package com.pocketagy.app.ui.drawer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.akagi.AkagiTimerLogic
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.QuotaGroup
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.formatRelativeTime
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.StatusBackgroundTask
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
    onOpenTimers: () -> Unit = {},
    armedTimersCount: Int = 0,
    interruptedTimersCount: Int = 0,
    onSelectConversation: (DrawerConversationItem) -> Unit,
    onConversationLongPress: (DrawerConversationItem) -> Unit,
    onProjectLongPress: (DrawerProjectGroup) -> Unit = {},
    onNewConversationInProject: (String?) -> Unit = { onNewConversation() },
    onOpenAppearance: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenPairing: () -> Unit,
    onOpenHostSwitcher: () -> Unit = onOpenPairing,
    hostProfileCount: Int = 1,
    modifier: Modifier = Modifier,
    socketState: SocketState = if (isConnected) SocketState.CONNECTED else SocketState.DISCONNECTED,
    isDrawerOpen: Boolean = true,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeTab by rememberSaveable { mutableStateOf(DrawerViewTab.PROJECTS) }
    var activeNowExpanded by rememberSaveable { mutableStateOf(true) }
    var showQuotaSheet by remember { mutableStateOf(false) }
    val expandedState = remember { mutableStateMapOf<String, Boolean>() }
    val visibleCounts = remember { mutableStateMapOf<String, Int>() }
    val view = LocalView.current

    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()

    val filteredGroups = remember(groups, trimmedQuery, isDrawerOpen) {
        if (!isDrawerOpen) {
            emptyList()
        } else if (trimmedQuery.isEmpty()) {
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

    val activeFeed = remember(filteredGroups, isDrawerOpen) {
        if (!isDrawerOpen) emptyList() else DrawerOrdering.buildActiveFeed(filteredGroups)
    }

    val recentFeed = remember(filteredGroups, isDrawerOpen) {
        if (!isDrawerOpen) emptyList() else DrawerOrdering.buildRecentFeed(filteredGroups)
    }

    val starredGroups = remember(filteredGroups, isDrawerOpen) {
        if (!isDrawerOpen) emptyList() else filteredGroups.filter { !it.isVirtual && (it.starred || it.pinned) }
    }

    val starredConversations = remember(recentFeed, isDrawerOpen) {
        if (!isDrawerOpen) emptyList() else recentFeed.filter { it.starred }
    }

    val activeProjectIdsForAutoExpand = remember(filteredGroups, activeConversationId, isDrawerOpen) {
        if (!isDrawerOpen) {
            emptySet()
        } else {
            val result = HashSet<String>()
            var expandedActiveBudget = if (filteredGroups.size <= 5) Int.MAX_VALUE else AUTO_EXPAND_TOP_ACTIVE_PROJECTS
            for (group in filteredGroups) {
                val containsActive = activeConversationId != null &&
                    group.conversations.any { it.id == activeConversationId }
                when {
                    group.pinned ||
                        group.starred ||
                        group.runningCount > 0 ||
                        group.backgroundActiveCount > 0 ||
                        group.attentionCount > 0 ||
                        containsActive -> {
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
    }

    val showSectionHeaders = remember(filteredGroups, isDrawerOpen) {
        if (!isDrawerOpen) {
            false
        } else {
            val hasPinnedOrStarred = filteredGroups.any { !it.isVirtual && (it.pinned || it.starred) }
            val hasEmptyAndActive = filteredGroups.any { !it.isVirtual && it.conversations.isEmpty() } &&
                filteredGroups.any { !it.isVirtual && it.conversations.isNotEmpty() }
            hasPinnedOrStarred || hasEmptyAndActive
        }
    }

    val pullRefreshState = rememberPullToRefreshState()

    // Material3 PullToRefreshBox inside ModalNavigationDrawer can freeze mid-pull when a diagonal
    // drawer swipe cancels nested scroll. Force-hide whenever not actively refreshing or drawer/tab changes.
    LaunchedEffect(isRefreshing, isDrawerOpen, activeTab) {
        if (!isRefreshing) {
            pullRefreshState.animateToHidden()
        }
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            // Top bar: Brand + Refresh + Host Status Pill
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !isRefreshing) {
                                view.performPocketHaptic(HapticCue.TICK)
                                onRefresh()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                strokeWidth = 1.8.dp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh workspaces",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                view.performPocketHaptic(HapticCue.TICK)
                                onOpenHostSwitcher()
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (hostProfileCount > 1) "Switch Host Profile" else "Manage Host Connection",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Prominent + New Conversation Pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(11.dp))
                    .clickable {
                        view.performPocketHaptic(HapticCue.TICK)
                        onNewConversation()
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "New Conversation",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "New Conversation",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Compact 2x2 Workspace Tools Grid (Automations, Timers, Plugins, Crowd-Control)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawerQuickChip(
                        icon = Icons.Rounded.Schedule,
                        label = "Automations",
                        onClick = onOpenAutomations,
                        modifier = Modifier.weight(1f),
                    )
                    DrawerQuickChip(
                        icon = Icons.Rounded.Alarm,
                        label = "Timers",
                        contentDescription = "Timers & Rooms",
                        badgeCount = if (interruptedTimersCount > 0) interruptedTimersCount else armedTimersCount,
                        badgeColor = when {
                            interruptedTimersCount > 0 -> StatusWarning
                            armedTimersCount > 0 -> StatusBackgroundTask
                            else -> null
                        },
                        onClick = onOpenTimers,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawerQuickChip(
                        icon = Icons.Rounded.Extension,
                        label = "Plugins",
                        onClick = onOpenPlugins,
                        modifier = Modifier.weight(1f),
                    )
                    DrawerQuickChip(
                        icon = Icons.Rounded.Hub,
                        label = "Crowd",
                        contentDescription = "Crowd-Control",
                        onClick = onOpenCrowdControl,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Real Search Field
            DrawerSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
            )

            // Collapsible "Active Now" Live Agent Strip across all workspaces
            if (activeFeed.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                DrawerActiveNowStrip(
                    items = activeFeed,
                    activeConversationId = activeConversationId,
                    expanded = activeNowExpanded,
                    animatePulse = isDrawerOpen,
                    onToggleExpand = {
                        view.performPocketHaptic(HapticCue.TICK)
                        activeNowExpanded = !activeNowExpanded
                    },
                    onSelectConversation = onSelectConversation,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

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

            // Projects / Recent / Starred List with clipped, auto-resetting Pull-to-Refresh
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                state = pullRefreshState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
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
                                        icon = Icons.Rounded.StarOutline,
                                        title = if (isSearching) "No matching starred items" else "No starred items yet",
                                        subtitle = if (isSearching) {
                                            "Try a different search filter"
                                        } else {
                                            "Tap ⋯ or long-press any project or chat to pin or star it"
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))
            Spacer(modifier = Modifier.height(8.dp))

            // Compact 2-Column Quota Footer (5h | Weekly) with Reset Countdown & Breakdown Sheet
            DrawerQuotaFooter(
                quota = quota,
                nowMillis = nowMillis,
                onOpenBreakdown = {
                    view.performPocketHaptic(HapticCue.TICK)
                    showQuotaSheet = true
                },
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Compact Side-by-Side Appearance & Settings Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .clickable(onClick = onOpenAppearance)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = "Appearance Studio",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Appearance",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (showQuotaSheet) {
        DrawerQuotaBreakdownSheet(
            quota = quota,
            nowMillis = nowMillis,
            onDismiss = { showQuotaSheet = false },
        )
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
private fun DrawerEmptyState(
    text: String = "",
    icon: ImageVector? = null,
    title: String? = null,
    subtitle: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Text(
            text = title ?: text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DrawerQuickChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = label,
    badgeCount: Int = 0,
    badgeColor: Color? = null,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(
                if (badgeColor == StatusWarning && badgeCount > 0) {
                    StatusWarning.copy(alpha = 0.12f)
                } else {
                    MaterialTheme.colorScheme.background.copy(alpha = 0.45f)
                },
            )
            .border(
                width = 1.dp,
                color = if (badgeColor == StatusWarning && badgeCount > 0) {
                    StatusWarning.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                },
                shape = RoundedCornerShape(9.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (badgeColor == StatusWarning && badgeCount > 0) {
                StatusWarning
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        if (badgeCount > 0 && badgeColor != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(badgeColor.copy(alpha = 0.2f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                Text(
                    text = badgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = badgeColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun DrawerActiveNowStrip(
    items: List<DrawerConversationItem>,
    activeConversationId: String?,
    expanded: Boolean,
    animatePulse: Boolean,
    onToggleExpand: () -> Unit,
    onSelectConversation: (DrawerConversationItem) -> Unit,
) {
    val attentionCount = items.count { it.awaitingDesktopInput }
    val runningCount = items.count { it.isRunning }
    val bgOnlyCount = items.count { !it.isRunning && !it.awaitingDesktopInput }
    val accentColor = when {
        attentionCount > 0 -> StatusWarning
        runningCount > 0 -> StatusRunning
        else -> StatusBackgroundTask
    }
    val summaryText = buildList {
        if (runningCount > 0) add("$runningCount running")
        if (bgOnlyCount > 0) add("$bgOnlyCount background")
        if (attentionCount > 0) add("$attentionCount needs input")
    }.joinToString(" · ")

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = accentColor.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                DrawerStatusPulseDot(color = accentColor, animate = animatePulse)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Active Now (${items.size})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    if (summaryText.isNotEmpty()) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse Active Now" else "Expand Active Now",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (expanded) {
                HorizontalDivider(color = accentColor.copy(alpha = 0.2f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items.take(4).forEach { convo ->
                        val isSelected = convo.id == activeConversationId
                        val itemDotColor = when {
                            convo.awaitingDesktopInput -> StatusWarning
                            convo.isRunning -> StatusRunning
                            else -> StatusBackgroundTask
                        }
                        val workLabel = buildActiveWorkBadge(convo)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { onSelectConversation(convo) }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DrawerStatusPulseDot(
                                color = itemDotColor,
                                animate = animatePulse && (convo.isRunning || convo.awaitingDesktopInput),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = convo.title,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = listOfNotNull(
                                    convo.projectName?.takeIf { it.isNotBlank() },
                                    workLabel,
                                ).joinToString(" · ")
                                if (meta.isNotEmpty()) {
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (convo.isHeartbeatRoom) {
                                Icon(
                                    imageVector = Icons.Rounded.Favorite,
                                    contentDescription = "Heartbeat room",
                                    tint = AcpBadgeAccent,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                    if (items.size > 4) {
                        Text(
                            text = "+${items.size - 4} more active sessions",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildActiveWorkBadge(item: DrawerConversationItem): String? {
    val parts = buildList {
        if (item.awaitingDesktopInput) add("Needs input")
        if (item.activeSubagentCount > 0) {
            add(if (item.activeSubagentCount == 1) "1 agent" else "${item.activeSubagentCount} agents")
        }
        if (item.activeBackgroundTaskCount > 0) {
            add(if (item.activeBackgroundTaskCount == 1) "1 task" else "${item.activeBackgroundTaskCount} tasks")
        }
        if (isEmpty() && item.isRunning) add("Running")
        if (isEmpty() && item.activityPhase == ActivityPhase.BACKGROUND_ONLY) add("Background")
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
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
    val emphasize = group.pinned ||
        group.starred ||
        containsActive ||
        group.runningCount > 0 ||
        group.backgroundActiveCount > 0 ||
        group.attentionCount > 0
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

        if (!expanded) {
            when {
                group.attentionCount > 0 -> {
                    DrawerStatusPulseDot(color = StatusWarning, animate = animateRunningDot)
                }
                group.runningCount > 0 -> {
                    DrawerRunningPulseDot(animate = animateRunningDot)
                }
                group.backgroundActiveCount > 0 -> {
                    DrawerStatusPulseDot(color = StatusBackgroundTask, animate = false)
                }
            }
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
                softWrap = false,
            )
        }

        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenActions),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreHoriz,
                contentDescription = "Project actions for ${group.name}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(16.dp),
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
        when {
            item.awaitingDesktopInput -> {
                DrawerStatusPulseDot(color = StatusWarning, animate = animateRunningDot)
            }
            item.isRunning -> {
                DrawerRunningPulseDot(animate = animateRunningDot)
            }
            item.activityPhase == ActivityPhase.BACKGROUND_ONLY ||
                item.activeBackgroundTaskCount > 0 ||
                item.activeSubagentCount > 0 -> {
                DrawerStatusPulseDot(color = StatusBackgroundTask, animate = false)
            }
        }
        if (item.pinned) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = "Pinned",
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(12.dp),
            )
        }
        val activeMetaBadge = buildActiveWorkBadge(item)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isSelected || item.isRunning || item.awaitingDesktopInput) {
                        FontWeight.Medium
                    } else {
                        FontWeight.Normal
                    },
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sublineParts = buildList {
                if (showProjectBadge && !item.projectName.isNullOrBlank()) {
                    add(item.projectName)
                }
                if (activeMetaBadge != null && activeMetaBadge != "Running") {
                    add(activeMetaBadge)
                }
            }
            if (sublineParts.isNotEmpty()) {
                Text(
                    text = sublineParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        item.awaitingDesktopInput -> StatusWarning
                        item.activeSubagentCount > 0 || item.activeBackgroundTaskCount > 0 -> StatusBackgroundTask
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (item.isHeartbeatRoom) {
            Icon(
                imageVector = Icons.Rounded.Favorite,
                contentDescription = "Heartbeat room",
                tint = AcpBadgeAccent,
                modifier = Modifier.size(12.dp),
            )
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
    DrawerStatusPulseDot(color = StatusRunning, animate = animate)
}

@Composable
private fun DrawerStatusPulseDot(color: Color, animate: Boolean) {
    val modifier = if (animate) {
        val transition = rememberInfiniteTransition(label = "drawer_status_pulse")
        val alpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "drawer_status_alpha",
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
            .background(color),
    )
}

@Composable
private fun DrawerQuotaFooter(
    quota: QuotaUi,
    nowMillis: Long,
    onOpenBreakdown: () -> Unit,
) {
    val hasDetails = quota.groups.isNotEmpty() ||
        !quota.fiveHourResetTime.isNullOrBlank() ||
        !quota.weeklyResetTime.isNullOrBlank()
    val fiveHourResetLabel = remember(quota.fiveHourResetTime, nowMillis, quota.isFiveHourCooldown, quota.fiveHourRemaining) {
        val countdown = formatQuotaResetCountdown(quota.fiveHourResetTime, nowMillis)
        when {
            quota.isFiveHourCooldown && countdown != null -> "Cooldown · $countdown"
            quota.isFiveHourCooldown -> "5h Cooldown"
            countdown != null && (quota.fiveHourRemaining ?: 1f) <= 0.35f -> countdown
            else -> null
        }
    }
    val weeklyResetLabel = remember(quota.weeklyResetTime, nowMillis, quota.weeklyRemaining) {
        if ((quota.weeklyRemaining ?: 1f) <= 0.35f) {
            formatQuotaResetCountdown(quota.weeklyResetTime, nowMillis)
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .then(
                if (hasDetails) {
                    Modifier.clickable(onClick = onOpenBreakdown)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            QuotaBarRow(
                label = "5h",
                fraction = quota.fiveHourRemaining,
                sublabel = fiveHourResetLabel,
                highlightSublabel = quota.isFiveHourCooldown,
                modifier = Modifier.weight(1f),
            )
            QuotaBarRow(
                label = "Weekly",
                fraction = quota.weeklyRemaining,
                sublabel = weeklyResetLabel,
                modifier = Modifier.weight(1f),
            )
            if (hasDetails) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Quota breakdown",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun QuotaBarRow(
    label: String,
    fraction: Float?,
    modifier: Modifier = Modifier,
    sublabel: String? = null,
    highlightSublabel: Boolean = false,
) {
    val clamped = fraction?.coerceIn(0f, 1f)
    val valueText = if (clamped != null) "${(clamped * 100).toInt()}%" else "—"
    val barColor = when {
        clamped == null -> MaterialTheme.colorScheme.primary
        clamped <= 0.15f -> StatusError
        clamped <= 0.30f -> StatusWarning
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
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
                .height(3.5.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        if (!sublabel.isNullOrBlank()) {
            Text(
                text = sublabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = if (highlightSublabel) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DrawerQuotaBreakdownSheet(
    quota: QuotaUi,
    nowMillis: Long,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Quota & Reset Schedule",
                style = MaterialTheme.typography.titleMedium,
            )

            if (quota.isFiveHourCooldown) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StatusWarning.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, StatusWarning.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = StatusWarning,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "5-Hour Quota Cooldown Active",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = StatusWarning,
                            )
                            val resetStr = formatQuotaResetCountdown(quota.fiveHourResetTime, nowMillis)
                            Text(
                                text = if (resetStr != null) {
                                    "Scheduled Akagi timers wait for manual 1-click recovery ($resetStr)."
                                } else {
                                    "Scheduled Akagi timers wait for manual 1-click recovery when quota resets."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    QuotaBarRow(
                        label = "5-Hour Window",
                        fraction = quota.fiveHourRemaining,
                        sublabel = formatQuotaResetCountdown(quota.fiveHourResetTime, nowMillis)
                            ?: quota.fiveHourResetTime,
                        highlightSublabel = quota.isFiveHourCooldown,
                    )
                    QuotaBarRow(
                        label = "Weekly Window",
                        fraction = quota.weeklyRemaining,
                        sublabel = formatQuotaResetCountdown(quota.weeklyResetTime, nowMillis)
                            ?: quota.weeklyResetTime,
                    )
                }
            }

            if (quota.groups.isNotEmpty()) {
                Text(
                    text = "MODEL GROUPS",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                quota.groups.forEach { group ->
                    QuotaGroupBreakdownCard(group = group, nowMillis = nowMillis)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun QuotaGroupBreakdownCard(
    group: QuotaGroup,
    nowMillis: Long,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = group.name.ifBlank { "Quota Group" },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            group.buckets.forEach { bucket ->
                val windowLabel = when {
                    bucket.window.contains("5h", ignoreCase = true) ||
                        bucket.window.contains("five", ignoreCase = true) -> "5h · ${bucket.name}"
                    bucket.window.contains("week", ignoreCase = true) ||
                        bucket.window.contains("7d", ignoreCase = true) -> "Weekly · ${bucket.name}"
                    else -> "${bucket.window} · ${bucket.name}"
                }
                QuotaBarRow(
                    label = windowLabel,
                    fraction = bucket.remainingFraction.toFloat(),
                    sublabel = formatQuotaResetCountdown(bucket.resetTime, nowMillis),
                    highlightSublabel = bucket.remainingFraction <= 0.001,
                )
            }
        }
    }
}

private fun formatQuotaResetCountdown(resetIso: String?, nowMillis: Long): String? {
    val resetMs = AkagiTimerLogic.parseIsoEpochMs(resetIso) ?: return null
    val remainSec = (resetMs - nowMillis) / 1000L
    if (remainSec <= 0L) return "resets soon"
    val days = remainSec / 86400L
    val hours = (remainSec % 86400L) / 3600L
    val minutes = (remainSec % 3600L) / 60L
    return when {
        days > 0L -> "resets in ${days}d ${hours}h"
        hours > 0L && minutes > 0L -> "resets in ${hours}h ${minutes}m"
        hours > 0L -> "resets in ${hours}h"
        minutes > 0L -> "resets in ${minutes}m"
        else -> "resets in <1m"
    }
}
