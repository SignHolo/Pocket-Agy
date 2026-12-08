package com.pocketagy.app.ui.navigation

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.chat.ChatScreen
import com.pocketagy.app.ui.drawer.ProjectDrawerContent
import com.pocketagy.app.ui.drawer.ProjectGroupUi
import com.pocketagy.app.ui.overview.OverviewBottomSheet
import com.pocketagy.app.ui.pairing.PairingScreen
import com.pocketagy.app.ui.settings.SettingsScreen
import com.pocketagy.app.ui.theme.ThemeMode
import kotlinx.coroutines.launch

private enum class RootScreen {
    CHAT,
    PAIRING,
    SETTINGS,
}

@Composable
fun PocketAgyRoot(
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var currentScreen by remember { mutableStateOf(RootScreen.CHAT) }
    var showOverviewSheet by remember { mutableStateOf(false) }
    var hostUrl by remember { mutableStateOf(ConnectionConfig.DEFAULT_BRIDGE_URL) }
    var selectedEngine by remember { mutableStateOf(EngineKind.LIVE_AGY2) }

    val sampleProjects = remember {
        listOf(
            ProjectGroupUi(
                project = ProjectItem(id = "pocket-agy", name = "Pocket Agy"),
                conversations = listOf(
                    ConversationSummary(
                        id = "preview-live",
                        engine = EngineKind.LIVE_AGY2,
                        projectId = "pocket-agy",
                        title = "Welcome to Pocket Agy",
                        runState = RunState.IDLE,
                        updatedAt = "2026-12-08T15:36:01Z",
                    ),
                ),
            ),
        )
    }

    var activeConversation by remember { mutableStateOf<ConversationSummary?>(null) }
    var localSteps by remember { mutableStateOf<List<TranscriptStep>>(emptyList()) }

    when (currentScreen) {
        RootScreen.PAIRING -> {
            PairingScreen(
                initialHostUrl = hostUrl,
                onBack = { currentScreen = RootScreen.CHAT },
                onPairSubmitted = { updatedHost, _ ->
                    hostUrl = updatedHost
                    currentScreen = RootScreen.CHAT
                },
            )
        }

        RootScreen.SETTINGS -> {
            SettingsScreen(
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                hostUrl = hostUrl,
                onThemeModeChange = onThemeModeChange,
                onDynamicColorChange = onDynamicColorChange,
                onOpenPairing = { currentScreen = RootScreen.PAIRING },
                onBack = { currentScreen = RootScreen.CHAT },
            )
        }

        RootScreen.CHAT -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ProjectDrawerContent(
                        hostLabel = hostUrl.removePrefix("http://").removePrefix("https://"),
                        isConnected = false,
                        projectGroups = sampleProjects,
                        activeConversationId = activeConversation?.id,
                        quotaFiveHourRemaining = 0.77f,
                        quotaWeeklyRemaining = 0.66f,
                        onNewConversation = {
                            activeConversation = null
                            localSteps = emptyList()
                            scope.launch { drawerState.close() }
                        },
                        onSelectConversation = { selected ->
                            activeConversation = selected
                            scope.launch { drawerState.close() }
                        },
                        onOpenSettings = {
                            scope.launch { drawerState.close() }
                            currentScreen = RootScreen.SETTINGS
                        },
                        onOpenPairing = {
                            scope.launch { drawerState.close() }
                            currentScreen = RootScreen.PAIRING
                        },
                    )
                },
            ) {
                ChatScreen(
                    activeConversation = activeConversation,
                    selectedProjectName = "Pocket Agy",
                    selectedEngine = selectedEngine,
                    steps = localSteps,
                    onEngineToggle = { selectedEngine = it },
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenOverview = { showOverviewSheet = true },
                    onNewConversation = {
                        activeConversation = null
                        localSteps = emptyList()
                    },
                    onSendPrompt = { text ->
                        val nextIdx = localSteps.size
                        localSteps = localSteps + TranscriptStep(
                            stepIndex = nextIdx,
                            role = "user",
                            type = "USER_INPUT",
                            status = "DONE",
                            createdAt = "2026-12-08T15:36:01Z",
                            content = text,
                        )
                    },
                )

                if (showOverviewSheet) {
                    OverviewBottomSheet(
                        engine = activeConversation?.engine ?: selectedEngine,
                        projectName = "Pocket Agy",
                        artifacts = emptyList(),
                        modifiedFiles = emptyList(),
                        onDismiss = { showOverviewSheet = false },
                    )
                }
            }
        }
    }
}
