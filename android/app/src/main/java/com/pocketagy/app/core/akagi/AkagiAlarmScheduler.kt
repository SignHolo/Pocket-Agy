package com.pocketagy.app.core.akagi

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * Schedules a single Doze-compatible Android [AlarmManager] wakeup using monotonic
 * [AlarmManager.ELAPSED_REALTIME_WAKEUP] driven by the Host <-> Android clock-synced real-time
 * delta. Immune to wall-clock drift while sleeping, and deduplicates redundant cancel IPCs.
 */
class AkagiAlarmScheduler(
    private val context: Context,
) {
    private val alarmManager: AlarmManager? =
        context.getSystemService(AlarmManager::class.java)

    @Volatile
    private var hasScheduledAlarm: Boolean = true

    /**
     * Arms the next wakeup [delayMs] from now in monotonic real time, or cancels the alarm
     * when [delayMs] is `null`.
     */
    fun scheduleNextWakeupInMs(delayMs: Long?) {
        val manager = alarmManager ?: return
        val pendingIntent = buildPendingIntent()
        if (delayMs == null) {
            if (hasScheduledAlarm) {
                runCatching { manager.cancel(pendingIntent) }
                hasScheduledAlarm = false
            }
            return
        }

        val triggerAtElapsed = HostClockMath.computeElapsedTriggerAtMs(
            elapsedRealtimeNowMs = SystemClock.elapsedRealtime(),
            delayMs = delayMs,
            minLeadMs = MIN_LEAD_MS,
        )
        runCatching {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
            if (canExact) {
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent,
                )
            } else {
                manager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent,
                )
            }
            hasScheduledAlarm = true
        }
    }

    /**
     * Wall-clock convenience overload delegating to monotonic [scheduleNextWakeupInMs].
     */
    fun scheduleNextWakeup(triggerAtMs: Long?) {
        if (triggerAtMs == null) {
            scheduleNextWakeupInMs(null)
            return
        }
        scheduleNextWakeupInMs(triggerAtMs - System.currentTimeMillis())
    }

    private fun buildPendingIntent(): PendingIntent {
        val intent = Intent(context, AkagiTimerAlarmReceiver::class.java).apply {
            action = ACTION_CHECK_TIMERS
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_CHECK_TIMERS = "com.pocketagy.app.action.AKAGI_CHECK_TIMERS"
        private const val REQUEST_CODE = 7842
        private const val MIN_LEAD_MS = HostClockMath.DEFAULT_MIN_LEAD_MS
    }
}
