package com.pocketagy.app

import com.pocketagy.app.core.network.ReconnectPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectPolicyTest {

    @Test
    fun followsConfiguredScheduleThenDoublesToMax() {
        val policy = ReconnectPolicy()

        assertEquals(500L, policy.nextDelayMs(0))
        assertEquals(1_000L, policy.nextDelayMs(1))
        assertEquals(2_000L, policy.nextDelayMs(2))
        assertEquals(5_000L, policy.nextDelayMs(3))
        assertEquals(10_000L, policy.nextDelayMs(4))
        assertEquals(15_000L, policy.nextDelayMs(5))
        assertEquals(15_000L, policy.nextDelayMs(6))
    }

    @Test
    fun clampsNegativeAndExtremeAttemptsWithoutOverflow() {
        val policy = ReconnectPolicy()

        assertEquals(500L, policy.nextDelayMs(-5))
        assertEquals(15_000L, policy.nextDelayMs(100))
    }

    @Test
    fun supportsCustomScheduleAndMaxCap() {
        val policy = ReconnectPolicy(
            delaysMs = listOf(250L, 750L),
            maxMs = 2_000L,
        )

        assertEquals(250L, policy.nextDelayMs(0))
        assertEquals(750L, policy.nextDelayMs(1))
        assertEquals(1_500L, policy.nextDelayMs(2))
        assertEquals(2_000L, policy.nextDelayMs(3))
    }
}
