package com.pocketagy.app.core.akagi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pocketagy.app.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Ultra-short-lived foreground micro-task service (`foregroundServiceType="shortService"` on
 * Android 14+) that wakes solely when an Akagi timer alarm is due or after boot/clock change.
 *
 * Injects ONLY [AkagiMicroTaskRunner] — never instantiating `PocketAgyRepository`,
 * `PocketAgyDatabase`, `BridgeWebSocket`, or Compose caches — holds a bounded 45s
 * `PARTIAL_WAKE_LOCK`, delivers due payloads to the host, arms the next exact real-time
 * delta alarm, and stops itself immediately (~1–2s lifetime).
 */
@AndroidEntryPoint
class AkagiMicroTaskService : Service() {

    @Inject
    lateinit var microTaskRunner: AkagiMicroTaskRunner

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = buildSilentNotification()
        val startedForeground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)

        if (!startedForeground) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val triggerSource = intent?.getStringExtra(EXTRA_TRIGGER_SOURCE)
            ?: AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM
        val probeClockFirst = intent?.getBooleanExtra(EXTRA_PROBE_CLOCK, true) ?: true

        acquireBoundedWakeLock()
        activeJob?.cancel()
        activeJob = serviceScope.launch {
            try {
                withTimeoutOrNull(WORK_TIMEOUT_MS) {
                    microTaskRunner.runMicroTaskCycle(
                        triggerSource = triggerSource,
                        syncPendingOps = true,
                        probeClockFirst = probeClockFirst,
                    )
                }
            } finally {
                releaseWakeLock()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        activeJob?.cancel()
        serviceScope.launch {
            runCatching { microTaskRunner.rescheduleNextAlarm() }
            releaseWakeLock()
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun acquireBoundedWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "pocketagy:AkagiMicroTask",
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Background Timer Delivery",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Brief micro-task wakeups delivering due Akagi timers to your host."
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildSilentNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Syncing due timer")
            .setSilent(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    companion object {
        private const val CHANNEL_ID = "pocket_agy_timer_microtask"
        private const val NOTIFICATION_ID = 5199
        private const val WAKE_LOCK_TIMEOUT_MS = 45_000L
        private const val WORK_TIMEOUT_MS = 40_000L
        private const val EXTRA_TRIGGER_SOURCE = "trigger_source"
        private const val EXTRA_PROBE_CLOCK = "probe_clock"

        /**
         * Attempts to launch [AkagiMicroTaskService] as a foreground `shortService`.
         * Returns `false` if the OS disallows FGS start from the current background state
         * so the caller can fall back cleanly to `BroadcastReceiver.goAsync()`.
         */
        fun start(
            context: Context,
            triggerSource: String = AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM,
            probeClockFirst: Boolean = true,
        ): Boolean = runCatching {
            val intent = Intent(context, AkagiMicroTaskService::class.java).apply {
                putExtra(EXTRA_TRIGGER_SOURCE, triggerSource)
                putExtra(EXTRA_PROBE_CLOCK, probeClockFirst)
            }
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrDefault(false)
    }
}
