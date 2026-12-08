package com.pocketagy.app.ui.navigation

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.ui.chat.ChatScreen
import com.pocketagy.app.ui.drawer.ConversationAction
import com.pocketagy.app.ui.drawer.ConversationActionsSheet
import com.pocketagy.app.ui.drawer.DrawerConversationItem
import com.pocketagy.app.ui.drawer.ProjectDrawerContent
import com.pocketagy.app.ui.overview.ArtifactReaderDialog
import com.pocketagy.app.ui.overview.OverviewBottomSheet
import com.pocketagy.app.ui.pairing.PairingScreen
import com.pocketagy.app.ui.settings.SettingsScreen
import com.pocketagy.app.ui.viewmodel.AppViewModel
import com.pocketagy.app.ui.viewmodel.ChatViewModel
import com.pocketagy.app.ui.viewmodel.PairingViewModel
import com.pocketagy.app.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch

private enum class RootScreen {
    CHAT,
    PAIRING,
    SETTINGS,
}

@Composable
fun PocketAgyRoot(
    pendingDeepLink: Pair<String, String>?,
    onDeepLinkConsumed: () -> Unit,
    appViewModel: AppViewModel = hiltViewModel(),
    chatViewModel: ChatViewModel = hiltViewModel(),
    pairingViewModel: PairingViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val appState by appViewModel.uiState.collectAsStateWithLifecycle()
    val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
    val pairingState by pairingViewModel.uiState.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val settingsConnection by settingsViewModel.connection.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var currentScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var returnScreen by rememberSaveable { mutableStateOf(RootScreen.CHAT) }
    var showOverviewSheet by remember { mutableStateOf(false) }
    var actionSheetItem by remember { mutableStateOf<DrawerConversationItem?>(null) }

    val deviceName = remember { Build.MODEL ?: "Android" }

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

    BackHandler(enabled = currentScreen == RootScreen.SETTINGS) {
        currentScreen = RootScreen.CHAT
    }

    BackHandler(enabled = currentScreen == RootScreen.PAIRING) {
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
                hostUrl = settingsConnection.baseUrl,
                hostName = settingsConnection.hostName,
                isPaired = settingsConnection.isPaired,
                onThemeModeChange = settingsViewModel::setThemeMode,
                onDynamicColorChange = settingsViewModel::setDynamicColor,
                onOpenPairing = {
                    returnScreen = RootScreen.SETTINGS
                    currentScreen = RootScreen.PAIRING
                },
                onUnpair = {
                    settingsViewModel.unpair()
                    returnScreen = RootScreen.CHAT
                    currentScreen = RootScreen.PAIRING
                },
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
            val hasAnyRunning = remember(appState.conversationsById) {
                appState.conversationsById.values.any { it.runState == RunState.RUNNING }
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
                        onSelectConversation = { item ->
                            chatViewModel.openConversation(item.id)
                            scope.launch { drawerState.close() }
                        },
                        onConversationLongPress = { item ->
                            actionSheetItem = item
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
                    isSending = chatState.isSending,
                    artifactCount = chatState.overview?.artifacts?.size ?: 0,
                    models = appState.models,
                    selectedModelId = appState.selectedModelId,
                    selectedEffort = appState.selectedEffort,
                    snackbarMessage = chatState.snackbarMessage,
                    onDraftChange = chatViewModel::updateDraft,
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
                        chatViewModel.sendPrompt(
                            projectId = appState.selectedProjectId,
                            modelId = appState.selectedModelId,
                            effort = appState.selectedEffort,
                        )
                    },
                    onCancelTurn = chatViewModel::cancelTurn,
                    onAttachStub = {
                        chatViewModel.showMessage("File & image attachments are coming in Phase 3.")
                    },
                    onMicStub = {
                        chatViewModel.showMessage("Voice dictation is coming in Phase 3.")
                    },
                    onOpenArtifact = chatViewModel::openArtifact,
                    onSnackbarShown = chatViewModel::clearSnackbar,
                )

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
                        overview = chatState.overview,
                        isLoading = chatState.isLoadingOverview,
                        onRefresh = chatViewModel::refreshOverview,
                        onOpenArtifact = { path ->
                            showOverviewSheet = false
                            chatViewModel.openArtifact(path)
                        },
                        onDismiss = { showOverviewSheet = false },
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
            }
        }
    }
}
