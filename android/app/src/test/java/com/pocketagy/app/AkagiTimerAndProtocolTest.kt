package com.pocketagy.app

import com.pocketagy.app.core.akagi.AkagiTimerLogic
import com.pocketagy.app.core.model.AkagiPulseOp
import com.pocketagy.app.core.model.AkagiTimer
import com.pocketagy.app.core.model.AkagiTimerDeliverRequest
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.SubagentDetailResponse
import com.pocketagy.app.core.model.decodeServerFrame
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AkagiTimerAndProtocolTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun parsesOffsetAndUtcTimestampsAndComputesLateMinutes() {
        val wibMs = AkagiTimerLogic.parseIsoEpochMs("2026-12-16T21:00:00+07:00")
        val utcMs = AkagiTimerLogic.parseIsoEpochMs("2026-12-16T14:00:00Z")
        assertNotNull(wibMs)
        assertEquals(utcMs, wibMs)

        assertEquals(0, AkagiTimerLogic.computeLateByMinutes(utcMs!!, utcMs - 30_000L))
        assertEquals(0, AkagiTimerLogic.computeLateByMinutes(utcMs, utcMs))
        assertEquals(12, AkagiTimerLogic.computeLateByMinutes(utcMs, utcMs + 12 * 60_000L + 45_000L))
        assertEquals("heartbeat:2026-12-16T14:00:00Z", AkagiTimerLogic.buildDeliveryKey("heartbeat", "2026-12-16T14:00:00Z"))
    }

    @Test
    fun honorsOnLateSkipPolicyAndMaxLateMinutes() {
        val fireAtMs = AkagiTimerLogic.parseIsoEpochMs("2026-12-16T14:00:00Z")!!
        // Within 15 min tolerance -> do not skip
        assertFalse(
            AkagiTimerLogic.shouldSkipExpired(
                onLate = "skip",
                maxLateMinutes = 15,
                fireAtMs = fireAtMs,
                nowMs = fireAtMs + 10 * 60_000L,
            ),
        )
        // Past 15 min tolerance -> skip
        assertTrue(
            AkagiTimerLogic.shouldSkipExpired(
                onLate = "skip",
                maxLateMinutes = 15,
                fireAtMs = fireAtMs,
                nowMs = fireAtMs + 16 * 60_000L,
            ),
        )
        // onLate=deliver never skips even if very late
        assertFalse(
            AkagiTimerLogic.shouldSkipExpired(
                onLate = "deliver",
                maxLateMinutes = 15,
                fireAtMs = fireAtMs,
                nowMs = fireAtMs + 180 * 60_000L,
            ),
        )
    }

    @Test
    fun appliesHeartbeatSingletonOverwriteMovePreservingFireAtAndCancel() {
        val nowIso = "2026-12-16T14:00:00Z"
        // AT6: Heartbeat overwrite replaces existing heartbeat and clears interrupted state
        val interruptedHb = AkagiTimer(
            id = "heartbeat",
            kind = "heartbeat",
            roomId = "room-a",
            fireAt = "2026-12-16T13:30:00Z",
            prompt = "Old beat",
            status = "interrupted",
            interruptedReason = "quota_5h_cooldown",
            resetAt = "2026-12-16T16:00:00Z",
        )
        val afterArm = AkagiTimerLogic.applyPulseOpToList(
            existing = listOf(interruptedHb),
            op = AkagiPulseOp(
                opId = "op-1",
                seq = 1,
                cmd = "timer.set",
                createdAt = nowIso,
                timer = AkagiTimer(
                    id = "custom-hb-id",
                    kind = "heartbeat",
                    roomId = "room-a",
                    fireAt = "2026-12-16T15:30:00Z",
                    prompt = "New beat",
                    onLate = "skip",
                    maxLateMinutes = 5,
                ),
            ),
            nowIso = nowIso,
        )
        assertEquals(1, afterArm.size)
        val hb = afterArm.single()
        assertEquals("heartbeat", hb.id)
        assertEquals("pending", hb.status)
        assertEquals("deliver", hb.onLate)
        assertNull(hb.maxLateMinutes)
        assertNull(hb.interruptedReason)
        assertEquals("2026-12-16T15:30:00Z", hb.fireAt)

        // AT3: timer.move updates roomId without changing original fireAt
        val afterMove = AkagiTimerLogic.applyPulseOpToList(
            existing = afterArm,
            op = AkagiPulseOp(
                opId = "op-2",
                seq = 2,
                cmd = "timer.move",
                createdAt = "2026-12-16T14:05:00Z",
                id = "heartbeat",
                roomId = "room-b",
            ),
            nowIso = "2026-12-16T14:05:00Z",
        )
        assertEquals("room-b", afterMove.single().roomId)
        assertEquals("2026-12-16T15:30:00Z", afterMove.single().fireAt)

        // Cancel marks timer cancelled
        val afterCancel = AkagiTimerLogic.applyPulseOpToList(
            existing = afterMove,
            op = AkagiPulseOp(
                opId = "op-3",
                seq = 3,
                cmd = "timer.cancel",
                createdAt = "2026-12-16T14:10:00Z",
                id = "heartbeat",
            ),
            nowIso = "2026-12-16T14:10:00Z",
        )
        assertEquals("cancelled", afterCancel.single().status)
    }

    @Test
    fun selectsDueTimersHeartbeatFirstThenAlarmsOldestFirstAndSortsInterruptedTop() {
        val nowMs = AkagiTimerLogic.parseIsoEpochMs("2026-12-16T15:00:00Z")!!
        val timers = listOf(
            AkagiTimer(
                id = "alarm-newer",
                kind = "alarm",
                roomId = "room-a",
                fireAt = "2026-12-16T14:50:00Z",
                prompt = "Newer due alarm",
                status = "pending",
            ),
            AkagiTimer(
                id = "alarm-future",
                kind = "alarm",
                roomId = "room-a",
                fireAt = "2026-12-16T16:00:00Z",
                prompt = "Future alarm",
                status = "pending",
            ),
            AkagiTimer(
                id = "alarm-older",
                kind = "alarm",
                roomId = "room-a",
                fireAt = "2026-12-16T14:10:00Z",
                prompt = "Older due alarm",
                status = "pending",
            ),
            AkagiTimer(
                id = "heartbeat",
                kind = "heartbeat",
                roomId = "room-a",
                fireAt = "2026-12-16T14:55:00Z",
                prompt = "Heartbeat due",
                status = "pending",
            ),
            AkagiTimer(
                id = "alarm-interrupted",
                kind = "alarm",
                roomId = "room-a",
                fireAt = "2026-12-16T13:00:00Z",
                prompt = "Paused on quota",
                status = "interrupted",
            ),
        )

        val due = AkagiTimerLogic.selectDueTimersOrdered(timers, nowMs)
        assertEquals(listOf("heartbeat", "alarm-older", "alarm-newer"), due.map { it.id })

        val sorted = AkagiTimerLogic.sortTimers(timers)
        assertEquals("alarm-interrupted", sorted.first().id)
        assertEquals("heartbeat", sorted[1].id)
    }

    @Test
    fun decodesAkagiWsFramesAndEnrichedOverviewSubagentPayloads() {
        val pulseFrame = decodeServerFrame(
            json,
            """
            {
              "type": "akagi.pulse_ops",
              "ops": [
                {
                  "opId": "op-99",
                  "seq": 5,
                  "cmd": "timer.move",
                  "id": "heartbeat",
                  "roomId": "room-2",
                  "createdAt": "2026-12-16T14:00:00Z"
                }
              ]
            }
            """.trimIndent(),
        ) as ServerFrame.AkagiPulseOpsFrame
        assertEquals(1, pulseFrame.ops.size)
        assertEquals("timer.move", pulseFrame.ops[0].cmd)
        assertEquals("room-2", pulseFrame.ops[0].roomId)

        val refreshFrame = decodeServerFrame(
            json,
            """{"type":"akagi.timers_refresh_requested","requestId":"req-42"}""",
        ) as ServerFrame.AkagiTimersRefreshRequestedFrame
        assertEquals("req-42", refreshFrame.requestId)

        val roomsFrame = decodeServerFrame(
            json,
            """
            {
              "type": "akagi.rooms_updated",
              "snapshot": {
                "version": 1,
                "currentRoomId": "room-2",
                "heartbeatRoomId": "room-2",
                "nextHeartbeatFireAt": "2026-12-16T17:00:00Z",
                "rooms": [
                  {"id":"room-2","name":"Main","purpose":"Daily chat","tone":"warm","lastActive":"2026-12-16T14:00:00Z","brief":"Checking in"}
                ]
              }
            }
            """.trimIndent(),
        ) as ServerFrame.AkagiRoomsUpdatedFrame
        assertEquals("room-2", roomsFrame.snapshot.heartbeatRoomId)
        assertEquals("Main", roomsFrame.snapshot.rooms.single().name)

        val interruptedFrame = decodeServerFrame(
            json,
            """
            {
              "type": "akagi.timer_interrupted",
              "timerId": "heartbeat",
              "deliveryKey": "heartbeat:2026-12-16T14:00:00Z",
              "reason": "quota_5h_cooldown",
              "resetAt": "2026-12-16T17:00:00Z",
              "message": "5h quota exhausted"
            }
            """.trimIndent(),
        ) as ServerFrame.AkagiTimerInterruptedFrame
        assertEquals("heartbeat", interruptedFrame.timerId)
        assertEquals("heartbeat:2026-12-16T14:00:00Z", interruptedFrame.deliveryKey)
        assertEquals("quota_5h_cooldown", interruptedFrame.reason)
        assertEquals("2026-12-16T17:00:00Z", interruptedFrame.resetAt)

        val overview = json.decodeFromString(
            ConversationOverview.serializer(),
            """
            {
              "conversationId": "conv-1",
              "focus": "Auditing subagents",
              "steps": [{"title":"Check logs","status":"in_progress"}],
              "subagents": [
                {
                  "id": "sub-1",
                  "role": "Codebase Researcher",
                  "status": "running",
                  "typeName": "research",
                  "conversationId": "child-1",
                  "source": "live_child",
                  "artifactCount": 2,
                  "stepCount": 4
                }
              ],
              "toolStats": {"totalCalls": 10, "runningCount": 1, "errorCount": 0, "recentTools": []},
              "gitSummary": {"branch": "main", "totalFiles": 2, "additions": 30, "deletions": 5, "files": []},
              "pendingPermissionsCount": 1,
              "pendingElicitationsCount": 0,
              "persistentTimers": []
            }
            """.trimIndent(),
        )
        assertEquals("Auditing subagents", overview.focus)
        assertEquals("child-1", overview.subagents.single().conversationId)
        assertEquals(2, overview.subagents.single().artifactCount)
        assertEquals(1, overview.pendingPermissionsCount)

        val subDetail = json.decodeFromString(
            SubagentDetailResponse.serializer(),
            """
            {
              "parentConversationId": "conv-1",
              "conversationId": "child-1",
              "role": "Codebase Researcher",
              "status": "done",
              "steps": [],
              "artifacts": [],
              "modifiedFiles": ["src/app.ts"]
            }
            """.trimIndent(),
        )
        assertEquals("conv-1", subDetail.parentConversationId)
        assertEquals(listOf("src/app.ts"), subDetail.modifiedFiles)

        val deliverReq = AkagiTimerDeliverRequest(
            timerId = "heartbeat",
            kind = "heartbeat",
            roomId = "room-a",
            fireAt = "2026-12-16T14:00:00Z",
            prompt = "Delayed catchup",
            lateByMinutes = 5,
            deliveryKey = "heartbeat:2026-12-16T14:00:00Z",
            clientClockOffsetMs = -2500L,
            lateBySeconds = 315,
            triggerSource = "delayed_catchup",
        )
        val encodedDeliver = json.encodeToString(AkagiTimerDeliverRequest.serializer(), deliverReq)
        val decodedDeliver = json.decodeFromString(AkagiTimerDeliverRequest.serializer(), encodedDeliver)
        assertEquals(-2500L, decodedDeliver.clientClockOffsetMs)
        assertEquals(315, decodedDeliver.lateBySeconds)
        assertEquals("delayed_catchup", decodedDeliver.triggerSource)
    }
}
