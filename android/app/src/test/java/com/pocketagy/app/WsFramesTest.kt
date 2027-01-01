package com.pocketagy.app

import com.pocketagy.app.core.model.ConversationsResponse
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.decodeServerFrame
import com.pocketagy.app.core.model.encodePing
import com.pocketagy.app.core.model.encodeSubscribe
import com.pocketagy.app.core.model.encodeSubscribeGlobal
import com.pocketagy.app.core.model.encodeUnsubscribe
import com.pocketagy.app.core.model.encodeUnsubscribeGlobal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsFramesTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun decodesHelloAndPongFrames() {
        val hello = decodeServerFrame(
            json,
            """{"type":"hello","protocolVersion":"1.0.0","hostMode":"sidecar","serverTime":"2026-12-08T15:00:00Z"}""",
        ) as ServerFrame.Hello
        assertEquals("1.0.0", hello.protocolVersion)
        assertEquals("sidecar", hello.hostMode)

        val pong = decodeServerFrame(
            json,
            """{"type":"pong","ts":1733670000000,"serverTs":1733670000450}""",
        ) as ServerFrame.Pong
        assertEquals(1733670000000L, pong.ts)
        assertEquals(1733670000450L, pong.serverTs)

        val legacyPong = decodeServerFrame(
            json,
            """{"type":"pong","ts":1733670000000}""",
        ) as ServerFrame.Pong
        assertEquals(1733670000000L, legacyPong.ts)
        assertNull(legacyPong.serverTs)
    }

    @Test
    fun decodesHealthClockAndCompleteSnapshotFlags() {
        val health = json.decodeFromString(
            HealthResponse.serializer(),
            """{"status":"ok","service":"@pocket-agy/bridge","version":"0.1.0","protocolVersion":"1.0.0","hostMode":"sidecar","serverTime":"2026-12-16T10:00:00Z","serverEpochMs":1797415200000,"engines":{"liveAgy2Ready":true,"acpReady":true}}""",
        )
        assertEquals("2026-12-16T10:00:00Z", health.serverTime)
        assertEquals(1797415200000L, health.serverEpochMs)

        val convs = json.decodeFromString(
            ConversationsResponse.serializer(),
            """{"conversations":[],"nextPageToken":null,"isCompleteSnapshot":true}""",
        )
        assertTrue(convs.isCompleteSnapshot)

        val legacyConvs = json.decodeFromString(
            ConversationsResponse.serializer(),
            """{"conversations":[],"nextPageToken":null}""",
        )
        assertFalse(legacyConvs.isCompleteSnapshot)
    }

    @Test
    fun decodesTranscriptResetAndQueueUpdatedFrames() {
        val reset = decodeServerFrame(
            json,
            """{"type":"transcript.reset","seq":19,"conversationId":"acp-1","steps":[],"latestStepIndex":2}""",
        ) as ServerFrame.TranscriptResetFrame
        assertEquals(19L, reset.seq)
        assertEquals("acp-1", reset.conversationId)
        assertEquals(2, reset.latestStepIndex)

        val queue = decodeServerFrame(
            json,
            """{"type":"conversation.queue_updated","seq":20,"conversationId":"acp-1","items":[{"id":"q1","conversationId":"acp-1","content":"Next","deliveryMode":"queue","attachmentCount":0,"createdAt":"2026-12-16T10:00:00Z"}]}""",
        ) as ServerFrame.ConversationQueueUpdatedFrame
        assertEquals(20L, queue.seq)
        assertEquals(1, queue.items.size)
        assertEquals("Next", queue.items.single().content)
    }

    @Test
    fun decodesTranscriptStepFrame() {
        val frame = decodeServerFrame(
            json,
            """
            {
              "type": "transcript.step",
              "seq": 4,
              "conversationId": "conv-42",
              "step": {
                "stepIndex": 7,
                "role": "assistant",
                "type": "PLANNER_RESPONSE",
                "status": "DONE",
                "createdAt": "2026-12-08T15:00:00Z",
                "content": "Completed step",
                "toolCalls": [],
                "extraField": "ignored"
              }
            }
            """.trimIndent(),
        ) as ServerFrame.TranscriptStepFrame

        assertEquals(4L, frame.seq)
        assertEquals("conv-42", frame.conversationId)
        assertEquals(7, frame.step.stepIndex)
        assertEquals("Completed step", frame.step.content)
    }

    @Test
    fun decodesConversationStateWithNullableTitle() {
        val frameNullTitle = decodeServerFrame(
            json,
            """{"type":"conversation.state","seq":2,"conversationId":"conv-1","runState":"RUN_STATE_RUNNING","title":null,"awaitingDesktopInput":true,"updatedAt":"2026-12-08T15:01:00Z"}""",
        ) as ServerFrame.ConversationStateFrame

        assertEquals(2L, frameNullTitle.seq)
        assertEquals(RunState.RUNNING, frameNullTitle.runState)
        assertNull(frameNullTitle.title)
        assertTrue(frameNullTitle.awaitingDesktopInput)

        val frameWithTitle = decodeServerFrame(
            json,
            """{"type":"conversation.state","seq":3,"conversationId":"conv-1","runState":"RUN_STATE_IDLE","title":"Refactored Bridge","awaitingDesktopInput":false,"updatedAt":"2026-12-08T15:02:00Z"}""",
        ) as ServerFrame.ConversationStateFrame

        assertEquals(RunState.IDLE, frameWithTitle.runState)
        assertEquals("Refactored Bridge", frameWithTitle.title)
        assertFalse(frameWithTitle.awaitingDesktopInput)
    }

    @Test
    fun decodesQuotaErrorAndUnknownFrames() {
        val quotaFrame = decodeServerFrame(
            json,
            """{"type":"quota.updated","quota":{"fetchedAt":"2026-12-08T15:00:00Z","groups":[{"name":"Gemini","buckets":[{"id":"b1","name":"5h","window":"5h","remainingFraction":0.5,"resetTime":null}]}]}}""",
        ) as ServerFrame.QuotaUpdated
        assertEquals(1, quotaFrame.quota.groups.size)

        val errorFrame = decodeServerFrame(
            json,
            """{"type":"error","code":"TRANSCRIPT_READ_ERROR","message":"File missing","conversationId":"conv-9"}""",
        ) as ServerFrame.ErrorFrame
        assertEquals("TRANSCRIPT_READ_ERROR", errorFrame.code)
        assertEquals("conv-9", errorFrame.conversationId)

        val unknownFrame = decodeServerFrame(
            json,
            """{"type":"future.experimental_event","seq":9}""",
        ) as ServerFrame.Unknown
        assertEquals("future.experimental_event", unknownFrame.type)

        assertNull(decodeServerFrame(json, "not-json"))
        assertNull(decodeServerFrame(json, """{"seq":1}"""))
    }

    @Test
    fun encodesClientFramesWithAndWithoutCursors() {
        val subNoCursor = json.parseToJsonElement(encodeSubscribe("conv-1")).jsonObject
        assertEquals("subscribe", subNoCursor["type"]?.jsonPrimitive?.content)
        assertEquals("conv-1", subNoCursor["conversationId"]?.jsonPrimitive?.content)
        assertFalse(subNoCursor.containsKey("lastSeq"))
        assertFalse(subNoCursor.containsKey("lastStepIndex"))

        val subWithCursor = json.parseToJsonElement(
            encodeSubscribe("conv-1", lastSeq = 12L, lastStepIndex = 5),
        ).jsonObject
        assertEquals(12L, subWithCursor["lastSeq"]?.jsonPrimitive?.long)
        assertEquals(5, subWithCursor["lastStepIndex"]?.jsonPrimitive?.int)

        val unsub = json.parseToJsonElement(encodeUnsubscribe("conv-1")).jsonObject
        assertEquals("unsubscribe", unsub["type"]?.jsonPrimitive?.content)
        assertEquals("conv-1", unsub["conversationId"]?.jsonPrimitive?.content)

        val ping = json.parseToJsonElement(encodePing(987654321L)).jsonObject
        assertEquals("ping", ping["type"]?.jsonPrimitive?.content)
        assertEquals(987654321L, ping["ts"]?.jsonPrimitive?.long)

        val subGlobal = json.parseToJsonElement(encodeSubscribeGlobal()).jsonObject
        assertEquals("subscribe_global", subGlobal["type"]?.jsonPrimitive?.content)

        val unsubGlobal = json.parseToJsonElement(encodeUnsubscribeGlobal()).jsonObject
        assertEquals("unsubscribe_global", unsubGlobal["type"]?.jsonPrimitive?.content)
    }

    @Test
    fun decodesSyncAckGlobalDeltasAndAcpTurnSnapshotFrames() {
        val ack = decodeServerFrame(
            json,
            """{"type":"subscribe.ack","conversationId":"conv-1","latestSeq":42,"latestStepIndex":7,"replayedCount":3,"resyncRequired":true}""",
        ) as ServerFrame.SubscribeAckFrame
        assertEquals("conv-1", ack.conversationId)
        assertEquals(42L, ack.lastSeq)
        assertEquals(3, ack.replayed)
        assertTrue(ack.truncated)

        val legacyAck = decodeServerFrame(
            json,
            """{"type":"subscribe.ack","conversationId":"conv-2","lastSeq":9,"replayed":1,"truncated":false}""",
        ) as ServerFrame.SubscribeAckFrame
        assertEquals(9L, legacyAck.lastSeq)
        assertEquals(1, legacyAck.replayed)
        assertFalse(legacyAck.truncated)

        val delta = decodeServerFrame(
            json,
            """
            {
              "type": "conversations.delta",
              "upserted": [
                {
                  "id": "conv-99",
                  "engine": "live_agy2",
                  "title": "Desktop Chat",
                  "runState": "RUN_STATE_RUNNING",
                  "updatedAt": "2026-12-12T08:00:00Z"
                }
              ],
              "deletedIds": ["conv-old"]
            }
            """.trimIndent(),
        ) as ServerFrame.ConversationsDeltaFrame
        assertEquals(1, delta.upserted.size)
        assertEquals("Desktop Chat", delta.upserted[0].title)
        assertEquals(listOf("conv-old"), delta.deletedIds)

        val projects = decodeServerFrame(
            json,
            """{"type":"projects.updated","projects":[{"id":"p1","name":"Pocket Agy","folders":["/repo"]}]}""",
        ) as ServerFrame.ProjectsUpdatedFrame
        assertEquals(1, projects.projects.size)
        assertEquals("Pocket Agy", projects.projects[0].name)

        val snapshot = decodeServerFrame(
            json,
            """
            {
              "type": "acp.turn_snapshot",
              "seq": 14,
              "conversationId": "acp-1",
              "turnId": 2,
              "text": "Partial answer",
              "thinking": "Reasoning so far",
              "toolCalls": [{"id":"tc1","name":"read_file","status":"done"}]
            }
            """.trimIndent(),
        ) as ServerFrame.AcpTurnSnapshotFrame
        assertEquals(14L, snapshot.seq)
        assertEquals(2L, snapshot.turnId)
        assertEquals("Partial answer", snapshot.text)
        assertEquals("Reasoning so far", snapshot.thinking)
        assertEquals(1, snapshot.toolCalls.size)
    }
}
