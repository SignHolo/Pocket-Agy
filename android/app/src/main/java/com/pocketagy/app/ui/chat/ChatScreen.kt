package com.pocketagy.app.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.chat.components.TranscriptStepItem
import com.pocketagy.app.ui.chat.composer.DefaultSlashCommands
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.ModelChoice
import com.pocketagy.app.ui.chat.composer.ModelPickerSheet
import com.pocketagy.app.ui.chat.composer.PillComposer
import androidx.compose.ui.graphics.Color
import com.pocketagy.app.ui.components.WallpaperBackdrop
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    activeConversation: ConversationSummary?,
    projects: List<ProjectItem>,
    selectedProjectId: String?,
    selectedEngine: EngineKind,
    hostLabel: String,
    hasAnyRunning: Boolean,
    awaitingDesktopInput: Boolean,
    steps: List<TranscriptStep>,
    draft: String,
    attachments: List<DraftAttachment> = emptyList(),
    isListeningVoice: Boolean = false,
    isSending: Boolean,
    artifactCount: Int,
    models: List<ModelChoice>,
    selectedModelId: String?,
    selectedEffort: EffortLevel?,
    snackbarMessage: String?,
    onDraftChange: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit = {},
    onSelectProject: (String?) -> Unit,
    onEngineToggle: (EngineKind) -> Unit,
    onSelectModel: (ModelChoice?) -> Unit,
    onSelectEffort: (EffortLevel?) -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenOverview: () -> Unit,
    onNewConversation: () -> Unit,
    onSendPrompt: () -> Unit,
    onCancelTurn: () -> Unit,
    onAttachStub: () -> Unit,
    onMicStub: () -> Unit,
    onOpenArtifact: (String) -> Unit,
    onSnackbarShown: () -> Unit,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showModelPicker by remember { mutableStateOf(false) }

    val effectiveProjectId = activeConversation?.projectId ?: selectedProjectId
    val effectiveProjectName = remember(projects, effectiveProjectId) {
        projects.firstOrNull { it.id == effectiveProjectId }?.name ?: "All Workspaces"
    }
    val effectiveEngine = activeConversation?.engine ?: selectedEngine
    val isTurnActive = activeConversation?.runState == RunState.RUNNING ||
        activeConversation?.runState == RunState.CANCELLING ||
        isSending

    var statusStripDismissed by remember(
        activeConversation?.id,
        awaitingDesktopInput,
        activeConversation?.runState,
        isSending,
    ) {
        mutableStateOf(false)
    }

    val isNearBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems == 0) {
                true
            } else {
                val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisibleIndex >= totalItems - 2
            }
        }
    }

    val showScrollToBottom by remember {
        derivedStateOf {
            steps.isNotEmpty() && !isNearBottom
        }
    }

    LaunchedEffect(activeConversation?.id) {
        if (steps.isNotEmpty()) {
            listState.scrollToItem(steps.lastIndex)
        }
    }

    val lastStep = steps.lastOrNull()
    LaunchedEffect(steps.size, lastStep?.content?.length, lastStep?.thinking?.length) {
        if (steps.isNotEmpty() && isNearBottom) {
            listState.animateScrollToItem(steps.lastIndex)
        }
    }

    LaunchedEffect(snackbarMessage) {
        if (!snackbarMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMessage)
            onSnackbarShown()
        }
    }

    val selectedModelLabel = remember(models, selectedModelId, selectedEffort) {
        val modelName = models.firstOrNull { it.id == selectedModelId }?.displayName
            ?: selectedModelId
            ?: "Auto"
        if (selectedEffort != null) {
            "$modelName · ${selectedEffort.label}"
        } else {
            modelName
        }
    }

    val appearance = LocalAppearanceConfig.current
    val hasWallpaper = appearance.hasActiveWallpaper

    Box(modifier = Modifier.fillMaxSize()) {
        WallpaperBackdrop(
            appearance = appearance,
            modifier = Modifier.fillMaxSize(),
        )

        Scaffold(
            containerColor = if (hasWallpaper) Color.Transparent else MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (hasWallpaper) {
                            MaterialTheme.colorScheme.background.copy(alpha = 0.56f)
                        } else {
                            MaterialTheme.colorScheme.background
                        },
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                navigationIcon = {
                    IconButton(onClick = onOpenDrawer) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Menu,
                                contentDescription = "Open Projects Drawer",
                            )
                            if (hasAnyRunning) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(StatusRunning),
                                )
                            }
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = activeConversation?.title?.takeIf { it.isNotBlank() } ?: "New Conversation",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val engineLabel = when (effectiveEngine) {
                            EngineKind.LIVE_AGY2 -> "Live Agy 2.0"
                            EngineKind.ACP -> "Interactive ACP"
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (activeConversation?.runState == RunState.RUNNING) {
                                PulsingDot(color = StatusRunning)
                            }
                            Text(
                                text = "$effectiveProjectName · $engineLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenOverview) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.ViewSidebar,
                                contentDescription = "Overview Sheet",
                            )
                            if (artifactCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                        }
                    }
                    IconButton(onClick = onNewConversation) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "New Chat",
                        )
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(
                    visible = (isTurnActive || awaitingDesktopInput) && !statusStripDismissed,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    LiveStatusStrip(
                        awaitingDesktopInput = awaitingDesktopInput,
                        isCancelling = activeConversation?.runState == RunState.CANCELLING,
                        hostLabel = hostLabel,
                        onDismiss = { statusStripDismissed = true },
                    )
                }

                val canStop = activeConversation?.capabilities?.canCancelTurn
                    ?: (effectiveEngine == EngineKind.ACP)

                PillComposer(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = if (effectiveEngine == EngineKind.LIVE_AGY2) {
                        "Message Antigravity 2.0..."
                    } else {
                        "Message Interactive ACP..."
                    },
                    selectedModelLabel = selectedModelLabel,
                    isTurnActive = isTurnActive,
                    canStop = canStop,
                    enabled = !isSending,
                    slashCommands = DefaultSlashCommands,
                    onSend = onSendPrompt,
                    onStop = onCancelTurn,
                    onAttach = onAttachStub,
                    onMic = onMicStub,
                    onOpenModelPicker = { showModelPicker = true },
                    attachments = attachments,
                    onRemoveAttachment = onRemoveAttachment,
                    isListeningVoice = isListeningVoice,
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (steps.isEmpty()) {
                EmptyChatHero(
                    projects = projects,
                    selectedProjectId = selectedProjectId,
                    selectedProjectName = effectiveProjectName,
                    selectedEngine = effectiveEngine,
                    hostLabel = hostLabel,
                    onSelectProject = onSelectProject,
                    onEngineToggle = onEngineToggle,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(appearance.messageDensity.stepSpacingDp.dp),
                ) {
                    items(
                        items = steps,
                        key = { it.stepIndex },
                        contentType = { it.role.lowercase() },
                    ) { step ->
                        val isStepStreaming = isTurnActive &&
                            step.stepIndex == lastStep?.stepIndex &&
                            step.role.equals("assistant", ignoreCase = true)
                        TranscriptStepItem(
                            step = step,
                            isStreaming = isStepStreaming,
                            onOpenArtifact = onOpenArtifact,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showScrollToBottom,
                    enter = fadeIn() + scaleIn(initialScale = 0.85f),
                    exit = fadeOut() + scaleOut(targetScale = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 14.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            coroutineScope.launch {
                                if (steps.isNotEmpty()) {
                                    listState.animateScrollToItem(steps.lastIndex)
                                }
                            }
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Scroll to bottom",
                        )
                    }
                }
            }
        }
    }
    }

    if (showModelPicker) {
        ModelPickerSheet(
            models = models,
            selectedModelId = selectedModelId,
            effort = selectedEffort,
            onSelectModel = onSelectModel,
            onSelectEffort = onSelectEffort,
            onDismiss = { showModelPicker = false },
        )
    }
}

@Composable
private fun LiveStatusStrip(
    awaitingDesktopInput: Boolean,
    isCancelling: Boolean,
    hostLabel: String,
    onDismiss: () -> Unit,
) {
    val accentColor = if (awaitingDesktopInput) StatusWarning else StatusRunning
    val message = when {
        awaitingDesktopInput -> "Awaiting confirmation on Antigravity Desktop"
        isCancelling -> "Cancelling turn on $hostLabel..."
        else -> "Running on $hostLabel..."
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = 1.dp,
            color = if (awaitingDesktopInput) {
                StatusWarning.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outline
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PulsingDot(color = accentColor)
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss status",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyChatHero(
    projects: List<ProjectItem>,
    selectedProjectId: String?,
    selectedProjectName: String,
    selectedEngine: EngineKind,
    hostLabel: String,
    onSelectProject: (String?) -> Unit,
    onEngineToggle: (EngineKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    var projectMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(34.dp),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Pocket Agy",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Connected to $hostLabel",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(16.dp))

        Box {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { projectMenuExpanded = true },
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = selectedProjectName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDown,
                        contentDescription = "Select Project",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            DropdownMenu(
                expanded = projectMenuExpanded,
                onDismissRequest = { projectMenuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("All Workspaces") },
                    trailingIcon = {
                        if (selectedProjectId == null) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    },
                    onClick = {
                        onSelectProject(null)
                        projectMenuExpanded = false
                    },
                )
                projects.forEach { project ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = project.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = {
                            if (selectedProjectId == project.id) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        },
                        onClick = {
                            onSelectProject(project.id)
                            projectMenuExpanded = false
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            EngineModePill(
                label = "Live Agy 2.0",
                selected = selectedEngine == EngineKind.LIVE_AGY2,
                onClick = { onEngineToggle(EngineKind.LIVE_AGY2) },
            )
            EngineModePill(
                label = "Interactive ACP",
                selected = selectedEngine == EngineKind.ACP,
                isAcp = true,
                onClick = { onEngineToggle(EngineKind.ACP) },
            )
        }
    }
}

@Composable
private fun EngineModePill(
    label: String,
    selected: Boolean,
    isAcp: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (isAcp) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = if (selected) AcpBadgeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PulsingDot(
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "status_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "status_pulse_alpha",
    )
    Box(
        modifier = modifier
            .size(7.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}
