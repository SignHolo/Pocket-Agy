package com.pocketagy.app

import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ContextUsage
import com.pocketagy.app.core.model.HostProfile
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.StepQuote
import com.pocketagy.app.core.model.WorkspaceFileEntry
import com.pocketagy.app.core.model.decodeServerFrame
import com.pocketagy.app.ui.chat.components.UserMessageSegment
import com.pocketagy.app.ui.chat.components.UserQuoteParser
import com.pocketagy.app.ui.chat.composer.formatCompactTokens
import com.pocketagy.app.ui.chat.composer.formatContextUsageSummary
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaFeaturesTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun parsesInlineQuotesInUserMessages() {
        val quotes = listOf(
            StepQuote(index = 0, preview = "Permission modes…", fullText = "Permission modes: Request Review, Auto, Turbo"),
            StepQuote(index = 1, preview = "Rollback via fork…", fullText = "Rollback via session/fork checkpoints"),
        )
        val segments = UserQuoteParser.parse(
            content = "@[Quote] stick to desktop\n@[Quote] yes, unsent & edit",
            quotes = quotes,
        )
        assertEquals(4, segments.size)
        assertEquals(UserMessageSegment.Quote(quotes[0]), segments[0])
        assertEquals(UserMessageSegment.Text("stick to desktop"), segments[1])
        assertEquals(UserMessageSegment.Quote(quotes[1]), segments[2])
        assertEquals(UserMessageSegment.Text("yes, unsent & edit"), segments[3])
    }

    @Test
    fun prependsQuotesWhenUserDidNotTypeRawToken() {
        val quotes = listOf(
            StepQuote(index = 0, preview = "First excerpt", fullText = "First excerpt full text"),
        )
        val segments = UserQuoteParser.parse("Can you explain this?", quotes)
        assertEquals(2, segments.size)
        assertEquals(UserMessageSegment.Quote(quotes[0]), segments[0])
        assertEquals(UserMessageSegment.Text("Can you explain this?"), segments[1])
    }

    @Test
    fun handlesLegacyQuoteTokensWithoutMetadataGracefully() {
        val segments = UserQuoteParser.parse("@[Quote] sounds good", emptyList())
        assertEquals(2, segments.size)
        val q = segments[0] as UserMessageSegment.Quote
        assertEquals("Quote", q.quote.preview)
        assertEquals(UserMessageSegment.Text("sounds good"), segments[1])
    }

    @Test
    fun mapsPermissionModesAndDesktopLabels() {
        assertEquals(PermissionMode.REQUEST_REVIEW, PermissionMode.fromWireValue(null))
        assertEquals(PermissionMode.REQUEST_REVIEW, PermissionMode.fromWireValue("request_review"))
        assertEquals(PermissionMode.AUTO, PermissionMode.fromWireValue("auto"))
        assertEquals(PermissionMode.TURBO, PermissionMode.fromWireValue("TURBO"))
        assertEquals("Request Review", PermissionMode.REQUEST_REVIEW.label)
        assertEquals("Auto", PermissionMode.AUTO.label)
        assertEquals("Turbo", PermissionMode.TURBO.label)
    }

    @Test
    fun formatsContextUsageTokensCompactly() {
        assertEquals("512", formatCompactTokens(512))
        assertEquals("32.4k", formatCompactTokens(32_400))
        assertEquals("250k", formatCompactTokens(250_000))
        assertEquals("1.0M", formatCompactTokens(1_048_576))
        val summary = formatContextUsageSummary(
            ContextUsage(usedTokens = 32_400, maxTokens = 1_048_576, fraction = 0.031),
        )
        assertEquals("32.4k / 1.0M (3.1%)", summary)
    }

    @Test
    fun detectsWorkspaceImageEntries() {
        assertTrue(WorkspaceFileEntry(name = "_verify_akagi_face_zoom.png", relativePath = "_verify_akagi_face_zoom.png").isImage)
        assertTrue(WorkspaceFileEntry(name = "photo.JPG", relativePath = "img/photo.JPG").isImage)
        assertTrue(WorkspaceFileEntry(name = "preview.webp", relativePath = "preview.webp").isImage)
        assertTrue(WorkspaceFileEntry(name = "banner", relativePath = "banner", mimeType = "image/png").isImage)
        assertFalse(WorkspaceFileEntry(name = "README.md", relativePath = "README.md").isImage)
        assertFalse(WorkspaceFileEntry(name = "Main.kt", relativePath = "Main.kt").isImage)
    }

    @Test
    fun resolvesActiveHostProfileEndpoint() {
        val profile = HostProfile(
            id = "p1",
            label = "Workspace",
            lanUrl = "http://192.168.1.6:7842",
            remoteUrl = "https://shine.tailnet.ts.net",
            useRemoteEndpoint = false,
            isPaired = true,
        )
        assertEquals("http://192.168.1.6:7842", profile.activeBaseUrl)
        assertEquals("https://shine.tailnet.ts.net", profile.copy(useRemoteEndpoint = true).activeBaseUrl)
        assertEquals(
            "http://192.168.1.6:7842",
            profile.copy(remoteUrl = "", useRemoteEndpoint = true).activeBaseUrl,
        )
    }

    @Test
    fun decodesNewMegaFeatureWebSocketFrames() {
        val stateFrame = decodeServerFrame(
            json,
            """
            {
              "type": "conversation.state",
              "seq": 10,
              "conversationId": "acp-1",
              "runState": "RUN_STATE_IDLE",
              "activityPhase": "background_only",
              "activeBackgroundTaskCount": 2,
              "permissionMode": "turbo",
              "contextUsage": { "usedTokens": 45000, "maxTokens": 1000000, "fraction": 0.045 },
              "title": "Akagi Session",
              "awaitingDesktopInput": false,
              "updatedAt": "2026-12-13T12:00:00Z"
            }
            """.trimIndent(),
        ) as ServerFrame.ConversationStateFrame
        assertEquals(RunState.IDLE, stateFrame.runState)
        assertEquals(ActivityPhase.BACKGROUND_ONLY, stateFrame.activityPhase)
        assertEquals(2, stateFrame.activeBackgroundTaskCount)
        assertEquals(PermissionMode.TURBO, stateFrame.permissionMode)
        assertEquals(45_000, stateFrame.contextUsage?.usedTokens)

        val queueFrame = decodeServerFrame(
            json,
            """
            {
              "type": "conversation.queue_updated",
              "seq": 11,
              "conversationId": "acp-1",
              "items": [
                {
                  "id": "q-1",
                  "conversationId": "acp-1",
                  "content": "Check tests after",
                  "deliveryMode": "delayed",
                  "sendAt": "2026-12-13T12:05:00Z"
                }
              ]
            }
            """.trimIndent(),
        ) as ServerFrame.ConversationQueueUpdatedFrame
        assertEquals(1, queueFrame.items.size)
        assertEquals("delayed", queueFrame.items[0].deliveryMode)
        assertEquals("Check tests after", queueFrame.items[0].content)

        val resetFrame = decodeServerFrame(
            json,
            """
            {
              "type": "transcript.reset",
              "seq": 12,
              "conversationId": "acp-1",
              "latestStepIndex": 1,
              "steps": [
                {
                  "stepIndex": 0,
                  "role": "user",
                  "type": "USER_INPUT",
                  "status": "DONE",
                  "createdAt": "2026-12-13T11:55:00Z",
                  "content": "Hello",
                  "canRollback": true
                }
              ]
            }
            """.trimIndent(),
        ) as ServerFrame.TranscriptResetFrame
        assertEquals(1, resetFrame.latestStepIndex)
        assertEquals(1, resetFrame.steps.size)
        assertTrue(resetFrame.steps[0].canRollback)
    }
}
