package com.pocketagy.app.core.akagi

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pocketagy.app.MainActivity
import com.pocketagy.app.R
import com.pocketagy.app.core.model.AkagiPulseAckRequest
import com.pocketagy.app.core.model.AkagiPulseOp
import com.pocketagy.app.core.model.AkagiTimerDeliverRequest
import com.pocketagy.app.core.model.AkagiTimersSyncRequest
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.storage.ConnectionStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ultra-low-memory background micro-task executor for Akagi's persistent timers.
 *
 * Intentionally has ZERO dependency on `PocketAgyRepository`, `PocketAgyDatabase`,
 * `BridgeWebSocket`, `NetworkMonitor`, or UI caches so Doze alarm wakeups touch only
 * `akagi_timers.db`, `ConnectionStore`, `HostClockSync`, and a bounded HTTP call.
 *
 * Preserves deliberate missed-timer delivery (`onLate == "deliver"`) with accurate Host-clock
 * time awareness (`lateBySeconds`, `lateByMinutes`, `clientClockOffsetMs`, `triggerSource`)
 * while eliminating 1.5s alarm storms via persisted exponential backoff and per-room busy tracking.
 */
@Singleton
class AkagiMicroTaskRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val timerDb: AkagiTimerDatabase,
    private val api: BridgeApiClient,
    private val connectionStore: ConnectionStore,
    private val clockSync: HostClockSync,
    private val alarmScheduler: AkagiAlarmScheduler,
) {
    private val dao = timerDb.timerDao()
    private val statePrefs = context.getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)
    private val cycleMutex = Mutex()
    private val busyRoomsUntilWallMs = ConcurrentHashMap<String, Long>()
    private val lastNotifiedInterruptByTimer = ConcurrentHashMap<String, Long>()

    fun ensureNotificationChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_TIMERS,
            "Akagi Timer Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when an Akagi timer is interrupted by 5h quota cooldown and ready for 1-click recovery."
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Performs a lightweight RTT-measured `/health` probe to synchronize Host UTC <-> Android
     * clock offset and verify host reachability fast before running delivery HTTP calls.
     * Returns `true` if the bridge host responded 200 OK, `false` if unreachable.
     */
    suspend fun syncClockViaHealth(profileId: String, baseUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val health = api.checkHealth(baseUrl).getOrNull() ?: return@withContext false
            val t1 = System.currentTimeMillis()
            val hostEpochMs = health.serverEpochMs
                ?: AkagiTimerLogic.parseIsoEpochMs(health.serverTime)
            if (hostEpochMs != null) {
                clockSync.recordRttSample(
                    profileId = profileId,
                    hostEpochMs = hostEpochMs,
                    clientSendWallMs = t0,
                    clientRecvWallMs = t1,
                )
            }
            true
        }

    fun clearNetworkBackoff(profileId: String) {
        statePrefs.edit()
            .remove(backoffUntilKey(profileId))
            .remove(failureCountKey(profileId))
            .apply()
    }

    fun clearRoomBusy(roomId: String): Boolean = busyRoomsUntilWallMs.remove(roomId) != null

    /**
     * Executes one complete micro-task wakeup cycle:
     * 1. Throttled (12h) history/dedup pruning.
     * 2. Optional Host clock RTT probe on cold wake / time jump.
     * 3. Optional pending pulse outbox sync + transactional ACK.
     * 4. Context-aware delivery of due timers (including deliberate missed-timer catch-up).
     * 5. Arms the next exact monotonic `ELAPSED_REALTIME_WAKEUP` delta and returns.
     */
    suspend fun runMicroTaskCycle(
        triggerSource: String,
        syncPendingOps: Boolean = true,
        probeClockFirst: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        cycleMutex.withLock {
            ensureNotificationChannel()
            maybePruneHistory()

            val activeProfileId = resolveActiveProfileId()
            val pendingProfileIds = dao.getPendingHostProfileIds()
            val profilesToCheck = linkedSetOf<String>().apply {
                if (activeProfileId != null) add(activeProfileId)
                addAll(pendingProfileIds)
            }

            for (profileId in profilesToCheck) {
                val creds = connectionStore.credentialsForProfile(profileId) ?: continue
                val (baseUrl, token) = creds

                var hostReachable = true
                if (probeClockFirst || !clockSync.hasSample(profileId)) {
                    hostReachable = syncClockViaHealth(profileId, baseUrl)
                }

                if (!hostReachable) {
                    // Host is offline right now: evaluate offline on_late=skip rules cleanly,
                    // keep deliberate on_late=deliver timers pending, and back off exponentially.
                    val hasDeliverableDue = evaluateOfflineSkipOnly(profileId)
                    if (hasDeliverableDue) {
                        recordNetworkFailureBackoff(profileId, System.currentTimeMillis())
                    }
                    continue
                }

                if (syncPendingOps && profileId == activeProfileId) {
                    api.getAkagiPendingOps(baseUrl, token).onSuccess { pending ->
                        clearNetworkBackoff(profileId)
                        if (pending.ops.isNotEmpty()) {
                            applyOpsAndAckInternal(profileId, baseUrl, token, pending.ops)
                        }
                    }
                }

                deliverDueTimersForProfile(
                    profileId = profileId,
                    baseUrl = baseUrl,
                    token = token,
                    triggerSource = triggerSource,
                )
            }

            rescheduleNextAlarmInternal()
        }
    }

    suspend fun applyOpsAndAck(ops: List<AkagiPulseOp>) = withContext(Dispatchers.IO) {
        if (ops.isEmpty()) return@withContext
        cycleMutex.withLock {
            val (profileId, baseUrl, token) = resolveActiveCredentials() ?: return@withLock
            applyOpsAndAckInternal(profileId, baseUrl, token, ops)
            rescheduleNextAlarmInternal()
        }
    }

    suspend fun pushTimerMirrorToBridge() = withContext(Dispatchers.IO) {
        val (profileId, baseUrl, token) = resolveActiveCredentials() ?: return@withContext
        pushTimerMirrorInternal(profileId, baseUrl, token)
    }

    suspend fun handleReactiveInterruption(frame: ServerFrame.AkagiTimerInterruptedFrame) =
        withContext(Dispatchers.IO) {
            cycleMutex.withLock {
                ensureNotificationChannel()
                val (profileId, baseUrl, token) = resolveActiveCredentials() ?: return@withLock
                val existing = dao.getTimer(profileId, frame.timerId) ?: return@withLock
                if (AkagiTimerLogic.buildDeliveryKey(existing.id, existing.fireAtIso) != frame.deliveryKey) {
                    return@withLock
                }
                dao.upsertTimer(
                    existing.copy(
                        status = "interrupted",
                        deliveredAtIso = null,
                        resolvedAtIso = null,
                        resolvedAtMs = null,
                        interruptedReason = frame.reason,
                        resetAtIso = frame.resetAt,
                    ),
                )
                pushTimerMirrorInternal(profileId, baseUrl, token)
                postInterruptedNotification(existing, frame.resetAt)
            }
        }

    /**
     * Manual 1-click Recover / Resend for a timer interrupted by 5h quota cooldown.
     * Never auto-creates or re-arms timers.
     */
    suspend fun recoverTimer(timerId: String): Result<String> = withContext(Dispatchers.IO) {
        cycleMutex.withLock {
            val (profileId, baseUrl, token) = resolveActiveCredentials()
                ?: return@withLock Result.failure(
                    IllegalStateException("Device is not paired with a bridge host."),
                )
            val entity = dao.getTimer(profileId, timerId)
                ?: return@withLock Result.failure(
                    IllegalStateException("Timer '$timerId' was not found."),
                )

            val wallNowMs = System.currentTimeMillis()
            val offsetMs = clockSync.getOffsetMs(profileId)
            val hostNowMs = HostClockMath.estimatedHostNowMs(wallNowMs, offsetMs)
            val nowIso = Instant.ofEpochMilli(hostNowMs).toString()
            val lateSec = HostClockMath.computeLateBySeconds(entity.fireAtMs, wallNowMs, offsetMs)
            val lateMin = lateSec / 60
            val deliveryKey = AkagiTimerLogic.buildDeliveryKey(entity.id, entity.fireAtIso)

            val response = api.deliverAkagiTimer(
                baseUrl = baseUrl,
                accessToken = token,
                body = AkagiTimerDeliverRequest(
                    timerId = entity.id,
                    kind = entity.kind,
                    roomId = entity.roomId,
                    fireAt = entity.fireAtIso,
                    prompt = entity.prompt,
                    label = entity.label,
                    lateByMinutes = lateMin,
                    deliveryKey = deliveryKey,
                    manualRecover = true,
                    recoveryReason = entity.interruptedReason ?: "manual_recover",
                    clientClockOffsetMs = offsetMs,
                    lateBySeconds = lateSec,
                    triggerSource = TRIGGER_MANUAL,
                ),
            ).getOrElse { err ->
                return@withLock Result.failure(err)
            }

            when (response.status) {
                "delivered" -> {
                    val deliveredAt = response.deliveredAt ?: nowIso
                    dao.upsertTimer(
                        entity.copy(
                            status = "delivered",
                            deliveredAtIso = deliveredAt,
                            resolvedAtIso = deliveredAt,
                            resolvedAtMs = hostNowMs,
                            lateByMinutes = lateMin,
                            interruptedReason = null,
                            resetAtIso = null,
                            skipReason = null,
                        ),
                    )
                    clearNetworkBackoff(profileId)
                    pushTimerMirrorInternal(profileId, baseUrl, token)
                    rescheduleNextAlarmInternal()
                    Result.success("Recovered and sent to room.")
                }

                "quota_cooldown" -> {
                    dao.upsertTimer(
                        entity.copy(
                            status = "interrupted",
                            interruptedReason = "quota_5h_cooldown",
                            resetAtIso = response.resetAt ?: entity.resetAtIso,
                        ),
                    )
                    pushTimerMirrorInternal(profileId, baseUrl, token)
                    Result.failure(
                        IllegalStateException(
                            response.message ?: "5h quota limit is still on cooldown.",
                        ),
                    )
                }

                "busy" -> {
                    val waitSec = (response.retryAfterSeconds ?: 10).coerceIn(5, 60)
                    busyRoomsUntilWallMs[entity.roomId] = wallNowMs + waitSec * 1_000L
                    rescheduleNextAlarmInternal()
                    Result.failure(
                        IllegalStateException("Target room is mid-turn right now. Try again once idle."),
                    )
                }

                "room_not_found" -> {
                    dao.upsertTimer(
                        entity.copy(
                            status = "skipped",
                            resolvedAtIso = nowIso,
                            resolvedAtMs = hostNowMs,
                            skipReason = "room_not_found",
                            interruptedReason = null,
                        ),
                    )
                    pushTimerMirrorInternal(profileId, baseUrl, token)
                    rescheduleNextAlarmInternal()
                    Result.failure(
                        IllegalStateException(response.message ?: "Target room no longer exists."),
                    )
                }

                else -> Result.failure(
                    IllegalStateException("Unexpected delivery status: ${response.status}"),
                )
            }
        }
    }

    suspend fun rescheduleNextAlarm() = withContext(Dispatchers.IO) {
        cycleMutex.withLock {
            rescheduleNextAlarmInternal()
        }
    }

    private suspend fun applyOpsAndAckInternal(
        profileId: String,
        baseUrl: String,
        token: String,
        ops: List<AkagiPulseOp>,
    ) {
        val hostNowMs = clockSync.estimatedHostNowMs(profileId)
        val nowIso = Instant.ofEpochMilli(hostNowMs).toString()

        val updated = dao.applyPulseOpsTransactionally(
            hostProfileId = profileId,
            ops = ops,
            nowMs = hostNowMs,
            nowIso = nowIso,
        )

        api.ackAkagiPulseOps(
            baseUrl = baseUrl,
            accessToken = token,
            body = AkagiPulseAckRequest(
                ackedOpIds = ops.map { it.opId },
                timers = updated,
            ),
        )
    }

    private suspend fun evaluateOfflineSkipOnly(profileId: String): Boolean {
        val wallNowMs = System.currentTimeMillis()
        val offsetMs = clockSync.getOffsetMs(profileId)
        val hostNowMs = HostClockMath.estimatedHostNowMs(wallNowMs, offsetMs)
        val hostNowIso = Instant.ofEpochMilli(hostNowMs).toString()
        val dueEntities = dao.getDuePendingTimers(profileId, hostNowMs)
        var hasDeliverableDue = false
        for (entity in dueEntities) {
            if (
                AkagiTimerLogic.shouldSkipExpired(
                    onLate = entity.onLate,
                    maxLateMinutes = entity.maxLateMinutes,
                    fireAtMs = entity.fireAtMs,
                    nowMs = hostNowMs,
                )
            ) {
                dao.upsertTimer(
                    entity.copy(
                        status = "skipped",
                        resolvedAtIso = hostNowIso,
                        resolvedAtMs = hostNowMs,
                        lateByMinutes = HostClockMath.computeLateByMinutes(
                            entity.fireAtMs,
                            wallNowMs,
                            offsetMs,
                        ),
                        skipReason = "expired_late",
                    ),
                )
            } else {
                hasDeliverableDue = true
            }
        }
        return hasDeliverableDue
    }

    private suspend fun deliverDueTimersForProfile(
        profileId: String,
        baseUrl: String,
        token: String,
        triggerSource: String,
    ) {
        val initialWallMs = System.currentTimeMillis()
        val offsetMs = clockSync.getOffsetMs(profileId)
        val initialHostNowMs = HostClockMath.estimatedHostNowMs(initialWallMs, offsetMs)

        val dueEntities = dao.getDuePendingTimers(profileId, initialHostNowMs)
        if (dueEntities.isEmpty()) {
            return
        }

        var stateChanged = false
        var deliveredCount = 0

        for (entity in dueEntities) {
            val checkWallMs = System.currentTimeMillis()
            val checkOffsetMs = clockSync.getOffsetMs(profileId)
            val checkHostNowMs = HostClockMath.estimatedHostNowMs(checkWallMs, checkOffsetMs)
            val checkHostIso = Instant.ofEpochMilli(checkHostNowMs).toString()

            // Respect on_late=skip even while offline/disconnected (evaluated in Host UTC)
            if (
                AkagiTimerLogic.shouldSkipExpired(
                    onLate = entity.onLate,
                    maxLateMinutes = entity.maxLateMinutes,
                    fireAtMs = entity.fireAtMs,
                    nowMs = checkHostNowMs,
                )
            ) {
                dao.upsertTimer(
                    entity.copy(
                        status = "skipped",
                        resolvedAtIso = checkHostIso,
                        resolvedAtMs = checkHostNowMs,
                        lateByMinutes = HostClockMath.computeLateByMinutes(
                            entity.fireAtMs,
                            checkWallMs,
                            checkOffsetMs,
                        ),
                        skipReason = "expired_late",
                    ),
                )
                stateChanged = true
                continue
            }

            // Skip rooms known to be mid-turn until backoff clears or WS reports idle
            val busyUntil = busyRoomsUntilWallMs[entity.roomId]
            if (busyUntil != null && checkWallMs < busyUntil) {
                continue
            }

            // Short coalesced spacing between multiple due deliveries
            if (deliveredCount > 0) {
                delay(INTER_DELIVERY_GAP_MS)
            }

            val lateSec = HostClockMath.computeLateBySeconds(
                fireAtHostMs = entity.fireAtMs,
                androidWallMs = checkWallMs,
                clockOffsetMs = checkOffsetMs,
            )
            val lateMin = lateSec / 60
            val effectiveTrigger = if (
                lateSec >= DELAYED_CATCHUP_THRESHOLD_SEC &&
                triggerSource == TRIGGER_EXACT_ALARM
            ) {
                TRIGGER_DELAYED_CATCHUP
            } else {
                triggerSource
            }
            val deliveryKey = AkagiTimerLogic.buildDeliveryKey(entity.id, entity.fireAtIso)

            val result = api.deliverAkagiTimer(
                baseUrl = baseUrl,
                accessToken = token,
                body = AkagiTimerDeliverRequest(
                    timerId = entity.id,
                    kind = entity.kind,
                    roomId = entity.roomId,
                    fireAt = entity.fireAtIso,
                    prompt = entity.prompt,
                    label = entity.label,
                    lateByMinutes = lateMin,
                    deliveryKey = deliveryKey,
                    clientClockOffsetMs = checkOffsetMs,
                    lateBySeconds = lateSec,
                    triggerSource = effectiveTrigger,
                ),
            )

            val response = result.getOrNull()
            if (response == null) {
                // Deliberate missed-timer behavior: keep pending & apply bounded exponential backoff
                recordNetworkFailureBackoff(profileId, System.currentTimeMillis())
                break
            }

            clearNetworkBackoff(profileId)

            when (response.status) {
                "delivered" -> {
                    val deliveredAt = response.deliveredAt ?: checkHostIso
                    dao.upsertTimer(
                        entity.copy(
                            status = "delivered",
                            deliveredAtIso = deliveredAt,
                            resolvedAtIso = deliveredAt,
                            resolvedAtMs = checkHostNowMs,
                            lateByMinutes = lateMin,
                            skipReason = null,
                            interruptedReason = null,
                            resetAtIso = null,
                        ),
                    )
                    busyRoomsUntilWallMs.remove(entity.roomId)
                    deliveredCount += 1
                    stateChanged = true
                }

                "busy" -> {
                    val waitSec = (response.retryAfterSeconds ?: 10).coerceIn(5, 60)
                    busyRoomsUntilWallMs[entity.roomId] = checkWallMs + waitSec * 1_000L
                }

                "quota_cooldown" -> {
                    dao.upsertTimer(
                        entity.copy(
                            status = "interrupted",
                            interruptedReason = "quota_5h_cooldown",
                            resetAtIso = response.resetAt,
                            lateByMinutes = lateMin,
                        ),
                    )
                    stateChanged = true
                    postInterruptedNotification(entity, response.resetAt)
                }

                "room_not_found" -> {
                    dao.upsertTimer(
                        entity.copy(
                            status = "skipped",
                            resolvedAtIso = checkHostIso,
                            resolvedAtMs = checkHostNowMs,
                            lateByMinutes = lateMin,
                            skipReason = "room_not_found",
                        ),
                    )
                    stateChanged = true
                }
            }
        }

        if (stateChanged) {
            pushTimerMirrorInternal(profileId, baseUrl, token)
        }
    }

    /**
     * Computes the exact clock-synced real-time delta until the next wakeup across all
     * profiles that have valid credentials, honoring both per-profile network backoff and
     * per-room busy backoff so AlarmManager NEVER enters a 1.5s Doze alarm storm.
     */
    private suspend fun rescheduleNextAlarmInternal() {
        val wallNowMs = System.currentTimeMillis()
        val pendingProfiles = dao.getPendingHostProfileIds()
        if (pendingProfiles.isEmpty()) {
            alarmScheduler.scheduleNextWakeupInMs(null)
            return
        }

        var soonestDelayMs: Long? = null
        for (profileId in pendingProfiles) {
            // Skip profiles without paired credentials (prevents unresolvable alarm storms)
            if (connectionStore.credentialsForProfile(profileId) == null) {
                continue
            }
            val pendingTimers = dao.getPendingTimersForHost(profileId)
            if (pendingTimers.isEmpty()) continue

            val offsetMs = clockSync.getOffsetMs(profileId)
            val profileBackoffUntil = getNetworkBackoffUntilMs(profileId)

            for (timer in pendingTimers) {
                val roomBusyUntil = busyRoomsUntilWallMs[timer.roomId]?.takeIf { it > wallNowMs }
                val effectiveBackoffUntil = listOfNotNull(profileBackoffUntil, roomBusyUntil)
                    .maxOrNull()
                val delayMs = HostClockMath.computeNextAlarmDelayMs(
                    soonestFireAtHostMs = timer.fireAtMs,
                    androidWallMs = wallNowMs,
                    clockOffsetMs = offsetMs,
                    backoffUntilWallMs = effectiveBackoffUntil,
                ) ?: continue
                if (soonestDelayMs == null || delayMs < soonestDelayMs) {
                    soonestDelayMs = delayMs
                }
            }
        }

        alarmScheduler.scheduleNextWakeupInMs(soonestDelayMs)
    }

    private suspend fun pushTimerMirrorInternal(
        profileId: String,
        baseUrl: String,
        token: String,
    ) {
        val current = AkagiTimerLogic.sortTimers(
            dao.getTimersForHost(profileId).map { it.toDomain() },
        )
        api.syncAkagiTimers(
            baseUrl = baseUrl,
            accessToken = token,
            body = AkagiTimersSyncRequest(timers = current),
        )
    }

    private suspend fun maybePruneHistory() {
        val nowMs = System.currentTimeMillis()
        val lastPrune = statePrefs.getLong(KEY_LAST_PRUNE_WALL_MS, 0L)
        if (nowMs - lastPrune < PRUNE_INTERVAL_MS) {
            return
        }
        dao.pruneExpiredHistory(nowMs - AkagiTimerLogic.RETENTION_MS)
        dao.pruneOldAppliedOps(nowMs - AkagiTimerLogic.APPLIED_OP_RETENTION_MS)
        statePrefs.edit().putLong(KEY_LAST_PRUNE_WALL_MS, nowMs).apply()
    }

    private fun recordNetworkFailureBackoff(profileId: String, wallNowMs: Long) {
        val prevCount = statePrefs.getInt(failureCountKey(profileId), 0)
        val nextCount = (prevCount + 1).coerceAtMost(10)
        val backoffMs = HostClockMath.computeExponentialBackoffMs(nextCount)
        statePrefs.edit()
            .putInt(failureCountKey(profileId), nextCount)
            .putLong(backoffUntilKey(profileId), wallNowMs + backoffMs)
            .apply()
    }

    private fun getNetworkBackoffUntilMs(profileId: String): Long? {
        val until = statePrefs.getLong(backoffUntilKey(profileId), 0L)
        return until.takeIf { it > 0L }
    }

    private suspend fun resolveActiveProfileId(): String? {
        val config = connectionStore.currentConfigOrNull()
            ?: runCatching { connectionStore.connectionFlow.first() }.getOrNull()
            ?: return null
        if (config.accessToken.isNullOrBlank()) return null
        return config.activeProfileId ?: AkagiTimerEngine.DEFAULT_PROFILE_ID
    }

    private suspend fun resolveActiveCredentials(): Triple<String, String, String>? {
        val config = connectionStore.currentConfigOrNull()
            ?: runCatching { connectionStore.connectionFlow.first() }.getOrNull()
            ?: return null
        val token = config.accessToken?.takeIf { it.isNotBlank() } ?: return null
        val profileId = config.activeProfileId ?: AkagiTimerEngine.DEFAULT_PROFILE_ID
        return Triple(profileId, config.baseUrl, token)
    }

    private fun postInterruptedNotification(entity: AkagiTimerEntity, resetAtIso: String?) {
        val now = System.currentTimeMillis()
        val prev = lastNotifiedInterruptByTimer[entity.id]
        if (prev != null && now - prev < INTERRUPT_ALERT_DEDUP_MS) {
            return
        }
        lastNotifiedInterruptByTimer[entity.id] = now

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val label = if (entity.kind == "heartbeat") {
            "Heartbeat"
        } else {
            entity.label.ifBlank { "Alarm" }
        }
        val body = if (!resetAtIso.isNullOrBlank()) {
            "$label paused on 5h quota cooldown. Tap Timers to recover once quota resets."
        } else {
            "$label paused on 5h quota cooldown. Tap Timers for 1-click recovery."
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AkagiTimerEngine.EXTRA_OPEN_TIMERS, true)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            7843,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_TIMERS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Timer interrupted (5h quota)")
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_BASE_ID + (entity.id.hashCode() and 0x0FFF), notification)
        }
    }

    private fun backoffUntilKey(profileId: String): String = "backoff_until_$profileId"
    private fun failureCountKey(profileId: String): String = "failure_count_$profileId"

    companion object {
        const val TRIGGER_EXACT_ALARM = "exact_alarm"
        const val TRIGGER_DELAYED_CATCHUP = "delayed_catchup"
        const val TRIGGER_RECONNECT = "reconnect"
        const val TRIGGER_MANUAL = "manual"

        private const val STATE_PREFS_NAME = "pocket_agy_timer_state"
        private const val KEY_LAST_PRUNE_WALL_MS = "last_prune_wall_ms"
        private const val PRUNE_INTERVAL_MS = 12L * 60L * 60L * 1000L
        private const val INTER_DELIVERY_GAP_MS = 1_500L
        private const val DELAYED_CATCHUP_THRESHOLD_SEC = 60
        private const val INTERRUPT_ALERT_DEDUP_MS = 10 * 60_000L
        private const val CHANNEL_TIMERS = "pocket_agy_akagi_timers"
        private const val NOTIFICATION_BASE_ID = 5100
    }
}
