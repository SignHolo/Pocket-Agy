package com.pocketagy.app

import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.ui.drawer.DrawerOrdering
import com.pocketagy.app.ui.drawer.QuotaUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerOverhaulTest {

    @Test
    fun buildsActiveFeedWithAttentionRunningAndBackgroundTasksAndTagsHeartbeatRoom() {
        val projects = listOf(
            ProjectItem(id = "p-akagi", name = "Akagi"),
            ProjectItem(id = "p-remote", name = "Agy Remote"),
        )
        val conversations = listOf(
            ConversationSummary(
                id = "c-idle",
                projectId = "p-remote",
                title = "Idle chat",
                runState = RunState.IDLE,
                activityPhase = ActivityPhase.IDLE,
                updatedAt = "2026-12-16T12:00:00Z",
            ),
            ConversationSummary(
                id = "c-bg-subagent",
                projectId = "p-remote",
                title = "Background research",
                runState = RunState.IDLE,
                activityPhase = ActivityPhase.BACKGROUND_ONLY,
                activeSubagentCount = 2,
                activeBackgroundTaskCount = 1,
                updatedAt = "2026-12-16T12:05:00Z",
            ),
            ConversationSummary(
                id = "c-running",
                projectId = "p-akagi",
                engine = EngineKind.ACP,
                title = "Akagi Main Room",
                runState = RunState.RUNNING,
                activityPhase = ActivityPhase.FOREGROUND_BUSY,
                updatedAt = "2026-12-16T12:03:00Z",
            ),
            ConversationSummary(
                id = "c-attention",
                projectId = "p-remote",
                title = "Needs approval",
                runState = RunState.IDLE,
                awaitingDesktopInput = true,
                updatedAt = "2026-12-16T12:01:00Z",
            ),
        )

        val groups = DrawerOrdering.buildSortedProjectGroups(
            projects = projects,
            conversations = conversations,
            heartbeatRoomId = "c-running",
        )

        val activeFeed = DrawerOrdering.buildActiveFeed(groups)
        assertEquals(
            listOf("c-attention", "c-running", "c-bg-subagent"),
            activeFeed.map { it.id },
        )

        val remoteGroup = groups.first { it.projectId == "p-remote" }
        assertEquals(0, remoteGroup.runningCount)
        assertEquals(1, remoteGroup.backgroundActiveCount)
        assertEquals(1, remoteGroup.attentionCount)

        val akagiGroup = groups.first { it.projectId == "p-akagi" }
        assertEquals(1, akagiGroup.runningCount)
        assertTrue(akagiGroup.conversations.single().isHeartbeatRoom)
        assertFalse(remoteGroup.conversations.any { it.isHeartbeatRoom })
    }

    @Test
    fun detectsFiveHourQuotaCooldownAccurately() {
        assertTrue(QuotaUi(fiveHourRemaining = 0.0f, weeklyRemaining = 0.8f).isFiveHourCooldown)
        assertTrue(QuotaUi(fiveHourRemaining = 0.0005f, weeklyRemaining = 0.8f).isFiveHourCooldown)
        assertFalse(QuotaUi(fiveHourRemaining = 0.05f, weeklyRemaining = 0.8f).isFiveHourCooldown)
        assertFalse(QuotaUi(fiveHourRemaining = null, weeklyRemaining = 0.8f).isFiveHourCooldown)
    }
}
