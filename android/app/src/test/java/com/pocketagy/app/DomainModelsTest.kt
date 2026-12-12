package com.pocketagy.app

import com.pocketagy.app.core.model.ApiError
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.DevicesResponse
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.HostStatus
import com.pocketagy.app.core.model.ModelsResponse
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.StagedUpload
import com.pocketagy.app.core.model.TranscriptResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun decodesModelsResponseWithUnknownFields() {
        val raw = """
            {
              "models": [
                {
                  "id": "gemini-2.5-pro",
                  "displayName": "Gemini 2.5 Pro",
                  "family": "Gemini 2.5 Pro",
                  "effort": null,
                  "provider": "Gemini",
                  "availableOnLiveAgy2": true,
                  "availableOnAcp": true,
                  "contextWindow": 1000000
                },
                {
                  "id": "claude-sonnet-4-high",
                  "displayName": "Claude Sonnet 4 (High)",
                  "family": "Claude Sonnet 4",
                  "effort": "high",
                  "provider": "Claude",
                  "availableOnLiveAgy2": true,
                  "availableOnAcp": true
                }
              ]
            }
        """.trimIndent()

        val response = json.decodeFromString(ModelsResponse.serializer(), raw)
        assertEquals(2, response.models.size)
        assertEquals("gemini-2.5-pro", response.models[0].id)
        assertEquals("Gemini", response.models[0].provider)
        assertTrue(response.models[0].availableOnAcp)
        assertEquals("high", response.models[1].effort)
        assertEquals("Claude Sonnet 4", response.models[1].family)
        assertTrue(response.models[1].availableOnAcp)
    }

    @Test
    fun decodesProjectItemWithPinnedAndStarredDefaults() {
        val pinnedRaw = """{"id":"p1","name":"Pocket Agy","folders":["/repo"],"pinned":true,"starred":true}"""
        val legacyRaw = """{"id":"p2","name":"Legacy","folders":[]}"""

        val pinned = json.decodeFromString(com.pocketagy.app.core.model.ProjectItem.serializer(), pinnedRaw)
        val legacy = json.decodeFromString(com.pocketagy.app.core.model.ProjectItem.serializer(), legacyRaw)

        assertTrue(pinned.pinned)
        assertTrue(pinned.starred)
        assertFalse(legacy.pinned)
        assertFalse(legacy.starred)
    }

    @Test
    fun decodesQuotaSnapshotWithGroupsAndBuckets() {
        val raw = """
            {
              "fetchedAt": "2026-12-08T16:00:00Z",
              "groups": [
                {
                  "name": "Gemini",
                  "buckets": [
                    {
                      "id": "gemini-5h",
                      "name": "5-Hour Window",
                      "window": "5h",
                      "remainingFraction": 0.77,
                      "resetTime": "2026-12-08T20:00:00Z"
                    },
                    {
                      "id": "gemini-weekly",
                      "name": "Weekly Window",
                      "window": "weekly",
                      "remainingFraction": 0.66,
                      "resetTime": null
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val quota = json.decodeFromString(QuotaSnapshot.serializer(), raw)
        assertEquals("2026-12-08T16:00:00Z", quota.fetchedAt)
        assertEquals(1, quota.groups.size)
        assertEquals(2, quota.groups[0].buckets.size)
        assertEquals(0.77, quota.groups[0].buckets[0].remainingFraction, 0.0001)
        assertNull(quota.groups[0].buckets[1].resetTime)
    }

    @Test
    fun decodesConversationOverviewAndTranscriptWithUnknownFields() {
        val overviewRaw = """
            {
              "conversationId": "conv-1",
              "artifacts": [
                {
                  "path": "plan.md",
                  "name": "plan.md",
                  "mimeType": "text/markdown",
                  "sizeBytes": 1024,
                  "updatedAt": "2026-12-08T15:00:00Z",
                  "extra": true
                }
              ],
              "modifiedFiles": ["android/app/build.gradle.kts"],
              "subagents": [
                {
                  "id": "sub-1",
                  "role": "Researcher",
                  "status": "done"
                }
              ]
            }
        """.trimIndent()

        val overview = json.decodeFromString(ConversationOverview.serializer(), overviewRaw)
        assertEquals("conv-1", overview.conversationId)
        assertEquals(1, overview.artifacts.size)
        assertEquals("plan.md", overview.artifacts[0].path)
        assertEquals(1, overview.modifiedFiles.size)
        assertEquals("Researcher", overview.subagents[0].role)

        val transcriptRaw = """
            {
              "conversationId": "conv-1",
              "hasMore": true,
              "steps": [
                {
                  "stepIndex": 0,
                  "role": "user",
                  "type": "USER_INPUT",
                  "status": "DONE",
                  "createdAt": "2026-12-08T15:00:00Z",
                  "content": "Hello",
                  "unknownMeta": "ignored"
                },
                {
                  "stepIndex": 1,
                  "role": "assistant",
                  "type": "PLANNER_RESPONSE",
                  "status": "DONE",
                  "createdAt": "2026-12-08T15:00:05Z",
                  "model": "gemini-2.5-pro",
                  "thinking": "Reasoning...",
                  "content": "Hi there!",
                  "toolCalls": [
                    {
                      "id": "tc-1",
                      "name": "read_file",
                      "summary": "Read README",
                      "status": "done",
                      "extraField": 42
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val transcript = json.decodeFromString(TranscriptResponse.serializer(), transcriptRaw)
        assertEquals("conv-1", transcript.conversationId)
        assertTrue(transcript.hasMore)
        assertEquals(2, transcript.steps.size)
        assertEquals("Hello", transcript.steps[0].content)
        assertEquals("read_file", transcript.steps[1].toolCalls[0].name)
    }

    @Test
    fun decodesHostStatusDevicesUploadAndApiError() {
        val status = json.decodeFromString(
            HostStatus.serializer(),
            """{"hostName":"WORKSTATION","advertiseHost":"192.168.1.6","port":7842,"hostMode":"sidecar","agyVersion":"1.5.23","engines":{"liveAgy2Ready":true,"acpReady":false}}""",
        )
        assertEquals("WORKSTATION", status.hostName)
        assertEquals("1.5.23", status.agyVersion)

        val devices = json.decodeFromString(
            DevicesResponse.serializer(),
            """{"devices":[{"deviceId":"d-1","deviceName":"Pixel 9","platform":"android","createdAt":"2026-12-08T10:00:00Z","lastSeenAt":"2026-12-08T12:00:00Z"}]}""",
        )
        assertEquals("Pixel 9", devices.devices[0].deviceName)

        val upload = json.decodeFromString(
            StagedUpload.serializer(),
            """{"uploadId":"up-1","fileName":"shot.png","mimeType":"image/png","sizeBytes":2048}""",
        )
        assertEquals(2048L, upload.sizeBytes)

        val error = json.decodeFromString(
            ApiError.serializer(),
            """{"error":"UNAUTHORIZED","message":"Valid Bearer token required."}""",
        )
        assertEquals("UNAUTHORIZED", error.error)
    }
}
