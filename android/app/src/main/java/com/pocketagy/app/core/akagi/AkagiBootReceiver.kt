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
 * Re-anchors the clock-synced monotonic [AlarmManager] schedule from `akagi_timers.db` after
 * device reboot, app update, manual clock change, or timezone change — without pulling heavy
 * UI/WebSocket dependencies into memory.
 */
@AndroidEntryPoint
class AkagiBootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var microTaskRunner: AkagiMicroTaskRunner

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        val triggerSource = AkagiMicroTaskRunner.TRIGGER_DELAYED_CATCHUP
        val startedService = AkagiMicroTaskService.start(
            context = context,
            triggerSource = triggerSource,
            probeClockFirst = true,
        )
        if (startedService) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(FALLBACK_TIMEOUT_MS) {
                    microTaskRunner.rescheduleNextAlarm()
                    microTaskRunner.runMicroTaskCycle(
                        triggerSource = triggerSource,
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
