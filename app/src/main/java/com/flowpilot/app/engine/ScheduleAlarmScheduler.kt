package com.flowpilot.app.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.flowpilot.app.data.model.Automation
import com.flowpilot.app.data.model.TriggerEvent
import com.flowpilot.app.data.model.triggerViews
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Schedules a single next-occurrence RTC_WAKEUP alarm for enabled TIME_SCHEDULE rules
 * so AutomationEngine wakes up reliably even when the CPU is suspended in Doze.
 */
internal object ScheduleAlarmScheduler {

    const val ACTION_SCHEDULE_ALARM = "com.flowpilot.app.ACTION_SCHEDULE_ALARM"
    const val WAKE_BUFFER_MS = 500L

    private const val TAG = "ScheduleAlarmScheduler"
    private const val REQUEST_CODE = 4001
    private const val WAKE_LOCK_TIMEOUT_MS = 20_000L
    private const val WAKE_LOCK_TAG = "FlowPilot:ScheduleWakeup"

    private val wakeLockLock = Any()
    private var activeWakeLock: PowerManager.WakeLock? = null

    fun sync(
        context: Context,
        rules: List<Automation>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val nextTriggerMs = nextTriggerEpochMillis(rules, now)
        if (nextTriggerMs == null) {
            cancel(appContext)
            return
        }

        val pendingIntent = buildPendingIntent(appContext, create = true) ?: return

        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    nextTriggerMs,
                    pendingIntent,
                )
                Log.i(TAG, "Scheduled next exact wake-up alarm at epochMs=$nextTriggerMs")
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    nextTriggerMs,
                    pendingIntent,
                )
                Log.i(TAG, "Scheduled next inexact wake-up alarm at epochMs=$nextTriggerMs")
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm denied, falling back to inexact idle alarm", e)
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                nextTriggerMs,
                pendingIntent,
            )
        }
    }

    fun cancel(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildPendingIntent(appContext, create = false) ?: return
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    fun acquireWakeLock(context: Context, timeoutMs: Long = WAKE_LOCK_TIMEOUT_MS) {
        synchronized(wakeLockLock) {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return
            val lock = activeWakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                WAKE_LOCK_TAG,
            ).apply {
                setReferenceCounted(false)
                activeWakeLock = this
            }
            lock.acquire(timeoutMs)
        }
    }

    fun releaseWakeLock() {
        synchronized(wakeLockLock) {
            val lock = activeWakeLock ?: return
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
    }

    /** Computes the earliest trigger timestamp strictly after the current local minute. */
    internal fun nextTriggerEpochMillis(
        rules: List<Automation>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Long? {
        val zone: ZoneId = now.zone
        val nowMinute = now.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)
        val scheduleTriggers = rules.triggerViews().filter {
            it.enabled &&
                it.triggerEvent == TriggerEvent.TIME_SCHEDULE &&
                it.scheduledMinute in 0..1439
        }
        if (scheduleTriggers.isEmpty()) return null

        var earliestMs: Long? = null
        for (rule in scheduleTriggers) {
            val hour = rule.scheduledMinute / 60
            val minute = rule.scheduledMinute % 60
            val days = rule.scheduledDays

            for (dayOffset in 0L..7L) {
                val date = nowMinute.toLocalDate().plusDays(dayOffset)
                if (days.isNotEmpty() && date.dayOfWeek.value !in days) continue
                val candidateLocal = date.atTime(hour, minute)
                if (!candidateLocal.isAfter(nowMinute)) continue

                val candidateMs = candidateLocal
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli() + WAKE_BUFFER_MS
                if (earliestMs == null || candidateMs < earliestMs) {
                    earliestMs = candidateMs
                }
                break
            }
        }
        return earliestMs
    }

    private fun buildPendingIntent(context: Context, create: Boolean): PendingIntent? {
        val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
            action = ACTION_SCHEDULE_ALARM
        }
        val flags = if (create) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }
}
