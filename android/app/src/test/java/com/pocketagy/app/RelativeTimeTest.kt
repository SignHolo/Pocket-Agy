package com.pocketagy.app

import com.pocketagy.app.ui.common.formatRelativeTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class RelativeTimeTest {

    private val nowInstant = Instant.parse("2026-06-15T12:00:00Z")
    private val nowMillis = nowInstant.toEpochMilli()

    private fun isoMinusMillis(deltaMillis: Long): String =
        Instant.ofEpochMilli(nowMillis - deltaMillis).toString()

    @Test
    fun `returns empty string for null blank or invalid inputs`() {
        assertEquals("", formatRelativeTime(null, nowMillis))
        assertEquals("", formatRelativeTime("", nowMillis))
        assertEquals("", formatRelativeTime("   ", nowMillis))
        assertEquals("", formatRelativeTime("not-an-iso-timestamp", nowMillis))
        assertEquals("", formatRelativeTime("2026-13-45T00:00:00Z", nowMillis))
    }

    @Test
    fun `returns now for future and sub-minute timestamps`() {
        assertEquals("now", formatRelativeTime(isoMinusMillis(-15_000L), nowMillis))
        assertEquals("now", formatRelativeTime(isoMinusMillis(0L), nowMillis))
        assertEquals("now", formatRelativeTime(isoMinusMillis(59_999L), nowMillis))
    }

    @Test
    fun `returns minutes bucket from 1m through 59m`() {
        assertEquals("1m", formatRelativeTime(isoMinusMillis(60_000L), nowMillis))
        assertEquals("42m", formatRelativeTime(isoMinusMillis(42 * 60_000L), nowMillis))
        assertEquals("59m", formatRelativeTime(isoMinusMillis(59 * 60_000L + 59_999L), nowMillis))
    }

    @Test
    fun `returns hours bucket from 1h through 23h`() {
        assertEquals("1h", formatRelativeTime(isoMinusMillis(60 * 60_000L), nowMillis))
        assertEquals("12h", formatRelativeTime(isoMinusMillis(12 * 3_600_000L), nowMillis))
        assertEquals("23h", formatRelativeTime(isoMinusMillis(23 * 3_600_000L + 3_599_999L), nowMillis))
    }

    @Test
    fun `returns days bucket from 1d through 6d`() {
        assertEquals("1d", formatRelativeTime(isoMinusMillis(24 * 3_600_000L), nowMillis))
        assertEquals("6d", formatRelativeTime(isoMinusMillis(6 * 86_400_000L + 86_399_999L), nowMillis))
    }

    @Test
    fun `returns weeks bucket from 1w through 4w`() {
        assertEquals("1w", formatRelativeTime(isoMinusMillis(7 * 86_400_000L), nowMillis))
        assertEquals("2w", formatRelativeTime(isoMinusMillis(14 * 86_400_000L), nowMillis))
        assertEquals("4w", formatRelativeTime(isoMinusMillis(34 * 86_400_000L + 86_399_999L), nowMillis))
    }

    @Test
    fun `returns MMM d format at 5 weeks and older`() {
        val fiveWeeksMillis = 35 * 86_400_000L
        val fiveWeeksIso = isoMinusMillis(fiveWeeksMillis)
        assertEquals("May 11", formatRelativeTime(fiveWeeksIso, nowMillis, ZoneOffset.UTC))

        val olderIso = "2026-01-05T12:00:00Z"
        val expectedSystem = DateTimeFormatter.ofPattern("MMM d", Locale.US)
            .withZone(ZoneId.systemDefault())
            .format(Instant.parse(olderIso))
        assertEquals(expectedSystem, formatRelativeTime(olderIso, nowMillis))
        assertEquals("Jan 5", formatRelativeTime(olderIso, nowMillis, ZoneOffset.UTC))
    }
}
