package com.pocketagy.app.ui.overview

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Pending
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketagy.app.core.akagi.AkagiTimerLogic
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.AgentStepItem
import com.pocketagy.app.core.model.AkagiTimer
import com.pocketagy.app.core.model.ArtifactItem
import com.pocketagy.app.core.model.BackgroundTaskItem
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.OverviewGitFileItem
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.SubagentDetailResponse
import com.pocketagy.app.core.model.SubagentItem
import com.pocketagy.app.core.model.ToolActivitySummaryItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.components.markdown.CodeBlockCard
import com.pocketagy.app.ui.components.markdown.MarkdownText
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import kotlinx.coroutines.delay
import java.time.Instant

private enum class InspectorTab(val label: String) {
    OVERVIEW("Overview"),
    AGENTS("Agents"),
    CHANGES("Changes"),
    TASKS("Tasks"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OverviewBottomSheet(
    engine: EngineKind,
    projectName: String,
    hasProject: Boolean,
    overview: ConversationOverview?,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onOpenDiff: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenArtifact: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenModifiedFile: ((String) -> Unit)? = null,
    onOpenSubagent: ((SubagentItem) -> Unit)? = null,
    onSummonAkagi: (() -> Unit)? = null,
    onSendQueuedNow: ((String) -> Unit)? = null,
    onCancelQueued: ((String) -> Unit)? = null,
    onRecoverTimer: ((String) -> Unit)? = null,
    recoveringTimerId: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val view = LocalView.current
    var activeTab by rememberSaveable { mutableStateOf(InspectorTab.OVERVIEW) }

    val artifacts = remember(overview?.artifacts) {
        overview?.artifacts.orEmpty().filterNot { artifact ->
            artifact.name.endsWith(".metadata.json", ignoreCase = true) ||
                artifact.path.endsWith(".metadata.json", ignoreCase = true)
        }
    }
    val modifiedFiles = remember(overview?.modifiedFiles) {
        overview?.modifiedFiles.orEmpty().filterNot { raw ->
            val norm = raw.replace('\\', '/').lowercase()
            norm.contains("/.gemini/antigravity/brain/") ||
                norm.startsWith(".gemini/antigravity/brain/") ||
                norm.contains("/.gemini/antigravity-cli/brain/") ||
                norm.startsWith(".gemini/antigravity-cli/brain/")
        }
    }
    val subagents = overview?.subagents.orEmpty()
    val runningSubagentsCount = remember(subagents) {
        subagents.count { isBackgroundTaskActive(it.status) }
    }
    val backgroundTasks = overview?.backgroundTasks.orEmpty()
    val persistentTimers = overview?.persistentTimers.orEmpty()
    val queuedMessages = overview?.queuedMessages.orEmpty()
    val steps = overview?.steps.orEmpty()
    val gitSummary = overview?.gitSummary
    val toolStats = overview?.toolStats

    val totalChangesCount = remember(gitSummary, modifiedFiles) {
        val gitPaths = gitSummary?.files.orEmpty().map { it.path.replace('\\', '/') }.toSet()
        val extraSessionFiles = modifiedFiles.count { raw ->
            val norm = raw.replace('\\', '/')
            gitPaths.none { norm == it || norm.endsWith("/$it") }
        }
        (gitSummary?.files?.size ?: 0) + extraSessionFiles
    }

    val activeTaskCount = remember(backgroundTasks, persistentTimers, queuedMessages) {
        backgroundTasks.count { isBackgroundTaskActive(it.status) } +
            persistentTimers.count { it.status == "pending" || it.status == "interrupted" } +
            queuedMessages.size
    }

    val hasActiveCountdown = remember(backgroundTasks, persistentTimers) {
        backgroundTasks.any { isBackgroundTaskActive(it.status) && !it.firesAt.isNullOrBlank() } ||
            persistentTimers.any { it.status == "pending" || it.status == "interrupted" }
    }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasActiveCountdown) {
        if (!hasActiveCountdown) return@LaunchedEffect
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Persistent Inspector Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "Session Inspector",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ActivityPhaseBadge(phase = overview?.activityPhase)
                }
                IconButton(
                    onClick = {
                        view.performPocketHaptic(HapticCue.TICK)
                        onRefresh()
                    },
                    enabled = !isLoading,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh inspector",
                        )
                    }
                }
            }

            // Quick Actions Row (Diff + Files + optional Summon Akagi on ACP)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onOpenDiff,
                    enabled = hasProject,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Difference,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    val diffLabel = if (gitSummary != null && gitSummary.totalFiles > 0) {
                        "Diff (${gitSummary.totalFiles})"
                    } else {
                        "Review Diff"
                    }
                    Text(diffLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = onOpenFiles,
                    enabled = hasProject,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Browse Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (engine == EngineKind.ACP && onSummonAkagi != null) {
                    FilledTonalButton(
                        onClick = {
                            view.performPocketHaptic(HapticCue.TICK)
                            onDismiss()
                            onSummonAkagi()
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "Summon Akagi",
                            tint = AcpBadgeAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Summon", maxLines = 1)
                    }
                }
            }

            // Segmented Tabs: Overview · Agents · Changes · Tasks
            InspectorTabBar(
                activeTab = activeTab,
                agentsCount = subagents.size,
                runningAgentsCount = runningSubagentsCount,
                changesCount = totalChangesCount,
                tasksCount = activeTaskCount,
                onSelectTab = { tab ->
                    view.performPocketHaptic(HapticCue.TICK)
                    activeTab = tab
                },
            )

            // Scrollable Tab Content
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (activeTab) {
                    InspectorTab.OVERVIEW -> {
                        SessionInfoCard(
                            engine = engine,
                            projectName = projectName,
                            overview = overview,
                        )

                        // Pending Approvals Banner
                        val pendingPerms = overview?.pendingPermissionsCount ?: 0
                        val pendingElicits = overview?.pendingElicitationsCount ?: 0
                        if (pendingPerms > 0 || pendingElicits > 0) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = StatusWarning.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, StatusWarning.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = StatusWarning,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    val detail = buildList {
                                        if (pendingPerms > 0) add("$pendingPerms tool permission(s)")
                                        if (pendingElicits > 0) add("$pendingElicits question(s)")
                                    }.joinToString(" & ")
                                    Text(
                                        text = "Waiting for your response: $detail",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        // Live Agent Focus & Plan Steps
                        if (!overview?.focus.isNullOrBlank() || steps.isNotEmpty()) {
                            AgentPlanCard(
                                focus = overview?.focus,
                                steps = steps,
                            )
                        }

                        // Artifacts Section (100% preserved)
                        OverviewSectionHeader(
                            icon = Icons.Rounded.Description,
                            title = "Artifacts (${artifacts.size})",
                        )
                        if (isLoading && overview == null) {
                            Text(
                                text = "Loading session inspector…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (artifacts.isEmpty()) {
                            Text(
                                text = "No artifacts generated in this session yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                artifacts.forEach { artifact ->
                                    ArtifactOverviewRow(
                                        artifact = artifact,
                                        onClick = {
                                            val target = artifact.path.ifBlank { artifact.name }
                                            onOpenArtifact(target)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    InspectorTab.AGENTS -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            OverviewSectionHeader(
                                icon = Icons.Rounded.SmartToy,
                                title = "Subagents, Swarm & Workflows (${subagents.size})",
                            )
                            if (runningSubagentsCount > 0) {
                                ActiveBadgePill(
                                    text = "$runningSubagentsCount running",
                                    color = StatusRunning,
                                )
                            }
                        }
                        if (subagents.isEmpty()) {
                            Text(
                                text = "No subagents, swarm workers, or workflows spawned in this conversation yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                subagents.forEach { subagent ->
                                    SubagentRichCard(
                                        subagent = subagent,
                                        onInspect = if (!subagent.conversationId.isNullOrBlank() && onOpenSubagent != null) {
                                            {
                                                view.performPocketHaptic(HapticCue.TICK)
                                                onOpenSubagent(subagent)
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }

                    InspectorTab.CHANGES -> {
                        // Git Workspace Diff Summary Card
                        if (gitSummary != null) {
                            GitSummaryCard(
                                branch = gitSummary.branch,
                                totalFiles = gitSummary.totalFiles,
                                additions = gitSummary.additions,
                                deletions = gitSummary.deletions,
                                onOpenFullDiff = onOpenDiff,
                            )
                        }

                        // Git Changed Files (with status + +/- stats)
                        val gitFiles = gitSummary?.files.orEmpty()
                        if (gitFiles.isNotEmpty()) {
                            OverviewSectionHeader(
                                icon = Icons.Rounded.Difference,
                                title = "Working Tree Diff (${gitFiles.size})",
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                gitFiles.forEach { file ->
                                    GitChangedFileRow(
                                        file = file,
                                        onClick = if (hasProject && onOpenModifiedFile != null) {
                                            { onOpenModifiedFile(file.path) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }

                        // Session-Modified Files (preserved & deduped against gitFiles)
                        val gitPathSet = remember(gitFiles) {
                            gitFiles.map { it.path.replace('\\', '/') }.toSet()
                        }
                        val extraSessionModified = remember(modifiedFiles, gitPathSet) {
                            modifiedFiles.filter { raw ->
                                val norm = raw.replace('\\', '/')
                                gitPathSet.none { norm == it || norm.endsWith("/$it") }
                            }
                        }
                        if (extraSessionModified.isNotEmpty() || gitFiles.isEmpty()) {
                            OverviewSectionHeader(
                                icon = Icons.Rounded.Code,
                                title = "Session Modified Files (${if (gitFiles.isEmpty()) modifiedFiles.size else extraSessionModified.size})",
                            )
                            val listToRender = if (gitFiles.isEmpty()) modifiedFiles else extraSessionModified
                            if (listToRender.isEmpty()) {
                                Text(
                                    text = "No modified workspace files tracked yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listToRender.forEach { filePath ->
                                        ModifiedFileRow(
                                            filePath = filePath,
                                            clickable = hasProject && onOpenModifiedFile != null,
                                            onClick = { onOpenModifiedFile?.invoke(filePath) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    InspectorTab.TASKS -> {
                        // 1. Persistent Room Timers (if any target this session)
                        if (persistentTimers.isNotEmpty()) {
                            OverviewSectionHeader(
                                icon = Icons.Rounded.AutoAwesome,
                                title = "Persistent Room Timers (${persistentTimers.size})",
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                persistentTimers.forEach { timer ->
                                    PersistentTimerCompactCard(
                                        timer = timer,
                                        nowMillis = nowMillis,
                                        isRecovering = recoveringTimerId == timer.id,
                                        onRecover = if (timer.status == "interrupted" && onRecoverTimer != null) {
                                            { onRecoverTimer(timer.id) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                        }

                        // 2. Queued & Delayed Outbound Messages
                        if (queuedMessages.isNotEmpty()) {
                            OverviewSectionHeader(
                                icon = Icons.AutoMirrored.Rounded.Send,
                                title = "Queued & Delayed Messages (${queuedMessages.size})",
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                queuedMessages.forEach { item ->
                                    QueuedMessageOverviewRow(
                                        item = item,
                                        onSendNow = onSendQueuedNow?.let { cb -> { cb(item.id) } },
                                        onCancel = onCancelQueued?.let { cb -> { cb(item.id) } },
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                        }

                        // 3. Background Tasks, Daemons & In-Session Schedules
                        val runningBg = backgroundTasks.count { isBackgroundTaskActive(it.status) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            OverviewSectionHeader(
                                icon = Icons.Rounded.Schedule,
                                title = "Schedules, Daemons & Commands (${backgroundTasks.size})",
                            )
                            if (runningBg > 0) {
                                ActiveBadgePill(
                                    text = "$runningBg active",
                                    color = StatusBackgroundTask,
                                )
                            }
                        }
                        if (backgroundTasks.isEmpty()) {
                            Text(
                                text = "No active schedules, daemons, or background commands.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                backgroundTasks.forEach { task ->
                                    BackgroundTaskOverviewRow(
                                        task = task,
                                        nowMillis = nowMillis,
                                    )
                                }
                            }
                        }

                        // 4. Recent Tool Activity & Errors
                        if (toolStats != null && toolStats.totalCalls > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                OverviewSectionHeader(
                                    icon = Icons.Rounded.Build,
                                    title = "Tool Activity (${toolStats.totalCalls})",
                                )
                                if (toolStats.errorCount > 0) {
                                    ActiveBadgePill(
                                        text = "${toolStats.errorCount} error${if (toolStats.errorCount == 1) "" else "s"}",
                                        color = StatusError,
                                    )
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                toolStats.recentTools.take(15).forEach { tool ->
                                    RecentToolRow(tool = tool)
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SubagentWorkDialog(
    role: String,
    typeName: String?,
    status: String,
    detail: SubagentDetailResponse?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    title = {
                        Column {
                            Text(
                                text = detail?.role ?: role,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subline = listOfNotNull(
                                detail?.typeName ?: typeName,
                                detail?.model,
                                detail?.status ?: status,
                            ).joinToString(" · ")
                            if (subline.isNotBlank()) {
                                Text(
                                    text = subline,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh, enabled = !isLoading) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh subagent",
                                )
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close subagent viewer",
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when {
                    isLoading && detail == null -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Loading subagent work…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    !error.isNullOrBlank() && detail == null -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StatusError.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, StatusError.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp)
                                .align(Alignment.TopCenter),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = StatusError,
                                )
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }

                    detail != null -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (detail.modifiedFiles.isNotEmpty() || detail.artifacts.isNotEmpty()) {
                                item(key = "subagent_summary_chips") {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (detail.artifacts.isNotEmpty()) {
                                                Text(
                                                    text = "Artifacts (${detail.artifacts.size})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    detail.artifacts.forEach { art ->
                                                        CompactChip(text = art.name)
                                                    }
                                                }
                                            }
                                            if (detail.modifiedFiles.isNotEmpty()) {
                                                Text(
                                                    text = "Modified Files (${detail.modifiedFiles.size})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    detail.modifiedFiles.forEach { path ->
                                                        CompactChip(
                                                            text = path.replace('\\', '/').substringAfterLast('/'),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (detail.steps.isEmpty()) {
                                item(key = "subagent_empty_steps") {
                                    Text(
                                        text = detail.summary ?: "No transcript steps recorded for this subagent yet.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                }
                            } else {
                                items(
                                    items = detail.steps,
                                    key = { step -> "sub_step_${step.stepIndex}" },
                                ) { step ->
                                    SubagentTranscriptCard(step = step)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentTranscriptCard(step: TranscriptStep) {
    val isUser = step.role == "user"
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isUser) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isUser) "Task Prompt" else "Subagent",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "#${step.stepIndex}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (step.toolCalls.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    step.toolCalls.forEach { tc ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when (tc.status.lowercase()) {
                                            "running" -> StatusRunning
                                            "error" -> StatusError
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    ),
                            )
                            Text(
                                text = tc.summary?.takeIf { it.isNotBlank() } ?: tc.name,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (!step.content.isNullOrBlank()) {
                MarkdownText(
                    markdown = step.content,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun InspectorTabBar(
    activeTab: InspectorTab,
    agentsCount: Int,
    runningAgentsCount: Int,
    changesCount: Int,
    tasksCount: Int,
    onSelectTab: (InspectorTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.65f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        InspectorTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val badge = when (tab) {
                InspectorTab.OVERVIEW -> null
                InspectorTab.AGENTS -> agentsCount.takeIf { it > 0 }
                InspectorTab.CHANGES -> changesCount.takeIf { it > 0 }
                InspectorTab.TASKS -> tasksCount.takeIf { it > 0 }
            }
            val label = if (badge != null) "${tab.label} ($badge)" else tab.label
            val showPulse = tab == InspectorTab.AGENTS && runningAgentsCount > 0

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                    )
                    .clickable { onSelectTab(tab) }
                    .padding(vertical = 7.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                if (showPulse) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(StatusRunning),
                    )
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionInfoCard(
    engine: EngineKind,
    projectName: String,
    overview: ConversationOverview?,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Project: $projectName",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (engine == EngineKind.ACP) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = AcpBadgeAccent,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Text(
                    text = if (engine == EngineKind.LIVE_AGY2) {
                        "Engine: Live Antigravity 2.0 (Sidecar)"
                    } else {
                        "Engine: Interactive ACP (agy acp)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Context Window Meter (when reported)
            val usage = overview?.contextUsage
            if (usage != null && usage.maxTokens > 0) {
                val frac = usage.fraction.toFloat().coerceIn(0f, 1f)
                val pct = (frac * 100).toInt()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Context Window",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "${formatCompactTokens(usage.usedTokens)} / ${formatCompactTokens(usage.maxTokens)} ($pct%)",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = if (frac >= 0.85f) StatusWarning else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = if (frac >= 0.85f) StatusWarning else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surface,
                    )
                }
            }

            val capabilities = buildList {
                if (engine == EngineKind.LIVE_AGY2) {
                    add("Transcript Sync")
                    add("Artifacts")
                    add("Live Subagents")
                    add("Desktop Handoff")
                } else {
                    add("Token Streaming")
                    add("Tool Approval")
                    add("Ask Question")
                    add("Turn Cancel")
                    overview?.permissionMode?.let { add("Mode: ${it.label}") }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                capabilities.forEach { flag ->
                    CompactChip(text = flag)
                }
            }
        }
    }
}

@Composable
private fun AgentPlanCard(
    focus: String?,
    steps: List<AgentStepItem>,
) {
    val doneCount = remember(steps) { steps.count { it.status == "done" } }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Agent Progress",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (steps.isNotEmpty()) {
                    Text(
                        text = "$doneCount/${steps.size} done",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (!focus.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(StatusRunning),
                    )
                    Text(
                        text = focus,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.forEach { step ->
                        val (icon, tint) = when (step.status.lowercase()) {
                            "done" -> Icons.Rounded.CheckCircle to StatusRunning
                            "in_progress" -> Icons.Rounded.PlayArrow to MaterialTheme.colorScheme.primary
                            "failed" -> Icons.Rounded.ErrorOutline to StatusError
                            "skipped" -> Icons.Rounded.Pending to MaterialTheme.colorScheme.onSurfaceVariant
                            else -> Icons.Rounded.RadioButtonUnchecked to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = step.status,
                                tint = tint,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = step.title,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (step.status == "in_progress") FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (step.status == "done" || step.status == "skipped") {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentRichCard(
    subagent: SubagentItem,
    onInspect: (() -> Unit)?,
) {
    val active = isBackgroundTaskActive(subagent.status)
    val statusLower = subagent.status.lowercase()
    val accentColor = when {
        active -> StatusRunning
        statusLower.contains("err") || statusLower.contains("fail") -> StatusError
        statusLower.contains("cancel") -> StatusWarning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val icon = when (subagent.source.lowercase()) {
        "swarm" -> Icons.Rounded.Hub
        "workflow" -> Icons.Rounded.Repeat
        else -> Icons.Rounded.SmartToy
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) accentColor.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .then(if (onInspect != null) Modifier.clickable(onClick = onInspect) else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = subagent.role,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accentColor.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = subagent.status,
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                if (onInspect != null) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Inspect subagent",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            val metaParts = buildList {
                subagent.typeName?.takeIf { it.isNotBlank() }?.let { add(it) }
                subagent.model?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (subagent.stepCount > 0) add("${subagent.stepCount} steps")
                if (subagent.artifactCount > 0) add("${subagent.artifactCount} artifacts")
            }
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val preview = subagent.resultPreview?.takeIf { it.isNotBlank() }
                ?: subagent.promptPreview?.takeIf { it.isNotBlank() }
            if (preview != null) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun GitSummaryCard(
    branch: String?,
    totalFiles: Int,
    additions: Int,
    deletions: Int,
    onOpenFullDiff: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenFullDiff),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = branch?.let { "Branch: $it" } ?: "Workspace Diff",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (totalFiles == 0) {
                        "Working tree clean"
                    } else {
                        "$totalFiles changed file${if (totalFiles == 1) "" else "s"}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (additions > 0) {
                    Text(
                        text = "+$additions",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = StatusRunning,
                    )
                }
                if (deletions > 0) {
                    Text(
                        text = "-$deletions",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = StatusError,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Open full diff",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun GitChangedFileRow(
    file: OverviewGitFileItem,
    onClick: (() -> Unit)?,
) {
    val statusColor = when (file.status.trim()) {
        "A", "??" -> StatusRunning
        "D" -> StatusError
        else -> StatusWarning
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = statusColor.copy(alpha = 0.16f),
            ) {
                Text(
                    text = file.status.ifBlank { "M" },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            val normalizedPath = remember(file.path) { file.path.replace('\\', '/') }
            val fileName = remember(normalizedPath) {
                normalizedPath.substringAfterLast('/').ifBlank { file.path }
            }
            val parentHint = remember(normalizedPath) { formatCompactParentPath(normalizedPath) }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (parentHint.isNotEmpty()) {
                    Text(
                        text = parentHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (file.additions > 0 || file.deletions > 0) {
                Text(
                    text = "+${file.additions} -${file.deletions}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onClick != null) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Inspect diff",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ModifiedFileRow(
    filePath: String,
    clickable: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = if (clickable) BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val normalizedPath = remember(filePath) { filePath.replace('\\', '/') }
            val fileName = remember(normalizedPath) {
                normalizedPath.substringAfterLast('/').ifBlank { filePath }
            }
            val parentHint = remember(normalizedPath) { formatCompactParentPath(normalizedPath) }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (parentHint.isNotEmpty()) {
                    Text(
                        text = parentHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (clickable) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Inspect file",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun PersistentTimerCompactCard(
    timer: AkagiTimer,
    nowMillis: Long,
    isRecovering: Boolean,
    onRecover: (() -> Unit)?,
) {
    val isInterrupted = timer.status == "interrupted"
    val accent = when (timer.status) {
        "interrupted" -> StatusWarning
        "pending" -> StatusBackgroundTask
        "delivered" -> StatusRunning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val countdown = remember(timer.fireAt, nowMillis, timer.status) {
        if (timer.status == "pending") formatCountdownLabel(timer.fireAt, nowMillis) else null
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isInterrupted) StatusWarning.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, accent.copy(alpha = if (isInterrupted) 0.55f else 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (timer.kind == "heartbeat") "Heartbeat" else timer.label.ifBlank { "Alarm (${timer.id})" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                )
                ActiveBadgePill(text = timer.status, color = accent)
            }
            Text(
                text = countdown ?: "Due: ${timer.fireAt}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isInterrupted && onRecover != null) {
                Button(
                    onClick = onRecover,
                    enabled = !isRecovering,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = StatusWarning),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isRecovering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Replay,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Recover & Resend Now")
                }
            }
        }
    }
}

@Composable
private fun QueuedMessageOverviewRow(
    item: QueuedMessageItem,
    onSendNow: (() -> Unit)?,
    onCancel: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (item.deliveryMode == "delayed" && !item.sendAt.isNullOrBlank()) {
                        "Delayed · ${item.sendAt}"
                    } else {
                        "Queued for next idle"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onSendNow != null) {
                IconButton(onClick = onSendNow, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Send now",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (onCancel != null) {
                IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Cancel queued message",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentToolRow(tool: ToolActivitySummaryItem) {
    val dotColor = when (tool.status.lowercase()) {
        "running" -> StatusRunning
        "error" -> StatusError
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (tool.status == "error") StatusError.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = tool.name,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = tool.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = dotColor,
                )
            }
            if (!tool.summary.isNullOrBlank()) {
                Text(
                    text = tool.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!tool.errorPreview.isNullOrBlank()) {
                Text(
                    text = tool.errorPreview,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = StatusError,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ActivityPhaseBadge(phase: ActivityPhase?) {
    val (label, color) = when (phase) {
        ActivityPhase.FOREGROUND_BUSY -> "Running" to StatusRunning
        ActivityPhase.BACKGROUND_ONLY -> "Background" to StatusBackgroundTask
        else -> return
    }
    ActiveBadgePill(text = label, color = color)
}

@Composable
private fun ActiveBadgePill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}

@Composable
private fun CompactChip(text: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactReaderDialog(
    name: String,
    mimeType: String,
    textContent: String?,
    isLoading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    imageBitmap: Bitmap? = null,
    onOpenFileLink: ((String) -> Unit)? = null,
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    title = {
                        Column {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (mimeType.isNotBlank()) {
                                Text(
                                    text = mimeType,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (!textContent.isNullOrBlank()) {
                            IconButton(
                                onClick = {
                                    view.performPocketHaptic(HapticCue.TICK)
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, name)
                                        putExtra(Intent.EXTRA_TEXT, textContent)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(shareIntent, "Share $name"))
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "Share artifact",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                val content = textContent ?: return@IconButton
                                clipboardManager.setText(AnnotatedString(content))
                                view.performPocketHaptic(HapticCue.COPY)
                                copied = true
                            },
                            enabled = !textContent.isNullOrBlank(),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "Copy artifact",
                                tint = if (copied) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close artifact",
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when {
                    isLoading -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Loading artifact...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    !error.isNullOrBlank() -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StatusError.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, StatusError.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp)
                                .align(Alignment.TopCenter),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = StatusError,
                                )
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }

                    imageBitmap != null -> {
                        val composeBitmap = remember(imageBitmap) { imageBitmap.asImageBitmap() }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = composeBitmap,
                                contentDescription = name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                        }
                    }

                    textContent != null -> {
                        val isMarkdown = mimeType.equals("text/markdown", ignoreCase = true) ||
                            name.endsWith(".md", ignoreCase = true)
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            if (isMarkdown) {
                                MarkdownText(
                                    markdown = textContent,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    onOpenFileLink = onOpenFileLink,
                                )
                            } else {
                                CodeBlockCard(
                                    code = textContent,
                                    language = inferLanguage(name, mimeType),
                                )
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }

                    else -> {
                        Text(
                            text = "No preview available for this artifact.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewSectionHeader(
    icon: ImageVector,
    title: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

@Composable
private fun ArtifactOverviewRow(
    artifact: ArtifactItem,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = artifact.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    if (!artifact.mimeType.isNullOrBlank()) {
                        append(artifact.mimeType)
                    } else {
                        append("Artifact")
                    }
                    if (artifact.sizeBytes > 0L) {
                        append(" · ")
                        append(formatBytes(artifact.sizeBytes))
                    }
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Open artifact",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun BackgroundTaskOverviewRow(
    task: BackgroundTaskItem,
    nowMillis: Long,
) {
    val active = isBackgroundTaskActive(task.status)
    val kindLower = task.kind.lowercase()
    val statusLower = task.status.lowercase()
    val icon = when (kindLower) {
        "cron" -> Icons.Rounded.Repeat
        "daemon" -> Icons.Rounded.Dns
        "command" -> Icons.Rounded.Terminal
        "subagent" -> Icons.Rounded.SmartToy
        else -> Icons.Rounded.Schedule
    }
    val accentColor = when {
        statusLower.contains("fail") || statusLower.contains("err") -> StatusError
        active && (kindLower == "schedule" || kindLower == "cron" || kindLower == "daemon") -> StatusBackgroundTask
        active -> StatusRunning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val countdownLabel = remember(task.firesAt, nowMillis, active) {
        if (!active) null else formatCountdownLabel(task.firesAt, nowMillis)
    }
    val subtitleParts = buildList {
        if (!countdownLabel.isNullOrBlank()) {
            add(countdownLabel)
        } else if (task.durationSeconds != null && task.durationSeconds > 0) {
            add(formatDurationCompact(task.durationSeconds.toLong()))
        }
        if (!task.cronExpression.isNullOrBlank()) {
            add("cron: ${task.cronExpression}")
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = if (active) BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accentColor.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = task.status,
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            if (subtitleParts.isNotEmpty()) {
                Text(
                    text = subtitleParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (active) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!task.summary.isNullOrBlank()) {
                Text(
                    text = task.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun isBackgroundTaskActive(status: String): Boolean {
    val lower = status.lowercase()
    return lower.contains("run") ||
        lower.contains("active") ||
        lower.contains("sched") ||
        lower.contains("wait") ||
        lower.contains("pend")
}

private fun formatCountdownLabel(firesAtIso: String?, nowMillis: Long): String? {
    val targetMs = AkagiTimerLogic.parseIsoEpochMs(firesAtIso) ?: return null
    val remainSec = (targetMs - nowMillis) / 1000L
    return if (remainSec <= 0L) {
        "Due now"
    } else {
        "Fires in ${formatDurationCompact(remainSec)}"
    }
}

private fun formatDurationCompact(totalSeconds: Long): String {
    val clamped = totalSeconds.coerceAtLeast(0L)
    val hours = clamped / 3600L
    val minutes = (clamped % 3600L) / 60L
    val seconds = clamped % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        minutes > 0L && seconds > 0L -> "${minutes}m ${seconds}s"
        minutes > 0L -> "${minutes}m"
        else -> "${seconds}s"
    }
}

private fun formatCompactTokens(tokens: Int): String = when {
    tokens >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000 -> "${tokens / 1_000}k"
    else -> tokens.toString()
}

private fun formatCompactParentPath(normalizedPath: String): String {
    val parent = normalizedPath.substringBeforeLast('/', missingDelimiterValue = "")
    if (parent.isBlank()) return ""
    val segments = parent.split('/').filter { it.isNotBlank() }
    if (segments.size <= 3) return segments.joinToString("/")
    return "…/${segments.takeLast(3).joinToString("/")}"
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun inferLanguage(name: String, mimeType: String): String? {
    val ext = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    if (ext.isNotBlank()) return ext
    return when {
        mimeType.contains("json", ignoreCase = true) -> "json"
        mimeType.contains("yaml", ignoreCase = true) -> "yaml"
        mimeType.contains("xml", ignoreCase = true) -> "xml"
        else -> null
    }
}
