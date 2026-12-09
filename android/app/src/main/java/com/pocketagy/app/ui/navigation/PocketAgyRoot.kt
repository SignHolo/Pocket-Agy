package com.pocketagy.app.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.monitor.AgentMonitorService
import com.pocketagy.app.core.voice.VoiceDictationController
import com.pocketagy.app.core.voice.mergeDictatedText
import com.pocketagy.app.ui.appearance.AppearanceStudioScreen
import com.pocketagy.app.ui.automations.AutomationsScreen
import com.pocketagy.app.ui.chat.ChatScreen
import com.pocketagy.app.ui.chat.acp.AcpElicitationSheet
import com.pocketagy.app.ui.chat.acp.AcpPermissionSheet
import com.pocketagy.app.ui.drawer.ConversationAction
import com.pocketagy.app.ui.drawer.ConversationActionsSheet
import com.pocketagy.app.ui.drawer.DrawerConversationItem
import com.pocketagy.app.ui.drawer.ProjectDrawerContent
import com.pocketagy.app.ui.overview.ArtifactReaderDialog
import com.pocketagy.app.ui.overview.OverviewBottomSheet
import com.pocketagy.app.ui.pairing.PairingScreen
import com.pocketagy.app.ui.plugins.PluginsScreen
import com.pocketagy.app.ui.plugins.PluginsTab
import com.pocketagy.app.ui.settings.SettingsScreen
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketAgyRoot(
    pendingDeepLink: Pair<String, String>?,
    onDeepLinkConsumed: () -> Unit,
    appViewModel: AppViewModel = hiltViewModel(),
    chatViewModel: ChatViewModel = hiltViewModel(),
    pairingViewModel: PairingViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    phase5ViewModel: Phase5ViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val appState by appViewModel.uiState.collectAsStateWithLifecycle()
    val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
    val pairingState by pairingViewModel.uiState.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val settingsConnection by settingsViewModel.connection.collectAsStateWithLifecycle()
    val profileError by settingsViewModel.profileError.collectAsStateWithLifecycle()
    val appearanceMessage by settingsViewModel.appearanceMessage.collectAsStateWithLifecycle()
    val phase5State by phase5ViewModel.uiState.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var currentScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var returnScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var pluginsInitialTab by rememberSaveable { mutableStateOf(PluginsTab.INSTALLED) }
    var showOverviewSheet by remember { mutableStateOf(false) }
    var showDiffDialog by remember { mutableStateOf(false) }
    var showFilesDialog by remember { mutableStateOf(false) }
    var showAttachSheet by remember { mutableStateOf(false) }
    var actionSheetItem by remember { mutableStateOf<DrawerConversationItem?>(null) }

    var isListeningVoice by remember { mutableStateOf(false) }
    var voicePrefix by remember { mutableStateOf("") }

    val voiceController = remember(context) { VoiceDictationController(context.applicationContext) }
    DisposableEffect(voiceController) {
        onDispose { voiceController.destroy() }
    }

    val startVoiceDictation: () -> Unit = {
        voicePrefix = chatState.draft.trimEnd()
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

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            chatViewModel.attachFromUri(context, uri)
        }
    }

    val wallpaperPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            settingsViewModel.importCustomWallpaper(context, uri)
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            chatViewModel.attachFromUri(context, uri)
        }
    }

    val deviceName = remember { Build.MODEL ?: "Android" }
    val hasAnyRunning = remember(appState.conversationsById) {
        appState.conversationsById.values.any { it.runState == RunState.RUNNING }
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

    LaunchedEffect(pairingState.pairedSuccess) {
        if (pairingState.pairedSuccess) {
            pairingViewModel.consumePairedSuccess()
            appViewModel.refreshAll()
            currentScreen = RootScreen.CHAT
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
            currentScreen == RootScreen.PLUGINS,
    ) {
        currentScreen = RootScreen.CHAT
    }

    BackHandler(
        enabled = currentScreen == RootScreen.PAIRING ||
            currentScreen == RootScreen.APPEARANCE,
    ) {
        currentScreen = returnScreen
    }

    BackHandler(enabled = currentScreen == RootScreen.CHAT && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    when (currentScreen) {
        RootScreen.PAIRING -> {
            PairingScreen(
                hostUrl = pairingState.hostUrl,
                pin = pairingState.pin,
                health = pairingState.health,
                isCheckingHealth = pairingState.isCheckingHealth,
                isPairing = pairingState.isPairing,
                errorMessage = pairingState.errorMessage,
                canNavigateBack = appState.isPaired || returnScreen != RootScreen.PAIRING,
                onHostUrlChange = pairingViewModel::updateHostUrl,
                onPinChange = pairingViewModel::updatePin,
                onTestConnection = pairingViewModel::testConnection,
                onPairSubmitted = { pairingViewModel.pair(deviceName) },
                onBack = { currentScreen = returnScreen },
            )
        }

        RootScreen.SETTINGS -> {
            SettingsScreen(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                backgroundMonitorEnabled = settings.backgroundMonitorEnabled,
                hostUrl = settingsConnection.baseUrl,
                hostName = settingsConnection.hostName,
                isPaired = settingsConnection.isPaired,
                activeProfile = settings.activeProfile,
                lanUrl = settings.lanUrl,
                remoteUrl = settings.remoteUrl,
                profileError = profileError,
                onSelectProfile = { profile ->
                    settingsViewModel.selectConnectionProfile(profile) {
                        appViewModel.refreshAll()
                    }
                },
                onSaveRemoteUrl = settingsViewModel::saveRemoteUrl,
                onClearProfileError = settingsViewModel::clearProfileError,
                onThemeModeChange = settingsViewModel::setThemeMode,
                onDynamicColorChange = settingsViewModel::setDynamicColor,
                onOpenAppearanceStudio = {
                    returnScreen = RootScreen.SETTINGS
                    currentScreen = RootScreen.APPEARANCE
                },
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
                onOpenPairing = {
                    returnScreen = RootScreen.SETTINGS
                    currentScreen = RootScreen.PAIRING
                },
                onUnpair = {
                    AgentMonitorService.stop(context)
                    settingsViewModel.unpair()
                    returnScreen = RootScreen.CHAT
                    currentScreen = RootScreen.PAIRING
                },
                onBack = { currentScreen = RootScreen.CHAT },
            )
        }

        RootScreen.APPEARANCE -> {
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
                onBack = { currentScreen = returnScreen },
            )
        }

        RootScreen.AUTOMATIONS -> {
            AutomationsScreen(
                automations = phase5State.automations,
                isLoading = phase5State.isLoadingAutomations,
                togglingId = phase5State.togglingAutomationId,
                errorMessage = phase5State.automationsError,
                onRefresh = phase5ViewModel::loadAutomations,
                onToggle = phase5ViewModel::toggleAutomation,
                onBack = { currentScreen = RootScreen.CHAT },
            )
        }

        RootScreen.PLUGINS -> {
            PluginsScreen(
                initialTab = pluginsInitialTab,
                plugins = phase5State.plugins,
                crowdControlRuns = phase5State.crowdControlRuns,
                isLoading = phase5State.isLoadingPlugins,
                errorMessage = phase5State.pluginsError,
                onRefresh = phase5ViewModel::loadPluginsAndRuns,
                onBack = { currentScreen = RootScreen.CHAT },
            )
        }

        RootScreen.CHAT -> {
            val activeConversation = chatState.activeConversationId?.let { id ->
                appState.conversationsById[id]
            }
            val activeProjectId = activeConversation?.projectId ?: appState.selectedProjectId
            val activeProjectName = remember(appState.projects, activeProjectId) {
                appState.projects.firstOrNull { it.id == activeProjectId }?.name ?: "All Workspaces"
            }
            val nowMillis = remember(drawerState.isOpen, appState.projectGroups) {
                System.currentTimeMillis()
            }

            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ProjectDrawerContent(
                        hostLabel = appState.hostLabel,
                        isConnected = appState.isConnected,
                        groups = appState.projectGroups,
                        activeConversationId = chatState.activeConversationId,
                        quota = appState.quota,
                        nowMillis = nowMillis,
                        onNewConversation = {
                            chatViewModel.startNewConversation()
                            scope.launch { drawerState.close() }
                        },
                        onOpenAutomations = {
                            scope.launch { drawerState.close() }
                            phase5ViewModel.loadAutomations()
                            currentScreen = RootScreen.AUTOMATIONS
                        },
                        onOpenPlugins = {
                            scope.launch { drawerState.close() }
                            pluginsInitialTab = PluginsTab.INSTALLED
                            phase5ViewModel.loadPluginsAndRuns()
                            currentScreen = RootScreen.PLUGINS
                        },
                        onOpenCrowdControl = {
                            scope.launch { drawerState.close() }
                            pluginsInitialTab = PluginsTab.CROWD_CONTROL
                            phase5ViewModel.loadPluginsAndRuns()
                            currentScreen = RootScreen.PLUGINS
                        },
                        onSelectConversation = { item ->
                            chatViewModel.openConversation(item.id)
                            scope.launch { drawerState.close() }
                        },
                        onConversationLongPress = { item ->
                            actionSheetItem = item
                        },
                        onOpenAppearance = {
                            scope.launch { drawerState.close() }
                            returnScreen = RootScreen.CHAT
                            currentScreen = RootScreen.APPEARANCE
                        },
                        onOpenSettings = {
                            scope.launch { drawerState.close() }
                            currentScreen = RootScreen.SETTINGS
                        },
                        onOpenPairing = {
                            scope.launch { drawerState.close() }
                            returnScreen = RootScreen.CHAT
                            currentScreen = RootScreen.PAIRING
                        },
                    )
                },
            ) {
                ChatScreen(
                    activeConversation = activeConversation,
                    projects = appState.projects,
                    selectedProjectId = appState.selectedProjectId,
                    selectedEngine = chatState.selectedEngine,
                    hostLabel = appState.hostLabel,
                    hasAnyRunning = hasAnyRunning,
                    awaitingDesktopInput = chatState.awaitingDesktopInput,
                    steps = chatState.steps,
                    draft = chatState.draft,
                    attachments = chatState.attachments,
                    isListeningVoice = isListeningVoice,
                    isSending = chatState.isSending,
                    artifactCount = chatState.overview?.artifacts?.size ?: 0,
                    models = appState.models,
                    selectedModelId = appState.selectedModelId,
                    selectedEffort = appState.selectedEffort,
                    snackbarMessage = chatState.snackbarMessage,
                    onDraftChange = chatViewModel::updateDraft,
                    onRemoveAttachment = chatViewModel::removeAttachment,
                    onSelectProject = appViewModel::selectProject,
                    onEngineToggle = chatViewModel::setEngine,
                    onSelectModel = appViewModel::selectModel,
                    onSelectEffort = appViewModel::selectEffort,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenOverview = {
                        showOverviewSheet = true
                        chatViewModel.refreshOverview()
                    },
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
                        )
                    },
                    onCancelTurn = chatViewModel::cancelTurn,
                    onAttachStub = { showAttachSheet = true },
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
                    onSnackbarShown = chatViewModel::clearSnackbar,
                )

                if (showAttachSheet) {
                    ModalBottomSheet(
                        onDismissRequest = { showAttachSheet = false },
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
                                onClick = {
                                    showAttachSheet = false
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                            )
                            AttachmentSourceRow(
                                icon = Icons.Rounded.Description,
                                title = "Document or File",
                                subtitle = "Attach code, logs, PDFs, or text files",
                                onClick = {
                                    showAttachSheet = false
                                    documentPickerLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }

                actionSheetItem?.let { item ->
                    ConversationActionsSheet(
                        item = item,
                        onDismiss = { actionSheetItem = null },
                        onAction = { action, renameTitle ->
                            appViewModel.performConversationAction(item, action, renameTitle)
                            if ((action == ConversationAction.DELETE || action == ConversationAction.ARCHIVE) &&
                                item.id == chatState.activeConversationId
                            ) {
                                chatViewModel.startNewConversation()
                            }
                        },
                    )
                }

                if (showOverviewSheet) {
                    OverviewBottomSheet(
                        engine = activeConversation?.engine ?: chatState.selectedEngine,
                        projectName = activeProjectName,
                        hasProject = !activeProjectId.isNullOrBlank(),
                        overview = chatState.overview,
                        isLoading = chatState.isLoadingOverview,
                        onRefresh = chatViewModel::refreshOverview,
                        onOpenDiff = {
                            val pid = activeProjectId ?: return@OverviewBottomSheet
                            showOverviewSheet = false
                            showDiffDialog = true
                            phase5ViewModel.loadProjectDiff(pid)
                        },
                        onOpenFiles = {
                            val pid = activeProjectId ?: return@OverviewBottomSheet
                            showOverviewSheet = false
                            showFilesDialog = true
                            phase5ViewModel.loadProjectFiles(pid, "")
                        },
                        onOpenArtifact = { path ->
                            showOverviewSheet = false
                            chatViewModel.openArtifact(path)
                        },
                        onDismiss = { showOverviewSheet = false },
                    )
                }

                if (showDiffDialog && !activeProjectId.isNullOrBlank()) {
                    ProjectDiffDialog(
                        projectName = activeProjectName,
                        diff = phase5State.diffResponse,
                        isLoading = phase5State.isLoadingDiff,
                        error = phase5State.diffError,
                        onRefresh = { phase5ViewModel.loadProjectDiff(activeProjectId) },
                        onDismiss = {
                            showDiffDialog = false
                            phase5ViewModel.clearDiffState()
                        },
                    )
                }

                if (showFilesDialog && !activeProjectId.isNullOrBlank()) {
                    ProjectFilesDialog(
                        projectName = activeProjectName,
                        currentPath = phase5State.filesPath,
                        entries = phase5State.fileEntries,
                        isLoadingList = phase5State.isLoadingFiles,
                        listError = phase5State.filesError,
                        openedFile = phase5State.openedFile,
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
                        onDismiss = {
                            showFilesDialog = false
                            phase5ViewModel.clearFilesState()
                        },
                    )
                }

                chatState.openedArtifact?.let { artifact ->
                    ArtifactReaderDialog(
                        name = artifact.name,
                        mimeType = artifact.mimeType,
                        textContent = artifact.textContent,
                        isLoading = artifact.isLoading,
                        error = artifact.error,
                        onDismiss = chatViewModel::closeArtifact,
                    )
                }

                chatState.pendingPermission?.let { permissionReq ->
                    AcpPermissionSheet(
                        request = permissionReq,
                        isSubmitting = chatState.isSubmittingInteractive,
                        onDecision = chatViewModel::respondToPermission,
                    )
                }

                chatState.pendingElicitation?.let { elicitReq ->
                    AcpElicitationSheet(
                        request = elicitReq,
                        isSubmitting = chatState.isSubmittingInteractive,
                        onSubmit = chatViewModel::respondToElicitation,
                    )
                }
            }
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
