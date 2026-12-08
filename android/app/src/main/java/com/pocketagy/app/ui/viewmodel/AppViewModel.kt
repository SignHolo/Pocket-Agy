package com.pocketagy.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.ConversationSummary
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
import com.pocketagy.app.ui.drawer.DrawerProjectGroup
import com.pocketagy.app.ui.drawer.QuotaUi
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AppUiState(
    val isPaired: Boolean = false,
    val hostUrl: String = ConnectionConfig.DEFAULT_BRIDGE_URL,
    val hostLabel: String = "192.168.1.6:7842",
    val isConnected: Boolean = false,
    val projects: List<ProjectItem> = emptyList(),
    val selectedProjectId: String? = null,
    val projectGroups: List<DrawerProjectGroup> = emptyList(),
    val conversationsById: Map<String, ConversationSummary> = emptyMap(),
    val models: List<ModelChoice> = emptyList(),
    val selectedModelId: String? = null,
    val selectedEffort: EffortLevel? = null,
    val quota: QuotaUi = QuotaUi(null, null),
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class AppViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
    private val settingsStore: SettingsStore,
) : ViewModel() {

    private val _selectedProjectId = MutableStateFlow<String?>(null)
    private val _models = MutableStateFlow<List<ModelChoice>>(emptyList())
    private val _quota = MutableStateFlow(QuotaUi(null, null))
    private val _isRefreshing = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    private var refreshJob: Job? = null

    private data class HostBundle(
        val isPaired: Boolean,
        val hostUrl: String,
        val hostLabel: String,
        val isConnected: Boolean,
        val settings: AppSettings,
    )

    private data class DomainBundle(
        val projects: List<ProjectItem>,
        val selectedProjectId: String?,
        val projectGroups: List<DrawerProjectGroup>,
        val conversationsById: Map<String, ConversationSummary>,
    )

    private data class StatusBundle(
        val models: List<ModelChoice>,
        val quota: QuotaUi,
        val isRefreshing: Boolean,
        val errorMessage: String?,
    )

    private val hostBundleFlow = combine(
        repository.connection,
        repository.socketState,
        settingsStore.settings,
    ) { config, socketState, settings ->
        HostBundle(
            isPaired = config.isPaired,
            hostUrl = config.baseUrl,
            hostLabel = formatHostLabel(config),
            isConnected = socketState == SocketState.CONNECTED,
            settings = settings,
        )
    }

    private val domainBundleFlow = combine(
        repository.projects,
        repository.conversations,
        _selectedProjectId,
    ) { projects, conversations, selectedProjectId ->
        val projectIds = projects.map { it.id }.toSet()
        val effectiveSelectedProjectId = selectedProjectId?.takeIf {
            it == UNASSIGNED_PROJECT_ID || it in projectIds
        }
        val projectGroups = buildProjectGroups(projects, conversations)
        DomainBundle(
            projects = projects,
            selectedProjectId = effectiveSelectedProjectId,
            projectGroups = projectGroups,
            conversationsById = conversations.associateBy { it.id },
        )
    }

    private val statusBundleFlow = combine(
        _models,
        _quota,
        _isRefreshing,
        _errorMessage,
    ) { models, quota, isRefreshing, errorMessage ->
        StatusBundle(
            models = models,
            quota = quota,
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
            isPaired = host.isPaired,
            hostUrl = host.hostUrl,
            hostLabel = host.hostLabel,
            isConnected = host.isConnected,
            projects = domain.projects,
            selectedProjectId = domain.selectedProjectId,
            projectGroups = domain.projectGroups,
            conversationsById = domain.conversationsById,
            models = status.models,
            selectedModelId = host.settings.selectedModelId,
            selectedEffort = parseEffortLevel(host.settings.effort),
            quota = status.quota,
            isRefreshing = status.isRefreshing,
            errorMessage = status.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppUiState(),
    )

    init {
        viewModelScope.launch {
            var wasPaired = false
            repository.connection.collect { config ->
                val isPaired = config.isPaired
                if (isPaired && !wasPaired) {
                    wasPaired = true
                    repository.startSocket()
                    refreshAll()
                } else if (!isPaired && wasPaired) {
                    wasPaired = false
                    refreshJob?.cancel()
                    _selectedProjectId.value = null
                    _models.value = emptyList()
                    _quota.value = QuotaUi(null, null)
                    _isRefreshing.value = false
                    _errorMessage.value = null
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
                }
                previousState = state
            }
        }
    }

    fun refreshAll() {
        if (refreshJob?.isActive == true) {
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

                    modelsResult.onSuccess { options ->
                        _models.value = options.map { option ->
                            ModelChoice(
                                id = option.id,
                                displayName = option.displayName,
                            )
                        }
                    }

                    quotaResult.onSuccess { snapshot ->
                        _quota.value = mapQuotaSnapshot(snapshot)
                    }

                    val firstError = projectsResult.exceptionOrNull()
                        ?: conversationsResult.exceptionOrNull()
                        ?: modelsResult.exceptionOrNull()
                        ?: quotaResult.exceptionOrNull()
                    if (firstError != null) {
                        _errorMessage.value = firstError.message ?: "Failed to refresh workspace data."
                    }
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun selectProject(projectId: String?) {
        _selectedProjectId.value = projectId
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

    private fun buildProjectGroups(
        projects: List<ProjectItem>,
        conversations: List<ConversationSummary>,
    ): List<DrawerProjectGroup> {
        val projectIds = projects.map { it.id }.toSet()
        val grouped = conversations.groupBy { summary ->
            val pid = summary.projectId
            if (pid != null && pid in projectIds) pid else UNASSIGNED_PROJECT_ID
        }

        val comparator = compareByDescending<ConversationSummary> { it.pinned }
            .thenByDescending { it.updatedAt }

        val projectGroups = projects.map { project ->
            val items = grouped[project.id].orEmpty()
                .sortedWith(comparator)
                .map { it.toDrawerItem() }
            DrawerProjectGroup(
                projectId = project.id,
                name = project.name,
                conversations = items,
            )
        }

        val unassigned = grouped[UNASSIGNED_PROJECT_ID].orEmpty()
        return if (unassigned.isEmpty()) {
            projectGroups
        } else {
            projectGroups + DrawerProjectGroup(
                projectId = UNASSIGNED_PROJECT_ID,
                name = "Unassigned",
                conversations = unassigned.sortedWith(comparator).map { it.toDrawerItem() },
            )
        }
    }

    private fun ConversationSummary.toDrawerItem(): DrawerConversationItem =
        DrawerConversationItem(
            id = id,
            title = title.ifBlank { "Untitled conversation" },
            engine = engine,
            isRunning = runState == RunState.RUNNING,
            pinned = pinned,
            starred = starred,
            updatedAt = updatedAt,
        )

    private fun mapQuotaSnapshot(snapshot: QuotaSnapshot): QuotaUi {
        val buckets = snapshot.groups.flatMap { it.buckets }
        val fiveHour = buckets.firstOrNull { bucket ->
            bucket.window.equals("5h", ignoreCase = true) ||
                bucket.id.contains("5h", ignoreCase = true) ||
                bucket.name.contains("5h", ignoreCase = true)
        }?.remainingFraction?.toFloat()?.coerceIn(0f, 1f)

        val weekly = buckets.firstOrNull { bucket ->
            bucket.window.equals("weekly", ignoreCase = true) ||
                bucket.window.contains("week", ignoreCase = true) ||
                bucket.id.contains("week", ignoreCase = true) ||
                bucket.name.contains("week", ignoreCase = true)
        }?.remainingFraction?.toFloat()?.coerceIn(0f, 1f)

        return QuotaUi(
            fiveHourRemaining = fiveHour,
            weeklyRemaining = weekly,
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
        const val UNASSIGNED_PROJECT_ID = "__unassigned__"
    }
}
