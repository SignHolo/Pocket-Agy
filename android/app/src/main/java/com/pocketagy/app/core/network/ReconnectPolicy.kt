package com.pocketagy.app.core.network

/**
 * Exponential backoff policy for WebSocket reconnects.
 *
 * Callers start at `attempt = 0` and increment on each consecutive failure.
 * Reset semantics: once a connection succeeds (e.g. WebSocket `onOpen`), callers
 * reset their attempt counter back to `0` so the next disconnect starts at the
 * shortest delay again.
 */
class ReconnectPolicy(
    private val delaysMs: List<Long> = listOf(500L, 1_000L, 2_000L, 5_000L),
    private val maxMs: Long = 15_000L,
) {
    /**
     * Returns the delay in milliseconds before the reconnect attempt at [attempt] (0-indexed).
     * Negative attempts are clamped to 0. Attempts beyond [delaysMs] double the last configured
     * delay per extra step, capped at [maxMs].
     */
    fun nextDelayMs(attempt: Int): Long {
        val normalizedAttempt = attempt.coerceAtLeast(0)
        val cap = maxMs.coerceAtLeast(0L)
        if (delaysMs.isEmpty()) {
            var delay = 500L.coerceAtMost(cap)
            repeat(normalizedAttempt) {
                if (delay >= cap) return cap
                delay = if (delay > cap / 2) cap else delay * 2
            }
            return delay
        }

        if (normalizedAttempt < delaysMs.size) {
            return delaysMs[normalizedAttempt].coerceIn(0L, cap)
        }

        var delay = delaysMs.last().coerceIn(0L, cap)
        val extraSteps = normalizedAttempt - (delaysMs.size - 1)
        repeat(extraSteps) {
            if (delay >= cap) return cap
            delay = if (delay > cap / 2) cap else delay * 2
        }
        return delay.coerceAtMost(cap)
    }
}
