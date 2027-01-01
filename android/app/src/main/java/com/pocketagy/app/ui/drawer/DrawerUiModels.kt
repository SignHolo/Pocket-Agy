package com.pocketagy.app.ui.drawer

import androidx.compose.runtime.Immutable
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.QuotaGroup
import com.pocketagy.app.core.model.RunState
import java.time.Instant

@Immutable
data class DrawerConversationItem(
    val id: String,
    val title: String,
    val engine: EngineKind = EngineKind.LIVE_AGY2,
    val isRunning: Boolean = false,
    val activityPhase: ActivityPhase = ActivityPhase.IDLE,
    val activeBackgroundTaskCount: Int = 0,
    val activeSubagentCount: Int = 0,
    val awaitingDesktopInput: Boolean = false,
    val isHeartbeatRoom: Boolean = false,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val updatedAt: String? = null,
    val updatedAtMs: Long = 0L,
    val projectId: String? = null,
    val projectName: String? = null,
) {
    val hasActiveWork: Boolean
        get() = isRunning ||
            activityPhase == ActivityPhase.BACKGROUND_ONLY ||
            activeBackgroundTaskCount > 0 ||
            activeSubagentCount > 0 ||
            awaitingDesktopInput
}

@Immutable
data class DrawerProjectGroup(
    val projectId: String,
    val name: String,
    val conversations: List<DrawerConversationItem>,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val runningCount: Int = 0,
    val backgroundActiveCount: Int = 0,
    val attentionCount: Int = 0,
    val latestActivityIso: String? = null,
    val latestActivityMs: Long = 0L,
    val isVirtual: Boolean = false,
)

@Immutable
data class QuotaUi(
    val fiveHourRemaining: Float? = null,
    val weeklyRemaining: Float? = null,
    val fiveHourResetTime: String? = null,
    val weeklyResetTime: String? = null,
    val groups: List<QuotaGroup> = emptyList(),
) {
    val isFiveHourCooldown: Boolean
        get() = fiveHourRemaining != null && fiveHourRemaining <= 0.001f
}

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
        if (a.awaitingDesktopInput != b.awaitingDesktopInput) {
            return@Comparator if (a.awaitingDesktopInput) -1 else 1
        }
        if (a.isRunning != b.isRunning) {
            return@Comparator if (a.isRunning) -1 else 1
        }
        if (a.hasActiveWork != b.hasActiveWork) {
            return@Comparator if (a.hasActiveWork) -1 else 1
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
        heartbeatRoomId: String? = null,
    ): List<DrawerProjectGroup> {
        val projectById = projects.associateBy { it.id }
        val grouped = conversations.groupBy { summary ->
            val pid = summary.projectId
            if (pid != null && pid in projectById) pid else UNASSIGNED_PROJECT_ID
        }

        val realGroups = projects.map { project ->
            val items = grouped[project.id]
                .orEmpty()
                .map { it.toDrawerItem(projectName = project.name, heartbeatRoomId = heartbeatRoomId) }
                .sortedWith(conversationComparator)
            val latest = items.maxByOrNull { it.updatedAtMs }
            DrawerProjectGroup(
                projectId = project.id,
                name = project.name,
                conversations = items,
                pinned = project.pinned,
                starred = project.starred,
                runningCount = items.count { it.isRunning },
                backgroundActiveCount = items.count {
                    !it.isRunning && (it.activityPhase == ActivityPhase.BACKGROUND_ONLY ||
                        it.activeBackgroundTaskCount > 0 ||
                        it.activeSubagentCount > 0)
                },
                attentionCount = items.count { it.awaitingDesktopInput },
                latestActivityIso = latest?.updatedAt,
                latestActivityMs = latest?.updatedAtMs ?: 0L,
                isVirtual = false,
            )
        }.sortedWith(projectGroupComparator)

        val unassignedItems = grouped[UNASSIGNED_PROJECT_ID]
            .orEmpty()
            .map { it.toDrawerItem(projectName = "Unassigned", heartbeatRoomId = heartbeatRoomId) }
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
                backgroundActiveCount = unassignedItems.count {
                    !it.isRunning && (it.activityPhase == ActivityPhase.BACKGROUND_ONLY ||
                        it.activeBackgroundTaskCount > 0 ||
                        it.activeSubagentCount > 0)
                },
                attentionCount = unassignedItems.count { it.awaitingDesktopInput },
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

    fun buildActiveFeed(groups: List<DrawerProjectGroup>): List<DrawerConversationItem> =
        groups
            .flatMap { it.conversations }
            .filter { it.hasActiveWork }
            .sortedWith(recentFeedComparator)

    private fun ConversationSummary.toDrawerItem(
        projectName: String?,
        heartbeatRoomId: String?,
    ): DrawerConversationItem {
        val effectivePhase = activityPhase ?: when {
            runState == RunState.RUNNING -> ActivityPhase.FOREGROUND_BUSY
            activeBackgroundTaskCount > 0 -> ActivityPhase.BACKGROUND_ONLY
            else -> ActivityPhase.IDLE
        }
        return DrawerConversationItem(
            id = id,
            title = title.ifBlank { "Untitled conversation" },
            engine = engine,
            isRunning = runState == RunState.RUNNING,
            activityPhase = effectivePhase,
            activeBackgroundTaskCount = activeBackgroundTaskCount,
            activeSubagentCount = activeSubagentCount,
            awaitingDesktopInput = awaitingDesktopInput,
            isHeartbeatRoom = !heartbeatRoomId.isNullOrBlank() && heartbeatRoomId == id,
            pinned = pinned,
            starred = starred,
            updatedAt = updatedAt,
            updatedAtMs = parseTimestampMillis(updatedAt),
            projectId = projectId,
            projectName = projectName,
        )
    }
}
