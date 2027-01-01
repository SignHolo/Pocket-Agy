package com.pocketagy.app.ui.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.akagi.AkagiTimerEngine
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.HostProfile
import com.pocketagy.app.core.model.ModelOption
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.storage.AppSettings
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.ModelChoice
import com.pocketagy.app.ui.drawer.ConversationAction
import com.pocketagy.app.ui.drawer.DrawerConversationItem
import com.pocketagy.app.ui.drawer.DrawerOrdering
import com.pocketagy.app.ui.drawer.DrawerProjectGroup
import com.pocketagy.app.ui.drawer.ProjectAction
import com.pocketagy.app.ui.drawer.QuotaUi
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject

@Immutable
data class AppUiState(
    val isHydrated: Boolean = false,
    val isPaired: Boolean = false,
    val activeProfileId: String? = null,
    val hostProfiles: List<HostProfile> = emptyList(),
    val hostUrl: String = ConnectionConfig.DEFAULT_BRIDGE_URL,
    val hostLabel: String = "192.168.1.6:7842",
    val isConnected: Boolean = false,
    val socketState: SocketState = SocketState.DISCONNECTED,
    val isOnline: Boolean = true,
    val projects: List<ProjectItem> = emptyList(),
    val selectedProjectId: String? = null,
    val projectGroups: List<DrawerProjectGroup> = emptyList(),
    val conversationsById: Map<String, ConversationSummary> = emptyMap(),
    val models: List<ModelChoice> = emptyList(),
    val isRefreshingModels: Boolean = false,
    val selectedModelId: String? = null,
    val selectedEffort: EffortLevel? = null,
    val defaultPermissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
    val scrollToOpenKeyboard: Boolean = false,
    val quota: QuotaUi = QuotaUi(null, null),
    val heartbeatRoomId: String? = null,
    val armedTimersCount: Int = 0,
    val interruptedTimersCount: Int = 0,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class AppViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
    private val settingsStore: SettingsStore,
    private val akagiTimerEngine: AkagiTimerEngine,
    private val json: Json,
) : ViewModel() {

    private val _selectedProjectId = MutableStateFlow<String?>(null)
    private val _models = MutableStateFlow<List<ModelChoice>>(emptyList())
    private val _isRefreshingModels = MutableStateFlow(false)
    private val _quota = MutableStateFlow(QuotaUi(null, null))
    private val _isRefreshing = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    private var refreshJob: Job? = null
    private var modelsRefreshJob: Job? = null
    private var conversationsRefreshJob: Job? = null
    private var lastFullRefreshAtMs: Long = 0L
    private var lastModelsRefreshAtMs: Long = 0L
    private var lastConversationsRefreshAtMs: Long = 0L
    private val modelListSerializer = ListSerializer(ModelOption.serializer())

    val isConnectionHydrated: StateFlow<Boolean> = repository.isConnectionHydrated

    /** Isolated quota flow so periodic quota updates only recompose the drawer footer, never ChatScreen. */
    val quotaState: StateFlow<QuotaUi> = _quota.asStateFlow()

    private data class HostBundle(
        val isHydrated: Boolean,
        val isPaired: Boolean,
        val activeProfileId: String?,
        val hostProfiles: List<HostProfile>,
        val hostUrl: String,
        val hostLabel: String,
        val isConnected: Boolean,
        val socketState: SocketState,
        val isOnline: Boolean,
        val settings: AppSettings,
    )

    private data class DomainBundle(
        val projects: List<ProjectItem>,
        val selectedProjectId: String?,
        val projectGroups: List<DrawerProjectGroup>,
        val conversationsById: Map<String, ConversationSummary>,
        val heartbeatRoomId: String?,
        val armedTimersCount: Int,
        val interruptedTimersCount: Int,
    )

    private data class StatusBundle(
        val models: List<ModelChoice>,
        val isRefreshingModels: Boolean,
        val isRefreshing: Boolean,
        val errorMessage: String?,
    )

    private val hostBundleFlow = combine(
        repository.connectionSnapshot,
        repository.socketState,
        repository.isOnline,
        repository.isConnectionHydrated,
        settingsStore.settings,
    ) { snapshot, socketState, isOnline, isHydrated, settings ->
        val config = snapshot.activeConnection
        HostBundle(
            isHydrated = isHydrated,
            isPaired = config.isPaired,
            activeProfileId = snapshot.activeProfileId,
            hostProfiles = snapshot.profiles,
            hostUrl = config.baseUrl,
            hostLabel = formatHostLabel(config),
            isConnected = socketState == SocketState.CONNECTED,
            socketState = socketState,
            isOnline = isOnline,
            settings = settings,
        )
    }

    private val domainBundleFlow = combine(
        repository.projects,
        repository.conversations,
        _selectedProjectId,
        akagiTimerEngine.timers,
        akagiTimerEngine.rooms,
    ) { projects, conversations, selectedProjectId, timers, rooms ->
        val projectIds = projects.map { it.id }.toSet()
        val effectiveSelectedProjectId = selectedProjectId?.takeIf {
            it == UNASSIGNED_PROJECT_ID || it in projectIds
        }
        val activeHeartbeatTimer = timers.firstOrNull {
            it.id == "heartbeat" && (it.status == "pending" || it.status == "interrupted")
        }
        val rawHeartbeatRoomId = activeHeartbeatTimer?.roomId ?: rooms.heartbeatRoomId
        val heartbeatRoomId = rawHeartbeatRoomId?.let { rooms.resolveConversationId(it) }
        val projectGroups = DrawerOrdering.buildSortedProjectGroups(
            projects = projects,
            conversations = conversations,
            heartbeatRoomId = heartbeatRoomId,
        )
        val orderedProjects = DrawerOrdering.sortProjectsForPicker(projects, projectGroups)
        DomainBundle(
            projects = orderedProjects,
            selectedProjectId = effectiveSelectedProjectId,
            projectGroups = projectGroups,
            conversationsById = conversations.associateBy { it.id },
            heartbeatRoomId = heartbeatRoomId,
            armedTimersCount = timers.count { it.status == "pending" },
            interruptedTimersCount = timers.count { it.status == "interrupted" },
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    private val statusBundleFlow = combine(
        _models,
        _isRefreshingModels,
        _isRefreshing,
        _errorMessage,
    ) { models, isRefreshingModels, isRefreshing, errorMessage ->
        StatusBundle(
            models = models,
            isRefreshingModels = isRefreshingModels,
            isRefreshing = isRefreshing,
            errorMessage = errorMessage,
        )
    }

    val uiState: StateFlow<AppUiState> = combine(
        hostBundleFlow,
        domainBundleFlow,
        statusBundleFlow,
    ) { host, domain, status ->
        AppUiState(
            isHydrated = host.isHydrated,
            isPaired = host.isPaired,
            activeProfileId = host.activeProfileId,
            hostProfiles = host.hostProfiles,
            hostUrl = host.hostUrl,
            hostLabel = host.hostLabel,
            isConnected = host.isConnected,
            socketState = host.socketState,
            isOnline = host.isOnline,
            projects = domain.projects,
            selectedProjectId = domain.selectedProjectId,
            projectGroups = domain.projectGroups,
            conversationsById = domain.conversationsById,
            models = status.models,
            isRefreshingModels = status.isRefreshingModels,
            selectedModelId = host.settings.selectedModelId,
            selectedEffort = parseEffortLevel(host.settings.effort),
            defaultPermissionMode = host.settings.defaultPermissionMode,
            scrollToOpenKeyboard = host.settings.scrollToOpenKeyboard,
            heartbeatRoomId = domain.heartbeatRoomId,
            armedTimersCount = domain.armedTimersCount,
            interruptedTimersCount = domain.interruptedTimersCount,
            isRefreshing = status.isRefreshing,
            errorMessage = status.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppUiState(),
    )

    init {
        // Hydrate cached model choices immediately so the Model Picker is instant on cold launch
        viewModelScope.launch {
            val cachedJson = settingsStore.cachedModelsJson.first()
            if (!cachedJson.isNullOrBlank() && _models.value.isEmpty()) {
                runCatching {
                    json.decodeFromString(modelListSerializer, cachedJson)
                }.getOrNull()?.let { cached ->
                    _models.value = cached.map { it.toChoice() }
                }
            }
        }

        viewModelScope.launch {
            var lastHostIdentity: String? = null
            repository.connection.collect { config ->
                val isPaired = config.isPaired
                val identity = if (isPaired) {
                    "${config.activeProfileId.orEmpty()}|${config.baseUrl}|${config.deviceId.orEmpty()}"
                } else {
                    null
                }
                if (identity != null && identity != lastHostIdentity) {
                    val wasSwitching = lastHostIdentity != null
                    lastHostIdentity = identity
                    if (wasSwitching) {
                        refreshJob?.cancel()
                        modelsRefreshJob?.cancel()
                        conversationsRefreshJob?.cancel()
                        _selectedProjectId.value = null
                        _models.value = emptyList()
                        _quota.value = QuotaUi(null, null)
                        _errorMessage.value = null
                    }
                    repository.startSocket()
                    refreshAll(force = true)
                } else if (identity == null && lastHostIdentity != null) {
                    lastHostIdentity = null
                    refreshJob?.cancel()
                    modelsRefreshJob?.cancel()
                    conversationsRefreshJob?.cancel()
                    _selectedProjectId.value = null
                    _models.value = emptyList()
                    _isRefreshingModels.value = false
                    _quota.value = QuotaUi(null, null)
                    _isRefreshing.value = false
                    _errorMessage.value = null
                    settingsStore.setCachedModelsJson(null)
                }
            }
        }

        viewModelScope.launch {
            repository.liveFrames.collect { frame ->
                if (frame is ServerFrame.QuotaUpdated) {
                    _quota.value = mapQuotaSnapshot(frame.quota)
                }
            }
        }

        viewModelScope.launch {
            var previousState: SocketState? = null
            repository.socketState.collect { state ->
                if (state == SocketState.AUTH_ERROR && previousState != SocketState.AUTH_ERROR) {
                    _errorMessage.value = "Bridge authentication failed. Please re-pair this device."
                } else if (
                    state == SocketState.CONNECTED &&
                    (previousState == SocketState.DISCONNECTED || previousState == SocketState.CONNECTING)
                ) {
                    // Refresh workspace state on reconnect after sleep / network switch
                    refreshConversationsIfStale(minIntervalMs = RECONNECT_REFRESH_DEBOUNCE_MS)
                }
                previousState = state
            }
        }
    }

    fun onAppForegrounded() {
        viewModelScope.launch {
            val config = repository.connection.first()
            if (!config.isPaired) return@launch
            val wasAlreadyConnected = repository.socketState.value == SocketState.CONNECTED
            repository.resumeSocketFromBackground()
            refreshConversationsIfStale(minIntervalMs = FOREGROUND_REFRESH_DEBOUNCE_MS)
            // When resuming from a paused socket, AkagiTimerEngine's CONNECTED collector syncs automatically.
            if (wasAlreadyConnected) {
                akagiTimerEngine.syncAndDeliverDueTimers()
            }
        }
    }

    fun onAppBackgrounded(keepSocketForMonitor: Boolean) {
        if (!keepSocketForMonitor) {
            repository.pauseSocketForBackground()
        }
    }

    fun refreshConversationsIfStale(minIntervalMs: Long = DRAWER_REFRESH_DEBOUNCE_MS) {
        val now = System.currentTimeMillis()
        if (now - lastConversationsRefreshAtMs < minIntervalMs) {
            return
        }
        if (conversationsRefreshJob?.isActive == true || refreshJob?.isActive == true) {
            return
        }
        conversationsRefreshJob = viewModelScope.launch {
            val isPaired = repository.connection.first().isPaired
            if (!isPaired) return@launch
            lastConversationsRefreshAtMs = System.currentTimeMillis()
            coroutineScope {
                val convoDeferred = async { repository.refreshConversations() }
                val projDeferred = async { repository.refreshProjects() }
                convoDeferred.await()
                projDeferred.await()
            }
        }
    }

    fun refreshAll(force: Boolean = true) {
        if (refreshJob?.isActive == true) {
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastFullRefreshAtMs < FULL_REFRESH_COOLDOWN_MS) {
            return
        }
        refreshJob = viewModelScope.launch {
            val isPaired = repository.connection.first().isPaired
            if (!isPaired) {
                return@launch
            }
            _isRefreshing.value = true
            _errorMessage.value = null
            try {
                coroutineScope {
                    val projectsDeferred = async { repository.refreshProjects() }
                    val conversationsDeferred = async { repository.refreshConversations() }
                    val modelsDeferred = async { repository.listModels() }
                    val quotaDeferred = async { repository.getQuota() }

                    val projectsResult = projectsDeferred.await()
                    val conversationsResult = conversationsDeferred.await()
                    val modelsResult = modelsDeferred.await()
                    val quotaResult = quotaDeferred.await()

                    val completedAt = System.currentTimeMillis()
                    lastFullRefreshAtMs = completedAt
                    lastConversationsRefreshAtMs = completedAt

                    modelsResult.onSuccess { options ->
                        applyFreshAccountModels(options)
                    }

                    quotaResult.onSuccess { snapshot ->
                        _quota.value = mapQuotaSnapshot(snapshot)
                    }

                    // Treat models/quota failures as non-fatal soft degradation; only surface core sync errors
                    val coreError = projectsResult.exceptionOrNull()
                        ?: conversationsResult.exceptionOrNull()
                    if (coreError != null) {
                        _errorMessage.value = coreError.message ?: "Failed to refresh workspace data."
                    }
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun refreshModels(force: Boolean = true) {
        if (modelsRefreshJob?.isActive == true) {
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastModelsRefreshAtMs < MODELS_REFRESH_COOLDOWN_MS && _models.value.isNotEmpty()) {
            return
        }
        modelsRefreshJob = viewModelScope.launch {
            val isPaired = repository.connection.first().isPaired
            if (!isPaired) return@launch
            _isRefreshingModels.value = true
            try {
                repository.listModels(forceRefresh = force)
                    .onSuccess { options ->
                        lastModelsRefreshAtMs = System.currentTimeMillis()
                        applyFreshAccountModels(options)
                    }
                    .onFailure { err ->
                        if (force) {
                            _errorMessage.value = err.message ?: "Failed to sync models from host."
                        }
                    }
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    fun selectProject(projectId: String?) {
        _selectedProjectId.value = projectId
    }

    fun switchHostProfile(profileId: String, onSwitched: () -> Unit = {}) {
        viewModelScope.launch {
            repository.switchHostProfile(profileId)
                .onSuccess { onSwitched() }
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "Failed to switch host profile."
                }
        }
    }

    fun renameHostProfile(profileId: String, newLabel: String) {
        viewModelScope.launch {
            repository.renameHostProfile(profileId, newLabel)
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "Failed to rename host profile."
                }
        }
    }

    fun removeHostProfile(profileId: String) {
        viewModelScope.launch {
            repository.removeHostProfile(profileId)
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "Failed to remove host profile."
                }
        }
    }

    fun toggleProfileEndpoint(profile: HostProfile, useRemote: Boolean) {
        if (useRemote && profile.remoteUrl.isBlank()) {
            _errorMessage.value = "Set a Remote HTTPS URL in Settings for ${profile.label} first."
            return
        }
        viewModelScope.launch {
            repository.updateProfileEndpoints(
                profileId = profile.id,
                useRemoteEndpoint = useRemote,
            ).onFailure { err ->
                _errorMessage.value = err.message ?: "Failed to switch endpoint."
            }
        }
    }

    fun performProjectAction(
        group: DrawerProjectGroup,
        action: ProjectAction,
    ) {
        if (action == ProjectAction.NEW_CHAT) {
            _selectedProjectId.value = if (group.isVirtual) null else group.projectId
            return
        }
        if (group.isVirtual) {
            return
        }
        viewModelScope.launch {
            val result = when (action) {
                ProjectAction.PIN -> repository.updateProject(group.projectId, pinned = true)
                ProjectAction.UNPIN -> repository.updateProject(group.projectId, pinned = false)
                ProjectAction.STAR -> repository.updateProject(group.projectId, starred = true)
                ProjectAction.UNSTAR -> repository.updateProject(group.projectId, starred = false)
                ProjectAction.NEW_CHAT -> return@launch
            }
            result.onFailure { err ->
                _errorMessage.value = err.message ?: "Project update failed."
            }
        }
    }

    fun performConversationAction(
        item: DrawerConversationItem,
        action: ConversationAction,
        renameTitle: String? = null,
    ) {
        viewModelScope.launch {
            val result: Result<Any> = when (action) {
                ConversationAction.PIN -> repository.updateConversation(
                    conversationId = item.id,
                    pinned = true,
                )

                ConversationAction.UNPIN -> repository.updateConversation(
                    conversationId = item.id,
                    pinned = false,
                )

                ConversationAction.STAR -> repository.updateConversation(
                    conversationId = item.id,
                    starred = true,
                )

                ConversationAction.UNSTAR -> repository.updateConversation(
                    conversationId = item.id,
                    starred = false,
                )

                ConversationAction.RENAME -> {
                    val trimmed = renameTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return@launch
                    repository.updateConversation(
                        conversationId = item.id,
                        title = trimmed,
                    )
                }

                ConversationAction.ARCHIVE -> repository.updateConversation(
                    conversationId = item.id,
                    archived = true,
                )

                ConversationAction.DELETE -> repository.deleteConversation(item.id)
            }

            result.onFailure { err ->
                _errorMessage.value = err.message ?: "Conversation action failed."
            }
        }
    }

    fun selectModel(choice: ModelChoice?) {
        viewModelScope.launch {
            settingsStore.setSelectedModelId(choice?.id)
            // When the account model variant already specifies an effort tier (e.g. High / XHigh),
            // clear the separate ACP effort override so labels and wire payloads stay unambiguous.
            if (choice?.resolvedEffort != null) {
                settingsStore.setEffort(null)
            }
        }
    }

    fun selectEffort(effort: EffortLevel?) {
        viewModelScope.launch {
            settingsStore.setEffort(effort?.wireValue)
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout().onFailure { err ->
                _errorMessage.value = err.message ?: "Failed to unpair device."
            }
        }
    }

    private suspend fun applyFreshAccountModels(options: List<ModelOption>) {
        val choices = options.map { it.toChoice() }
        _models.value = choices
        runCatching {
            settingsStore.setCachedModelsJson(
                json.encodeToString(modelListSerializer, options),
            )
        }
        // Keep persisted selection strictly synced with live Agy account availability
        val currentSelectedId = settingsStore.currentSettingsOrNull()?.selectedModelId
            ?: settingsStore.settings.first().selectedModelId
        if (!currentSelectedId.isNullOrBlank() && choices.isNotEmpty()) {
            val stillAvailable = choices.any { it.id.equals(currentSelectedId, ignoreCase = true) }
            if (!stillAvailable) {
                settingsStore.setSelectedModelId(null)
            }
        }
    }

    private fun ModelOption.toChoice(): ModelChoice = ModelChoice(
        id = id,
        displayName = displayName,
        family = family,
        effort = effort,
        provider = provider,
        availableOnLiveAgy2 = availableOnLiveAgy2,
        availableOnAcp = availableOnAcp,
    )

    private fun mapQuotaSnapshot(snapshot: QuotaSnapshot): QuotaUi {
        val buckets = snapshot.groups.flatMap { it.buckets }
        val fiveHourBucket = buckets.firstOrNull { bucket ->
            bucket.window.equals("5h", ignoreCase = true) ||
                bucket.id.contains("5h", ignoreCase = true) ||
                bucket.name.contains("5h", ignoreCase = true)
        }
        val weeklyBucket = buckets.firstOrNull { bucket ->
            bucket.window.equals("weekly", ignoreCase = true) ||
                bucket.window.contains("week", ignoreCase = true) ||
                bucket.id.contains("week", ignoreCase = true) ||
                bucket.name.contains("week", ignoreCase = true)
        }

        return QuotaUi(
            fiveHourRemaining = fiveHourBucket?.remainingFraction?.toFloat()?.coerceIn(0f, 1f),
            weeklyRemaining = weeklyBucket?.remainingFraction?.toFloat()?.coerceIn(0f, 1f),
            fiveHourResetTime = fiveHourBucket?.resetTime,
            weeklyResetTime = weeklyBucket?.resetTime,
            groups = snapshot.groups,
        )
    }

    private fun parseEffortLevel(raw: String?): EffortLevel? {
        if (raw.isNullOrBlank()) return null
        return EffortLevel.entries.firstOrNull { level ->
            level.wireValue.equals(raw, ignoreCase = true) ||
                level.name.equals(raw, ignoreCase = true)
        }
    }

    private fun formatHostLabel(config: ConnectionConfig): String {
        val label = config.profileLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (label != null) {
            return label
        }
        val named = config.hostName?.trim()?.takeIf { it.isNotEmpty() }
        if (named != null) {
            return named
        }
        return config.baseUrl
            .trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')
            .ifBlank { "192.168.1.6:7842" }
    }

    companion object {
        const val UNASSIGNED_PROJECT_ID = DrawerOrdering.UNASSIGNED_PROJECT_ID
        private const val DRAWER_REFRESH_DEBOUNCE_MS = 10_000L
        private const val FOREGROUND_REFRESH_DEBOUNCE_MS = 5_000L
        private const val RECONNECT_REFRESH_DEBOUNCE_MS = 3_000L
        private const val FULL_REFRESH_COOLDOWN_MS = 8_000L
        private const val MODELS_REFRESH_COOLDOWN_MS = 15_000L
    }
}
