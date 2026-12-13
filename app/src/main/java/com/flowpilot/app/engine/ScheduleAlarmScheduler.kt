package com.flowpilot.app.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.flowpilot.app.data.model.Automation
import com.flowpilot.app.data.model.TriggerDefinition
import com.flowpilot.app.data.model.TriggerEvent
import com.flowpilot.app.data.model.triggerViews
import java.time.Instant
import java.time.ZoneId

/**
 * Wakes the device for the next TIME_SCHEDULE occurrence. The engine's 500 ms coroutine loop
 * cannot run while the CPU sleeps (screen off / Doze), so a single AlarmManager alarm is kept
 * armed for the earliest upcoming fixed-time or interval occurrence. When it fires,
 * [ScheduleAlarmReceiver] wakes the CPU long enough for the engine loop to claim and run it.
 */
object ScheduleAlarmScheduler {
    private const val TAG = "ScheduleAlarm"
    const val ACTION_FIRE = "com.flowpilot.app.action.SCHEDULE_ALARM"
    private const val REQUEST_CODE = 7001
    // Fire just after the boundary so ScheduleWindow's minute truncation always sees the new minute.
    private const val BOUNDARY_PAD_MS = 1_000L

    /** Earliest enabled schedule occurrence strictly after [now], or null if there is none. */
    internal fun nextOccurrence(rules: List<Automation>, now: Instant, zone: ZoneId): Instant? {
        val schedules = rules.triggerViews().filter { it.enabled && it.triggerEvent == TriggerEvent.TIME_SCHEDULE }
        var best: Instant? = null
        for (rule in schedules) {
            val candidate = if (rule.intervalMinutes != null) {
                nextIntervalOccurrence(
                    TriggerDefinition.Schedule(
                        rule.scheduledMinute, rule.scheduledDays, rule.intervalMinutes,
                        rule.windowStartMinute, rule.windowEndMinute,
                    ),
                    now, zone,
                )
            } else {
                nextFixedOccurrence(rule.scheduledMinute, rule.scheduledDays, now, zone)
            }
            if (candidate != null && (best == null || candidate < best)) best = candidate
        }
        return best
    }

    internal fun nextFixedOccurrence(minuteOfDay: Int, days: Set<Int>, now: Instant, zone: ZoneId): Instant? {
        if (minuteOfDay !in 0..1439) return null
        val today = now.atZone(zone).toLocalDate()
        for (offset in 0L..8L) {
            val date = today.plusDays(offset)
            if (days.isNotEmpty() && date.dayOfWeek.value !in days) continue
            val local = date.atTime(minuteOfDay / 60, minuteOfDay % 60)
            // A local time skipped by a DST jump never happens; the engine skips it too.
            if (zone.rules.getValidOffsets(local).isEmpty()) continue
            val instant = local.atZone(zone).toInstant()
            if (instant > now) return instant
        }
        return null
    }

    /** Arms (or clears) the alarm for the current rule set. Safe to call as often as needed. */
    fun reschedule(context: Context, rules: List<Automation>) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val next = nextOccurrence(rules, Instant.now(), ZoneId.systemDefault())
        if (next == null) {
            cancel(app)
            return
        }
        val triggerAt = next.toEpochMilli() + BOUNDARY_PAD_MS
        val pi = pendingIntent(app)
        try {
            if (canScheduleExact(am)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                // Exact alarm access not granted: still wakes the device, but the system may delay it.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm denied, using inexact alarm")
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pendingIntent(app))
    }

    fun canScheduleExact(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return canScheduleExact(am)
    }

    /** Opens "Alarms & reminders" for this app (Android 12+). Null on older versions. */
    fun exactAlarmSettingsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else null

    private fun canScheduleExact(am: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, ScheduleAlarmReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
