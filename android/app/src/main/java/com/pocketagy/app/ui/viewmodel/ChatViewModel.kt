package com.pocketagy.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.chat.composer.EffortLevel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OpenedArtifactUi(
    val path: String,
    val name: String,
    val mimeType: String = "text/plain",
    val textContent: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

data class ChatUiState(
    val activeConversationId: String? = null,
    val selectedEngine: EngineKind = EngineKind.LIVE_AGY2,
    val draft: String = "",
    val steps: List<TranscriptStep> = emptyList(),
    val isSending: Boolean = false,
    val awaitingDesktopInput: Boolean = false,
    val overview: ConversationOverview? = null,
    val isLoadingOverview: Boolean = false,
    val openedArtifact: OpenedArtifactUi? = null,
    val snackbarMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
) : ViewModel() {

    private val activeConversationIdFlow = MutableStateFlow<String?>(null)
    private val _selectedEngine = MutableStateFlow(EngineKind.LIVE_AGY2)
    private val _draft = MutableStateFlow("")
    private val _isSending = MutableStateFlow(false)
    private val _awaitingDesktopInput = MutableStateFlow(false)
    private val _overview = MutableStateFlow<ConversationOverview?>(null)
    private val _isLoadingOverview = MutableStateFlow(false)
    private val _openedArtifact = MutableStateFlow<OpenedArtifactUi?>(null)
    private val _snackbarMessage = MutableStateFlow<String?>(null)

    private val stepsFlow: Flow<List<TranscriptStep>> =
        activeConversationIdFlow.flatMapLatest { conversationId ->
            if (conversationId == null) {
                flowOf(emptyList())
            } else {
                repository.observeTranscript(conversationId)
            }
        }

    private data class ConversationBundle(
        val activeConversationId: String?,
        val selectedEngine: EngineKind,
        val draft: String,
        val steps: List<TranscriptStep>,
    )

    private data class TurnBundle(
        val isSending: Boolean,
        val awaitingDesktopInput: Boolean,
        val overview: ConversationOverview?,
        val isLoadingOverview: Boolean,
    )

    private val conversationBundleFlow = combine(
        activeConversationIdFlow,
        _selectedEngine,
        _draft,
        stepsFlow,
    ) { conversationId, engine, draft, steps ->
        ConversationBundle(
            activeConversationId = conversationId,
            selectedEngine = engine,
            draft = draft,
            steps = steps,
        )
    }

    private val turnBundleFlow = combine(
        _isSending,
        _awaitingDesktopInput,
        _overview,
        _isLoadingOverview,
    ) { isSending, awaitingDesktopInput, overview, isLoadingOverview ->
        TurnBundle(
            isSending = isSending,
            awaitingDesktopInput = awaitingDesktopInput,
            overview = overview,
            isLoadingOverview = isLoadingOverview,
        )
    }

    val uiState: StateFlow<ChatUiState> = combine(
        conversationBundleFlow,
        turnBundleFlow,
        _openedArtifact,
        _snackbarMessage,
    ) { conversation, turn, openedArtifact, snackbarMessage ->
        ChatUiState(
            activeConversationId = conversation.activeConversationId,
            selectedEngine = conversation.selectedEngine,
            draft = conversation.draft,
            steps = conversation.steps,
            isSending = turn.isSending,
            awaitingDesktopInput = turn.awaitingDesktopInput,
            overview = turn.overview,
            isLoadingOverview = turn.isLoadingOverview,
            openedArtifact = openedArtifact,
            snackbarMessage = snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState(),
    )

    init {
        viewModelScope.launch {
            repository.liveFrames.collect { frame ->
                when (frame) {
                    is ServerFrame.ConversationStateFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value) {
                            _awaitingDesktopInput.value = frame.awaitingDesktopInput
                        }
                    }

                    is ServerFrame.ErrorFrame -> {
                        val activeId = activeConversationIdFlow.value
                        if (frame.conversationId == null || frame.conversationId == activeId) {
                            if (frame.message.isNotBlank()) {
                                _snackbarMessage.value = frame.message
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    fun openConversation(id: String) {
        val previousId = activeConversationIdFlow.value
        if (previousId != null && previousId != id) {
            repository.unwatchConversation(previousId)
        }
        activeConversationIdFlow.value = id
        _awaitingDesktopInput.value = false
        _overview.value = null
        _openedArtifact.value = null
        _isLoadingOverview.value = false

        viewModelScope.launch {
            val summary = repository.conversations.first().firstOrNull { it.id == id }
            if (summary != null && activeConversationIdFlow.value == id) {
                _selectedEngine.value = summary.engine
            }
            repository.watchConversation(id)
            repository.refreshTranscript(id).onFailure { err ->
                if (activeConversationIdFlow.value == id) {
                    _snackbarMessage.value = err.message ?: "Failed to load transcript."
                }
            }
        }
    }

    fun startNewConversation() {
        val previousId = activeConversationIdFlow.value
        if (previousId != null) {
            repository.unwatchConversation(previousId)
        }
        activeConversationIdFlow.value = null
        _awaitingDesktopInput.value = false
        _overview.value = null
        _openedArtifact.value = null
        _isLoadingOverview.value = false
        _isSending.value = false
    }

    fun setEngine(engine: EngineKind) {
        _selectedEngine.value = engine
    }

    fun updateDraft(text: String) {
        _draft.value = text
    }

    fun sendPrompt(
        projectId: String?,
        modelId: String?,
        effort: EffortLevel?,
    ) {
        val prompt = _draft.value.trim()
        if (prompt.isEmpty() || _isSending.value) {
            return
        }

        _isSending.value = true
        _draft.value = ""

        viewModelScope.launch {
            try {
                val activeId = activeConversationIdFlow.value
                if (activeId == null) {
                    val effectiveProjectId = projectId?.takeIf {
                        it.isNotBlank() && it != AppViewModel.UNASSIGNED_PROJECT_ID
                    }
                    repository.createConversation(
                        engine = _selectedEngine.value,
                        projectId = effectiveProjectId,
                        model = modelId,
                        effort = effort?.wireValue,
                        prompt = prompt,
                    ).onSuccess { created ->
                        activeConversationIdFlow.value = created.id
                        repository.watchConversation(created.id)
                        repository.refreshTranscript(created.id)
                    }.onFailure { err ->
                        if (_draft.value.isEmpty()) {
                            _draft.value = prompt
                        }
                        _snackbarMessage.value = err.message ?: "Failed to start conversation."
                    }
                } else {
                    repository.sendMessage(
                        conversationId = activeId,
                        content = prompt,
                        model = modelId,
                        effort = effort?.wireValue,
                    ).onSuccess {
                        repository.refreshTranscript(activeId)
                    }.onFailure { err ->
                        if (_draft.value.isEmpty()) {
                            _draft.value = prompt
                        }
                        _snackbarMessage.value = err.message ?: "Failed to send message."
                    }
                }
            } finally {
                _isSending.value = false
            }
        }
    }

    fun cancelTurn() {
        val message = when (_selectedEngine.value) {
            EngineKind.LIVE_AGY2 ->
                "Live Antigravity 2.0 turns cannot be cancelled from mobile."
            EngineKind.ACP ->
                "Interactive ACP turn cancellation is not wired in this build yet."
        }
        _snackbarMessage.value = message
    }

    fun refreshOverview() {
        val conversationId = activeConversationIdFlow.value ?: return
        _isLoadingOverview.value = true

        viewModelScope.launch {
            try {
                repository.getOverview(conversationId)
                    .onSuccess { overview ->
                        if (activeConversationIdFlow.value == conversationId) {
                            _overview.value = overview
                        }
                    }
                    .onFailure { err ->
                        if (activeConversationIdFlow.value == conversationId) {
                            _snackbarMessage.value = err.message ?: "Failed to load session overview."
                        }
                    }
            } finally {
                _isLoadingOverview.value = false
            }
        }
    }

    fun openArtifact(path: String) {
        val conversationId = activeConversationIdFlow.value ?: return
        val existingMeta = _overview.value?.artifacts?.firstOrNull { it.path == path }
        val fileName = existingMeta?.name?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path }
        val initialMime = existingMeta?.mimeType?.takeIf { it.isNotBlank() } ?: "text/plain"

        _openedArtifact.value = OpenedArtifactUi(
            path = path,
            name = fileName,
            mimeType = initialMime,
            isLoading = true,
        )

        viewModelScope.launch {
            repository.getArtifactContent(conversationId, path)
                .onSuccess { (responseMime, bytes) ->
                    if (activeConversationIdFlow.value != conversationId) {
                        return@onSuccess
                    }
                    val resolvedMime = responseMime.ifBlank { initialMime }
                    val isText = isTextArtifact(resolvedMime, path)
                    _openedArtifact.value = OpenedArtifactUi(
                        path = path,
                        name = fileName,
                        mimeType = resolvedMime,
                        textContent = if (isText) bytes.decodeToString() else null,
                        isLoading = false,
                        error = if (isText) {
                            null
                        } else {
                            "Binary preview ($resolvedMime, ${bytes.size} bytes) is not supported."
                        },
                    )
                }
                .onFailure { err ->
                    if (activeConversationIdFlow.value != conversationId) {
                        return@onFailure
                    }
                    _openedArtifact.value = OpenedArtifactUi(
                        path = path,
                        name = fileName,
                        mimeType = initialMime,
                        isLoading = false,
                        error = err.message ?: "Failed to load artifact.",
                    )
                }
        }
    }

    fun closeArtifact() {
        _openedArtifact.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        activeConversationIdFlow.value?.let { repository.unwatchConversation(it) }
        super.onCleared()
    }

    private fun isTextArtifact(mimeType: String, path: String): Boolean {
        val lowerMime = mimeType.lowercase()
        if (
            lowerMime.startsWith("text/") ||
            lowerMime == "application/json" ||
            lowerMime == "application/xml" ||
            lowerMime == "application/javascript" ||
            lowerMime.endsWith("+json") ||
            lowerMime.endsWith("+xml")
        ) {
            return true
        }
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in TEXT_EXTENSIONS
    }

    private companion object {
        val TEXT_EXTENSIONS = setOf(
            "md", "markdown", "txt", "json", "yaml", "yml", "toml",
            "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py",
            "rs", "go", "c", "cpp", "h", "hpp", "cs", "swift",
            "xml", "html", "css", "scss", "sh", "bash", "ps1",
            "sql", "gradle", "properties", "env", "log", "csv",
        )
    }
}
