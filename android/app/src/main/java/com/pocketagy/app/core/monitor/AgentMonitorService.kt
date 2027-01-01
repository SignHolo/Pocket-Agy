package com.pocketagy.app.core.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pocketagy.app.MainActivity
import com.pocketagy.app.R
import com.pocketagy.app.core.akagi.AkagiMicroTaskRunner
import com.pocketagy.app.core.akagi.AkagiTimerEngine
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Opt-in foreground service that keeps watching active Antigravity 2.0 sessions
 * while the app is backgrounded and fires local alerts on completion or desktop pause.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@AndroidEntryPoint
class AgentMonitorService : Service() {

    @Inject
    lateinit var repository: PocketAgyRepository

    @Inject
    lateinit var settingsStore: SettingsStore

    @Inject
    lateinit var akagiTimerEngine: AkagiTimerEngine

    @Inject
    lateinit var microTaskRunner: AkagiMicroTaskRunner

    // Single-threaded dispatcher confines mutable AgentMonitorTracker & idleStopJob cleanly
    private val trackerDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val serviceScope = CoroutineScope(SupervisorJob() + trackerDispatcher)
    private val tracker = AgentMonitorTracker()
    private val recentAlertTimestamps = mutableMapOf<String, Long>()
    private var idleStopJob: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var startedMonitoring = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }

        ServiceCompat.startForeground(
            this,
            ONGOING_NOTIFICATION_ID,
            buildOngoingNotification("Monitoring active Antigravity agents…"),
            foregroundType,
        )

        if (!startedMonitoring) {
            startedMonitoring = true
            acquireWifiLock()
            startObserving()
        }

        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 6h dataSync foreground quota reached: notify user cleanly and re-arm timer alarms
        val notice = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Background monitor paused")
            .setContentText("Android reached its 6h background sync cap. Tap to resume live monitoring.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(createLaunchIntent(null))
            .build()
        notifySafely(TIMEOUT_NOTIFICATION_ID, notice)
        serviceScope.launch {
            runCatching { microTaskRunner.rescheduleNextAlarm() }
            releaseWifiLock()
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        idleStopJob?.cancel()
        releaseWifiLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startObserving() {
        akagiTimerEngine.start()
        serviceScope.launch {
            repository.startSocket()
        }

        serviceScope.launch {
            settingsStore.settings.collect { settings ->
                if (!settings.backgroundMonitorEnabled) {
                    stopSelf()
                }
            }
        }

        serviceScope.launch {
            repository.conversations.collect { conversations ->
                val alerts = tracker.onConversationsSnapshot(conversations)
                alerts.forEach { postAlert(it) }
                updateOngoingOrScheduleStop()
            }
        }

        serviceScope.launch {
            repository.liveFrames.collect { frame ->
                when (frame) {
                    is ServerFrame.ConversationStateFrame -> {
                        val alerts = tracker.onConversationStateFrame(frame)
                        alerts.forEach { postAlert(it) }
                        updateOngoingOrScheduleStop()
                    }

                    is ServerFrame.AcpPermissionRequestFrame,
                    is ServerFrame.AcpElicitationRequestFrame,
                    -> {
                        tracker.onAcpInteractiveFrame(frame)?.let { postAlert(it) }
                    }

                    else -> Unit
                }
            }
        }

        // Light fallback poll only when the global WebSocket is disconnected
        serviceScope.launch {
            while (true) {
                delay(FALLBACK_POLL_INTERVAL_MS)
                if (repository.socketState.value != SocketState.CONNECTED) {
                    repository.refreshConversations()
                }
            }
        }
    }

    private fun updateOngoingOrScheduleStop() {
        val count = tracker.activeRunningCount()
        if (count > 0) {
            idleStopJob?.cancel()
            idleStopJob = null
            val titles = tracker.activeRunningTitles()
            val text = if (count == 1) {
                "Running: ${titles.firstOrNull() ?: "Active session"}"
            } else {
                "$count active Antigravity agents running"
            }
            notifySafely(ONGOING_NOTIFICATION_ID, buildOngoingNotification(text))
        } else if (idleStopJob == null) {
            idleStopJob = serviceScope.launch {
                delay(IDLE_GRACE_MS)
                if (tracker.activeRunningCount() == 0) {
                    stopSelf()
                }
            }
        }
    }

    private fun postAlert(alert: MonitorAlert) {
        val dedupKey = "${alert::class.simpleName}:${alert.conversationId}"
        val now = System.currentTimeMillis()
        val lastAt = recentAlertTimestamps[dedupKey]
        if (lastAt != null && now - lastAt < ALERT_DEDUP_WINDOW_MS) {
            return
        }
        recentAlertTimestamps[dedupKey] = now

        val (title, body) = when (alert) {
            is MonitorAlert.AgentFinished ->
                "Agent finished" to alert.title
            is MonitorAlert.AwaitingDesktopConfirmation ->
                "Awaiting desktop confirmation" to alert.title
            is MonitorAlert.PermissionRequested ->
                "Permission requested: ${alert.toolName}" to alert.title
            is MonitorAlert.QuestionRequested ->
                "Agent needs your answer" to alert.title
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(createLaunchIntent(alert.conversationId))
            .build()

        val id = ALERT_NOTIFICATION_BASE_ID + (alert.conversationId.hashCode() and 0x0FFF)
        notifySafely(id, notification)
    }

    private fun buildOngoingNotification(contentText: String): Notification {
        val stopIntent = Intent(this, AgentMonitorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Pocket Agy Active Monitor")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(createLaunchIntent(null))
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun createLaunchIntent(conversationId: String?): PendingIntent {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!conversationId.isNullOrBlank()) {
                putExtra(EXTRA_CONVERSATION_ID, conversationId)
            }
        }
        val requestCode = if (conversationId.isNullOrBlank()) {
            0
        } else {
            1000 + (conversationId.hashCode() and 0x0FFF)
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifySafely(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                return
            }
        }
        runCatching {
            NotificationManagerCompat.from(this).notify(id, notification)
        }
    }

    private fun ensureNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val monitorChannel = NotificationChannel(
            CHANNEL_MONITOR,
            "Active Agent Monitor",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Silent ongoing indicator while watching running Antigravity agents."
        }
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS,
            "Agent Completion Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Notifies when an agent finishes a turn or waits for desktop confirmation."
        }
        manager.createNotificationChannel(monitorChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        runCatching {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager.createWifiLock(mode, "pocketagy:AgentMonitorWifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            wifiLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        }
        wifiLock = null
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "com.pocketagy.app.extra.CONVERSATION_ID"
        private const val CHANNEL_MONITOR = "pocket_agy_monitor"
        private const val CHANNEL_ALERTS = "pocket_agy_alerts"
        private const val ONGOING_NOTIFICATION_ID = 4101
        private const val TIMEOUT_NOTIFICATION_ID = 4102
        private const val ALERT_NOTIFICATION_BASE_ID = 4200
        private const val FALLBACK_POLL_INTERVAL_MS = 30_000L
        private const val IDLE_GRACE_MS = 25_000L
        private const val ALERT_DEDUP_WINDOW_MS = 10_000L
        private const val ACTION_STOP = "com.pocketagy.app.action.STOP_MONITOR"

        fun startIfNeeded(context: Context) {
            val intent = Intent(context, AgentMonitorService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AgentMonitorService::class.java)
            runCatching {
                context.stopService(intent)
            }
        }
    }
}
