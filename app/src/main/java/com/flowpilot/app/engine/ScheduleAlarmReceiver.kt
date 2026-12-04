package com.flowpilot.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flowpilot.app.data.AutomationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Handles exact schedule wake-up alarms and system clock/permission changes.
 */
class ScheduleAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        if (action == ScheduleAlarmScheduler.ACTION_SCHEDULE_ALARM) {
            ScheduleAlarmScheduler.acquireWakeLock(appContext)
        }

        receiverScope.launch {
            var handedOffToService = false
            try {
                val repository = AutomationRepository(appContext)
                if (!repository.isEngineEnabled.first()) {
                    ScheduleAlarmScheduler.cancel(appContext)
                    return@launch
                }
                val rules = repository.automations.first()
                when (action) {
                    ScheduleAlarmScheduler.ACTION_SCHEDULE_ALARM -> {
                        handedOffToService = AutomationService.dispatchScheduleWakeup(appContext)
                        if (!handedOffToService) {
                            ScheduleAlarmScheduler.sync(appContext, rules)
                        }
                    }
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    ACTION_EXACT_ALARM_PERMISSION_CHANGED,
                    -> {
                        ScheduleAlarmScheduler.sync(appContext, rules)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "ScheduleAlarmReceiver failed (${e.javaClass.simpleName})")
            } finally {
                if (!handedOffToService) {
                    ScheduleAlarmScheduler.releaseWakeLock()
                }
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        const val TAG = "ScheduleAlarmReceiver"
        // Matches AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED (API 31+)
        const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val HANDLED_ACTIONS = setOf(
            ScheduleAlarmScheduler.ACTION_SCHEDULE_ALARM,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_EXACT_ALARM_PERMISSION_CHANGED,
        )
    }
}
