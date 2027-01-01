package com.pocketagy.app.core.akagi

import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.AkagiRoomsSnapshot
import com.pocketagy.app.core.model.AkagiTimer
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.data.PocketAgyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Foreground & WebSocket reactive coordinator for Akagi's timers and room registry.
 *
 * All durable execution, Host-clock-synced scheduling, exponential backoff, and delivery
 * live in the ultra-low-memory [AkagiMicroTaskRunner] so background alarm wakeups never
 * pull `PocketAgyRepository`, `BridgeWebSocket`, or chat caches into RAM.
 *
 * Zero polling loop: timers fire strictly via clock-synced `ELAPSED_REALTIME_WAKEUP` alarms,
 * WS reconnects, `akagi.pulse_ops` frames, and room-idle transitions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class AkagiTimerEngine @Inject constructor(
    private val timerDb: AkagiTimerDatabase,
    private val api: BridgeApiClient,
    private val connectionStore: ConnectionStore,
    private val repository: PocketAgyRepository,
    private val clockSync: HostClockSync,
    private val microTaskRunner: AkagiMicroTaskRunner,
) {
    private val dao = timerDb.timerDao()
    private val engineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val started = AtomicBoolean(false)
    private val lastWsPulseOpsWallMs = AtomicLong(0L)

    private val _rooms = MutableStateFlow(AkagiRoomsSnapshot())
    val rooms: StateFlow<AkagiRoomsSnapshot> = _rooms.asStateFlow()

    val timers: Flow<List<AkagiTimer>> = connectionStore.connectionFlow
        .map { it.activeProfileId ?: DEFAULT_PROFILE_ID }
        .flatMapLatest { profileId ->
            dao.observeTimers(profileId).map { entities ->
                AkagiTimerLogic.sortTimers(entities.map { it.toDomain() })
            }
        }

    fun start() {
        if (!started.compareAndSet(false, true)) {
            return
        }
        microTaskRunner.ensureNotificationChannel()

        // Re-anchor monotonic alarm schedule on UI/Monitor start
        scope.launch {
            microTaskRunner.rescheduleNextAlarm()
        }

        // Observe WS connection recovery -> clear network backoff, sync, and deliver any delayed timers
        scope.launch {
            repository.socketState.collect { state ->
                if (state == SocketState.CONNECTED) {
                    val profileId = currentProfileId()
                    if (profileId != null) {
                        microTaskRunner.clearNetworkBackoff(profileId)
                    }
                    // Deduplicate GET /akagi/pulse/pending if WS subscribe_global just pushed ops
                    val recentWsPush =
                        System.currentTimeMillis() - lastWsPulseOpsWallMs.get() < WS_PULSE_DEDUP_WINDOW_MS
                    microTaskRunner.runMicroTaskCycle(
                        triggerSource = AkagiMicroTaskRunner.TRIGGER_RECONNECT,
                        syncPendingOps = !recentWsPush,
                        probeClockFirst = false,
                    )
                    refreshRoomsInternal()
                }
            }
        }

        // Observe live bridge WS frames (clock sync, pulse ops, refresh ping, rooms, quota interrupt, room idle)
        scope.launch {
            repository.liveFrames.collect { frame ->
                when (frame) {
                    is ServerFrame.Hello -> {
                        val profileId = currentProfileId()
                        if (profileId != null) {
                            val shifted = clockSync.recordServerTimeIso(
                                profileId = profileId,
                                serverTimeIso = frame.serverTime,
                            )
                            if (shifted) {
                                microTaskRunner.rescheduleNextAlarm()
                            }
                        }
                    }

                    is ServerFrame.Pong -> {
                        val serverTs = frame.serverTs
                        val profileId = currentProfileId()
                        if (serverTs != null && profileId != null && frame.ts > 0L) {
                            val shifted = clockSync.recordRttSample(
                                profileId = profileId,
                                hostEpochMs = serverTs,
                                clientSendWallMs = frame.ts,
                                clientRecvWallMs = System.currentTimeMillis(),
                            )
                            if (shifted) {
                                microTaskRunner.rescheduleNextAlarm()
                            }
                        }
                    }

                    is ServerFrame.AkagiPulseOpsFrame -> {
                        lastWsPulseOpsWallMs.set(System.currentTimeMillis())
                        if (frame.ops.isNotEmpty()) {
                            microTaskRunner.applyOpsAndAck(frame.ops)
                            microTaskRunner.runMicroTaskCycle(
                                triggerSource = AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM,
                                syncPendingOps = false,
                                probeClockFirst = false,
                            )
                        }
                    }

                    is ServerFrame.AkagiTimersRefreshRequestedFrame -> {
                        microTaskRunner.pushTimerMirrorToBridge()
                    }

                    is ServerFrame.AkagiRoomsUpdatedFrame -> {
                        _rooms.value = frame.snapshot
                    }

                    is ServerFrame.AkagiTimerInterruptedFrame -> {
                        microTaskRunner.handleReactiveInterruption(frame)
                    }

                    is ServerFrame.ConversationStateFrame -> {
                        val isReady = frame.runState == RunState.IDLE ||
                            frame.activityPhase == ActivityPhase.IDLE ||
                            frame.activityPhase == ActivityPhase.BACKGROUND_ONLY
                        if (isReady && microTaskRunner.clearRoomBusy(frame.conversationId)) {
                            microTaskRunner.runMicroTaskCycle(
                                triggerSource = AkagiMicroTaskRunner.TRIGGER_EXACT_ALARM,
                                syncPendingOps = false,
                                probeClockFirst = false,
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    suspend fun syncAndDeliverDueTimers() = withContext(engineDispatcher) {
        microTaskRunner.runMicroTaskCycle(
            triggerSource = AkagiMicroTaskRunner.TRIGGER_RECONNECT,
            syncPendingOps = true,
            probeClockFirst = true,
        )
    }

    suspend fun refreshRooms(): Result<AkagiRoomsSnapshot> = withContext(engineDispatcher) {
        refreshRoomsInternal()
    }

    /**
     * Manual 1-click Recover / Resend for a timer interrupted by 5h quota cooldown
     * (or manually retried by Shiné). Never auto-creates or re-arms timers.
     */
    suspend fun recoverTimer(timerId: String): Result<String> =
        microTaskRunner.recoverTimer(timerId)

    suspend fun rescheduleNextAlarm() = microTaskRunner.rescheduleNextAlarm()

    private suspend fun refreshRoomsInternal(): Result<AkagiRoomsSnapshot> {
        val creds = currentCredentials()
            ?: return Result.failure(IllegalStateException("Device is not paired."))
        val (baseUrl, token, _) = creds
        return api.getAkagiRooms(baseUrl, token).onSuccess { snapshot ->
            _rooms.value = snapshot
        }
    }

    private suspend fun currentProfileId(): String? {
        val config = connectionStore.currentConfigOrNull()
            ?: runCatching { connectionStore.connectionFlow.first() }.getOrNull()
            ?: return null
        if (config.accessToken.isNullOrBlank()) return null
        return config.activeProfileId ?: DEFAULT_PROFILE_ID
    }

    private suspend fun currentCredentials(): Triple<String, String, String>? {
        val config = connectionStore.currentConfigOrNull()
            ?: runCatching { connectionStore.connectionFlow.first() }.getOrNull()
            ?: return null
        val token = config.accessToken?.takeIf { it.isNotBlank() } ?: return null
        val profileId = config.activeProfileId ?: DEFAULT_PROFILE_ID
        return Triple(config.baseUrl, token, profileId)
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "default"
        const val EXTRA_OPEN_TIMERS = "com.pocketagy.app.extra.OPEN_TIMERS"
        private const val WS_PULSE_DEDUP_WINDOW_MS = 2_000L
    }
}
