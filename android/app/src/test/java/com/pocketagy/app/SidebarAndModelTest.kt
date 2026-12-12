package com.pocketagy.app

import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.ModelChoice
import com.pocketagy.app.ui.chat.composer.ModelDisplayFormatter
import com.pocketagy.app.ui.drawer.DrawerOrdering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarAndModelTest {

    @Test
    fun drawerOrderingSortsProjectsByPinnedStarredRecencyAndEmptyFallback() {
        val projects = listOf(
            ProjectItem(id = "alpha-empty", name = "Alpha Empty"),
            ProjectItem(id = "beta-older", name = "Beta Older"),
            ProjectItem(id = "gamma-newest", name = "Gamma Newest"),
            ProjectItem(id = "delta-starred", name = "Delta Starred", starred = true),
            ProjectItem(id = "epsilon-pinned-old", name = "Epsilon Pinned Old", pinned = true),
            ProjectItem(id = "zeta-pinned-new", name = "Zeta Pinned New", pinned = true),
        )

        val conversations = listOf(
            ConversationSummary(
                id = "c-beta",
                projectId = "beta-older",
                title = "Older chat",
                updatedAt = "2026-12-10T10:00:00Z",
            ),
            ConversationSummary(
                id = "c-gamma-1",
                projectId = "gamma-newest",
                title = "Recent chat",
                updatedAt = "2026-12-12T12:00:00Z",
            ),
            ConversationSummary(
                id = "c-gamma-pinned",
                projectId = "gamma-newest",
                title = "Pinned older chat",
                pinned = true,
                updatedAt = "2026-12-09T09:00:00Z",
            ),
            ConversationSummary(
                id = "c-delta",
                projectId = "delta-starred",
                title = "Starred project chat",
                updatedAt = "2026-12-08T08:00:00Z",
            ),
            ConversationSummary(
                id = "c-eps",
                projectId = "epsilon-pinned-old",
                title = "Pinned old",
                updatedAt = "2026-12-07T08:00:00Z",
            ),
            ConversationSummary(
                id = "c-zeta",
                projectId = "zeta-pinned-new",
                title = "Pinned new",
                runState = RunState.RUNNING,
                updatedAt = "2026-12-11T15:00:00Z",
            ),
            ConversationSummary(
                id = "c-unassigned",
                projectId = null,
                title = "Loose chat",
                updatedAt = "2026-12-12T18:00:00Z",
            ),
        )

        val groups = DrawerOrdering.buildSortedProjectGroups(projects, conversations)

        // Expected order: Pinned (newest -> oldest), Starred, Active by recency, Empty alphabetical, Unassigned last
        assertEquals(
            listOf(
                "zeta-pinned-new",
                "epsilon-pinned-old",
                "delta-starred",
                "gamma-newest",
                "beta-older",
                "alpha-empty",
                DrawerOrdering.UNASSIGNED_PROJECT_ID,
            ),
            groups.map { it.projectId },
        )

        // Inside gamma-newest, pinned session floats above newer unpinned session
        val gamma = groups.first { it.projectId == "gamma-newest" }
        assertEquals(listOf("c-gamma-pinned", "c-gamma-1"), gamma.conversations.map { it.id })
        assertEquals("2026-12-12T12:00:00Z", gamma.latestActivityIso)

        // Running count tracked accurately on project group
        val zeta = groups.first { it.projectId == "zeta-pinned-new" }
        assertEquals(1, zeta.runningCount)

        // Picker order mirrors real project groups without virtual Unassigned bucket
        val pickerProjects = DrawerOrdering.sortProjectsForPicker(projects, groups)
        assertEquals(
            listOf(
                "zeta-pinned-new",
                "epsilon-pinned-old",
                "delta-starred",
                "gamma-newest",
                "beta-older",
                "alpha-empty",
            ),
            pickerProjects.map { it.id },
        )

        // Recent feed surfaces RUNNING first, then newest across all projects
        val recent = DrawerOrdering.buildRecentFeed(groups)
        assertEquals("c-zeta", recent.first().id)
        assertEquals("c-unassigned", recent[1].id)
        assertEquals("c-gamma-1", recent[2].id)
    }

    @Test
    fun modelDisplayFormatterGroupsAccountVariantsAndEliminatesRawSlugs() {
        val accountModels = listOf(
            ModelChoice(id = "family-a-high", displayName = "Alpha 4 (High)", family = "Alpha 4", effort = "high", provider = "Gemini"),
            ModelChoice(id = "family-a-xhigh", displayName = "Alpha 4 (XHigh)", family = "Alpha 4", effort = "xhigh", provider = "Gemini"),
            ModelChoice(id = "family-a-low", displayName = "Alpha 4 (Low)", family = "Alpha 4", effort = "low", provider = "Gemini"),
            ModelChoice(id = "orch-neon", displayName = "Orchestrator (Neon)", family = "Orchestrator (Neon)", effort = null, provider = "Orchestrator"),
            ModelChoice(id = "family-b-medium", displayName = "Beta 5.5 (Medium)", family = "Beta 5.5", effort = "medium", provider = "Claude"),
            ModelChoice(id = "family-b-high", displayName = "Beta 5.5 (High)", family = "Beta 5.5", effort = "high", provider = "Claude"),
        )

        val sections = ModelDisplayFormatter.groupModelsForPicker(accountModels)
        assertEquals(listOf("Gemini", "Orchestrator", "Claude"), sections.map { it.providerLabel })

        val alphaGroup = sections[0].families.single()
        assertEquals("Alpha 4", alphaGroup.familyName)
        assertTrue(alphaGroup.hasEffortVariants)
        assertEquals(listOf("low", "high", "xhigh"), alphaGroup.variants.map { it.resolvedEffort })

        val orchGroup = sections[1].families.single()
        assertFalse(orchGroup.hasEffortVariants)
        assertNull(orchGroup.variants.single().resolvedEffort)

        // Composer label uses clean family · tier without duplicating effort
        assertEquals(
            "Alpha 4 · XHigh",
            ModelDisplayFormatter.formatComposerModelLabel(accountModels, "family-a-xhigh", EffortLevel.HIGH),
        )
        assertEquals(
            "Orchestrator (Neon)",
            ModelDisplayFormatter.formatComposerModelLabel(accountModels, "orch-neon", null),
        )
        assertEquals(
            "Auto",
            ModelDisplayFormatter.formatComposerModelLabel(accountModels, null, null),
        )

        // Historical or unloaded raw slug never displays raw hyphenated ID
        assertEquals(
            "Custom Model 5.5 (XHigh)",
            ModelDisplayFormatter.resolveModelDisplayName("custom-model-5-5-xhigh", accountModels),
        )
        assertEquals(
            "Alpha 4 (High)",
            ModelDisplayFormatter.resolveModelDisplayName("family-a-high", accountModels),
        )
    }
}
