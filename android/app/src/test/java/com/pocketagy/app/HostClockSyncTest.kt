package com.pocketagy.app

import com.pocketagy.app.core.akagi.HostClockMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostClockSyncTest {

    @Test
    fun computesRttMidpointOffsetAndRejectsExtremeRttOutliers() {
        // Android wall clock is 5_000 ms behind Host UTC, RTT = 100 ms (midpoint = 1_000_050)
        val offset = HostClockMath.computeSampleOffsetMs(
            hostEpochMs = 1_005_050L,
            clientSendWallMs = 1_000_000L,
            clientRecvWallMs = 1_000_100L,
        )
        assertEquals(5_000L, offset)

        // Android wall clock is 3_500 ms ahead of Host UTC, RTT = 40 ms
        val negOffset = HostClockMath.computeSampleOffsetMs(
            hostEpochMs = 996_520L,
            clientSendWallMs = 1_000_000L,
            clientRecvWallMs = 1_000_040L,
        )
        assertEquals(-3_500L, negOffset)

        // RTT > 10s must be rejected as an outlier
        assertNull(
            HostClockMath.computeSampleOffsetMs(
                hostEpochMs = 1_015_000L,
                clientSendWallMs = 1_000_000L,
                clientRecvWallMs = 1_012_000L,
            ),
        )
    }

    @Test
    fun smoothsSmallDriftAndSnapsImmediatelyOnWallClockJump() {
        // Initial sample accepts raw offset directly
        val first = HostClockMath.smoothOffset(
            previousOffsetMs = null,
            sampleOffsetMs = 4_000L,
            hasPreviousSample = false,
        )
        assertEquals(4_000L, first.offsetMs)
        assertTrue(first.shiftedSignificantly)

        // Small jitter (+100 ms) is smoothed (0.7 * 4000 + 0.3 * 4100 = 4030) and doesn't re-anchor
        val jitter = HostClockMath.smoothOffset(
            previousOffsetMs = 4_000L,
            sampleOffsetMs = 4_100L,
            hasPreviousSample = true,
        )
        assertEquals(4_030L, jitter.offsetMs)
        assertFalse(jitter.shiftedSignificantly)

        // Sudden 60-second Android manual clock jump snaps immediately & flags re-anchor
        val jump = HostClockMath.smoothOffset(
            previousOffsetMs = 4_030L,
            sampleOffsetMs = -56_000L,
            hasPreviousSample = true,
        )
        assertEquals(-56_000L, jump.offsetMs)
        assertTrue(jump.shiftedSignificantly)
    }

    @Test
    fun computesAccurateRealTimeDeltaAndLateAwarenessUnderClockSkew() {
        val androidWallMs = 1_700_000_000_000L
        val clockOffsetMs = 120_000L // Host clock is 2 minutes ahead of Android
        val hostNow = HostClockMath.estimatedHostNowMs(androidWallMs, clockOffsetMs)
        assertEquals(androidWallMs + 120_000L, hostNow)

        // Timer set for Host UTC (hostNow + 5 min) -> real-time delta is 5 min (not 7 min!)
        val fireAtFutureHostMs = hostNow + 300_000L
        assertEquals(300_000L, HostClockMath.computeDelayUntilFireMs(fireAtFutureHostMs, androidWallMs, clockOffsetMs))
        assertEquals(0, HostClockMath.computeLateBySeconds(fireAtFutureHostMs, androidWallMs, clockOffsetMs))
        assertEquals(0, HostClockMath.computeLateByMinutes(fireAtFutureHostMs, androidWallMs, clockOffsetMs))

        // Deliberately missed timer (hostNow - 3m 25s) reports exact 205s / 3m late
        val fireAtPastHostMs = hostNow - 205_000L
        assertEquals(205, HostClockMath.computeLateBySeconds(fireAtPastHostMs, androidWallMs, clockOffsetMs))
        assertEquals(3, HostClockMath.computeLateByMinutes(fireAtPastHostMs, androidWallMs, clockOffsetMs))

        // Monotonic elapsed trigger adds positive delta cleanly and clamps sub-lead values
        assertEquals(50_000L + 300_000L, HostClockMath.computeElapsedTriggerAtMs(50_000L, 300_000L))
        assertEquals(50_000L + 1_500L, HostClockMath.computeElapsedTriggerAtMs(50_000L, -10_000L))
    }

    @Test
    fun preventsAlarmStormsWhenOverdueTimerHasNetworkOrBusyBackoff() {
        val androidWallMs = 1_700_000_000_000L
        val overdueFireAtHostMs = androidWallMs - 10 * 60_000L // 10 minutes overdue
        val backoffUntilWallMs = androidWallMs + 60_000L // 60s network backoff

        val nextDelayMs = HostClockMath.computeNextAlarmDelayMs(
            soonestFireAtHostMs = overdueFireAtHostMs,
            androidWallMs = androidWallMs,
            clockOffsetMs = 0L,
            backoffUntilWallMs = backoffUntilWallMs,
        )
        // MUST schedule 60s out — never clamped to 1.5s!
        assertEquals(60_000L, nextDelayMs)

        // When no pending timer exists, returns null to cancel AlarmManager
        assertNull(
            HostClockMath.computeNextAlarmDelayMs(
                soonestFireAtHostMs = null,
                androidWallMs = androidWallMs,
                clockOffsetMs = 0L,
                backoffUntilWallMs = backoffUntilWallMs,
            ),
        )

        // Exponential backoff ladder: 30s -> 1m -> 2m -> 5m -> 15m (capped)
        assertEquals(0L, HostClockMath.computeExponentialBackoffMs(0))
        assertEquals(30_000L, HostClockMath.computeExponentialBackoffMs(1))
        assertEquals(60_000L, HostClockMath.computeExponentialBackoffMs(2))
        assertEquals(120_000L, HostClockMath.computeExponentialBackoffMs(3))
        assertEquals(300_000L, HostClockMath.computeExponentialBackoffMs(4))
        assertEquals(900_000L, HostClockMath.computeExponentialBackoffMs(5))
        assertEquals(900_000L, HostClockMath.computeExponentialBackoffMs(9))
    }
}
