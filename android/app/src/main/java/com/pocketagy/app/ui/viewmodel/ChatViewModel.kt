package com.pocketagy.app.ui.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.media.AttachmentReader
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.network.BridgeApiException
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.chat.composer.AttachmentUploadStatus
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.EffortLevel
import com.pocketagy.app.ui.chat.composer.hasPendingUploads
import com.pocketagy.app.ui.chat.composer.readyUploadIds
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

enum class PendingSendStatus {
    SENDING,
    FAILED,
}

@Immutable
data class PendingUserMessage(
    val localId: String,
    val conversationId: String?,
    val content: String,
    val attachmentCount: Int = 0,
    val attachments: List<DraftAttachment> = emptyList(),
    val projectId: String? = null,
    val modelId: String? = null,
    val effort: EffortLevel? = null,
    val status: PendingSendStatus = PendingSendStatus.SENDING,
    val errorMessage: String? = null,
    val createdAtIso: String = Instant.now().toString(),
)

data class OpenedArtifactUi(
    val path: String,
    val name: String,
    val mimeType: String = "text/plain",
    val textContent: String? = null,
    val imageBitmap: Bitmap? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

@Immutable
data class ChatChromeState(
    val activeConversationId: String? = null,
    val selectedEngine: EngineKind = EngineKind.LIVE_AGY2,
    val awaitingDesktopInput: Boolean = false,
    val isPendingTurn: Boolean = false,
    val artifactCount: Int = 0,
    val snackbarMessage: String? = null,
)

@Immutable
data class ChatDraftState(
    val draft: String = "",
    val attachments: List<DraftAttachment> = emptyList(),
    val isSending: Boolean = false,
)

@Immutable
data class ChatTranscriptState(
    val conversationId: String? = null,
    val steps: List<TranscriptStep> = emptyList(),
    val pendingMessages: List<PendingUserMessage> = emptyList(),
    val isLoading: Boolean = false,
)

data class ChatOverlayState(
    val overview: ConversationOverview? = null,
    val isLoadingOverview: Boolean = false,
    val openedArtifact: OpenedArtifactUi? = null,
    val pendingPermission: ServerFrame.AcpPermissionRequestFrame? = null,
    val pendingElicitation: ServerFrame.AcpElicitationRequestFrame? = null,
    val isSubmittingInteractive: Boolean = false,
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
    private val _isPendingTurn = MutableStateFlow(false)
    private val _overview = MutableStateFlow<ConversationOverview?>(null)
    private val _isLoadingOverview = MutableStateFlow(false)
    private val _openedArtifact = MutableStateFlow<OpenedArtifactUi?>(null)
    private val _streamingStep = MutableStateFlow<TranscriptStep?>(null)
    private val _pendingMessages = MutableStateFlow<List<PendingUserMessage>>(emptyList())
    private val _permissionQueue = MutableStateFlow<List<ServerFrame.AcpPermissionRequestFrame>>(emptyList())
    private val _elicitationQueue = MutableStateFlow<List<ServerFrame.AcpElicitationRequestFrame>>(emptyList())
    private val _isSubmittingInteractive = MutableStateFlow(false)
    private val _snackbarMessage = MutableStateFlow<String?>(null)

    /** Per-conversation draft/attachment cache so switching chats never destroys typed prompts. */
    private val savedDraftsByKey = mutableMapOf<String, Pair<String, List<DraftAttachment>>>()
    private val uploadJobsByLocalId = mutableMapOf<String, Job>()

    private var openConversationJob: Job? = null
    private var overviewJob: Job? = null
    private var artifactJob: Job? = null
    private var pendingTurnGraceJob: Job? = null

    // Coalesced ACP delta buffer (~30fps / 33ms flush) to avoid 60+ Compose recompositions/sec
    private val streamLock = Any()
    private val streamTextBuffer = StringBuilder()
    private val streamThinkingBuffer = StringBuilder()
    private val streamToolCalls = mutableListOf<ToolCallItem>()
    private var streamDirty = false
    private var streamConversationId: String? = null
    private var streamFlushJob: Job? = null
    private var awaitingPersistedHandoff = false
    private var lastPersistedAssistantStepIndex = -1

    private data class LoadedTranscript(
        val conversationId: String?,
        val steps: List<TranscriptStep>,
        val isLoading: Boolean,
    )

    private val loadedTranscriptFlow: Flow<LoadedTranscript> =
        activeConversationIdFlow.flatMapLatest { conversationId ->
            if (conversationId == null) {
                flowOf(LoadedTranscript(conversationId = null, steps = emptyList(), isLoading = false))
            } else {
                repository.observeTranscript(conversationId)
                    .map { steps ->
                        LoadedTranscript(
                            conversationId = conversationId,
                            steps = steps,
                            isLoading = false,
                        )
                    }
                    .onStart {
                        emit(
                            LoadedTranscript(
                                conversationId = conversationId,
                                steps = emptyList(),
                                isLoading = true,
                            ),
                        )
                    }
            }
        }

    val transcriptState: StateFlow<ChatTranscriptState> = combine(
        loadedTranscriptFlow,
        _pendingMessages,
    ) { loaded, pending ->
        val relevantPending = pending.filter { msg ->
            msg.conversationId == loaded.conversationId
        }
        // Reconcile optimistic user bubbles once Room has persisted the matching user step
        val persistedUserContents = loaded.steps
            .asSequence()
            .filter { it.role == "user" }
            .mapNotNull { it.content?.trim() }
            .toList()
        val reconciledPending = relevantPending.filter { msg ->
            if (msg.status == PendingSendStatus.FAILED) {
                true
            } else {
                // Keep until a matching user step appears near the tail of the transcript
                val tailUsers = persistedUserContents.takeLast(4)
                msg.content.trim() !in tailUsers
            }
        }

        // Complete streaming -> persisted handoff cleanly once Room emits the new assistant step
        if (awaitingPersistedHandoff) {
            val maxAssistantIdx = loaded.steps
                .asSequence()
                .filter { it.role == "assistant" }
                .maxOfOrNull { it.stepIndex } ?: -1
            if (maxAssistantIdx > lastPersistedAssistantStepIndex) {
                clearStreamingBuffer()
            }
        } else {
            lastPersistedAssistantStepIndex = loaded.steps
                .asSequence()
                .filter { it.role == "assistant" }
                .maxOfOrNull { it.stepIndex } ?: -1
        }

        ChatTranscriptState(
            conversationId = loaded.conversationId,
            steps = loaded.steps,
            pendingMessages = reconciledPending,
            isLoading = loaded.isLoading && loaded.steps.isEmpty() && reconciledPending.isEmpty(),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatTranscriptState(),
    )

    val streamingState: StateFlow<TranscriptStep?> = _streamingStep.asStateFlow()

    val draftState: StateFlow<ChatDraftState> = combine(
        _draft,
        _attachments,
        _isSending,
    ) { draft, attachments, isSending ->
        ChatDraftState(
            draft = draft,
            attachments = attachments,
            isSending = isSending,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatDraftState(),
    )

    val chromeState: StateFlow<ChatChromeState> = combine(
        activeConversationIdFlow,
        _selectedEngine,
        _awaitingDesktopInput,
        _isPendingTurn,
        combine(_overview, _snackbarMessage) { ov, msg -> (ov?.artifacts?.size ?: 0) to msg },
    ) { convId, engine, awaitingDesktop, pendingTurn, (artifactCount, snackbar) ->
        ChatChromeState(
            activeConversationId = convId,
            selectedEngine = engine,
            awaitingDesktopInput = awaitingDesktop,
            isPendingTurn = pendingTurn,
            artifactCount = artifactCount,
            snackbarMessage = snackbar,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatChromeState(),
    )

    val overlayState: StateFlow<ChatOverlayState> = combine(
        _overview,
        _isLoadingOverview,
        _openedArtifact,
        combine(_permissionQueue, _elicitationQueue, _isSubmittingInteractive) { perms, elicits, busy ->
            Triple(perms.firstOrNull(), elicits.firstOrNull(), busy)
        },
    ) { overview, loadingOverview, artifact, (perm, elicit, busy) ->
        ChatOverlayState(
            overview = overview,
            isLoadingOverview = loadingOverview,
            openedArtifact = artifact,
            pendingPermission = perm,
            pendingElicitation = elicit,
            isSubmittingInteractive = busy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatOverlayState(),
    )

    init {
        // Reset all conversation/draft state cleanly on unpair/logout
        viewModelScope.launch {
            var wasPaired = false
            repository.connection.collect { config ->
                if (config.isPaired) {
                    wasPaired = true
                } else if (wasPaired) {
                    wasPaired = false
                    resetAllOnLogout()
                }
            }
        }

        viewModelScope.launch {
            repository.liveFrames.collect { frame ->
                handleLiveFrame(frame)
            }
        }
    }

    private fun handleLiveFrame(frame: ServerFrame) {
        val activeId = activeConversationIdFlow.value
        when (frame) {
            is ServerFrame.ConversationStateFrame -> {
                if (frame.conversationId == activeId) {
                    _awaitingDesktopInput.value = frame.awaitingDesktopInput
                    if (frame.runState == RunState.RUNNING) {
                        clearPendingTurnGrace()
                    } else if (frame.runState == RunState.IDLE) {
                        clearPendingTurnGrace()
                        clearStreamingBuffer()
                        _permissionQueue.value = emptyList()
                        _elicitationQueue.value = emptyList()
                    }
                }
            }

            is ServerFrame.TranscriptStepFrame -> {
                if (frame.conversationId == activeId) {
                    if (frame.step.role == "user") {
                        // Remove matching optimistic sending bubble immediately
                        val stepText = frame.step.content?.trim()
                        if (!stepText.isNullOrEmpty()) {
                            _pendingMessages.update { list ->
                                list.filterNot {
                                    it.conversationId == activeId &&
                                        it.status == PendingSendStatus.SENDING &&
                                        it.content.trim() == stepText
                                }
                            }
                        }
                    } else if (frame.step.role == "assistant") {
                        clearPendingTurnGrace()
                        // Keep streamingStep visible until Room emits the persisted step (atomic handoff!)
                        if (_streamingStep.value != null) {
                            awaitingPersistedHandoff = true
                        }
                    }
                }
            }

            is ServerFrame.AcpDeltaFrame -> {
                if (frame.conversationId == activeId) {
                    clearPendingTurnGrace()
                    synchronized(streamLock) {
                        if (streamConversationId != activeId) {
                            resetStreamBuffersLocked(activeId)
                        }
                        if (frame.channel == "thinking") {
                            streamThinkingBuffer.append(frame.delta)
                        } else {
                            streamTextBuffer.append(frame.delta)
                        }
                        streamDirty = true
                    }
                    scheduleStreamFlush()
                }
            }

            is ServerFrame.AcpToolCallFrame -> {
                if (frame.conversationId == activeId) {
                    clearPendingTurnGrace()
                    synchronized(streamLock) {
                        if (streamConversationId != activeId) {
                            resetStreamBuffersLocked(activeId)
                        }
                        val updatedCall = ToolCallItem(
                            id = frame.toolCallId,
                            name = frame.name,
                            summary = frame.summary,
                            outputPreview = frame.diffPreview,
                            status = frame.status,
                        )
                        val existingIdx = streamToolCalls.indexOfFirst { it.id == frame.toolCallId }
                        if (existingIdx >= 0) {
                            streamToolCalls[existingIdx] = updatedCall
                        } else {
                            streamToolCalls.add(updatedCall)
                        }
                        streamDirty = true
                    }
                    flushStreamingSnapshotNow()
                }
            }

            is ServerFrame.AcpTurnSnapshotFrame -> {
                if (frame.conversationId == activeId) {
                    clearPendingTurnGrace()
                    synchronized(streamLock) {
                        resetStreamBuffersLocked(activeId)
                        streamTextBuffer.append(frame.text)
                        streamThinkingBuffer.append(frame.thinking)
                        streamToolCalls.addAll(frame.toolCalls)
                        streamDirty = true
                    }
                    flushStreamingSnapshotNow()
                }
            }

            is ServerFrame.AcpPermissionRequestFrame -> {
                if (frame.conversationId == activeId) {
                    _permissionQueue.update { queue ->
                        if (queue.any { it.requestId == frame.requestId }) queue else queue + frame
                    }
                }
            }

            is ServerFrame.AcpElicitationRequestFrame -> {
                if (frame.conversationId == activeId) {
                    _elicitationQueue.update { queue ->
                        if (queue.any { it.requestId == frame.requestId }) queue else queue + frame
                    }
                }
            }

            is ServerFrame.ErrorFrame -> {
                if (frame.conversationId == null || frame.conversationId == activeId) {
                    if (frame.message.isNotBlank()) {
                        _snackbarMessage.value = frame.message
                    }
                }
            }

            else -> Unit
        }
    }

    private fun scheduleStreamFlush() {
        if (streamFlushJob?.isActive == true) return
        streamFlushJob = viewModelScope.launch {
            delay(STREAM_FLUSH_INTERVAL_MS)
            flushStreamingSnapshotNow()
        }
    }

    private fun flushStreamingSnapshotNow() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        val snapshot = synchronized(streamLock) {
            if (!streamDirty || streamConversationId != activeConversationIdFlow.value) {
                return
            }
            streamDirty = false
            val text = streamTextBuffer.toString().takeIf { it.isNotEmpty() }
            val thinking = streamThinkingBuffer.toString().takeIf { it.isNotEmpty() }
            val calls = streamToolCalls.toList()
            if (text == null && thinking == null && calls.isEmpty()) {
                null
            } else {
                TranscriptStep(
                    stepIndex = STREAMING_STEP_INDEX,
                    role = "assistant",
                    type = "PLANNER_RESPONSE",
                    status = "ACTIVE",
                    createdAt = "",
                    content = text,
                    thinking = thinking,
                    toolCalls = calls,
                )
            }
        }
        if (snapshot != null) {
            _streamingStep.value = snapshot
        }
    }

    private fun clearStreamingBuffer() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        synchronized(streamLock) {
            streamTextBuffer.setLength(0)
            streamThinkingBuffer.setLength(0)
            streamToolCalls.clear()
            streamDirty = false
            streamConversationId = null
        }
        awaitingPersistedHandoff = false
        _streamingStep.value = null
    }

    private fun resetStreamBuffersLocked(conversationId: String?) {
        streamTextBuffer.setLength(0)
        streamThinkingBuffer.setLength(0)
        streamToolCalls.clear()
        streamConversationId = conversationId
        awaitingPersistedHandoff = false
    }

    private fun startPendingTurnGrace() {
        pendingTurnGraceJob?.cancel()
        _isPendingTurn.value = true
        pendingTurnGraceJob = viewModelScope.launch {
            delay(PENDING_TURN_GRACE_MS)
            _isPendingTurn.value = false
        }
    }

    private fun clearPendingTurnGrace() {
        pendingTurnGraceJob?.cancel()
        pendingTurnGraceJob = null
        _isPendingTurn.value = false
    }

    private fun saveCurrentDraft(conversationKey: String) {
        val text = _draft.value
        val atts = _attachments.value
        if (text.isBlank() && atts.isEmpty()) {
            savedDraftsByKey.remove(conversationKey)
        } else {
            savedDraftsByKey[conversationKey] = text to atts
        }
    }

    private fun restoreDraft(conversationKey: String) {
        val restored = savedDraftsByKey[conversationKey]
        _draft.value = restored?.first ?: ""
        _attachments.value = restored?.second ?: emptyList()
    }

    fun openConversation(id: String) {
        val previousId = activeConversationIdFlow.value
        if (previousId == id) {
            // Already open: just trigger quiet incremental transcript catch-up without resetting UI
            viewModelScope.launch {
                repository.refreshTranscript(id)
            }
            return
        }

        saveCurrentDraft(previousId ?: NEW_CONVERSATION_DRAFT_KEY)
        if (previousId != null) {
            repository.unwatchConversation(previousId)
        }

        openConversationJob?.cancel()
        overviewJob?.cancel()
        artifactJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()

        activeConversationIdFlow.value = id
        restoreDraft(id)
        _awaitingDesktopInput.value = false
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _overview.value = null
        _openedArtifact.value = null
        _isLoadingOverview.value = false
        lastPersistedAssistantStepIndex = -1

        openConversationJob = viewModelScope.launch {
            val summary = repository.conversations.first().firstOrNull { it.id == id }
            if (summary != null && activeConversationIdFlow.value == id) {
                _selectedEngine.value = summary.engine
            }
            // Sequential: REST catch-up updates step cursor BEFORE WS subscribe so zero duplicate replay occurs
            repository.refreshTranscript(id).onFailure { err ->
                if (activeConversationIdFlow.value == id) {
                    _snackbarMessage.value = err.message ?: "Failed to load transcript."
                }
            }
            if (activeConversationIdFlow.value == id) {
                repository.watchConversation(id)
            }
        }
    }

    fun refreshActiveTranscriptIfOpen() {
        val activeId = activeConversationIdFlow.value ?: return
        viewModelScope.launch {
            repository.refreshTranscript(activeId)
        }
    }

    fun startNewConversation() {
        val previousId = activeConversationIdFlow.value
        saveCurrentDraft(previousId ?: NEW_CONVERSATION_DRAFT_KEY)
        if (previousId != null) {
            repository.unwatchConversation(previousId)
        }

        openConversationJob?.cancel()
        overviewJob?.cancel()
        artifactJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()

        activeConversationIdFlow.value = null
        restoreDraft(NEW_CONVERSATION_DRAFT_KEY)
        _awaitingDesktopInput.value = false
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _overview.value = null
        _openedArtifact.value = null
        _isLoadingOverview.value = false
        _isSending.value = false
        lastPersistedAssistantStepIndex = -1
    }

    fun setEngine(engine: EngineKind) {
        _selectedEngine.value = engine
    }

    fun updateDraft(text: String) {
        _draft.value = text
    }

    fun attachFromUri(context: Context, uri: Uri) {
        val localId = UUID.randomUUID().toString()
        val appContext = context.applicationContext
        val uriString = uri.toString()
        val placeholder = DraftAttachment(
            localId = localId,
            fileName = "Preparing…",
            mimeType = "application/octet-stream",
            status = AttachmentUploadStatus.UPLOADING,
            previewUri = uriString,
        )
        _attachments.update { it + placeholder }

        val job = viewModelScope.launch {
            try {
                val inspected = AttachmentReader.inspectUri(appContext, uri).getOrElse { err ->
                    _attachments.update { list -> list.filterNot { it.localId == localId } }
                    _snackbarMessage.value = err.message ?: "Failed to read attachment."
                    return@launch
                }

                _attachments.update { list ->
                    list.map { item ->
                        if (item.localId == localId) {
                            item.copy(
                                fileName = inspected.fileName,
                                mimeType = inspected.mimeType,
                                sizeBytes = inspected.sizeBytes,
                                previewUri = if (inspected.mimeType.startsWith("image/")) uriString else null,
                            )
                        } else {
                            item
                        }
                    }
                }

                repository.uploadFromUri(
                    context = appContext,
                    uri = uri,
                    fileName = inspected.fileName,
                    mimeType = inspected.mimeType,
                    sizeBytes = inspected.sizeBytes,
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
            } finally {
                uploadJobsByLocalId.remove(localId)
            }
        }
        uploadJobsByLocalId[localId] = job
    }

    fun removeAttachment(localId: String) {
        uploadJobsByLocalId.remove(localId)?.cancel()
        _attachments.update { list -> list.filterNot { it.localId == localId } }
    }

    fun sendPrompt(
        projectId: String?,
        modelId: String?,
        effort: EffortLevel?,
    ) {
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
        val targetConversationId = activeConversationIdFlow.value

        // Clear composer immediately & insert optimistic user bubble (<16ms feedback)
        _draft.value = ""
        _attachments.value = emptyList()
        savedDraftsByKey.remove(targetConversationId ?: NEW_CONVERSATION_DRAFT_KEY)

        val pendingLocalId = UUID.randomUUID().toString()
        val optimistic = PendingUserMessage(
            localId = pendingLocalId,
            conversationId = targetConversationId,
            content = prompt,
            attachmentCount = uploadIds.size,
            attachments = currentAttachments,
            projectId = projectId,
            modelId = modelId,
            effort = effort,
            status = PendingSendStatus.SENDING,
        )
        _pendingMessages.update { it + optimistic }
        dispatchPendingMessage(optimistic)
    }

    fun retryPendingMessage(localId: String) {
        val failed = _pendingMessages.value.firstOrNull { it.localId == localId } ?: return
        val retrying = failed.copy(status = PendingSendStatus.SENDING, errorMessage = null)
        _pendingMessages.update { list ->
            list.map { if (it.localId == localId) retrying else it }
        }
        dispatchPendingMessage(retrying)
    }

    fun editFailedMessage(localId: String) {
        val failed = _pendingMessages.value.firstOrNull { it.localId == localId } ?: return
        _pendingMessages.update { list -> list.filterNot { it.localId == localId } }
        if (_draft.value.isBlank()) {
            _draft.value = failed.content
        }
        if (_attachments.value.isEmpty() && failed.attachments.isNotEmpty()) {
            _attachments.value = failed.attachments
        }
    }

    fun dismissPendingMessage(localId: String) {
        _pendingMessages.update { list -> list.filterNot { it.localId == localId } }
    }

    private fun dispatchPendingMessage(message: PendingUserMessage) {
        val uploadIds = readyUploadIds(message.attachments)
        viewModelScope.launch {
            _isSending.value = true
            try {
                val activeId = message.conversationId
                if (activeId == null) {
                    val effectiveProjectId = message.projectId?.takeIf {
                        it.isNotBlank() && it != AppViewModel.UNASSIGNED_PROJECT_ID
                    }
                    repository.createConversation(
                        engine = _selectedEngine.value,
                        projectId = effectiveProjectId,
                        model = message.modelId,
                        effort = message.effort?.wireValue,
                        prompt = message.content,
                        attachmentIds = uploadIds,
                    ).onSuccess { created ->
                        // Re-bind optimistic bubble to the newly created conversation ID
                        _pendingMessages.update { list ->
                            list.map {
                                if (it.localId == message.localId) {
                                    it.copy(conversationId = created.id)
                                } else {
                                    it
                                }
                            }
                        }
                        if (activeConversationIdFlow.value == null) {
                            activeConversationIdFlow.value = created.id
                        }
                        if (created.engine == EngineKind.LIVE_AGY2) {
                            startPendingTurnGrace()
                        }
                        repository.refreshTranscript(created.id)
                        repository.watchConversation(created.id)
                    }.onFailure { err ->
                        markPendingFailed(
                            message.localId,
                            err.message ?: "Failed to start conversation.",
                        )
                    }
                } else {
                    repository.sendMessage(
                        conversationId = activeId,
                        content = message.content,
                        model = message.modelId,
                        effort = message.effort?.wireValue,
                        attachmentIds = uploadIds,
                    ).onSuccess {
                        if (_selectedEngine.value == EngineKind.LIVE_AGY2) {
                            startPendingTurnGrace()
                        }
                        repository.refreshTranscript(activeId)
                    }.onFailure { err ->
                        markPendingFailed(
                            message.localId,
                            err.message ?: "Failed to send message.",
                        )
                    }
                }
            } finally {
                _isSending.value = _pendingMessages.value.any { it.status == PendingSendStatus.SENDING }
            }
        }
    }

    private fun markPendingFailed(localId: String, errorMsg: String) {
        _pendingMessages.update { list ->
            list.map { item ->
                if (item.localId == localId) {
                    item.copy(status = PendingSendStatus.FAILED, errorMessage = errorMsg)
                } else {
                    item
                }
            }
        }
        _snackbarMessage.value = errorMsg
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
        val pending = _permissionQueue.value.firstOrNull() ?: return
        if (_isSubmittingInteractive.value) return
        _isSubmittingInteractive.value = true
        viewModelScope.launch {
            try {
                repository.respondToPermission(
                    conversationId = pending.conversationId,
                    requestId = pending.requestId,
                    decision = decision,
                ).onSuccess {
                    _permissionQueue.update { q -> q.filterNot { it.requestId == pending.requestId } }
                }.onFailure { err ->
                    if (err is BridgeApiException && err.statusCode == 404) {
                        _permissionQueue.update { q -> q.filterNot { it.requestId == pending.requestId } }
                        _snackbarMessage.value = "Permission request already expired."
                    } else {
                        _snackbarMessage.value = err.message ?: "Failed to submit permission decision."
                    }
                }
            } finally {
                _isSubmittingInteractive.value = false
            }
        }
    }

    fun respondToElicitation(answers: Map<String, JsonElement>) {
        val pending = _elicitationQueue.value.firstOrNull() ?: return
        if (_isSubmittingInteractive.value) return
        _isSubmittingInteractive.value = true
        viewModelScope.launch {
            try {
                repository.respondToElicitation(
                    conversationId = pending.conversationId,
                    requestId = pending.requestId,
                    answers = answers,
                ).onSuccess {
                    _elicitationQueue.update { q -> q.filterNot { it.requestId == pending.requestId } }
                }.onFailure { err ->
                    if (err is BridgeApiException && err.statusCode == 404) {
                        _elicitationQueue.update { q -> q.filterNot { it.requestId == pending.requestId } }
                        _snackbarMessage.value = "Question already expired."
                    } else {
                        _snackbarMessage.value = err.message ?: "Failed to submit answer."
                    }
                }
            } finally {
                _isSubmittingInteractive.value = false
            }
        }
    }

    fun refreshOverview() {
        val conversationId = activeConversationIdFlow.value ?: return
        overviewJob?.cancel()
        _isLoadingOverview.value = true

        overviewJob = viewModelScope.launch {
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
                if (activeConversationIdFlow.value == conversationId) {
                    _isLoadingOverview.value = false
                }
            }
        }
    }

    fun openArtifact(path: String) {
        val conversationId = activeConversationIdFlow.value ?: return
        val existingMeta = _overview.value?.artifacts?.firstOrNull { it.path == path }
        val fileName = existingMeta?.name?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path }
        val initialMime = existingMeta?.mimeType?.takeIf { it.isNotBlank() } ?: "text/plain"

        artifactJob?.cancel()
        _openedArtifact.value = OpenedArtifactUi(
            path = path,
            name = fileName,
            mimeType = initialMime,
            isLoading = true,
        )

        artifactJob = viewModelScope.launch {
            repository.getArtifactContent(conversationId, path)
                .onSuccess { (responseMime, bytes) ->
                    if (activeConversationIdFlow.value != conversationId) {
                        return@onSuccess
                    }
                    val resolvedMime = responseMime.ifBlank { initialMime }
                    val isText = isTextArtifact(resolvedMime, path)
                    val isImage = isImageArtifact(resolvedMime, path)
                    val decoded = withContext(Dispatchers.Default) {
                        when {
                            isText -> bytes.decodeToString() to null
                            isImage -> null to decodePreviewBitmap(bytes)
                            else -> null to null
                        }
                    }
                    if (activeConversationIdFlow.value != conversationId) {
                        return@onSuccess
                    }
                    _openedArtifact.value = OpenedArtifactUi(
                        path = path,
                        name = fileName,
                        mimeType = resolvedMime,
                        textContent = decoded.first,
                        imageBitmap = decoded.second,
                        isLoading = false,
                        error = when {
                            decoded.first != null || decoded.second != null -> null
                            isImage -> "Unable to decode image artifact ($resolvedMime)."
                            else -> "Binary preview ($resolvedMime, ${bytes.size} bytes) is not supported."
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
        artifactJob?.cancel()
        artifactJob = null
        _openedArtifact.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    private fun resetAllOnLogout() {
        openConversationJob?.cancel()
        overviewJob?.cancel()
        artifactJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()
        uploadJobsByLocalId.values.forEach { it.cancel() }
        uploadJobsByLocalId.clear()
        savedDraftsByKey.clear()

        activeConversationIdFlow.value = null
        _selectedEngine.value = EngineKind.LIVE_AGY2
        _draft.value = ""
        _attachments.value = emptyList()
        _pendingMessages.value = emptyList()
        _isSending.value = false
        _awaitingDesktopInput.value = false
        _overview.value = null
        _openedArtifact.value = null
        _isLoadingOverview.value = false
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _isSubmittingInteractive.value = false
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        activeConversationIdFlow.value?.let { repository.unwatchConversation(it) }
        super.onCleared()
    }

    private fun decodePreviewBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / 2 >= 2048) {
            sample *= 2
            longest /= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()

    private fun isImageArtifact(mimeType: String, path: String): Boolean {
        val lower = mimeType.lowercase()
        if (lower.startsWith("image/") && lower != "image/svg+xml") return true
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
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
        const val STREAM_FLUSH_INTERVAL_MS = 33L
        const val PENDING_TURN_GRACE_MS = 4_000L
        const val NEW_CONVERSATION_DRAFT_KEY = "__new__"
        val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
        val TEXT_EXTENSIONS = setOf(
            "md", "markdown", "txt", "json", "yaml", "yml", "toml",
            "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py",
            "rs", "go", "c", "cpp", "h", "hpp", "cs", "swift",
            "xml", "html", "css", "scss", "sh", "bash", "ps1",
            "sql", "gradle", "properties", "env", "log", "csv",
        )
    }
}
