package com.pocketagy.app.core.akagi

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToLong

data class ClockOffsetUpdate(
    val offsetMs: Long,
    val shiftedSignificantly: Boolean,
)

/**
 * Pure, JVM-testable clock-offset & real-time delta math synchronizing Host UTC timer
 * timestamps to Android's wall & monotonic (`ELAPSED_REALTIME`) clocks.
 */
object HostClockMath {
    const val MAX_VALID_RTT_MS: Long = 10_000L
    const val CLOCK_JUMP_THRESHOLD_MS: Long = 5_000L
    const val REANCHOR_THRESHOLD_MS: Long = 2_000L
    const val DEFAULT_MIN_LEAD_MS: Long = 1_500L

    private val BACKOFF_STEPS_MS = longArrayOf(
        30_000L,
        60_000L,
        120_000L,
        300_000L,
        900_000L,
    )

    /**
     * Computes `hostEpochMs - androidMidpointWallMs` for an RTT-measured probe (`ping`/`pong` or `/health`).
     * Returns `null` if RTT exceeds [MAX_VALID_RTT_MS] or inputs are invalid.
     */
    fun computeSampleOffsetMs(
        hostEpochMs: Long,
        clientSendWallMs: Long,
        clientRecvWallMs: Long,
    ): Long? {
        if (hostEpochMs <= 0L || clientSendWallMs <= 0L || clientRecvWallMs <= 0L) {
            return null
        }
        val rttMs = (clientRecvWallMs - clientSendWallMs).coerceAtLeast(0L)
        if (rttMs > MAX_VALID_RTT_MS) {
            return null
        }
        val midpointWallMs = clientSendWallMs + (rttMs / 2L)
        return hostEpochMs - midpointWallMs
    }

    /**
     * Computes one-way `hostEpochMs - clientRecvWallMs` for server-initiated timestamps (`hello.serverTime`).
     */
    fun computeOneWayOffsetMs(hostEpochMs: Long, clientRecvWallMs: Long): Long =
        hostEpochMs - clientRecvWallMs

    /**
     * Exponentially smooths clock offset while immediately snapping on large wall-clock jumps
     * (e.g., manual time changes or NTP resyncs).
     */
    fun smoothOffset(
        previousOffsetMs: Long?,
        sampleOffsetMs: Long,
        hasPreviousSample: Boolean,
    ): ClockOffsetUpdate {
        if (!hasPreviousSample || previousOffsetMs == null) {
            return ClockOffsetUpdate(
                offsetMs = sampleOffsetMs,
                shiftedSignificantly = abs(sampleOffsetMs) > REANCHOR_THRESHOLD_MS,
            )
        }
        val delta = abs(sampleOffsetMs - previousOffsetMs)
        if (delta > CLOCK_JUMP_THRESHOLD_MS) {
            return ClockOffsetUpdate(
                offsetMs = sampleOffsetMs,
                shiftedSignificantly = true,
            )
        }
        val smoothed = (previousOffsetMs * 0.7 + sampleOffsetMs * 0.3).roundToLong()
        return ClockOffsetUpdate(
            offsetMs = smoothed,
            shiftedSignificantly = abs(smoothed - previousOffsetMs) > REANCHOR_THRESHOLD_MS,
        )
    }

    fun estimatedHostNowMs(androidWallMs: Long, clockOffsetMs: Long): Long =
        androidWallMs + clockOffsetMs

    fun computeDelayUntilFireMs(
        fireAtHostMs: Long,
        androidWallMs: Long,
        clockOffsetMs: Long,
    ): Long = fireAtHostMs - estimatedHostNowMs(androidWallMs, clockOffsetMs)

    fun computeLateBySeconds(
        fireAtHostMs: Long,
        androidWallMs: Long,
        clockOffsetMs: Long,
    ): Int {
        val diffMs = estimatedHostNowMs(androidWallMs, clockOffsetMs) - fireAtHostMs
        if (diffMs <= 0L) return 0
        return (diffMs / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun computeLateByMinutes(
        fireAtHostMs: Long,
        androidWallMs: Long,
        clockOffsetMs: Long,
    ): Int = computeLateBySeconds(fireAtHostMs, androidWallMs, clockOffsetMs) / 60

    fun computeElapsedTriggerAtMs(
        elapsedRealtimeNowMs: Long,
        delayMs: Long,
        minLeadMs: Long = DEFAULT_MIN_LEAD_MS,
    ): Long = elapsedRealtimeNowMs + delayMs.coerceAtLeast(minLeadMs)

    /**
     * Computes the real-time delay until the next alarm wakeup.
     * Ensures overdue missed timers (`fireAtHostMs <= hostNow`) ALWAYS respect [backoffUntilWallMs]
     * rather than clamping to `minLeadMs` in an infinite Doze alarm storm.
     */
    fun computeNextAlarmDelayMs(
        soonestFireAtHostMs: Long?,
        androidWallMs: Long,
        clockOffsetMs: Long,
        backoffUntilWallMs: Long? = null,
        minLeadMs: Long = DEFAULT_MIN_LEAD_MS,
    ): Long? {
        if (soonestFireAtHostMs == null) return null
        val rawDelayMs = computeDelayUntilFireMs(soonestFireAtHostMs, androidWallMs, clockOffsetMs)
        val backoffDelayMs = if (backoffUntilWallMs != null && backoffUntilWallMs > androidWallMs) {
            backoffUntilWallMs - androidWallMs
        } else {
            0L
        }
        return maxOf(rawDelayMs, backoffDelayMs, minLeadMs)
    }

    /**
     * Bounded exponential backoff for unreachable host / 503 retries:
     * 30s -> 1m -> 2m -> 5m -> 15m (capped).
     */
    fun computeExponentialBackoffMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return 0L
        val idx = (consecutiveFailures - 1).coerceIn(0, BACKOFF_STEPS_MS.lastIndex)
        return BACKOFF_STEPS_MS[idx]
    }
}

/**
 * Lightweight, ultra-low-memory Host <-> Android clock offset store backed by SharedPreferences
 * (zero DataStore/Room/WebSocket overhead during background alarm wakeups).
 */
@Singleton
class HostClockSync @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val offsetCache = ConcurrentHashMap<String, Long>()
    private val hasSampleCache = ConcurrentHashMap<String, Boolean>()

    fun getOffsetMs(profileId: String): Long {
        offsetCache[profileId]?.let { return it }
        val key = offsetKey(profileId)
        val stored = if (prefs.contains(key)) {
            hasSampleCache[profileId] = true
            prefs.getLong(key, 0L)
        } else {
            0L
        }
        offsetCache[profileId] = stored
        return stored
    }

    fun hasSample(profileId: String): Boolean {
        if (hasSampleCache[profileId] == true) return true
        val present = prefs.contains(offsetKey(profileId))
        if (present) {
            hasSampleCache[profileId] = true
        }
        return present
    }

    /**
     * Records an RTT-compensated Host epoch sample (`ping`/`pong` or `/health`).
     * Returns `true` if the clock offset shifted significantly and alarms should be re-anchored.
     */
    fun recordRttSample(
        profileId: String,
        hostEpochMs: Long,
        clientSendWallMs: Long,
        clientRecvWallMs: Long,
    ): Boolean {
        val sample = HostClockMath.computeSampleOffsetMs(
            hostEpochMs = hostEpochMs,
            clientSendWallMs = clientSendWallMs,
            clientRecvWallMs = clientRecvWallMs,
        ) ?: return false
        return applySample(profileId, sample)
    }

    /**
     * Records a one-way Host epoch sample (e.g. `hello.serverTime`).
     * Returns `true` if the clock offset shifted significantly and alarms should be re-anchored.
     */
    fun recordOneWaySample(
        profileId: String,
        hostEpochMs: Long,
        clientRecvWallMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (hostEpochMs <= 0L) return false
        val sample = HostClockMath.computeOneWayOffsetMs(hostEpochMs, clientRecvWallMs)
        return applySample(profileId, sample)
    }

    fun recordServerTimeIso(
        profileId: String,
        serverTimeIso: String?,
        clientRecvWallMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val hostEpochMs = AkagiTimerLogic.parseIsoEpochMs(serverTimeIso) ?: return false
        return recordOneWaySample(profileId, hostEpochMs, clientRecvWallMs)
    }

    fun estimatedHostNowMs(
        profileId: String,
        androidWallMs: Long = System.currentTimeMillis(),
    ): Long = HostClockMath.estimatedHostNowMs(androidWallMs, getOffsetMs(profileId))

    fun computeDelayUntilFireMs(
        profileId: String,
        fireAtHostMs: Long,
        androidWallMs: Long = System.currentTimeMillis(),
    ): Long = HostClockMath.computeDelayUntilFireMs(
        fireAtHostMs = fireAtHostMs,
        androidWallMs = androidWallMs,
        clockOffsetMs = getOffsetMs(profileId),
    )

    private fun applySample(profileId: String, sampleOffsetMs: Long): Boolean {
        val hadSample = hasSample(profileId)
        val previous = if (hadSample) getOffsetMs(profileId) else null
        val update = HostClockMath.smoothOffset(
            previousOffsetMs = previous,
            sampleOffsetMs = sampleOffsetMs,
            hasPreviousSample = hadSample,
        )
        offsetCache[profileId] = update.offsetMs
        hasSampleCache[profileId] = true
        prefs.edit().putLong(offsetKey(profileId), update.offsetMs).apply()
        return update.shiftedSignificantly
    }

    private fun offsetKey(profileId: String): String = "offset_ms_$profileId"

    companion object {
        private const val PREFS_NAME = "pocket_agy_clock_sync"
    }
}
