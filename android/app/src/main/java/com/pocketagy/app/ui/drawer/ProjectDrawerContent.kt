package com.pocketagy.app.ui.drawer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.formatRelativeTime
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning

private const val INITIAL_VISIBLE_COUNT = 5
private const val SHOW_MORE_STEP = 20
private const val AUTO_EXPAND_TOP_ACTIVE_PROJECTS = 3

private enum class ProjectSectionTier(val label: String) {
    PINNED("Pinned Projects"),
    STARRED("Starred"),
    RECENT("Recent Projects"),
    EMPTY("Other Projects"),
    UNASSIGNED("Unassigned"),
}

private fun DrawerProjectGroup.sectionTier(): ProjectSectionTier = when {
    isVirtual -> ProjectSectionTier.UNASSIGNED
    pinned -> ProjectSectionTier.PINNED
    starred -> ProjectSectionTier.STARRED
    conversations.isNotEmpty() -> ProjectSectionTier.RECENT
    else -> ProjectSectionTier.EMPTY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDrawerContent(
    hostLabel: String,
    isConnected: Boolean,
    groups: List<DrawerProjectGroup>,
    activeConversationId: String?,
    quota: QuotaUi,
    nowMillis: Long,
    onNewConversation: () -> Unit,
    onOpenAutomations: () -> Unit,
    onOpenPlugins: () -> Unit,
    onOpenCrowdControl: () -> Unit,
    onSelectConversation: (DrawerConversationItem) -> Unit,
    onConversationLongPress: (DrawerConversationItem) -> Unit,
    onProjectLongPress: (DrawerProjectGroup) -> Unit = {},
    onNewConversationInProject: (String?) -> Unit = { onNewConversation() },
    onOpenAppearance: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenPairing: () -> Unit,
    modifier: Modifier = Modifier,
    socketState: SocketState = if (isConnected) SocketState.CONNECTED else SocketState.DISCONNECTED,
    isDrawerOpen: Boolean = true,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeTab by rememberSaveable { mutableStateOf(DrawerViewTab.PROJECTS) }
    val expandedState = remember { mutableStateMapOf<String, Boolean>() }
    val visibleCounts = remember { mutableStateMapOf<String, Int>() }
    val view = LocalView.current

    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()

    val filteredGroups = remember(groups, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            groups
        } else {
            groups.mapNotNull { group ->
                if (group.name.contains(trimmedQuery, ignoreCase = true)) {
                    group
                } else {
                    val matchingConversations = group.conversations.filter {
                        it.title.contains(trimmedQuery, ignoreCase = true)
                    }
                    if (matchingConversations.isEmpty()) {
                        null
                    } else {
                        group.copy(conversations = matchingConversations)
                    }
                }
            }
        }
    }

    val recentFeed = remember(filteredGroups) {
        DrawerOrdering.buildRecentFeed(filteredGroups)
    }

    val starredGroups = remember(filteredGroups) {
        filteredGroups.filter { !it.isVirtual && (it.starred || it.pinned) }
    }

    val starredConversations = remember(recentFeed) {
        recentFeed.filter { it.starred }
    }

    val activeProjectIdsForAutoExpand = remember(filteredGroups, activeConversationId) {
        val result = HashSet<String>()
        var expandedActiveBudget = if (filteredGroups.size <= 5) Int.MAX_VALUE else AUTO_EXPAND_TOP_ACTIVE_PROJECTS
        for (group in filteredGroups) {
            val containsActive = activeConversationId != null &&
                group.conversations.any { it.id == activeConversationId }
            when {
                group.pinned || group.starred || group.runningCount > 0 || containsActive -> {
                    result += group.projectId
                }
                group.conversations.isNotEmpty() && expandedActiveBudget > 0 -> {
                    result += group.projectId
                    expandedActiveBudget -= 1
                }
            }
        }
        result
    }

    val showSectionHeaders = remember(filteredGroups) {
        val hasPinnedOrStarred = filteredGroups.any { !it.isVirtual && (it.pinned || it.starred) }
        val hasEmptyAndActive = filteredGroups.any { !it.isVirtual && it.conversations.isEmpty() } &&
            filteredGroups.any { !it.isVirtual && it.conversations.isNotEmpty() }
        hasPinnedOrStarred || hasEmptyAndActive
    }

    ModalDrawerSheet(
        modifier = modifier.width(316.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            // Top bar: Brand + Host Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Pocket Agy",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenPairing),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when (socketState) {
                                        SocketState.CONNECTED -> StatusRunning
                                        SocketState.CONNECTING -> StatusWarning
                                        SocketState.AUTH_ERROR -> StatusError
                                        SocketState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                ),
                        )
                        Text(
                            text = hostLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Prominent + New Conversation Pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                    .clickable {
                        view.performPocketHaptic(HapticCue.TICK)
                        onNewConversation()
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "New Conversation",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "New Conversation",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Primary Sidebar Navigation Rows (matching Antigravity 2.0 sidebar)
            DrawerNavRow(
                icon = Icons.Rounded.Schedule,
                label = "Automations",
                onClick = onOpenAutomations,
            )
            DrawerNavRow(
                icon = Icons.Rounded.Extension,
                label = "Plugins",
                onClick = onOpenPlugins,
            )
            DrawerNavRow(
                icon = Icons.Rounded.Hub,
                label = "Crowd-Control",
                onClick = onOpenCrowdControl,
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Real Search Field
            DrawerSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Compact View Switcher: Projects (recency + pin/star) · Recent · Starred
            DrawerViewTabs(
                activeTab = activeTab,
                starredCount = starredGroups.size + starredConversations.size,
                onSelectTab = { tab ->
                    view.performPocketHaptic(HapticCue.TICK)
                    activeTab = tab
                },
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Projects / Recent / Starred List with native Pull-to-Refresh
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    when (activeTab) {
                        DrawerViewTab.PROJECTS -> {
                            renderProjectsTree(
                                groups = filteredGroups,
                                showSectionHeaders = showSectionHeaders && !isSearching,
                                isSearching = isSearching,
                                trimmedQuery = trimmedQuery,
                                activeConversationId = activeConversationId,
                                activeProjectIdsForAutoExpand = activeProjectIdsForAutoExpand,
                                expandedState = expandedState,
                                visibleCounts = visibleCounts,
                                nowMillis = nowMillis,
                                isDrawerOpen = isDrawerOpen,
                                onToggleExpand = { projectId, nextExpanded ->
                                    view.performPocketHaptic(HapticCue.TICK)
                                    expandedState[projectId] = nextExpanded
                                },
                                onShowMore = { projectId, nextLimit ->
                                    view.performPocketHaptic(HapticCue.TICK)
                                    visibleCounts[projectId] = nextLimit
                                },
                                onProjectLongPress = { group ->
                                    view.performPocketHaptic(HapticCue.LONG_PRESS)
                                    onProjectLongPress(group)
                                },
                                onNewConversationInProject = { projectId ->
                                    view.performPocketHaptic(HapticCue.TICK)
                                    onNewConversationInProject(projectId)
                                },
                                onSelectConversation = onSelectConversation,
                                onConversationLongPress = { convo ->
                                    view.performPocketHaptic(HapticCue.LONG_PRESS)
                                    onConversationLongPress(convo)
                                },
                            )
                        }

                        DrawerViewTab.RECENT -> {
                            if (recentFeed.isEmpty()) {
                                item(key = "empty_recent", contentType = "empty") {
                                    DrawerEmptyState(
                                        text = if (isSearching) {
                                            "No matching recent chats"
                                        } else {
                                            "No conversations yet"
                                        },
                                    )
                                }
                            } else {
                                items(
                                    items = recentFeed,
                                    key = { convo -> "recent:${convo.id}" },
                                    contentType = { "recent_conversation" },
                                ) { convo ->
                                    DrawerConversationRow(
                                        item = convo,
                                        isSelected = convo.id == activeConversationId,
                                        animateRunningDot = isDrawerOpen,
                                        relativeTime = formatRelativeTime(convo.updatedAt, nowMillis),
                                        indented = false,
                                        showProjectBadge = true,
                                        onClick = { onSelectConversation(convo) },
                                        onLongClick = {
                                            view.performPocketHaptic(HapticCue.LONG_PRESS)
                                            onConversationLongPress(convo)
                                        },
                                    )
                                }
                            }
                        }

                        DrawerViewTab.STARRED -> {
                            if (starredGroups.isEmpty() && starredConversations.isEmpty()) {
                                item(key = "empty_starred", contentType = "empty") {
                                    DrawerEmptyState(
                                        text = if (isSearching) {
                                            "No matching starred items"
                                        } else {
                                            "Long-press any project or chat to pin or star it here"
                                        },
                                    )
                                }
                            } else {
                                if (starredGroups.isNotEmpty()) {
                                    item(key = "starred_projects_hdr", contentType = "section_header") {
                                        DrawerSectionLabel(text = "Pinned & Starred Projects")
                                    }
                                    renderProjectsTree(
                                        groups = starredGroups,
                                        showSectionHeaders = false,
                                        isSearching = isSearching,
                                        trimmedQuery = trimmedQuery,
                                        activeConversationId = activeConversationId,
                                        activeProjectIdsForAutoExpand = activeProjectIdsForAutoExpand,
                                        expandedState = expandedState,
                                        visibleCounts = visibleCounts,
                                        nowMillis = nowMillis,
                                        isDrawerOpen = isDrawerOpen,
                                        keyPrefix = "starred_",
                                        onToggleExpand = { projectId, nextExpanded ->
                                            view.performPocketHaptic(HapticCue.TICK)
                                            expandedState[projectId] = nextExpanded
                                        },
                                        onShowMore = { projectId, nextLimit ->
                                            view.performPocketHaptic(HapticCue.TICK)
                                            visibleCounts[projectId] = nextLimit
                                        },
                                        onProjectLongPress = { group ->
                                            view.performPocketHaptic(HapticCue.LONG_PRESS)
                                            onProjectLongPress(group)
                                        },
                                        onNewConversationInProject = { projectId ->
                                            view.performPocketHaptic(HapticCue.TICK)
                                            onNewConversationInProject(projectId)
                                        },
                                        onSelectConversation = onSelectConversation,
                                        onConversationLongPress = { convo ->
                                            view.performPocketHaptic(HapticCue.LONG_PRESS)
                                            onConversationLongPress(convo)
                                        },
                                    )
                                }

                                if (starredConversations.isNotEmpty()) {
                                    item(key = "starred_chats_hdr", contentType = "section_header") {
                                        DrawerSectionLabel(
                                            text = "Starred Chats",
                                            topPaddingDp = if (starredGroups.isNotEmpty()) 10 else 2,
                                        )
                                    }
                                    items(
                                        items = starredConversations,
                                        key = { convo -> "starred_chat:${convo.id}" },
                                        contentType = { "recent_conversation" },
                                    ) { convo ->
                                        DrawerConversationRow(
                                            item = convo,
                                            isSelected = convo.id == activeConversationId,
                                            animateRunningDot = isDrawerOpen,
                                            relativeTime = formatRelativeTime(convo.updatedAt, nowMillis),
                                            indented = false,
                                            showProjectBadge = true,
                                            onClick = { onSelectConversation(convo) },
                                            onLongClick = {
                                                view.performPocketHaptic(HapticCue.LONG_PRESS)
                                                onConversationLongPress(convo)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(10.dp))

            // Quota Footer (5h + Weekly)
            DrawerQuotaFooter(quota = quota)

            Spacer(modifier = Modifier.height(8.dp))

            // Appearance Studio Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenAppearance)
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Palette,
                    contentDescription = "Appearance Studio",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Appearance",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            // Settings Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun LazyListScope.renderProjectsTree(
    groups: List<DrawerProjectGroup>,
    showSectionHeaders: Boolean,
    isSearching: Boolean,
    trimmedQuery: String,
    activeConversationId: String?,
    activeProjectIdsForAutoExpand: Set<String>,
    expandedState: Map<String, Boolean>,
    visibleCounts: Map<String, Int>,
    nowMillis: Long,
    isDrawerOpen: Boolean,
    keyPrefix: String = "",
    onToggleExpand: (String, Boolean) -> Unit,
    onShowMore: (String, Int) -> Unit,
    onProjectLongPress: (DrawerProjectGroup) -> Unit,
    onNewConversationInProject: (String?) -> Unit,
    onSelectConversation: (DrawerConversationItem) -> Unit,
    onConversationLongPress: (DrawerConversationItem) -> Unit,
) {
    if (groups.isEmpty()) {
        item(key = "${keyPrefix}empty_projects", contentType = "empty") {
            DrawerEmptyState(
                text = if (trimmedQuery.isNotEmpty()) {
                    "No matching chats or projects"
                } else {
                    "No conversations yet"
                },
            )
        }
        return
    }

    var lastSection: ProjectSectionTier? = null

    groups.forEach { group ->
        val tier = group.sectionTier()
        if (showSectionHeaders && tier != lastSection) {
            val isFirstSection = lastSection == null
            lastSection = tier
            item(
                key = "${keyPrefix}section:${tier.name}",
                contentType = "section_header",
            ) {
                DrawerSectionLabel(
                    text = tier.label,
                    topPaddingDp = if (isFirstSection) 2 else 10,
                )
            }
        }

        val isExpanded = if (isSearching) {
            true
        } else {
            expandedState[group.projectId] ?: (group.projectId in activeProjectIdsForAutoExpand)
        }
        val visibleLimit = visibleCounts[group.projectId] ?: INITIAL_VISIBLE_COUNT
        val visibleConversations = if (isSearching) {
            group.conversations
        } else {
            group.conversations.take(visibleLimit)
        }
        val remaining = if (isSearching) {
            0
        } else {
            (group.conversations.size - visibleConversations.size).coerceAtLeast(0)
        }
        val containsActive = activeConversationId != null &&
            group.conversations.any { it.id == activeConversationId }

        item(
            key = "${keyPrefix}project:${group.projectId}",
            contentType = "project_header",
        ) {
            ProjectGroupHeader(
                group = group,
                expanded = isExpanded,
                containsActive = containsActive,
                animateRunningDot = isDrawerOpen,
                relativeActivity = formatRelativeTime(group.latestActivityIso, nowMillis),
                onToggle = {
                    if (!isSearching) {
                        onToggleExpand(group.projectId, !isExpanded)
                    }
                },
                onOpenActions = { onProjectLongPress(group) },
            )
        }

        if (isExpanded) {
            if (visibleConversations.isEmpty()) {
                item(
                    key = "${keyPrefix}empty_in_project:${group.projectId}",
                    contentType = "empty_project_action",
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 22.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onNewConversationInProject(if (group.isVirtual) null else group.projectId)
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Start a chat in ${group.name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                items(
                    items = visibleConversations,
                    key = { convo -> "${keyPrefix}convo:${group.projectId}:${convo.id}" },
                    contentType = { "conversation" },
                ) { convo ->
                    DrawerConversationRow(
                        item = convo,
                        isSelected = convo.id == activeConversationId,
                        animateRunningDot = isDrawerOpen,
                        relativeTime = formatRelativeTime(convo.updatedAt, nowMillis),
                        indented = true,
                        showProjectBadge = false,
                        onClick = { onSelectConversation(convo) },
                        onLongClick = { onConversationLongPress(convo) },
                    )
                }

                if (remaining > 0) {
                    item(
                        key = "${keyPrefix}more:${group.projectId}",
                        contentType = "show_more",
                    ) {
                        Text(
                            text = "Show $remaining more",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 22.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onShowMore(group.projectId, visibleLimit + SHOW_MORE_STEP)
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerViewTabs(
    activeTab: DrawerViewTab,
    starredCount: Int,
    onSelectTab: (DrawerViewTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        DrawerViewTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val label = if (tab == DrawerViewTab.STARRED && starredCount > 0) {
                "${tab.label} ($starredCount)"
            } else {
                tab.label
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                    )
                    .clickable { onSelectTab(tab) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionLabel(
    text: String,
    topPaddingDp: Int = 2,
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        modifier = Modifier.padding(
            start = 6.dp,
            end = 6.dp,
            top = topPaddingDp.dp,
            bottom = 2.dp,
        ),
    )
}

@Composable
private fun DrawerEmptyState(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
    )
}

@Composable
private fun DrawerNavRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DrawerSearchField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = "Search",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = "Search chats & projects…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Clear search",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectGroupHeader(
    group: DrawerProjectGroup,
    expanded: Boolean,
    containsActive: Boolean,
    animateRunningDot: Boolean,
    relativeActivity: String,
    onToggle: () -> Unit,
    onOpenActions: () -> Unit,
) {
    val emphasize = group.pinned || group.starred || containsActive || group.runningCount > 0
    val folderTint = when {
        group.pinned -> MaterialTheme.colorScheme.primary
        group.starred -> StatusWarning
        containsActive -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClick = onToggle,
                onLongClick = onOpenActions,
            )
            .padding(start = 4.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = if (expanded) {
                Icons.Rounded.KeyboardArrowDown
            } else {
                Icons.AutoMirrored.Rounded.KeyboardArrowRight
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Icon(
            imageVector = Icons.Rounded.Folder,
            contentDescription = null,
            tint = folderTint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = group.name,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = if (emphasize) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (emphasize) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (group.runningCount > 0 && !expanded) {
            DrawerRunningPulseDot(animate = animateRunningDot)
        }
        if (group.pinned) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = "Pinned project",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp),
            )
        }
        if (group.starred) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = "Starred project",
                tint = StatusWarning,
                modifier = Modifier.size(13.dp),
            )
        }

        val metaText = when {
            !expanded && group.conversations.isNotEmpty() -> {
                if (relativeActivity.isNotEmpty()) {
                    "${group.conversations.size} · $relativeActivity"
                } else {
                    "${group.conversations.size}"
                }
            }
            expanded && relativeActivity.isNotEmpty() -> relativeActivity
            else -> ""
        }
        if (metaText.isNotEmpty()) {
            Text(
                text = metaText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                maxLines = 1,
            )
        }

        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenActions),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreHoriz,
                contentDescription = "Project actions for ${group.name}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerConversationRow(
    item: DrawerConversationItem,
    isSelected: Boolean,
    animateRunningDot: Boolean,
    relativeTime: String,
    indented: Boolean,
    showProjectBadge: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indented) 20.dp else 0.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(
                if (isSelected) {
                    MaterialTheme.colorScheme.surfaceVariant
                } else {
                    MaterialTheme.colorScheme.surface
                },
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(start = if (isSelected) 6.dp else 10.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isSelected) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        if (item.isRunning) {
            DrawerRunningPulseDot(animate = animateRunningDot)
        }
        if (item.pinned) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = "Pinned",
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(12.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isSelected || item.isRunning) FontWeight.Medium else FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showProjectBadge && !item.projectName.isNullOrBlank()) {
                Text(
                    text = item.projectName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (item.starred) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = "Starred",
                tint = StatusWarning,
                modifier = Modifier.size(13.dp),
            )
        }
        if (item.engine == EngineKind.ACP) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = "Interactive ACP",
                tint = AcpBadgeAccent,
                modifier = Modifier.size(14.dp),
            )
        }
        if (relativeTime.isNotEmpty()) {
            Text(
                text = relativeTime,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DrawerRunningPulseDot(animate: Boolean) {
    val modifier = if (animate) {
        val transition = rememberInfiniteTransition(label = "drawer_running_pulse")
        val alpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "drawer_running_alpha",
        )
        Modifier.graphicsLayer { this.alpha = alpha }
    } else {
        Modifier
    }
    Box(
        modifier = Modifier
            .size(7.dp)
            .then(modifier)
            .clip(CircleShape)
            .background(StatusRunning),
    )
}

@Composable
private fun DrawerQuotaFooter(quota: QuotaUi) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        QuotaBarRow(
            label = "5h Quota",
            fraction = quota.fiveHourRemaining,
        )
        QuotaBarRow(
            label = "Weekly Quota",
            fraction = quota.weeklyRemaining,
        )
    }
}

@Composable
private fun QuotaBarRow(
    label: String,
    fraction: Float?,
) {
    val clamped = fraction?.coerceIn(0f, 1f)
    val valueText = if (clamped != null) "${(clamped * 100).toInt()}%" else "—"
    val barColor = when {
        clamped == null -> MaterialTheme.colorScheme.primary
        clamped <= 0.15f -> StatusError
        clamped <= 0.30f -> StatusWarning
        else -> MaterialTheme.colorScheme.primary
    }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = if (clamped != null && clamped <= 0.15f) StatusError else MaterialTheme.colorScheme.onSurface,
            )
        }
        LinearProgressIndicator(
            progress = { clamped ?: 0f },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}
