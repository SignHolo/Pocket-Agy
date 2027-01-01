package com.pocketagy.app.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.model.WorkspaceFileEntry
import com.pocketagy.app.core.monitor.AgentMonitorService
import com.pocketagy.app.core.voice.VoiceDictationController
import com.pocketagy.app.core.voice.mergeDictatedText
import com.pocketagy.app.ui.appearance.AppearanceStudioScreen
import com.pocketagy.app.ui.automations.AutomationsScreen
import com.pocketagy.app.ui.chat.ChatScreen
import com.pocketagy.app.ui.chat.acp.AcpElicitationSheet
import com.pocketagy.app.ui.chat.acp.AcpPermissionSheet
import com.pocketagy.app.ui.components.ImageLightboxDialog
import com.pocketagy.app.ui.drawer.ConversationAction
import com.pocketagy.app.ui.drawer.ConversationActionsSheet
import com.pocketagy.app.ui.drawer.DrawerConversationItem
import com.pocketagy.app.ui.drawer.DrawerProjectGroup
import com.pocketagy.app.ui.drawer.HostProfileSwitcherSheet
import com.pocketagy.app.ui.drawer.ProjectAction
import com.pocketagy.app.ui.drawer.ProjectActionsSheet
import com.pocketagy.app.ui.drawer.ProjectDrawerContent
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusWarning
import com.pocketagy.app.ui.overview.ArtifactReaderDialog
import com.pocketagy.app.ui.overview.OverviewBottomSheet
import com.pocketagy.app.ui.overview.SubagentWorkDialog
import com.pocketagy.app.ui.pairing.PairingScreen
import com.pocketagy.app.ui.plugins.PluginsScreen
import com.pocketagy.app.ui.plugins.PluginsTab
import com.pocketagy.app.ui.settings.SettingsScreen
import com.pocketagy.app.ui.timers.AkagiTimersScreen
import com.pocketagy.app.ui.viewmodel.AkagiTimersViewModel
import com.pocketagy.app.ui.viewmodel.AppUiState
import com.pocketagy.app.ui.viewmodel.AppViewModel
import com.pocketagy.app.ui.viewmodel.ChatViewModel
import com.pocketagy.app.ui.viewmodel.PairingViewModel
import com.pocketagy.app.ui.viewmodel.Phase5ViewModel
import com.pocketagy.app.ui.viewmodel.SettingsViewModel
import com.pocketagy.app.ui.workspace.ProjectDiffDialog
import com.pocketagy.app.ui.workspace.ProjectFilesDialog
import kotlinx.coroutines.launch

private enum class RootScreen {
    CHAT,
    PAIRING,
    SETTINGS,
    APPEARANCE,
    AUTOMATIONS,
    PLUGINS,
    AKAGI_TIMERS,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketAgyRoot(
    pendingDeepLink: Pair<String, String>?,
    onDeepLinkConsumed: () -> Unit,
    pendingConversationId: String? = null,
    onConversationDeepLinkConsumed: () -> Unit = {},
    pendingOpenTimers: Boolean = false,
    onOpenTimersConsumed: () -> Unit = {},
    appViewModel: AppViewModel = hiltViewModel(),
    chatViewModel: ChatViewModel = hiltViewModel(),
    pairingViewModel: PairingViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    phase5ViewModel: Phase5ViewModel = hiltViewModel(),
    akagiTimersViewModel: AkagiTimersViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appState by appViewModel.uiState.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()

    var currentScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var returnScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var pluginsInitialTab by rememberSaveable { mutableStateOf(PluginsTab.INSTALLED) }
    var hasEvaluatedInitialRoute by rememberSaveable { mutableStateOf(false) }
    var showHostSwitcherSheet by remember { mutableStateOf(false) }

    val deviceName = remember { Build.MODEL ?: "Android" }
    val chatHasActiveWork by chatViewModel.hasActiveSessionWork.collectAsStateWithLifecycle()
    val hasAnyRunning = remember(appState.conversationsById, chatHasActiveWork) {
        chatHasActiveWork || appState.conversationsById.values.any {
            it.runState == RunState.RUNNING ||
                it.runState == RunState.CANCELLING ||
                it.activityPhase == ActivityPhase.BACKGROUND_ONLY ||
                it.activeBackgroundTaskCount > 0
        }
    }

    // Lifecycle foreground sync & battery-safe background WebSocket pause
    DisposableEffect(lifecycleOwner, settings.backgroundMonitorEnabled, hasAnyRunning) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    appViewModel.onAppForegrounded()
                    chatViewModel.refreshActiveTranscriptIfOpen()
                }
                Lifecycle.Event.ON_STOP -> {
                    val keepSocket = settings.backgroundMonitorEnabled && hasAnyRunning
                    appViewModel.onAppBackgrounded(keepSocketForMonitor = keepSocket)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Route straight to Pairing on first launch when unpaired (no empty chat flash)
    LaunchedEffect(appState.isHydrated, appState.isPaired) {
        if (appState.isHydrated && !hasEvaluatedInitialRoute) {
            hasEvaluatedInitialRoute = true
            if (!appState.isPaired && pendingDeepLink == null) {
                returnScreen = RootScreen.CHAT
                currentScreen = RootScreen.PAIRING
            }
        }
    }

    LaunchedEffect(settings.backgroundMonitorEnabled, hasAnyRunning, appState.isPaired) {
        if (settings.backgroundMonitorEnabled && appState.isPaired && hasAnyRunning) {
            AgentMonitorService.startIfNeeded(context)
        } else if (!settings.backgroundMonitorEnabled || !appState.isPaired) {
            AgentMonitorService.stop(context)
        }
    }

    LaunchedEffect(pendingDeepLink) {
        if (pendingDeepLink != null) {
            val (host, pin) = pendingDeepLink
            returnScreen = RootScreen.CHAT
            currentScreen = RootScreen.PAIRING
            pairingViewModel.applyDeepLink(
                host = host,
                pin = pin,
                deviceName = deviceName,
            )
            onDeepLinkConsumed()
        }
    }

    LaunchedEffect(pendingConversationId, appState.isPaired) {
        if (!pendingConversationId.isNullOrBlank() && appState.isPaired) {
            currentScreen = RootScreen.CHAT
            chatViewModel.openConversation(pendingConversationId)
            onConversationDeepLinkConsumed()
        }
    }

    LaunchedEffect(pendingOpenTimers, appState.isPaired) {
        if (pendingOpenTimers && appState.isPaired) {
            akagiTimersViewModel.refresh()
            currentScreen = RootScreen.AKAGI_TIMERS
            onOpenTimersConsumed()
        }
    }

    LaunchedEffect(appState.errorMessage) {
        val message = appState.errorMessage
        if (!message.isNullOrBlank()) {
            chatViewModel.showMessage(message)
            appViewModel.clearError()
        }
    }

    BackHandler(
        enabled = currentScreen == RootScreen.SETTINGS ||
            currentScreen == RootScreen.AUTOMATIONS ||
            currentScreen == RootScreen.PLUGINS ||
            currentScreen == RootScreen.AKAGI_TIMERS,
    ) {
        currentScreen = RootScreen.CHAT
    }

    BackHandler(
        enabled = currentScreen == RootScreen.PAIRING ||
            currentScreen == RootScreen.APPEARANCE,
    ) {
        currentScreen = returnScreen
    }

    // Keep ChatBranch mounted underneath secondary screens so LazyListState & drawer state stay 100% intact
    Box(modifier = Modifier.fillMaxSize()) {
        ChatWorkspaceHost(
            appState = appState,
            hasAnyRunning = hasAnyRunning,
            isForegroundScreen = currentScreen == RootScreen.CHAT,
            appViewModel = appViewModel,
            chatViewModel = chatViewModel,
            phase5ViewModel = phase5ViewModel,
            onNavigateToAutomations = {
                phase5ViewModel.loadAutomations()
                currentScreen = RootScreen.AUTOMATIONS
            },
            onNavigateToTimers = {
                akagiTimersViewModel.refresh()
                currentScreen = RootScreen.AKAGI_TIMERS
            },
            onNavigateToPlugins = { tab ->
                pluginsInitialTab = tab
                phase5ViewModel.loadPluginsAndRuns()
                currentScreen = RootScreen.PLUGINS
            },
            onNavigateToAppearance = {
                returnScreen = RootScreen.CHAT
                currentScreen = RootScreen.APPEARANCE
            },
            onNavigateToSettings = {
                currentScreen = RootScreen.SETTINGS
            },
            onNavigateToPairing = {
                returnScreen = RootScreen.CHAT
                currentScreen = RootScreen.PAIRING
            },
            onOpenHostSwitcher = {
                showHostSwitcherSheet = true
            },
        )

        // Secondary screens animate crisply over the preserved Chat canvas
        AnimatedVisibility(
            visible = currentScreen == RootScreen.PAIRING,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                PairingRoute(
                    pairingViewModel = pairingViewModel,
                    appViewModel = appViewModel,
                    deviceName = deviceName,
                    savedProfileCount = appState.hostProfiles.size,
                    canNavigateBack = appState.isPaired || returnScreen != RootScreen.PAIRING,
                    onPaired = { currentScreen = RootScreen.CHAT },
                    onBack = { currentScreen = returnScreen },
                )
            }
        }

        AnimatedVisibility(
            visible = currentScreen == RootScreen.SETTINGS,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                SettingsRoute(
                    settingsViewModel = settingsViewModel,
                    appViewModel = appViewModel,
                    chatViewModel = chatViewModel,
                    onOpenAppearanceStudio = {
                        returnScreen = RootScreen.SETTINGS
                        currentScreen = RootScreen.APPEARANCE
                    },
                    onOpenHostSwitcher = {
                        showHostSwitcherSheet = true
                    },
                    onOpenPairing = {
                        pairingViewModel.prepareForNewHost()
                        returnScreen = RootScreen.SETTINGS
                        currentScreen = RootScreen.PAIRING
                    },
                    onUnpaired = {
                        returnScreen = RootScreen.CHAT
                        currentScreen = RootScreen.PAIRING
                    },
                    onBack = { currentScreen = RootScreen.CHAT },
                )
            }
        }

        AnimatedVisibility(
            visible = currentScreen == RootScreen.APPEARANCE,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                AppearanceRoute(
                    settingsViewModel = settingsViewModel,
                    onBack = { currentScreen = returnScreen },
                )
            }
        }

        AnimatedVisibility(
            visible = currentScreen == RootScreen.AUTOMATIONS,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                AutomationsRoute(
                    phase5ViewModel = phase5ViewModel,
                    onBack = { currentScreen = RootScreen.CHAT },
                )
            }
        }

        AnimatedVisibility(
            visible = currentScreen == RootScreen.PLUGINS,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                PluginsRoute(
                    initialTab = pluginsInitialTab,
                    phase5ViewModel = phase5ViewModel,
                    onBack = { currentScreen = RootScreen.CHAT },
                )
            }
        }

        AnimatedVisibility(
            visible = currentScreen == RootScreen.AKAGI_TIMERS,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 6 },
        ) {
            Surface(modifier = Modifier.fillMaxSize()) {
                AkagiTimersRoute(
                    akagiTimersViewModel = akagiTimersViewModel,
                    onOpenRoom = { roomId ->
                        chatViewModel.openConversation(roomId)
                        currentScreen = RootScreen.CHAT
                    },
                    onBack = { currentScreen = RootScreen.CHAT },
                )
            }
        }

        if (showHostSwitcherSheet) {
            HostProfileSwitcherSheet(
                profiles = appState.hostProfiles,
                activeProfileId = appState.activeProfileId,
                activeSocketState = appState.socketState,
                onSelectProfile = { profileId ->
                    appViewModel.switchHostProfile(profileId) {
                        currentScreen = RootScreen.CHAT
                    }
                },
                onToggleEndpoint = appViewModel::toggleProfileEndpoint,
                onRenameProfile = appViewModel::renameHostProfile,
                onRemoveProfile = appViewModel::removeHostProfile,
                onPairAnotherHost = {
                    pairingViewModel.prepareForNewHost()
                    returnScreen = currentScreen
                    currentScreen = RootScreen.PAIRING
                },
                onDismiss = { showHostSwitcherSheet = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatWorkspaceHost(
    appState: AppUiState,
    hasAnyRunning: Boolean,
    isForegroundScreen: Boolean,
    appViewModel: AppViewModel,
    chatViewModel: ChatViewModel,
    phase5ViewModel: Phase5ViewModel,
    onNavigateToAutomations: () -> Unit,
    onNavigateToTimers: () -> Unit,
    onNavigateToPlugins: (PluginsTab) -> Unit,
    onNavigateToAppearance: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToPairing: () -> Unit,
    onOpenHostSwitcher: () -> Unit,
) {
    val context = LocalContext.current
    val chromeState by chatViewModel.chromeState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var showOverviewSheet by remember { mutableStateOf(false) }
    var showDiffDialog by remember { mutableStateOf(false) }
    var initialDiffFilePath by remember { mutableStateOf<String?>(null) }
    var showFilesDialog by remember { mutableStateOf(false) }
    var showAttachSheet by remember { mutableStateOf(false) }
    var actionSheetItem by remember { mutableStateOf<DrawerConversationItem?>(null) }
    var projectActionSheetGroup by remember { mutableStateOf<DrawerProjectGroup?>(null) }
    var quoteSourceText by remember { mutableStateOf<String?>(null) }
    var rollbackConfirmStep by remember { mutableStateOf<TranscriptStep?>(null) }

    // Always-mounted ActivityResult launchers survive picker dismissal & config changes
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            chatViewModel.attachFromUri(context, uri)
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            chatViewModel.attachFromUri(context, uri)
        }
    }

    // Quietly refresh sidebar whenever the user opens the drawer
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            appViewModel.refreshConversationsIfStale()
        }
    }

    BackHandler(enabled = isForegroundScreen && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    val activeConversation = chromeState.activeConversationId?.let { id ->
        appState.conversationsById[id]
    }
    val activeProjectId = activeConversation?.projectId ?: appState.selectedProjectId
    val activeProject = remember(appState.projects, activeProjectId) {
        appState.projects.firstOrNull { it.id == activeProjectId }
    }
    val activeProjectName = activeProject?.name ?: "All Workspaces"

    val latestActiveProject by rememberUpdatedState(activeProject)
    val latestProjects by rememberUpdatedState(appState.projects)
    val openFileCitation: (String) -> Unit = remember(chatViewModel, phase5ViewModel) {
        { rawUri ->
            val decodedPath = extractDecodedFilePath(rawUri)
            if (decodedPath != null) {
                val normalized = decodedPath.replace('\\', '/')
                if (normalized.contains("/brain/", ignoreCase = true) || normalized.startsWith("brain/", ignoreCase = true)) {
                    val artifactName = normalized.substringAfterLast('/')
                    if (artifactName.isNotBlank()) {
                        chatViewModel.openArtifact(artifactName)
                    }
                } else {
                    val resolved = resolveProjectAndRelativePath(
                        absoluteOrRelativePath = normalized,
                        activeProject = latestActiveProject,
                        allProjects = latestProjects,
                    )
                    if (resolved != null) {
                        val ext = resolved.second.substringAfterLast('.', "").lowercase()
                        if (ext in WorkspaceFileEntry.IMAGE_EXTENSIONS) {
                            chatViewModel.openProjectImageLightbox(resolved.first, resolved.second)
                        } else {
                            showFilesDialog = true
                            phase5ViewModel.openProjectFile(resolved.first, resolved.second)
                        }
                    } else {
                        chatViewModel.showMessage("Cannot open file outside the current workspace.")
                    }
                }
            }
        }
    }

    val drawerClosedThresholdPx = with(LocalDensity.current) { -316.dp.toPx() + 2f }
    val isDrawerVisible by remember(drawerState, drawerClosedThresholdPx) {
        derivedStateOf {
            drawerState.isOpen ||
                drawerState.targetValue == DrawerValue.Open ||
                drawerState.isAnimationRunning ||
                (!drawerState.currentOffset.isNaN() && drawerState.currentOffset > drawerClosedThresholdPx)
        }
    }

    val nowMillis = remember(isDrawerVisible, appState.projectGroups) {
        System.currentTimeMillis()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = isForegroundScreen,
        drawerContent = {
            val quota by appViewModel.quotaState.collectAsStateWithLifecycle()
            ProjectDrawerContent(
                hostLabel = appState.hostLabel,
                isConnected = appState.isConnected,
                socketState = appState.socketState,
                isDrawerOpen = isDrawerVisible,
                isRefreshing = appState.isRefreshing,
                onRefresh = { appViewModel.refreshAll(force = true) },
                groups = appState.projectGroups,
                activeConversationId = chromeState.activeConversationId,
                quota = quota,
                nowMillis = nowMillis,
                onNewConversation = {
                    chatViewModel.startNewConversation()
                    scope.launch { drawerState.close() }
                },
                onOpenAutomations = {
                    scope.launch { drawerState.close() }
                    onNavigateToAutomations()
                },
                onOpenTimers = {
                    scope.launch { drawerState.close() }
                    onNavigateToTimers()
                },
                armedTimersCount = appState.armedTimersCount,
                interruptedTimersCount = appState.interruptedTimersCount,
                onOpenPlugins = {
                    scope.launch { drawerState.close() }
                    onNavigateToPlugins(PluginsTab.INSTALLED)
                },
                onOpenCrowdControl = {
                    scope.launch { drawerState.close() }
                    onNavigateToPlugins(PluginsTab.CROWD_CONTROL)
                },
                onSelectConversation = { item ->
                    chatViewModel.openConversation(item.id)
                    scope.launch { drawerState.close() }
                },
                onConversationLongPress = { item ->
                    actionSheetItem = item
                },
                onProjectLongPress = { group ->
                    projectActionSheetGroup = group
                },
                onNewConversationInProject = { projectId ->
                    appViewModel.selectProject(projectId)
                    chatViewModel.startNewConversation()
                    scope.launch { drawerState.close() }
                },
                onOpenAppearance = {
                    scope.launch { drawerState.close() }
                    onNavigateToAppearance()
                },
                onOpenSettings = {
                    scope.launch { drawerState.close() }
                    onNavigateToSettings()
                },
                onOpenPairing = {
                    scope.launch { drawerState.close() }
                    onNavigateToPairing()
                },
                onOpenHostSwitcher = {
                    scope.launch { drawerState.close() }
                    onOpenHostSwitcher()
                },
                hostProfileCount = appState.hostProfiles.size,
            )
        },
    ) {
        ChatContentSlot(
            appState = appState,
            activeConversation = activeConversation,
            hasAnyRunning = hasAnyRunning,
            chatViewModel = chatViewModel,
            appViewModel = appViewModel,
            onOpenDrawer = { scope.launch { drawerState.open() } },
            onOpenOverview = {
                showOverviewSheet = true
                chatViewModel.refreshOverview()
            },
            onShowAttachSheet = { showAttachSheet = true },
            onOpenFileLink = openFileCitation,
            onRequestQuote = { text -> quoteSourceText = text },
            onRequestRollback = { step -> rollbackConfirmStep = step },
        )

        if (showAttachSheet) {
            AttachFileModalSheet(
                onPickImage = {
                    showAttachSheet = false
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onPickDocument = {
                    showAttachSheet = false
                    documentPickerLauncher.launch(arrayOf("*/*"))
                },
                onDismiss = { showAttachSheet = false },
            )
        }

        actionSheetItem?.let { item ->
            ConversationActionsSheet(
                item = item,
                onDismiss = { actionSheetItem = null },
                onAction = { action, renameTitle ->
                    appViewModel.performConversationAction(item, action, renameTitle)
                    if ((action == ConversationAction.DELETE || action == ConversationAction.ARCHIVE) &&
                        item.id == chromeState.activeConversationId
                    ) {
                        chatViewModel.startNewConversation()
                    }
                },
            )
        }

        projectActionSheetGroup?.let { group ->
            ProjectActionsSheet(
                group = group,
                nowMillis = nowMillis,
                onDismiss = { projectActionSheetGroup = null },
                onAction = { action ->
                    appViewModel.performProjectAction(group, action)
                    if (action == ProjectAction.NEW_CHAT) {
                        chatViewModel.startNewConversation()
                        scope.launch { drawerState.close() }
                    }
                },
            )
        }

        quoteSourceText?.let { sourceText ->
            QuoteSnippetSheet(
                sourceText = sourceText,
                onConfirmQuote = { snippet ->
                    chatViewModel.addDraftQuote(snippet)
                    quoteSourceText = null
                },
                onDismiss = { quoteSourceText = null },
            )
        }

        rollbackConfirmStep?.let { targetStep ->
            AlertDialog(
                onDismissRequest = { rollbackConfirmStep = null },
                title = { Text("Rollback & Edit Message?") },
                text = {
                    Text(
                        "Rewinds this ACP conversation and tool history back to before this message and puts your prompt back in the composer as unsent.\n\nNote: File changes already written on disk remain inspectable in Review Diff.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val idx = targetStep.stepIndex
                            rollbackConfirmStep = null
                            chatViewModel.rollbackToStep(idx, restoreToComposer = true)
                        },
                    ) {
                        Text("Rollback & Edit", color = StatusWarning)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { rollbackConfirmStep = null }) {
                        Text("Cancel")
                    }
                },
            )
        }

        ChatOverlaysHost(
            activeEngine = activeConversation?.engine ?: chromeState.selectedEngine,
            activeProjectId = activeProjectId,
            activeProjectName = activeProjectName,
            selectedModelId = appState.selectedModelId,
            selectedEffort = appState.selectedEffort,
            defaultPermissionMode = appState.defaultPermissionMode,
            showOverviewSheet = showOverviewSheet,
            showDiffDialog = showDiffDialog,
            initialDiffFilePath = initialDiffFilePath,
            showFilesDialog = showFilesDialog,
            chatViewModel = chatViewModel,
            phase5ViewModel = phase5ViewModel,
            onDismissOverview = { showOverviewSheet = false },
            onOpenDiff = { targetFile ->
                val pid = activeProjectId ?: return@ChatOverlaysHost
                showOverviewSheet = false
                initialDiffFilePath = targetFile
                showDiffDialog = true
                phase5ViewModel.loadProjectDiff(pid)
            },
            onOpenFiles = {
                val pid = activeProjectId ?: return@ChatOverlaysHost
                showOverviewSheet = false
                showFilesDialog = true
                phase5ViewModel.loadProjectFiles(pid, "")
            },
            onDismissDiff = {
                showDiffDialog = false
                initialDiffFilePath = null
                phase5ViewModel.clearDiffState()
            },
            onDismissFiles = {
                showFilesDialog = false
                phase5ViewModel.clearFilesState()
            },
            onOpenFileLink = openFileCitation,
        )
    }
}

@Composable
private fun ChatContentSlot(
    appState: AppUiState,
    activeConversation: com.pocketagy.app.core.model.ConversationSummary?,
    hasAnyRunning: Boolean,
    chatViewModel: ChatViewModel,
    appViewModel: AppViewModel,
    onOpenDrawer: () -> Unit,
    onOpenOverview: () -> Unit,
    onShowAttachSheet: () -> Unit,
    onOpenFileLink: (String) -> Unit,
    onRequestQuote: (String) -> Unit,
    onRequestRollback: (TranscriptStep) -> Unit,
) {
    val context = LocalContext.current
    val chromeState by chatViewModel.chromeState.collectAsStateWithLifecycle()
    val draftState by chatViewModel.draftState.collectAsStateWithLifecycle()
    val transcriptState by chatViewModel.transcriptState.collectAsStateWithLifecycle()
    val streamingStep by chatViewModel.streamingState.collectAsStateWithLifecycle()

    var isListeningVoice by remember { mutableStateOf(false) }
    var voicePrefix by remember { mutableStateOf("") }

    val voiceController = remember(context) { VoiceDictationController(context.applicationContext) }
    DisposableEffect(voiceController) {
        onDispose { voiceController.destroy() }
    }

    val startVoiceDictation: () -> Unit = {
        voicePrefix = draftState.draft.trimEnd()
        voiceController.startListening(
            onPartial = { partial ->
                chatViewModel.updateDraft(mergeDictatedText(voicePrefix, partial))
            },
            onFinal = { finalText ->
                chatViewModel.updateDraft(mergeDictatedText(voicePrefix, finalText))
            },
            onError = { message ->
                chatViewModel.showMessage(message)
            },
            onListeningChanged = { listening ->
                isListeningVoice = listening
            },
        )
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startVoiceDictation()
        } else {
            chatViewModel.showMessage("Microphone permission is required for voice dictation.")
        }
    }

    ChatScreen(
        activeConversation = activeConversation,
        activeConversationId = chromeState.activeConversationId,
        projects = appState.projects,
        selectedProjectId = appState.selectedProjectId,
        selectedEngine = chromeState.selectedEngine,
        hostLabel = appState.hostLabel,
        isPaired = appState.isPaired,
        socketState = appState.socketState,
        isOnline = appState.isOnline,
        hasAnyRunning = hasAnyRunning,
        activityPhase = chromeState.activityPhase,
        activeBackgroundTaskCount = chromeState.activeBackgroundTaskCount,
        permissionMode = chromeState.permissionMode,
        isPermissionModeFromSettings = chromeState.isPermissionModeFromSettings,
        contextUsage = chromeState.contextUsage,
        queuedMessages = chromeState.queuedMessages,
        draftQuotes = draftState.quotes,
        awaitingDesktopInput = chromeState.awaitingDesktopInput,
        isPendingTurn = chromeState.isPendingTurn,
        steps = transcriptState.steps,
        displayItems = transcriptState.displayItems,
        hasOlderSteps = transcriptState.hasOlderSteps,
        isLoadingOlder = transcriptState.isLoadingOlder,
        streamingStep = streamingStep,
        pendingMessages = transcriptState.pendingMessages,
        isLoadingTranscript = transcriptState.isLoading,
        draft = draftState.draft,
        attachments = draftState.attachments,
        isListeningVoice = isListeningVoice,
        isSending = draftState.isSending,
        artifactCount = chromeState.artifactCount,
        models = appState.models,
        isRefreshingModels = appState.isRefreshingModels,
        selectedModelId = appState.selectedModelId,
        selectedEffort = appState.selectedEffort,
        scrollToOpenKeyboard = appState.scrollToOpenKeyboard,
        snackbarMessage = chromeState.snackbarMessage,
        onDraftChange = chatViewModel::updateDraft,
        onRemoveAttachment = chatViewModel::removeAttachment,
        onSelectProject = appViewModel::selectProject,
        onEngineToggle = chatViewModel::setEngine,
        onSelectModel = appViewModel::selectModel,
        onSelectEffort = appViewModel::selectEffort,
        onRefreshModels = appViewModel::refreshModels,
        onOpenDrawer = onOpenDrawer,
        onOpenOverview = onOpenOverview,
        onNewConversation = chatViewModel::startNewConversation,
        onSendPrompt = {
            if (isListeningVoice) {
                voiceController.stopListening()
                isListeningVoice = false
            }
            chatViewModel.sendPrompt(
                projectId = appState.selectedProjectId,
                modelId = appState.selectedModelId,
                effort = appState.selectedEffort,
                defaultPermissionMode = appState.defaultPermissionMode,
            )
        },
        onSendDelayed = { delaySeconds ->
            if (isListeningVoice) {
                voiceController.stopListening()
                isListeningVoice = false
            }
            chatViewModel.sendDelayedPrompt(
                projectId = appState.selectedProjectId,
                modelId = appState.selectedModelId,
                effort = appState.selectedEffort,
                delaySeconds = delaySeconds,
            )
        },
        onSendQueuedNow = chatViewModel::sendQueuedNow,
        onEditQueued = chatViewModel::editQueuedToComposer,
        onCancelQueued = chatViewModel::cancelQueuedItem,
        onSelectPermissionMode = chatViewModel::setPermissionMode,
        onRemoveDraftQuote = chatViewModel::removeDraftQuote,
        onQuoteText = onRequestQuote,
        onRollbackStep = onRequestRollback,
        onEditFollowUp = { text ->
            val merged = if (draftState.draft.isBlank()) text else "${draftState.draft}\n$text"
            chatViewModel.updateDraft(merged)
        },
        loadConversationMediaBitmap = chatViewModel::loadConversationMediaBitmap,
        onOpenAttachmentLightbox = chatViewModel::openAttachmentLightbox,
        onOpenLocalImageLightbox = { uri, fileName ->
            chatViewModel.openLocalImageLightbox(context, uri, fileName)
        },
        onCancelTurn = chatViewModel::cancelTurn,
        onAttachStub = onShowAttachSheet,
        onMicStub = {
            if (isListeningVoice) {
                voiceController.stopListening()
                isListeningVoice = false
            } else {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    startVoiceDictation()
                } else {
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        onOpenArtifact = chatViewModel::openArtifact,
        onOpenFileLink = onOpenFileLink,
        onLoadOlderMessages = chatViewModel::loadOlderMessages,
        onRetryPendingMessage = chatViewModel::retryPendingMessage,
        onEditFailedMessage = chatViewModel::editFailedMessage,
        onDismissPendingMessage = chatViewModel::dismissPendingMessage,
        onSnackbarShown = chatViewModel::clearSnackbar,
    )
}

@Composable
private fun ChatOverlaysHost(
    activeEngine: com.pocketagy.app.core.model.EngineKind,
    activeProjectId: String?,
    activeProjectName: String,
    selectedModelId: String?,
    selectedEffort: com.pocketagy.app.ui.chat.composer.EffortLevel?,
    defaultPermissionMode: com.pocketagy.app.core.model.PermissionMode,
    showOverviewSheet: Boolean,
    showDiffDialog: Boolean,
    initialDiffFilePath: String?,
    showFilesDialog: Boolean,
    chatViewModel: ChatViewModel,
    phase5ViewModel: Phase5ViewModel,
    onDismissOverview: () -> Unit,
    onOpenDiff: (String?) -> Unit,
    onOpenFiles: () -> Unit,
    onDismissDiff: () -> Unit,
    onDismissFiles: () -> Unit,
    onOpenFileLink: (String) -> Unit,
) {
    val overlayState by chatViewModel.overlayState.collectAsStateWithLifecycle()

    if (showOverviewSheet) {
        OverviewBottomSheet(
            engine = activeEngine,
            projectName = activeProjectName,
            hasProject = !activeProjectId.isNullOrBlank(),
            overview = overlayState.overview,
            isLoading = overlayState.isLoadingOverview,
            onRefresh = chatViewModel::refreshOverview,
            onOpenDiff = { onOpenDiff(null) },
            onOpenFiles = onOpenFiles,
            onOpenArtifact = { path ->
                onDismissOverview()
                chatViewModel.openArtifact(path)
            },
            onOpenModifiedFile = { filePath ->
                onOpenDiff(filePath)
            },
            onOpenSubagent = { subagent ->
                chatViewModel.openSubagent(subagent)
            },
            onSummonAkagi = {
                chatViewModel.summonAkagi(
                    projectId = activeProjectId,
                    modelId = selectedModelId,
                    effort = selectedEffort,
                    defaultPermissionMode = defaultPermissionMode,
                )
            },
            onSendQueuedNow = chatViewModel::sendQueuedNow,
            onCancelQueued = chatViewModel::cancelQueuedItem,
            onRecoverTimer = chatViewModel::recoverTimer,
            recoveringTimerId = overlayState.recoveringTimerId,
            onDismiss = onDismissOverview,
        )
    }

    overlayState.openedSubagent?.let { sub ->
        SubagentWorkDialog(
            role = sub.role,
            typeName = sub.typeName,
            status = sub.status,
            detail = sub.detail,
            isLoading = sub.isLoading,
            error = sub.error,
            onRefresh = chatViewModel::refreshOpenedSubagent,
            onDismiss = chatViewModel::closeSubagent,
        )
    }

    if ((showDiffDialog || showFilesDialog) && !activeProjectId.isNullOrBlank()) {
        val phase5State by phase5ViewModel.uiState.collectAsStateWithLifecycle()
        if (showDiffDialog) {
            ProjectDiffDialog(
                projectName = activeProjectName,
                diff = phase5State.diffResponse,
                isLoading = phase5State.isLoadingDiff,
                error = phase5State.diffError,
                initialFilePath = initialDiffFilePath,
                onRefresh = { phase5ViewModel.loadProjectDiff(activeProjectId) },
                onDismiss = onDismissDiff,
            )
        }
        if (showFilesDialog) {
            ProjectFilesDialog(
                projectName = activeProjectName,
                currentPath = phase5State.filesPath,
                entries = phase5State.fileEntries,
                isLoadingList = phase5State.isLoadingFiles,
                listError = phase5State.filesError,
                openedFile = phase5State.openedFile,
                openedImage = phase5State.openedImage,
                isLoadingFile = phase5State.isLoadingFileContent,
                fileError = phase5State.fileContentError,
                onNavigateDir = { dirPath ->
                    phase5ViewModel.loadProjectFiles(activeProjectId, dirPath)
                },
                onOpenFile = { filePath ->
                    phase5ViewModel.openProjectFile(activeProjectId, filePath)
                },
                onCloseFile = phase5ViewModel::closeProjectFile,
                onRefresh = {
                    phase5ViewModel.loadProjectFiles(activeProjectId, phase5State.filesPath)
                },
                onDismiss = onDismissFiles,
            )
        }
    }

    overlayState.openedArtifact?.let { artifact ->
        if (artifact.imageBitmap != null && artifact.textContent == null) {
            ImageLightboxDialog(
                title = artifact.name,
                subtitle = artifact.mimeType,
                mimeType = artifact.mimeType,
                bitmap = artifact.imageBitmap,
                isLoading = artifact.isLoading,
                error = artifact.error,
                onDismiss = chatViewModel::closeArtifact,
            )
        } else {
            ArtifactReaderDialog(
                name = artifact.name,
                mimeType = artifact.mimeType,
                textContent = artifact.textContent,
                imageBitmap = artifact.imageBitmap,
                isLoading = artifact.isLoading,
                error = artifact.error,
                onOpenFileLink = onOpenFileLink,
                onDismiss = chatViewModel::closeArtifact,
            )
        }
    }

    overlayState.lightboxImage?.let { img ->
        ImageLightboxDialog(
            title = img.title,
            subtitle = img.subtitle,
            mimeType = img.mimeType,
            bitmap = img.bitmap,
            rawBytes = img.rawBytes,
            isLoading = img.isLoading,
            error = img.error,
            onDismiss = chatViewModel::closeLightbox,
        )
    }

    overlayState.pendingPermission?.let { permissionReq ->
        AcpPermissionSheet(
            request = permissionReq,
            isSubmitting = overlayState.isSubmittingInteractive,
            queueCount = overlayState.pendingPermissionCount,
            onDecision = chatViewModel::respondToPermission,
        )
    }

    overlayState.pendingElicitation?.let { elicitReq ->
        AcpElicitationSheet(
            request = elicitReq,
            isSubmitting = overlayState.isSubmittingInteractive,
            queueCount = overlayState.pendingElicitationCount,
            onSubmit = chatViewModel::respondToElicitation,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachFileModalSheet(
    onPickImage: () -> Unit,
    onPickDocument: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Attach to Prompt",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            AttachmentSourceRow(
                icon = Icons.Rounded.Image,
                title = "Photo or Image",
                subtitle = "Pick from your gallery (up to 25 MB)",
                onClick = onPickImage,
            )
            AttachmentSourceRow(
                icon = Icons.Rounded.Description,
                title = "Document or File",
                subtitle = "Attach code, logs, PDFs, or text files",
                onClick = onPickDocument,
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PairingRoute(
    pairingViewModel: PairingViewModel,
    appViewModel: AppViewModel,
    deviceName: String,
    savedProfileCount: Int,
    canNavigateBack: Boolean,
    onPaired: () -> Unit,
    onBack: () -> Unit,
) {
    val pairingState by pairingViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(pairingState.pairedSuccess) {
        if (pairingState.pairedSuccess) {
            pairingViewModel.consumePairedSuccess()
            appViewModel.refreshAll(force = true)
            onPaired()
        }
    }

    PairingScreen(
        hostUrl = pairingState.hostUrl,
        profileLabel = pairingState.profileLabel,
        pin = pairingState.pin,
        health = pairingState.health,
        isCheckingHealth = pairingState.isCheckingHealth,
        isPairing = pairingState.isPairing,
        errorMessage = pairingState.errorMessage,
        canNavigateBack = canNavigateBack,
        savedProfileCount = savedProfileCount,
        onHostUrlChange = pairingViewModel::updateHostUrl,
        onProfileLabelChange = pairingViewModel::updateProfileLabel,
        onPinChange = pairingViewModel::updatePin,
        onTestConnection = pairingViewModel::testConnection,
        onPairSubmitted = { pairingViewModel.pair(deviceName) },
        onBack = onBack,
    )
}

@Composable
private fun SettingsRoute(
    settingsViewModel: SettingsViewModel,
    appViewModel: AppViewModel,
    chatViewModel: ChatViewModel,
    onOpenAppearanceStudio: () -> Unit,
    onOpenHostSwitcher: () -> Unit,
    onOpenPairing: () -> Unit,
    onUnpaired: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val settingsConnection by settingsViewModel.connection.collectAsStateWithLifecycle()
    val hostProfiles by settingsViewModel.hostProfiles.collectAsStateWithLifecycle()
    val profileError by settingsViewModel.profileError.collectAsStateWithLifecycle()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            settingsViewModel.setBackgroundMonitorEnabled(true)
        } else {
            settingsViewModel.setBackgroundMonitorEnabled(false)
            chatViewModel.showMessage("Notification permission is required for Active Agent Monitor.")
        }
    }

    SettingsScreen(
        themeMode = settings.themeMode,
        dynamicColor = settings.dynamicColor,
        backgroundMonitorEnabled = settings.backgroundMonitorEnabled,
        scrollToOpenKeyboard = settings.scrollToOpenKeyboard,
        defaultPermissionMode = settings.defaultPermissionMode,
        hostUrl = settingsConnection.baseUrl,
        hostName = settingsConnection.profileLabel ?: settingsConnection.hostName,
        isPaired = settingsConnection.isPaired,
        hostProfiles = hostProfiles,
        activeProfile = settings.activeProfile,
        lanUrl = settings.lanUrl,
        remoteUrl = settings.remoteUrl,
        profileError = profileError,
        onSelectProfile = { profile ->
            settingsViewModel.selectConnectionProfile(profile) {
                appViewModel.refreshAll(force = true)
            }
        },
        onSaveRemoteUrl = settingsViewModel::saveRemoteUrl,
        onClearProfileError = settingsViewModel::clearProfileError,
        onThemeModeChange = settingsViewModel::setThemeMode,
        onDynamicColorChange = settingsViewModel::setDynamicColor,
        onOpenAppearanceStudio = onOpenAppearanceStudio,
        onScrollToOpenKeyboardChange = settingsViewModel::setScrollToOpenKeyboard,
        onDefaultPermissionModeChange = settingsViewModel::setDefaultPermissionMode,
        onOpenHostSwitcher = onOpenHostSwitcher,
        onBackgroundMonitorChange = { enabled ->
            if (!enabled) {
                settingsViewModel.setBackgroundMonitorEnabled(false)
                AgentMonitorService.stop(context)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    settingsViewModel.setBackgroundMonitorEnabled(true)
                } else {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                settingsViewModel.setBackgroundMonitorEnabled(true)
            }
        },
        onOpenPairing = onOpenPairing,
        onUnpair = {
            AgentMonitorService.stop(context)
            settingsViewModel.unpair()
            onUnpaired()
        },
        onBack = onBack,
    )
}

@Composable
private fun AppearanceRoute(
    settingsViewModel: SettingsViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val appearanceMessage by settingsViewModel.appearanceMessage.collectAsStateWithLifecycle()

    val wallpaperPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            settingsViewModel.importCustomWallpaper(context, uri)
        }
    }

    AppearanceStudioScreen(
        themeMode = settings.themeMode,
        dynamicColor = settings.dynamicColor,
        appearance = settings.appearance,
        snackbarMessage = appearanceMessage,
        onThemeModeChange = settingsViewModel::setThemeMode,
        onDynamicColorChange = settingsViewModel::setDynamicColor,
        onUpdateAppearance = settingsViewModel::updateAppearance,
        onPickCustomWallpaper = {
            wallpaperPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onResetAppearance = settingsViewModel::resetAppearance,
        onSnackbarShown = settingsViewModel::clearAppearanceMessage,
        onBack = onBack,
    )
}

@Composable
private fun AutomationsRoute(
    phase5ViewModel: Phase5ViewModel,
    onBack: () -> Unit,
) {
    val phase5State by phase5ViewModel.uiState.collectAsStateWithLifecycle()
    AutomationsScreen(
        automations = phase5State.automations,
        isLoading = phase5State.isLoadingAutomations,
        togglingId = phase5State.togglingAutomationId,
        errorMessage = phase5State.automationsError,
        onRefresh = phase5ViewModel::loadAutomations,
        onToggle = phase5ViewModel::toggleAutomation,
        onBack = onBack,
    )
}

@Composable
private fun PluginsRoute(
    initialTab: PluginsTab,
    phase5ViewModel: Phase5ViewModel,
    onBack: () -> Unit,
) {
    val phase5State by phase5ViewModel.uiState.collectAsStateWithLifecycle()
    PluginsScreen(
        initialTab = initialTab,
        plugins = phase5State.plugins,
        crowdControlRuns = phase5State.crowdControlRuns,
        isLoading = phase5State.isLoadingPlugins,
        errorMessage = phase5State.pluginsError,
        onRefresh = phase5ViewModel::loadPluginsAndRuns,
        onBack = onBack,
    )
}

@Composable
private fun AkagiTimersRoute(
    akagiTimersViewModel: AkagiTimersViewModel,
    onOpenRoom: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state by akagiTimersViewModel.uiState.collectAsStateWithLifecycle()
    AkagiTimersScreen(
        state = state,
        onRefresh = akagiTimersViewModel::refresh,
        onRecoverTimer = akagiTimersViewModel::recoverTimer,
        onOpenRoom = onOpenRoom,
        onMessageShown = akagiTimersViewModel::clearMessage,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuoteSnippetSheet(
    sourceText: String,
    onConfirmQuote: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val paragraphs = remember(sourceText) {
        sourceText
            .split(Regex("\\n{2,}"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(8)
    }
    var snippetDraft by remember(sourceText) {
        mutableStateOf(paragraphs.firstOrNull()?.take(400) ?: sourceText.trim().take(400))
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
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.FormatQuote,
                    contentDescription = null,
                    tint = StatusBackgroundTask,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Quote Excerpt",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (paragraphs.size > 1) {
                Text(
                    text = "Tap a section to quote, or edit below:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    paragraphs.forEach { para ->
                        val selected = snippetDraft.trim() == para
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                StatusBackgroundTask.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) {
                                    StatusBackgroundTask.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { snippetDraft = para },
                        ) {
                            Text(
                                text = para.replace('\n', ' '),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = snippetDraft,
                onValueChange = { snippetDraft = it },
                label = { Text("Quoted text") },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            Button(
                onClick = { onConfirmQuote(snippetDraft.trim()) },
                enabled = snippetDraft.trim().isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text("Add Quote to Composer")
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun AttachmentSourceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun extractDecodedFilePath(rawUri: String): String? {
    val withoutFragment = rawUri.substringBefore('#').trim()
    val parsed = runCatching { Uri.parse(withoutFragment).path }.getOrNull()
    val rawPath = parsed?.takeIf { it.isNotBlank() }
        ?: withoutFragment.removePrefix("file://").let { Uri.decode(it) }
    val cleaned = rawPath.trim()
    if (cleaned.isEmpty()) return null
    // Strip leading slash before Windows drive letters like "/C:/Users/..."
    return if (cleaned.length >= 3 && cleaned[0] == '/' && cleaned[2] == ':') {
        cleaned.substring(1)
    } else {
        cleaned
    }
}

private fun resolveProjectAndRelativePath(
    absoluteOrRelativePath: String,
    activeProject: ProjectItem?,
    allProjects: List<ProjectItem>,
): Pair<String, String>? {
    val normTarget = absoluteOrRelativePath.replace('\\', '/').trimEnd('/')
    val candidates = buildList {
        if (activeProject != null) add(activeProject)
        allProjects.forEach { if (it.id != activeProject?.id) add(it) }
    }
    for (project in candidates) {
        for (folder in project.folders) {
            val normFolder = folder.replace('\\', '/').trimEnd('/')
            if (normFolder.isNotEmpty() && normTarget.startsWith("$normFolder/", ignoreCase = true)) {
                val rel = normTarget.substring(normFolder.length + 1)
                if (rel.isNotBlank()) return project.id to rel
            }
        }
    }
    // Fall back to treating non-absolute paths as relative to the active project
    val looksAbsolute = normTarget.startsWith("/") || (normTarget.length >= 2 && normTarget[1] == ':')
    if (!looksAbsolute && activeProject != null && normTarget.isNotBlank()) {
        return activeProject.id to normTarget
    }
    return null
}
