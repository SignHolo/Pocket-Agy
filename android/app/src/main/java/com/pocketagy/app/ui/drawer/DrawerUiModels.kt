package com.pocketagy.app.ui.drawer

import androidx.compose.runtime.Immutable
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import java.time.Instant

@Immutable
data class DrawerConversationItem(
    val id: String,
    val title: String,
    val engine: EngineKind = EngineKind.LIVE_AGY2,
    val isRunning: Boolean = false,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val updatedAt: String? = null,
    val updatedAtMs: Long = 0L,
    val projectId: String? = null,
    val projectName: String? = null,
)

@Immutable
data class DrawerProjectGroup(
    val projectId: String,
    val name: String,
    val conversations: List<DrawerConversationItem>,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val runningCount: Int = 0,
    val latestActivityIso: String? = null,
    val latestActivityMs: Long = 0L,
    val isVirtual: Boolean = false,
)

@Immutable
data class QuotaUi(
    val fiveHourRemaining: Float? = null,
    val weeklyRemaining: Float? = null,
)

enum class ConversationAction {
    PIN,
    UNPIN,
    STAR,
    UNSTAR,
    RENAME,
    ARCHIVE,
    DELETE,
}

enum class ProjectAction {
    PIN,
    UNPIN,
    STAR,
    UNSTAR,
    NEW_CHAT,
}

enum class DrawerViewTab(val label: String) {
    PROJECTS("Projects"),
    RECENT("Recent"),
    STARRED("Starred"),
}

/**
 * Pure, deterministic recency + pin/star sorting engine for the sidebar and project selectors.
 *
 * Project order:
 * 1. Pinned projects (sorted by most recent conversation activity DESC, starred DESC, name ASC)
 * 2. Starred projects (sorted by most recent conversation activity DESC, name ASC)
 * 3. Active projects with ≥1 conversation (sorted by most recent conversation activity DESC, name ASC)
 * 4. Idle/empty projects with 0 conversations (sorted by name ASC)
 * 5. Virtual "Unassigned" group at bottom when non-empty
 *
 * Session order inside each project:
 * 1. Pinned sessions first
 * 2. Most recently updated (updatedAtMs DESC, updatedAtIso DESC)
 */
object DrawerOrdering {
    const val UNASSIGNED_PROJECT_ID = "__unassigned__"

    private val conversationComparator = Comparator<DrawerConversationItem> { a, b ->
        if (a.pinned != b.pinned) {
            return@Comparator if (a.pinned) -1 else 1
        }
        val msCompare = b.updatedAtMs.compareTo(a.updatedAtMs)
        if (msCompare != 0) {
            return@Comparator msCompare
        }
        (b.updatedAt ?: "").compareTo(a.updatedAt ?: "")
    }

    private val recentFeedComparator = Comparator<DrawerConversationItem> { a, b ->
        if (a.isRunning != b.isRunning) {
            return@Comparator if (a.isRunning) -1 else 1
        }
        val msCompare = b.updatedAtMs.compareTo(a.updatedAtMs)
        if (msCompare != 0) {
            return@Comparator msCompare
        }
        (b.updatedAt ?: "").compareTo(a.updatedAt ?: "")
    }

    private val projectGroupComparator = Comparator<DrawerProjectGroup> { a, b ->
        if (a.isVirtual != b.isVirtual) {
            return@Comparator if (a.isVirtual) 1 else -1
        }
        if (a.pinned != b.pinned) {
            return@Comparator if (a.pinned) -1 else 1
        }
        if (a.starred != b.starred) {
            return@Comparator if (a.starred) -1 else 1
        }
        val aHasChats = a.conversations.isNotEmpty()
        val bHasChats = b.conversations.isNotEmpty()
        if (aHasChats != bHasChats) {
            return@Comparator if (aHasChats) -1 else 1
        }
        val activityCompare = b.latestActivityMs.compareTo(a.latestActivityMs)
        if (activityCompare != 0) {
            return@Comparator activityCompare
        }
        a.name.compareTo(b.name, ignoreCase = true)
    }

    fun parseTimestampMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    fun buildSortedProjectGroups(
        projects: List<ProjectItem>,
        conversations: List<ConversationSummary>,
    ): List<DrawerProjectGroup> {
        val projectById = projects.associateBy { it.id }
        val grouped = conversations.groupBy { summary ->
            val pid = summary.projectId
            if (pid != null && pid in projectById) pid else UNASSIGNED_PROJECT_ID
        }

        val realGroups = projects.map { project ->
            val items = grouped[project.id]
                .orEmpty()
                .map { it.toDrawerItem(projectName = project.name) }
                .sortedWith(conversationComparator)
            val latest = items.maxByOrNull { it.updatedAtMs }
            DrawerProjectGroup(
                projectId = project.id,
                name = project.name,
                conversations = items,
                pinned = project.pinned,
                starred = project.starred,
                runningCount = items.count { it.isRunning },
                latestActivityIso = latest?.updatedAt,
                latestActivityMs = latest?.updatedAtMs ?: 0L,
                isVirtual = false,
            )
        }.sortedWith(projectGroupComparator)

        val unassignedItems = grouped[UNASSIGNED_PROJECT_ID]
            .orEmpty()
            .map { it.toDrawerItem(projectName = "Unassigned") }
            .sortedWith(conversationComparator)

        return if (unassignedItems.isEmpty()) {
            realGroups
        } else {
            val latest = unassignedItems.maxByOrNull { it.updatedAtMs }
            realGroups + DrawerProjectGroup(
                projectId = UNASSIGNED_PROJECT_ID,
                name = "Unassigned",
                conversations = unassignedItems,
                pinned = false,
                starred = false,
                runningCount = unassignedItems.count { it.isRunning },
                latestActivityIso = latest?.updatedAt,
                latestActivityMs = latest?.updatedAtMs ?: 0L,
                isVirtual = true,
            )
        }
    }

    fun sortProjectsForPicker(
        projects: List<ProjectItem>,
        sortedGroups: List<DrawerProjectGroup>,
    ): List<ProjectItem> {
        val orderIndex = sortedGroups
            .filterNot { it.isVirtual }
            .mapIndexed { idx, group -> group.projectId to idx }
            .toMap()
        return projects.sortedWith(
            compareBy<ProjectItem> { orderIndex[it.id] ?: Int.MAX_VALUE }
                .thenBy { it.name.lowercase() },
        )
    }

    fun buildRecentFeed(groups: List<DrawerProjectGroup>): List<DrawerConversationItem> =
        groups
            .flatMap { it.conversations }
            .sortedWith(recentFeedComparator)

    private fun ConversationSummary.toDrawerItem(projectName: String?): DrawerConversationItem =
        DrawerConversationItem(
            id = id,
            title = title.ifBlank { "Untitled conversation" },
            engine = engine,
            isRunning = runState == RunState.RUNNING,
            pinned = pinned,
            starred = starred,
            updatedAt = updatedAt,
            updatedAtMs = parseTimestampMillis(updatedAt),
            projectId = projectId,
            projectName = projectName,
        )
}
