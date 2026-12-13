package com.flowpilot.app.engine

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.flowpilot.app.data.AutomationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Receives the schedule alarm (and clock / timezone / exact-alarm-permission changes), keeps the
 * CPU awake long enough for the engine loop to run the due rules, makes sure the engine service
 * is up, and arms the next alarm.
 */
class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val action = intent.action ?: return
        if (action != ScheduleAlarmScheduler.ACTION_FIRE &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED &&
            action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) return

        if (action == ScheduleAlarmScheduler.ACTION_FIRE) {
            // The engine loop ticks every 500 ms; this keeps the CPU up so it can claim the minute
            // and start the actions. Released automatically by the timeout.
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlowPilot:ScheduleAlarm")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MS)
            }
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repository = AutomationRepository(app)
                if (repository.isEngineEnabled.first()) {
                    // Restarts the service if it was killed; no-op when it is already running.
                    AutomationService.reconcileEnabled(app)
                    ScheduleAlarmScheduler.reschedule(app, repository.automations.first())
                } else {
                    ScheduleAlarmScheduler.cancel(app)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Schedule alarm handling failed (${t.javaClass.simpleName})")
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
    }

    private companion object {
        const val TAG = "ScheduleAlarmReceiver"
        const val WAKE_LOCK_MS = 60_000L
    }
}
