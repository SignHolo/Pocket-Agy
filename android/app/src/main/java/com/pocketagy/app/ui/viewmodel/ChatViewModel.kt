package com.pocketagy.app.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.media.AttachmentReader
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.chat.composer.AttachmentUploadStatus
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.hasPendingUploads
import com.pocketagy.app.ui.chat.composer.readyUploadIds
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.util.UUID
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
    val attachments: List<DraftAttachment> = emptyList(),
    val steps: List<TranscriptStep> = emptyList(),
    val isSending: Boolean = false,
    val awaitingDesktopInput: Boolean = false,
    val overview: ConversationOverview? = null,
    val isLoadingOverview: Boolean = false,
    val openedArtifact: OpenedArtifactUi? = null,
    val pendingPermission: ServerFrame.AcpPermissionRequestFrame? = null,
    val pendingElicitation: ServerFrame.AcpElicitationRequestFrame? = null,
    val isSubmittingInteractive: Boolean = false,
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
    private val _attachments = MutableStateFlow<List<DraftAttachment>>(emptyList())
    private val _isSending = MutableStateFlow(false)
    private val _awaitingDesktopInput = MutableStateFlow(false)
    private val _overview = MutableStateFlow<ConversationOverview?>(null)
    private val _isLoadingOverview = MutableStateFlow(false)
    private val _openedArtifact = MutableStateFlow<OpenedArtifactUi?>(null)
    private val _streamingStep = MutableStateFlow<TranscriptStep?>(null)
    private val _pendingPermission = MutableStateFlow<ServerFrame.AcpPermissionRequestFrame?>(null)
    private val _pendingElicitation = MutableStateFlow<ServerFrame.AcpElicitationRequestFrame?>(null)
    private val _isSubmittingInteractive = MutableStateFlow(false)
    private val _snackbarMessage = MutableStateFlow<String?>(null)

    private val stepsFlow: Flow<List<TranscriptStep>> =
        combine(
            activeConversationIdFlow.flatMapLatest { conversationId ->
                if (conversationId == null) {
                    flowOf(emptyList())
                } else {
                    repository.observeTranscript(conversationId)
                }
            },
            _streamingStep,
        ) { persisted, streaming ->
            if (streaming != null) persisted + streaming else persisted
        }

    private data class ConversationBundle(
        val activeConversationId: String?,
        val selectedEngine: EngineKind,
        val draft: String,
        val attachments: List<DraftAttachment>,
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
        _attachments,
        stepsFlow,
    ) { conversationId, engine, draft, attachments, steps ->
        ConversationBundle(
            activeConversationId = conversationId,
            selectedEngine = engine,
            draft = draft,
            attachments = attachments,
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

    private data class InteractiveBundle(
        val openedArtifact: OpenedArtifactUi?,
        val pendingPermission: ServerFrame.AcpPermissionRequestFrame?,
        val pendingElicitation: ServerFrame.AcpElicitationRequestFrame?,
        val isSubmittingInteractive: Boolean,
    )

    private val interactiveBundleFlow = combine(
        _openedArtifact,
        _pendingPermission,
        _pendingElicitation,
        _isSubmittingInteractive,
    ) { openedArtifact, pendingPermission, pendingElicitation, isSubmittingInteractive ->
        InteractiveBundle(
            openedArtifact = openedArtifact,
            pendingPermission = pendingPermission,
            pendingElicitation = pendingElicitation,
            isSubmittingInteractive = isSubmittingInteractive,
        )
    }

    val uiState: StateFlow<ChatUiState> = combine(
        conversationBundleFlow,
        turnBundleFlow,
        interactiveBundleFlow,
        _snackbarMessage,
    ) { conversation, turn, interactive, snackbarMessage ->
        ChatUiState(
            activeConversationId = conversation.activeConversationId,
            selectedEngine = conversation.selectedEngine,
            draft = conversation.draft,
            attachments = conversation.attachments,
            steps = conversation.steps,
            isSending = turn.isSending,
            awaitingDesktopInput = turn.awaitingDesktopInput,
            overview = turn.overview,
            isLoadingOverview = turn.isLoadingOverview,
            openedArtifact = interactive.openedArtifact,
            pendingPermission = interactive.pendingPermission,
            pendingElicitation = interactive.pendingElicitation,
            isSubmittingInteractive = interactive.isSubmittingInteractive,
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
                            if (frame.runState == RunState.IDLE) {
                                _streamingStep.value = null
                                _pendingPermission.value = null
                                _pendingElicitation.value = null
                            }
                        }
                    }

                    is ServerFrame.TranscriptStepFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value &&
                            frame.step.role == "assistant"
                        ) {
                            _streamingStep.value = null
                        }
                    }

                    is ServerFrame.AcpDeltaFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value) {
                            _streamingStep.update { current ->
                                val base = current ?: TranscriptStep(
                                    stepIndex = STREAMING_STEP_INDEX,
                                    role = "assistant",
                                    type = "PLANNER_RESPONSE",
                                    status = "ACTIVE",
                                    createdAt = "",
                                    content = "",
                                    thinking = null,
                                    toolCalls = emptyList(),
                                )
                                if (frame.channel == "thinking") {
                                    base.copy(thinking = (base.thinking.orEmpty()) + frame.delta)
                                } else {
                                    base.copy(content = (base.content.orEmpty()) + frame.delta)
                                }
                            }
                        }
                    }

                    is ServerFrame.AcpToolCallFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value) {
                            _streamingStep.update { current ->
                                val base = current ?: TranscriptStep(
                                    stepIndex = STREAMING_STEP_INDEX,
                                    role = "assistant",
                                    type = "PLANNER_RESPONSE",
                                    status = "ACTIVE",
                                    createdAt = "",
                                    content = null,
                                    thinking = null,
                                    toolCalls = emptyList(),
                                )
                                val updatedCall = ToolCallItem(
                                    id = frame.toolCallId,
                                    name = frame.name,
                                    summary = frame.summary,
                                    outputPreview = frame.diffPreview,
                                    status = frame.status,
                                )
                                val existingIdx = base.toolCalls.indexOfFirst { it.id == frame.toolCallId }
                                val nextCalls = if (existingIdx >= 0) {
                                    base.toolCalls.toMutableList().apply { this[existingIdx] = updatedCall }
                                } else {
                                    base.toolCalls + updatedCall
                                }
                                base.copy(toolCalls = nextCalls)
                            }
                        }
                    }

                    is ServerFrame.AcpPermissionRequestFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value) {
                            _pendingPermission.value = frame
                        }
                    }

                    is ServerFrame.AcpElicitationRequestFrame -> {
                        if (frame.conversationId == activeConversationIdFlow.value) {
                            _pendingElicitation.value = frame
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
        _streamingStep.value = null
        _pendingPermission.value = null
        _pendingElicitation.value = null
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
        _streamingStep.value = null
        _pendingPermission.value = null
        _pendingElicitation.value = null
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

    fun attachFromUri(context: Context, uri: Uri) {
        val localId = UUID.randomUUID().toString()
        val placeholder = DraftAttachment(
            localId = localId,
            fileName = "Reading file…",
            mimeType = "application/octet-stream",
            status = AttachmentUploadStatus.UPLOADING,
        )
        _attachments.update { it + placeholder }

        viewModelScope.launch {
            val readResult = AttachmentReader.readFromUri(context, uri)
            val read = readResult.getOrElse { err ->
                _attachments.update { list -> list.filterNot { it.localId == localId } }
                _snackbarMessage.value = err.message ?: "Failed to read attachment."
                return@launch
            }

            _attachments.update { list ->
                list.map { item ->
                    if (item.localId == localId) {
                        item.copy(
                            fileName = read.fileName,
                            mimeType = read.mimeType,
                            sizeBytes = read.bytes.size.toLong(),
                        )
                    } else {
                        item
                    }
                }
            }

            repository.uploadFile(
                fileName = read.fileName,
                mimeType = read.mimeType,
                bytes = read.bytes,
            ).onSuccess { staged ->
                _attachments.update { list ->
                    list.map { item ->
                        if (item.localId == localId) {
                            item.copy(
                                fileName = staged.fileName,
                                mimeType = staged.mimeType,
                                sizeBytes = staged.sizeBytes,
                                status = AttachmentUploadStatus.READY,
                                uploadId = staged.uploadId,
                                errorMessage = null,
                            )
                        } else {
                            item
                        }
                    }
                }
            }.onFailure { err ->
                val message = err.message ?: "Upload failed."
                _attachments.update { list ->
                    list.map { item ->
                        if (item.localId == localId) {
                            item.copy(
                                status = AttachmentUploadStatus.FAILED,
                                errorMessage = message,
                            )
                        } else {
                            item
                        }
                    }
                }
                _snackbarMessage.value = message
            }
        }
    }

    fun removeAttachment(localId: String) {
        _attachments.update { list -> list.filterNot { it.localId == localId } }
    }

    fun sendPrompt(
        projectId: String?,
        modelId: String?,
        effort: EffortLevel?,
    ) {
        if (_isSending.value) {
            return
        }
        val currentAttachments = _attachments.value
        if (hasPendingUploads(currentAttachments)) {
            _snackbarMessage.value = "Please wait for attachments to finish uploading."
            return
        }
        val uploadIds = readyUploadIds(currentAttachments)
        val rawPrompt = _draft.value.trim()
        if (rawPrompt.isEmpty() && uploadIds.isEmpty()) {
            return
        }
        val prompt = rawPrompt.ifEmpty { "Please inspect the attached file(s)." }

        _isSending.value = true
        _draft.value = ""
        _attachments.value = emptyList()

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
                        attachmentIds = uploadIds,
                    ).onSuccess { created ->
                        activeConversationIdFlow.value = created.id
                        repository.watchConversation(created.id)
                        repository.refreshTranscript(created.id)
                    }.onFailure { err ->
                        if (_draft.value.isEmpty()) {
                            _draft.value = rawPrompt
                        }
                        if (_attachments.value.isEmpty()) {
                            _attachments.value = currentAttachments
                        }
                        _snackbarMessage.value = err.message ?: "Failed to start conversation."
                    }
                } else {
                    repository.sendMessage(
                        conversationId = activeId,
                        content = prompt,
                        model = modelId,
                        effort = effort?.wireValue,
                        attachmentIds = uploadIds,
                    ).onSuccess {
                        repository.refreshTranscript(activeId)
                    }.onFailure { err ->
                        if (_draft.value.isEmpty()) {
                            _draft.value = rawPrompt
                        }
                        if (_attachments.value.isEmpty()) {
                            _attachments.value = currentAttachments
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
        val activeId = activeConversationIdFlow.value
        if (_selectedEngine.value != EngineKind.ACP || activeId == null) {
            _snackbarMessage.value = "Live Antigravity 2.0 turns cannot be cancelled from mobile."
            return
        }
        viewModelScope.launch {
            repository.cancelTurn(activeId).onFailure { err ->
                _snackbarMessage.value = err.message ?: "Failed to cancel turn."
            }
        }
    }

    fun respondToPermission(decision: String) {
        val pending = _pendingPermission.value ?: return
        if (_isSubmittingInteractive.value) return
        _isSubmittingInteractive.value = true
        viewModelScope.launch {
            try {
                repository.respondToPermission(
                    conversationId = pending.conversationId,
                    requestId = pending.requestId,
                    decision = decision,
                ).onSuccess {
                    _pendingPermission.value = null
                }.onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to submit permission decision."
                }
            } finally {
                _isSubmittingInteractive.value = false
            }
        }
    }

    fun respondToElicitation(answers: Map<String, JsonElement>) {
        val pending = _pendingElicitation.value ?: return
        if (_isSubmittingInteractive.value) return
        _isSubmittingInteractive.value = true
        viewModelScope.launch {
            try {
                repository.respondToElicitation(
                    conversationId = pending.conversationId,
                    requestId = pending.requestId,
                    answers = answers,
                ).onSuccess {
                    _pendingElicitation.value = null
                }.onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to submit answer."
                }
            } finally {
                _isSubmittingInteractive.value = false
            }
        }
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
        const val STREAMING_STEP_INDEX = Int.MAX_VALUE
        val TEXT_EXTENSIONS = setOf(
            "md", "markdown", "txt", "json", "yaml", "yml", "toml",
            "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py",
            "rs", "go", "c", "cpp", "h", "hpp", "cs", "swift",
            "xml", "html", "css", "scss", "sh", "bash", "ps1",
            "sql", "gradle", "properties", "env", "log", "csv",
        )
    }
}
