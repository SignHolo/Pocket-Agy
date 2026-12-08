package com.pocketagy.app

import com.pocketagy.app.core.media.AttachmentReader
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.monitor.AgentMonitorTracker
import com.pocketagy.app.core.monitor.MonitorAlert
import com.pocketagy.app.core.voice.mergeDictatedText
import com.pocketagy.app.ui.chat.composer.AttachmentUploadStatus
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.hasPendingUploads
import com.pocketagy.app.ui.chat.composer.readyUploadIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3LogicTest {

    @Test
    fun attachmentSizeValidationEnforces25MbCap() {
        assertTrue(AttachmentReader.validateSize(0L).isSuccess)
        assertTrue(AttachmentReader.validateSize(AttachmentReader.MAX_UPLOAD_BYTES).isSuccess)
        assertTrue(AttachmentReader.validateSize(AttachmentReader.MAX_UPLOAD_BYTES + 1L).isFailure)
        assertTrue(AttachmentReader.validateSize(-1L).isFailure)
        assertEquals("attachment_100.png", AttachmentReader.inferFallbackFileName("image/png", 100L))
        assertEquals("attachment_200.pdf", AttachmentReader.inferFallbackFileName("application/pdf", 200L))
    }

    @Test
    fun draftAttachmentHelpersTrackPendingAndReadyUploads() {
        val items = listOf(
            DraftAttachment("1", "a.png", "image/png", 10, AttachmentUploadStatus.READY, "up-1"),
            DraftAttachment("2", "b.txt", "text/plain", 20, AttachmentUploadStatus.UPLOADING, null),
            DraftAttachment("3", "c.pdf", "application/pdf", 30, AttachmentUploadStatus.FAILED, null, "err"),
        )
        assertTrue(hasPendingUploads(items))
        assertEquals(listOf("up-1"), readyUploadIds(items))
        assertFalse(hasPendingUploads(items.filterNot { it.localId == "2" }))
    }

    @Test
    fun mergeDictatedTextJoinsCleanlyWithPrefix() {
        assertEquals("hello world", mergeDictatedText("", "  hello world "))
        assertEquals("fix bug in parser", mergeDictatedText("fix bug ", "in parser"))
        assertEquals("existing text", mergeDictatedText("existing text  ", "   "))
    }

    @Test
    fun agentMonitorTrackerEmitsAlertsOnRealTransitionsOnly() {
        val tracker = AgentMonitorTracker()
        val running = ConversationSummary(
            id = "c1",
            title = "Refactor bridge",
            runState = RunState.RUNNING,
            updatedAt = "2026-12-09T00:00:00Z",
        )
        val idle = running.copy(runState = RunState.IDLE, updatedAt = "2026-12-09T00:01:00Z")

        // Initial seed must never emit false completion alerts
        assertTrue(tracker.onConversationsSnapshot(listOf(running)).isEmpty())
        assertEquals(1, tracker.activeRunningCount())

        // Waiting on desktop confirmation fires once
        val waitFrame = ServerFrame.ConversationStateFrame(
            seq = 1,
            conversationId = "c1",
            runState = RunState.RUNNING,
            title = "Refactor bridge",
            awaitingDesktopInput = true,
            updatedAt = "2026-12-09T00:00:30Z",
        )
        val waitAlerts = tracker.onConversationStateFrame(waitFrame)
        assertEquals(1, waitAlerts.size)
        assertTrue(waitAlerts.first() is MonitorAlert.AwaitingDesktopConfirmation)

        // Duplicate waiting frame must not re-alert
        assertTrue(tracker.onConversationStateFrame(waitFrame.copy(seq = 2)).isEmpty())

        // RUNNING -> IDLE emits AgentFinished and clears active count
        val doneAlerts = tracker.onConversationsSnapshot(listOf(idle))
        assertEquals(1, doneAlerts.size)
        assertTrue(doneAlerts.first() is MonitorAlert.AgentFinished)
        assertEquals("Refactor bridge", doneAlerts.first().title)
        assertEquals(0, tracker.activeRunningCount())
    }
}
