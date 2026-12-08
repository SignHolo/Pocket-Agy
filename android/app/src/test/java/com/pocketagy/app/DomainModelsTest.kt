package com.pocketagy.app

import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.RunState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun decodesBridgeHealthResponseWithForwardCompatibleFields() {
        val raw = """
            {
              "status": "ok",
              "service": "@pocket-agy/bridge",
              "version": "0.1.0",
              "protocolVersion": "1.0.0",
              "hostMode": "sidecar",
              "engines": {
                "liveAgy2Ready": true,
                "acpReady": true
              },
              "futureAdditiveField": 123
            }
        """.trimIndent()

        val health = json.decodeFromString(HealthResponse.serializer(), raw)
        assertEquals("ok", health.status)
        assertEquals("sidecar", health.hostMode)
        assertTrue(health.engines.liveAgy2Ready)
    }

    @Test
    fun decodesConversationSummaryEnumsCorrectly() {
        val raw = """
            {
              "id": "conv-123",
              "engine": "live_agy2",
              "projectId": "proj-1",
              "title": "Plan Pocket Agy",
              "runState": "RUN_STATE_RUNNING",
              "updatedAt": "2026-12-08T15:36:01Z"
            }
        """.trimIndent()

        val summary = json.decodeFromString(ConversationSummary.serializer(), raw)
        assertEquals(EngineKind.LIVE_AGY2, summary.engine)
        assertEquals(RunState.RUNNING, summary.runState)
        assertEquals("Plan Pocket Agy", summary.title)
    }
}
