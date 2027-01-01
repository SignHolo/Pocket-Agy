package com.pocketagy.app

import com.pocketagy.app.core.model.ElicitationAnswerRequest
import com.pocketagy.app.core.model.PermissionDecisionRequest
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.decodeServerFrame
import com.pocketagy.app.core.monitor.AgentMonitorTracker
import com.pocketagy.app.core.monitor.MonitorAlert
import com.pocketagy.app.ui.chat.acp.resolvePermissionDisplay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4AcpTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Test
    fun decodesAllInteractiveAcpWebSocketFrames() {
        val delta = decodeServerFrame(
            json,
            """{"type":"acp.delta","seq":5,"conversationId":"s1","channel":"thinking","delta":"Reasoning..."}""",
        ) as ServerFrame.AcpDeltaFrame
        assertEquals("thinking", delta.channel)
        assertEquals("Reasoning...", delta.delta)

        val tool = decodeServerFrame(
            json,
            """{"type":"acp.tool_call","seq":6,"conversationId":"s1","toolCallId":"t1","name":"run_command","status":"running","summary":"pnpm test"}""",
        ) as ServerFrame.AcpToolCallFrame
        assertEquals("t1", tool.toolCallId)
        assertEquals("pnpm test", tool.summary)

        val perm = decodeServerFrame(
            json,
            """{"type":"acp.permission_request","seq":7,"conversationId":"s1","requestId":"r1","toolName":"run_command","summary":"Run tests?","commandOrPath":"pnpm test"}""",
        ) as ServerFrame.AcpPermissionRequestFrame
        assertEquals("r1", perm.requestId)
        assertEquals("pnpm test", perm.commandOrPath)

        val elicit = decodeServerFrame(
            json,
            """{"type":"acp.elicitation_request","seq":8,"conversationId":"s1","requestId":"r2","questions":[{"id":"q1","question":"Target?","options":["Debug","Release"],"isMultiSelect":false}]}""",
        ) as ServerFrame.AcpElicitationRequestFrame
        assertEquals(1, elicit.questions.size)
        assertEquals(listOf("Debug", "Release"), elicit.questions.first().options)
    }

    @Test
    fun monitorTrackerAlertsOnAcpPermissionAndQuestionFrames() {
        val tracker = AgentMonitorTracker()
        val permAlert = tracker.onAcpInteractiveFrame(
            ServerFrame.AcpPermissionRequestFrame(
                seq = 1,
                conversationId = "s1",
                requestId = "r1",
                toolName = "run_command",
                summary = "Run build",
            ),
        )
        assertTrue(permAlert is MonitorAlert.PermissionRequested)
        assertEquals("run_command", (permAlert as MonitorAlert.PermissionRequested).toolName)

        val qAlert = tracker.onAcpInteractiveFrame(
            ServerFrame.AcpElicitationRequestFrame(
                seq = 2,
                conversationId = "s1",
                requestId = "r2",
                questions = emptyList(),
            ),
        )
        assertTrue(qAlert is MonitorAlert.QuestionRequested)
    }

    @Test
    fun encodesInteractiveRequestPayloads() {
        val permJson = json.encodeToString(
            PermissionDecisionRequest.serializer(),
            PermissionDecisionRequest("allow_once"),
        )
        assertTrue(permJson.contains("\"allow_once\""))

        val elicitJson = json.encodeToString(
            ElicitationAnswerRequest.serializer(),
            ElicitationAnswerRequest(mapOf("q1" to JsonPrimitive("Debug"))),
        )
        assertTrue(elicitJson.contains("\"Debug\""))
    }

    @Test
    fun resolvesLongDuplicatePermissionCommandWithoutRepeatingInHeaderOrSummary() {
        val giantCommand = "python tools/desk.py collect \"C:/a/1.jpg\" --title \"One\"; python tools/desk.py collect \"C:/a/2.jpg\" --title \"Two\""
        val display = resolvePermissionDisplay(
            ServerFrame.AcpPermissionRequestFrame(
                seq = 9,
                conversationId = "s1",
                requestId = "r9",
                toolName = giantCommand,
                summary = giantCommand,
                commandOrPath = giantCommand,
            ),
        )
        assertEquals("Run Command (python)", display.toolLabel)
        assertEquals(giantCommand, display.commandText)
        assertTrue(display.summaryText.length < 100)
        assertTrue(!display.summaryText.contains("desk.py"))

        val shortDisplay = resolvePermissionDisplay(
            ServerFrame.AcpPermissionRequestFrame(
                seq = 10,
                conversationId = "s1",
                requestId = "r10",
                toolName = "Edit File",
                summary = "Update AGENTS.md with new memory block",
                commandOrPath = "AGENTS.md",
            ),
        )
        assertEquals("Edit File", shortDisplay.toolLabel)
        assertEquals("Update AGENTS.md with new memory block", shortDisplay.summaryText)
        assertEquals("AGENTS.md", shortDisplay.commandText)
    }
}
