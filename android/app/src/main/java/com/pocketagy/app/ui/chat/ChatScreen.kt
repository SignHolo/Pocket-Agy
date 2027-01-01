package com.pocketagy.app.ui.chat

import android.graphics.Bitmap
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
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeNestedScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewSidebar
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ContextUsage
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.StepAttachment
import com.pocketagy.app.core.model.StepQuoteInput
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.ui.chat.components.OptimisticUserMessageItem
import com.pocketagy.app.ui.chat.components.ToolActivityGroupCard
import com.pocketagy.app.ui.chat.components.TranscriptStepItem
import com.pocketagy.app.ui.chat.composer.DefaultSlashCommands
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.ModelChoice
import com.pocketagy.app.ui.chat.composer.ModelDisplayFormatter
import com.pocketagy.app.ui.chat.composer.ModelPickerSheet
import com.pocketagy.app.ui.chat.composer.PillComposer
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.components.WallpaperBackdrop
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import com.pocketagy.app.ui.viewmodel.PendingUserMessage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    activeConversation: ConversationSummary?,
    activeConversationId: String?,
    projects: List<ProjectItem>,
    selectedProjectId: String?,
    selectedEngine: EngineKind,
    hostLabel: String,
    isPaired: Boolean,
    socketState: SocketState,
    isOnline: Boolean,
    hasAnyRunning: Boolean,
    activityPhase: ActivityPhase = ActivityPhase.IDLE,
    activeBackgroundTaskCount: Int = 0,
    permissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
    isPermissionModeFromSettings: Boolean = true,
    contextUsage: ContextUsage? = null,
    queuedMessages: List<QueuedMessageItem> = emptyList(),
    draftQuotes: List<StepQuoteInput> = emptyList(),
    awaitingDesktopInput: Boolean,
    isPendingTurn: Boolean,
    steps: List<TranscriptStep>,
    displayItems: List<ChatDisplayItem>? = null,
    hasOlderSteps: Boolean = false,
    isLoadingOlder: Boolean = false,
    streamingStep: TranscriptStep?,
    pendingMessages: List<PendingUserMessage>,
    isLoadingTranscript: Boolean,
    draft: String,
    attachments: List<DraftAttachment> = emptyList(),
    isListeningVoice: Boolean = false,
    isSending: Boolean,
    artifactCount: Int,
    models: List<ModelChoice>,
    isRefreshingModels: Boolean = false,
    selectedModelId: String?,
    selectedEffort: EffortLevel?,
    scrollToOpenKeyboard: Boolean = false,
    snackbarMessage: String?,
    onDraftChange: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit = {},
    onSelectProject: (String?) -> Unit,
    onEngineToggle: (EngineKind) -> Unit,
    onSelectModel: (ModelChoice?) -> Unit,
    onSelectEffort: (EffortLevel?) -> Unit,
    onRefreshModels: (Boolean) -> Unit = {},
    onOpenDrawer: () -> Unit,
    onOpenOverview: () -> Unit,
    onNewConversation: () -> Unit,
    onSendPrompt: () -> Unit,
    onSendDelayed: (Int) -> Unit = {},
    onSendQueuedNow: (String) -> Unit = {},
    onEditQueued: (QueuedMessageItem) -> Unit = {},
    onCancelQueued: (String) -> Unit = {},
    onSelectPermissionMode: (PermissionMode) -> Unit = {},
    onRemoveDraftQuote: (Int) -> Unit = {},
    onQuoteText: (String) -> Unit = {},
    onRollbackStep: (TranscriptStep) -> Unit = {},
    onEditFollowUp: (String) -> Unit = {},
    loadConversationMediaBitmap: suspend (String, String) -> Bitmap? = { _, _ -> null },
    onOpenAttachmentLightbox: (String, StepAttachment) -> Unit = { _, _ -> },
    onOpenLocalImageLightbox: (String, String) -> Unit = { _, _ -> },
    onCancelTurn: () -> Unit,
    onAttachStub: () -> Unit,
    onMicStub: () -> Unit,
    onOpenArtifact: (String) -> Unit,
    onOpenFileLink: (String) -> Unit = {},
    onLoadOlderMessages: () -> Unit = {},
    onRetryPendingMessage: (String) -> Unit = {},
    onEditFailedMessage: (String) -> Unit = {},
    onDismissPendingMessage: (String) -> Unit = {},
    onSnackbarShown: () -> Unit,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val view = LocalView.current

    var showModelPicker by remember { mutableStateOf(false) }

    val effectiveProjectId = activeConversation?.projectId ?: selectedProjectId
    val effectiveProjectName = remember(projects, effectiveProjectId) {
        projects.firstOrNull { it.id == effectiveProjectId }?.name ?: "All Workspaces"
    }
    val effectiveEngine = activeConversation?.engine ?: selectedEngine
    val effectivePhase = when {
        activityPhase != ActivityPhase.IDLE -> activityPhase
        activeConversation?.activityPhase != null -> activeConversation.activityPhase
        activeConversation?.runState == RunState.RUNNING || activeConversation?.runState == RunState.CANCELLING ->
            ActivityPhase.FOREGROUND_BUSY
        else -> ActivityPhase.IDLE
    }
    val effectiveBackgroundTaskCount = maxOf(
        activeBackgroundTaskCount,
        activeConversation?.activeBackgroundTaskCount ?: 0,
    )
    val isForegroundBusy = effectivePhase == ActivityPhase.FOREGROUND_BUSY ||
        streamingStep != null ||
        (effectivePhase != ActivityPhase.BACKGROUND_ONLY && (isPendingTurn || isSending))
    val isTurnActive = isForegroundBusy

    var statusStripDismissed by remember(
        activeConversationId,
        awaitingDesktopInput,
        effectivePhase,
        activeConversation?.runState,
        isPendingTurn,
    ) {
        mutableStateOf(false)
    }

    val resolvedDisplayItems = displayItems
        ?: remember(steps) { TranscriptDisplayNormalizer.buildDisplayItems(steps) }
    val showPendingThinkingIndicator = isTurnActive &&
        streamingStep == null &&
        (resolvedDisplayItems.isNotEmpty() || pendingMessages.isNotEmpty())
    val hasCanvasContent = resolvedDisplayItems.isNotEmpty() ||
        pendingMessages.isNotEmpty() ||
        streamingStep != null

    // Smart auto-follow state machine (ChatGPT/Claude Mobile grade: never fights upward scroll)
    var autoFollowPinned by remember(activeConversationId) { mutableStateOf(true) }

    val isAtBottomEdge by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) {
                true
            } else {
                val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                val viewportEnd = info.viewportEndOffset - info.afterContentPadding
                lastVisible.index >= total - 1 &&
                    (lastVisible.offset + lastVisible.size) <= viewportEnd + 48
            }
        }
    }

    // Re-arm auto-follow only when user naturally scrolls back down to the bottom edge
    LaunchedEffect(isAtBottomEdge, listState.isScrollInProgress) {
        if (isAtBottomEdge && !listState.isScrollInProgress) {
            autoFollowPinned = true
        }
    }

    // Immediate unpin the very first pixel the user drags downward (scrolling UP into history)
    val userScrollDetector = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 4f) {
                    autoFollowPinned = false
                }
                return Offset.Zero
            }
        }
    }

    val showScrollToBottom by remember(hasCanvasContent) {
        derivedStateOf {
            hasCanvasContent && !isAtBottomEdge
        }
    }

    // Snap cleanly to bottom when switching to a different conversation once items appear
    LaunchedEffect(activeConversationId, resolvedDisplayItems.isNotEmpty()) {
        val total = listState.layoutInfo.totalItemsCount
        if (activeConversationId != null && total > 0 && autoFollowPinned) {
            listState.scrollToItem(total - 1, scrollOffset = 100_000)
        }
    }

    // Smoothly bring newly sent optimistic user message into view
    LaunchedEffect(pendingMessages.size) {
        if (pendingMessages.isNotEmpty()) {
            autoFollowPinned = true
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) {
                listState.animateScrollToItem(total - 1)
            }
        }
    }

    // Pixel-level tail pinning while streaming or new steps arrive (no spring-restart stutter)
    val streamingTickKey = (streamingStep?.content?.length ?: 0) +
        (streamingStep?.thinking?.length ?: 0) +
        (streamingStep?.toolCalls?.size ?: 0) * 10_000
    LaunchedEffect(
        resolvedDisplayItems.size,
        streamingTickKey,
        showPendingThinkingIndicator,
        autoFollowPinned,
    ) {
        if (!autoFollowPinned) return@LaunchedEffect
        val info = listState.layoutInfo
        val total = info.totalItemsCount
        if (total <= 0) return@LaunchedEffect
        val lastVisible = info.visibleItemsInfo.lastOrNull()
        if (lastVisible != null && lastVisible.index == total - 1) {
            val viewportEnd = info.viewportEndOffset - info.afterContentPadding
            val overflow = (lastVisible.offset + lastVisible.size) - viewportEnd
            if (overflow > 0) {
                listState.scrollBy(overflow.toFloat())
            }
        } else {
            listState.scrollToItem(total - 1, scrollOffset = 100_000)
        }
    }

    LaunchedEffect(snackbarMessage) {
        if (!snackbarMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMessage)
            onSnackbarShown()
        }
    }

    val selectedModelLabel = remember(models, selectedModelId, selectedEffort) {
        ModelDisplayFormatter.formatComposerModelLabel(
            models = models,
            selectedModelId = selectedModelId,
            selectedEffort = selectedEffort,
        )
    }

    val modelLabelLookup: (String?) -> String? = remember(models) {
        { rawId -> ModelDisplayFormatter.resolveModelDisplayName(rawId, models) }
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
                            MaterialTheme.colorScheme.background.copy(alpha = 0.72f)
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
                                text = activeConversation?.title?.takeIf { it.isNotBlank() }
                                    ?: if (activeConversationId != null) "Conversation" else "New Conversation",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val engineLabel = when (effectiveEngine) {
                                EngineKind.LIVE_AGY2 -> "Live Agy 2.0"
                                EngineKind.ACP -> "Interactive ACP"
                            }
                            val connectionSuffix = when {
                                !isPaired -> " · Not paired"
                                !isOnline -> " · Offline"
                                socketState == SocketState.AUTH_ERROR -> " · Auth error"
                                socketState == SocketState.CONNECTING -> " · Reconnecting…"
                                socketState == SocketState.DISCONNECTED -> " · Offline"
                                else -> ""
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                when {
                                    isTurnActive -> PulsingDot(color = StatusRunning)
                                    !isOnline || socketState == SocketState.DISCONNECTED -> {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)),
                                        )
                                    }
                                    socketState == SocketState.CONNECTING -> PulsingDot(color = StatusWarning)
                                    socketState == SocketState.AUTH_ERROR -> {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(StatusError),
                                        )
                                    }
                                }
                                Text(
                                    text = "$effectiveProjectName · $engineLabel$connectionSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (socketState == SocketState.AUTH_ERROR) {
                                        StatusError
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (activeConversationId != null || hasCanvasContent) {
                            IconButton(onClick = onOpenOverview) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ViewSidebar,
                                        contentDescription = "Overview Sheet",
                                    )
                                    val activeSubagents = activeConversation?.activeSubagentCount ?: 0
                                    if (effectiveBackgroundTaskCount > 0 || activeSubagents > 0) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(top = 1.dp, end = 1.dp),
                                        ) {
                                            PulsingDot(color = StatusBackgroundTask)
                                        }
                                    } else if (artifactCount > 0) {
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
                        }
                    },
                )
            },
            bottomBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val canStop = activeConversation?.capabilities?.canCancelTurn
                        ?: (effectiveEngine == EngineKind.ACP)

                    AnimatedVisibility(
                        visible = (isForegroundBusy || awaitingDesktopInput) && !statusStripDismissed,
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        LiveStatusStrip(
                            awaitingDesktopInput = awaitingDesktopInput,
                            isCancelling = activeConversation?.runState == RunState.CANCELLING,
                            canStop = isForegroundBusy && canStop,
                            hostLabel = hostLabel,
                            onStop = onCancelTurn,
                            onDismiss = { statusStripDismissed = true },
                        )
                    }

                    PillComposer(
                        value = draft,
                        onValueChange = onDraftChange,
                        placeholder = if (effectiveEngine == EngineKind.LIVE_AGY2) {
                            "Message Antigravity 2.0…"
                        } else {
                            "Message Interactive ACP…"
                        },
                        selectedModelLabel = selectedModelLabel,
                        isTurnActive = isForegroundBusy,
                        canStop = canStop,
                        enabled = true,
                        slashCommands = DefaultSlashCommands,
                        onSend = onSendPrompt,
                        onStop = onCancelTurn,
                        onAttach = onAttachStub,
                        onMic = onMicStub,
                        onOpenModelPicker = { showModelPicker = true },
                        attachments = attachments,
                        onRemoveAttachment = onRemoveAttachment,
                        isListeningVoice = isListeningVoice,
                        isAcpEngine = effectiveEngine == EngineKind.ACP,
                        canScheduleDelayed = activeConversationId != null,
                        permissionMode = permissionMode,
                        isPermissionModeFromSettings = isPermissionModeFromSettings,
                        contextUsage = contextUsage ?: activeConversation?.contextUsage,
                        queuedMessages = queuedMessages,
                        draftQuotes = draftQuotes,
                        onSendDelayed = onSendDelayed,
                        onSendQueuedNow = onSendQueuedNow,
                        onEditQueued = onEditQueued,
                        onCancelQueued = onCancelQueued,
                        onSelectPermissionMode = onSelectPermissionMode,
                        onRemoveDraftQuote = onRemoveDraftQuote,
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when {
                    isLoadingTranscript && !hasCanvasContent -> {
                        TranscriptLoadingSkeleton(modifier = Modifier.fillMaxSize())
                    }

                    !hasCanvasContent && activeConversationId == null -> {
                        EmptyChatHero(
                            projects = projects,
                            selectedProjectId = selectedProjectId,
                            selectedProjectName = effectiveProjectName,
                            selectedEngine = effectiveEngine,
                            hostLabel = hostLabel,
                            isPaired = isPaired,
                            socketState = socketState,
                            isOnline = isOnline,
                            onSelectProject = onSelectProject,
                            onEngineToggle = onEngineToggle,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    !hasCanvasContent -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Send a message to continue this session.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (scrollToOpenKeyboard) Modifier.imeNestedScroll() else Modifier)
                                .nestedScroll(userScrollDetector),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(appearance.messageDensity.stepSpacingDp.dp),
                        ) {
                            if (hasOlderSteps) {
                                item(
                                    key = "load_older_messages",
                                    contentType = "load_older",
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TextButton(
                                            onClick = onLoadOlderMessages,
                                            enabled = !isLoadingOlder,
                                        ) {
                                            if (isLoadingOlder) {
                                                CircularProgressIndicator(
                                                    strokeWidth = 1.8.dp,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("Loading earlier messages…")
                                            } else {
                                                Text("Load earlier messages")
                                            }
                                        }
                                    }
                                }
                            }

                            items(
                                items = resolvedDisplayItems,
                                key = { it.stableKey },
                                contentType = { it.contentType },
                            ) { item ->
                                when (item) {
                                    is ChatDisplayItem.SingleStep -> {
                                        val isStepStreaming = isTurnActive &&
                                            streamingStep == null &&
                                            item.step.stepIndex == steps.lastOrNull()?.stepIndex &&
                                            item.step.role.equals("assistant", ignoreCase = true)
                                        TranscriptStepItem(
                                            step = item.step,
                                            conversationId = activeConversationId,
                                            isStreaming = isStepStreaming,
                                            showActionBar = !item.isIntermediateNarration,
                                            modelLabelResolver = modelLabelLookup,
                                            onOpenArtifact = onOpenArtifact,
                                            onOpenFileLink = onOpenFileLink,
                                            onQuoteText = onQuoteText,
                                            onRollbackStep = onRollbackStep,
                                            onEditFollowUp = onEditFollowUp,
                                            loadMediaBitmap = loadConversationMediaBitmap,
                                            onOpenAttachmentLightbox = onOpenAttachmentLightbox,
                                        )
                                    }

                                    is ChatDisplayItem.ToolBatch -> {
                                        ToolActivityGroupCard(
                                            toolCalls = item.toolCalls,
                                            groupKey = item.stableKey,
                                        )
                                    }
                                }
                            }

                            items(
                                items = pendingMessages,
                                key = { "pending_${it.localId}" },
                                contentType = { "pending_user" },
                            ) { pending ->
                                OptimisticUserMessageItem(
                                    message = pending,
                                    onRetry = { onRetryPendingMessage(pending.localId) },
                                    onEdit = { onEditFailedMessage(pending.localId) },
                                    onDismiss = { onDismissPendingMessage(pending.localId) },
                                    onOpenLocalImage = onOpenLocalImageLightbox,
                                )
                            }

                            if (streamingStep != null) {
                                item(
                                    key = "live_streaming_step",
                                    contentType = "streaming_assistant",
                                ) {
                                    TranscriptStepItem(
                                        step = streamingStep,
                                        conversationId = activeConversationId,
                                        isStreaming = true,
                                        modelLabelResolver = modelLabelLookup,
                                        onOpenArtifact = onOpenArtifact,
                                        onOpenFileLink = onOpenFileLink,
                                        onQuoteText = onQuoteText,
                                    )
                                }
                            } else if (showPendingThinkingIndicator) {
                                item(
                                    key = "pending_thinking_indicator",
                                    contentType = "thinking_indicator",
                                ) {
                                    QuietThinkingIndicator()
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = showScrollToBottom,
                            enter = fadeIn() + scaleIn(initialScale = 0.85f),
                            exit = fadeOut() + scaleOut(targetScale = 0.85f),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp),
                        ) {
                            Surface(
                                onClick = {
                                    view.performPocketHaptic(HapticCue.TICK)
                                    autoFollowPinned = true
                                    coroutineScope.launch {
                                        val total = listState.layoutInfo.totalItemsCount
                                        if (total > 0) {
                                            listState.animateScrollToItem(total - 1)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                shadowElevation = 4.dp,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "Scroll to bottom",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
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
            engine = effectiveEngine,
            isRefreshingModels = isRefreshingModels,
            onRefreshModels = onRefreshModels,
            onSelectModel = onSelectModel,
            onSelectEffort = onSelectEffort,
            onDismiss = { showModelPicker = false },
        )
    }
}

@Composable
private fun QuietThinkingIndicator() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PulsingDot(color = MaterialTheme.colorScheme.primary)
        Text(
            text = "Thinking…",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TranscriptLoadingSkeleton(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton_shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeleton_alpha",
    )
    val placeholderColor = MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.End)
                .width(190.dp)
                .height(38.dp)
                .graphicsLayer { this.alpha = alpha }
                .clip(RoundedCornerShape(16.dp))
                .background(placeholderColor),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .height(14.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .clip(RoundedCornerShape(6.dp))
                    .background(placeholderColor),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .height(14.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .clip(RoundedCornerShape(6.dp))
                    .background(placeholderColor),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.58f)
                    .height(14.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .clip(RoundedCornerShape(6.dp))
                    .background(placeholderColor),
            )
        }
    }
}

@Composable
private fun LiveStatusStrip(
    awaitingDesktopInput: Boolean,
    isCancelling: Boolean,
    canStop: Boolean,
    hostLabel: String,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accentColor = if (awaitingDesktopInput) StatusWarning else StatusRunning
    val message = when {
        awaitingDesktopInput -> "Awaiting confirmation on Antigravity Desktop"
        isCancelling -> "Cancelling turn on $hostLabel…"
        else -> "Running on $hostLabel…"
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
                .padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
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
            if (canStop && !isCancelling) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = StatusError.copy(alpha = 0.14f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onStop),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop turn",
                            tint = StatusError,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusError,
                        )
                    }
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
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
    isPaired: Boolean,
    socketState: SocketState,
    isOnline: Boolean,
    onSelectProject: (String?) -> Unit,
    onEngineToggle: (EngineKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    var projectMenuExpanded by remember { mutableStateOf(false) }

    val statusText = when {
        !isPaired -> "Not paired · Open menu to connect host"
        !isOnline -> "Offline · Waiting for network"
        socketState == SocketState.CONNECTED -> "Connected to $hostLabel"
        socketState == SocketState.CONNECTING -> "Connecting to $hostLabel…"
        socketState == SocketState.AUTH_ERROR -> "Authentication failed · Re-pair required"
        else -> "Disconnected from $hostLabel"
    }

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
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (socketState == SocketState.AUTH_ERROR) {
                StatusError
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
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
                        leadingIcon = if (project.pinned || project.starred) {
                            {
                                Icon(
                                    imageVector = if (project.pinned) Icons.Rounded.PushPin else Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = if (project.pinned) MaterialTheme.colorScheme.primary else StatusWarning,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        } else {
                            null
                        },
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
    color: Color,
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
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(color),
    )
}
