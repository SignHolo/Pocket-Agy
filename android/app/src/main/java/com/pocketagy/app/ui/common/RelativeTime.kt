package com.pocketagy.app.ui.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

private const val MINUTE_MILLIS = 60_000L
private const val HOUR_MILLIS = 3_600_000L
private const val DAY_MILLIS = 86_400_000L
private const val DAYS_PER_WEEK = 7L
private const val MAX_RELATIVE_WEEKS = 5L
private val MONTH_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

/**
 * Formats an ISO-8601 timestamp into a compact Antigravity-style relative label:
 * `"now"` (<1m), `"Nm"`, `"Nh"`, `"Nd"` (<7d), `"Nw"` (<5w), or `"MMM d"` (Locale.US).
 * Returns `""` when [isoTimestamp] is null, blank, or unparseable.
 */
fun formatRelativeTime(isoTimestamp: String?, nowMillis: Long): String =
    formatRelativeTime(isoTimestamp, nowMillis, ZoneId.systemDefault())

internal fun formatRelativeTime(
    isoTimestamp: String?,
    nowMillis: Long,
    zoneId: ZoneId,
): String {
    val trimmed = isoTimestamp?.trim()
    if (trimmed.isNullOrEmpty()) return ""

    val instant = try {
        Instant.parse(trimmed)
    } catch (_: DateTimeParseException) {
        return ""
    }

    val diffMillis = (nowMillis - instant.toEpochMilli()).coerceAtLeast(0L)
    val minutes = diffMillis / MINUTE_MILLIS
    if (minutes < 1L) return "now"

    val hours = diffMillis / HOUR_MILLIS
    if (hours < 1L) return "${minutes}m"

    val days = diffMillis / DAY_MILLIS
    if (days < 1L) return "${hours}h"
    if (days < DAYS_PER_WEEK) return "${days}d"

    val weeks = days / DAYS_PER_WEEK
    if (weeks < MAX_RELATIVE_WEEKS) return "${weeks}w"

    return MONTH_DAY_FORMATTER
        .withZone(zoneId)
        .format(instant)
}
