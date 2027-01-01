package com.pocketagy.app.core.akagi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Doze-compatible [AlarmManager] receiver that wakes Pocket Agy's lightweight micro-task
 * listener right when an Akagi timer is due.
 *
 * Delegates to [AkagiMicroTaskService] (`shortService` + bounded `PARTIAL_WAKE_LOCK`) so
 * delivery is never killed at the 10-second `BroadcastReceiver.goAsync()` ceiling, while
 * injecting ONLY [AkagiMicroTaskRunner] (zero UI/WebSocket/chat-DB memory overhead).
 */
@AndroidEntryPoint
class AkagiTimerAlarmReceiver : BroadcastReceiver() {

    @Inject
    lateinit var microTaskRunner: AkagiMicroTaskRunner

    override fun onReceive(context: Context, intent: Intent?) {
        val startedService = AkagiMicroTaskService.start(
            context = context,
            triggerSource = AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM,
            probeClockFirst = true,
        )
        if (startedService) {
            return
        }

        // Graceful fallback if OS restricts background FGS start (e.g., exact alarm permission revoked)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(FALLBACK_TIMEOUT_MS) {
                    microTaskRunner.runMicroTaskCycle(
                        triggerSource = AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM,
                        syncPendingOps = true,
                        probeClockFirst = true,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val FALLBACK_TIMEOUT_MS = 8_500L
    }
}
