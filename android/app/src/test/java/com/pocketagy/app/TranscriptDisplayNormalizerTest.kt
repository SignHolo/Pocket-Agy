package com.pocketagy.app.ui.chat

import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptDisplayNormalizerTest {

    @Test
    fun `folds sequential timestamped tool results into parent toolCalls and collapses tool bursts`() {
        val steps = listOf(
            TranscriptStep(
                stepIndex = 1,
                role = "user",
                type = "USER_INPUT",
                status = "DONE",
                createdAt = "2026-12-11T02:52:30Z",
                content = "use git-crow",
            ),
            TranscriptStep(
                stepIndex = 2,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:52:35Z",
                toolCalls = listOf(
                    ToolCallItem(name = "read_file", summary = "Read File", status = "done"),
                    ToolCallItem(name = "run_command", summary = "Check scripts", status = "done"),
                ),
            ),
            TranscriptStep(
                stepIndex = 3,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:36Z",
                content = "Created At: 2026-12-11T02:52:36+07:00\nCompleted At: 2026-12-11T02:52:36+07:00\nShowing lines 1-4 of 4",
            ),
            TranscriptStep(
                stepIndex = 4,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:37Z",
                content = "Created At: 2026-12-11T02:52:36+07:00\nCompleted At: 2026-12-11T02:52:37+07:00\nCommand exited with code 1.\nNot found",
            ),
            TranscriptStep(
                stepIndex = 5,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:52:38Z",
                toolCalls = listOf(
                    ToolCallItem(name = "update_steps", summary = "Update Steps", status = "done"),
                    ToolCallItem(name = "update_focus", summary = "Update Focus", status = "done"),
                ),
            ),
            TranscriptStep(
                stepIndex = 6,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:39Z",
                content = "Created At: 2026-12-11T02:52:39+07:00\nCompleted At: 2026-12-11T02:52:39+07:00\nOK",
            ),
            TranscriptStep(
                stepIndex = 7,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:39Z",
                content = "Created At: 2026-12-11T02:52:39+07:00\nCompleted At: 2026-12-11T02:52:39+07:00\nOK",
            ),
            TranscriptStep(
                stepIndex = 8,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:52:45Z",
                content = "Running `git-crow` now.",
                toolCalls = listOf(
                    ToolCallItem(name = "run_command", summary = "Push main", status = "done"),
                ),
            ),
            TranscriptStep(
                stepIndex = 9,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:52Z",
                content = "Created At: 2026-12-11T02:52:45+07:00\nCompleted At: 2026-12-11T02:52:52+07:00\nCommand exited with code 0.",
            ),
            TranscriptStep(
                stepIndex = 10,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:53:10Z",
                content = "v0.1.1 is pushed and live on GitHub!",
            ),
        )

        val items = TranscriptDisplayNormalizer.buildDisplayItems(steps)
        assertEquals(4, items.size)

        val userItem = items[0] as ChatDisplayItem.SingleStep
        assertEquals("use git-crow", userItem.step.content)

        val toolBatch = items[1] as ChatDisplayItem.ToolBatch
        assertEquals(2, toolBatch.toolCalls.size)
        assertEquals("Showing lines 1-4 of 4", toolBatch.toolCalls[0].outputPreview)
        assertEquals("done", toolBatch.toolCalls[0].status)
        assertEquals("Command exited with code 1.\nNot found", toolBatch.toolCalls[1].outputPreview)
        assertEquals("error", toolBatch.toolCalls[1].status)

        val narrationItem = items[2] as ChatDisplayItem.SingleStep
        assertTrue(narrationItem.isIntermediateNarration)
        assertEquals("Command exited with code 0.", narrationItem.step.toolCalls.first().outputPreview)

        val finalItem = items[3] as ChatDisplayItem.SingleStep
        assertFalse(finalItem.isIntermediateNarration)
        assertEquals("v0.1.1 is pushed and live on GitHub!", finalItem.step.content)
    }

    @Test
    fun `drops orphaned routine timestamped receipts at pagination boundary`() {
        val steps = listOf(
            TranscriptStep(
                stepIndex = 99,
                role = "tool",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:36Z",
                content = "Created At: 2026-12-11T02:52:36+07:00\nCompleted At: 2026-12-11T02:52:36+07:00\nOK",
            ),
            TranscriptStep(
                stepIndex = 100,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:52:40Z",
                content = "All set!",
            ),
        )

        val items = TranscriptDisplayNormalizer.buildDisplayItems(steps)
        assertEquals(1, items.size)
        assertEquals("All set!", (items[0] as ChatDisplayItem.SingleStep).step.content)
    }

    @Test
    fun `hides internal SYSTEM_MESSAGE harness notifications`() {
        val steps = listOf(
            TranscriptStep(
                stepIndex = 1,
                role = "system",
                type = "GENERIC",
                status = "DONE",
                createdAt = "2026-12-11T02:52:36Z",
                content = "The following is a <SYSTEM_MESSAGE> not actually sent by the user.\n<SYSTEM_MESSAGE>failed task</SYSTEM_MESSAGE>",
            ),
            TranscriptStep(
                stepIndex = 2,
                role = "assistant",
                type = "PLANNER_RESPONSE",
                status = "DONE",
                createdAt = "2026-12-11T02:52:40Z",
                content = "Done.",
            ),
        )

        val items = TranscriptDisplayNormalizer.buildDisplayItems(steps)
        assertEquals(1, items.size)
        assertEquals("Done.", (items[0] as ChatDisplayItem.SingleStep).step.content)
    }
}
