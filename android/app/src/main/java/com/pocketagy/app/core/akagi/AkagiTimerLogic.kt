package com.pocketagy.app.core.akagi

import com.pocketagy.app.core.model.AkagiPulseOp
import com.pocketagy.app.core.model.AkagiTimer
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Pure, JVM-testable timer evaluation, ordering, and outbox-application rules
 * shared by [AkagiTimerEngine] and unit tests.
 */
object AkagiTimerLogic {
    const val RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1000L
    const val APPLIED_OP_RETENTION_MS: Long = 30L * 24L * 60L * 60L * 1000L

    fun parseIsoEpochMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(iso.trim()).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(iso.trim()).toEpochMilli() }
            .getOrNull()
    }

    fun computeLateByMinutes(fireAtMs: Long, nowMs: Long): Int {
        val diffMs = nowMs - fireAtMs
        if (diffMs <= 0L) return 0
        return (diffMs / 60_000L).toInt()
    }

    fun shouldSkipExpired(
        onLate: String,
        maxLateMinutes: Int?,
        fireAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!onLate.equals("skip", ignoreCase = true)) return false
        if (maxLateMinutes == null || maxLateMinutes < 0) return false
        val limitMs = maxLateMinutes.toLong() * 60_000L
        return (nowMs - fireAtMs) > limitMs
    }

    fun buildDeliveryKey(timerId: String, fireAt: String): String = "$timerId:$fireAt"

    /**
     * Applies a single bridge outbox mutation onto an in-memory timer snapshot.
     * - `timer.set`: heartbeat singleton replaces `id == "heartbeat"`; alarms upsert by id.
     * - `timer.cancel`: marks existing timer `cancelled`.
     * - `timer.move`: retargets `roomId` while keeping original `fireAt` intact.
     */
    fun applyPulseOpToList(
        existing: List<AkagiTimer>,
        op: AkagiPulseOp,
        nowIso: String,
    ): List<AkagiTimer> {
        val map = existing.associateBy { it.id }.toMutableMap()
        when (op.cmd) {
            "timer.set" -> {
                val incoming = op.timer ?: return existing
                val normalized = if (incoming.kind == "heartbeat") {
                    incoming.copy(
                        id = "heartbeat",
                        onLate = "deliver",
                        maxLateMinutes = null,
                        status = "pending",
                        deliveredAt = null,
                        resolvedAt = null,
                        lateByMinutes = null,
                        skipReason = null,
                        interruptedReason = null,
                        resetAt = null,
                    )
                } else {
                    incoming.copy(
                        status = "pending",
                        deliveredAt = null,
                        resolvedAt = null,
                        lateByMinutes = null,
                        skipReason = null,
                        interruptedReason = null,
                        resetAt = null,
                    )
                }
                map[normalized.id] = normalized
            }

            "timer.cancel" -> {
                val targetId = op.id ?: return existing
                val current = map[targetId] ?: return existing
                map[targetId] = current.copy(
                    status = "cancelled",
                    resolvedAt = op.createdAt.ifBlank { nowIso },
                    interruptedReason = null,
                )
            }

            "timer.move" -> {
                val targetId = op.id ?: return existing
                val newRoomId = op.roomId?.takeIf { it.isNotBlank() } ?: return existing
                val current = map[targetId] ?: return existing
                if (current.status == "pending" || current.status == "interrupted") {
                    map[targetId] = current.copy(roomId = newRoomId)
                }
            }
        }
        return sortTimers(map.values.toList())
    }

    /**
     * Returns pending timers that are due (`fireAt <= nowMs`), coalesced with at most one
     * heartbeat first followed by due alarms oldest-first (`fireAtMs ASC`).
     */
    fun selectDueTimersOrdered(
        timers: List<AkagiTimer>,
        nowMs: Long,
    ): List<AkagiTimer> {
        val due = timers.mapNotNull { timer ->
            if (timer.status != "pending") return@mapNotNull null
            val fireMs = parseIsoEpochMs(timer.fireAt) ?: return@mapNotNull null
            if (fireMs <= nowMs) timer to fireMs else null
        }
        val heartbeat = due.firstOrNull { it.first.kind == "heartbeat" }
        val alarms = due
            .filter { it.first.kind != "heartbeat" }
            .sortedBy { it.second }
        return buildList {
            if (heartbeat != null) add(heartbeat.first)
            alarms.forEach { add(it.first) }
        }
    }

    fun sortTimers(timers: List<AkagiTimer>): List<AkagiTimer> =
        timers.sortedWith(
            compareBy<AkagiTimer>(
                {
                    when (it.status) {
                        "interrupted" -> 0
                        "pending" -> 1
                        else -> 2
                    }
                },
                { if (it.kind == "heartbeat") 0 else 1 },
                { parseIsoEpochMs(it.fireAt) ?: Long.MAX_VALUE },
            ),
        )
}
