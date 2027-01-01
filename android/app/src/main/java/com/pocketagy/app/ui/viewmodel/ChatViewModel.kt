package com.pocketagy.app.ui.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.akagi.AkagiTimerEngine
import com.pocketagy.app.core.media.AttachmentReader
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.ContextUsage
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.StepAttachment
import com.pocketagy.app.core.model.StepQuoteInput
import com.pocketagy.app.core.model.SubagentDetailResponse
import com.pocketagy.app.core.model.SubagentItem
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.network.BridgeApiException
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.storage.SettingsStore
import com.pocketagy.app.data.PocketAgyRepository
import com.pocketagy.app.ui.chat.ChatDisplayItem
import com.pocketagy.app.ui.chat.TranscriptDisplayNormalizer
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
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

data class LightboxImageUi(
    val title: String,
    val subtitle: String? = null,
    val mimeType: String = "image/png",
    val bitmap: Bitmap? = null,
    val rawBytes: ByteArray? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

data class OpenedSubagentUi(
    val conversationId: String,
    val role: String,
    val typeName: String? = null,
    val status: String = "done",
    val detail: SubagentDetailResponse? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

@Immutable
data class ChatChromeState(
    val activeConversationId: String? = null,
    val selectedEngine: EngineKind = EngineKind.LIVE_AGY2,
    val activityPhase: ActivityPhase = ActivityPhase.IDLE,
    val activeBackgroundTaskCount: Int = 0,
    val permissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
    val isPermissionModeFromSettings: Boolean = true,
    val contextUsage: ContextUsage? = null,
    val queuedMessages: List<QueuedMessageItem> = emptyList(),
    val awaitingDesktopInput: Boolean = false,
    val isPendingTurn: Boolean = false,
    val artifactCount: Int = 0,
    val snackbarMessage: String? = null,
)

@Immutable
data class ChatDraftState(
    val draft: String = "",
    val attachments: List<DraftAttachment> = emptyList(),
    val quotes: List<StepQuoteInput> = emptyList(),
    val isSending: Boolean = false,
)

@Immutable
data class ChatTranscriptState(
    val conversationId: String? = null,
    val steps: List<TranscriptStep> = emptyList(),
    val displayItems: List<ChatDisplayItem> = emptyList(),
    val pendingMessages: List<PendingUserMessage> = emptyList(),
    val hasOlderSteps: Boolean = false,
    val isLoadingOlder: Boolean = false,
    val isLoading: Boolean = false,
)

data class ChatOverlayState(
    val overview: ConversationOverview? = null,
    val isLoadingOverview: Boolean = false,
    val openedArtifact: OpenedArtifactUi? = null,
    val openedSubagent: OpenedSubagentUi? = null,
    val lightboxImage: LightboxImageUi? = null,
    val pendingPermission: ServerFrame.AcpPermissionRequestFrame? = null,
    val pendingPermissionCount: Int = 0,
    val pendingElicitation: ServerFrame.AcpElicitationRequestFrame? = null,
    val pendingElicitationCount: Int = 0,
    val isSubmittingInteractive: Boolean = false,
    val isRollingBack: Boolean = false,
    val recoveringTimerId: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
    private val settingsStore: SettingsStore,
    private val akagiTimerEngine: AkagiTimerEngine,
) : ViewModel() {

    private val activeConversationIdFlow = MutableStateFlow<String?>(null)
    private val _selectedEngine = MutableStateFlow(EngineKind.LIVE_AGY2)
    private val _activityPhase = MutableStateFlow(ActivityPhase.IDLE)
    private val _activeBackgroundTaskCount = MutableStateFlow(0)
    private val _sessionPermissionMode = MutableStateFlow<PermissionMode?>(null)
    private val _contextUsage = MutableStateFlow<ContextUsage?>(null)
    private val _queuedMessages = MutableStateFlow<List<QueuedMessageItem>>(emptyList())
    private val _draft = MutableStateFlow("")
    private val _attachments = MutableStateFlow<List<DraftAttachment>>(emptyList())
    private val _draftQuotes = MutableStateFlow<List<StepQuoteInput>>(emptyList())
    private val _isSending = MutableStateFlow(false)
    private val _awaitingDesktopInput = MutableStateFlow(false)
    private val _isPendingTurn = MutableStateFlow(false)
    private val _overview = MutableStateFlow<ConversationOverview?>(null)
    private val _isLoadingOverview = MutableStateFlow(false)
    private val _openedArtifact = MutableStateFlow<OpenedArtifactUi?>(null)
    private val _openedSubagent = MutableStateFlow<OpenedSubagentUi?>(null)
    private val _lightboxImage = MutableStateFlow<LightboxImageUi?>(null)
    private val _streamingStep = MutableStateFlow<TranscriptStep?>(null)
    private val _pendingMessages = MutableStateFlow<List<PendingUserMessage>>(emptyList())
    private val _permissionQueue = MutableStateFlow<List<ServerFrame.AcpPermissionRequestFrame>>(emptyList())
    private val _elicitationQueue = MutableStateFlow<List<ServerFrame.AcpElicitationRequestFrame>>(emptyList())
    private val _isSubmittingInteractive = MutableStateFlow(false)
    private val _isRollingBack = MutableStateFlow(false)
    private val _recoveringTimerId = MutableStateFlow<String?>(null)
    private val _snackbarMessage = MutableStateFlow<String?>(null)
    private val _transcriptWindowLimit = MutableStateFlow(INITIAL_TRANSCRIPT_WINDOW)
    private val _isLoadingOlder = MutableStateFlow(false)
    private val _hasOlderOnBridge = MutableStateFlow(false)

    // Byte-bounded 8 MB thumbnail bitmap cache (prevents OOM on high-res image chats)
    private val mediaThumbnailCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }
    private var lightboxJob: Job? = null
    private var subagentJob: Job? = null
    private var loadOlderJob: Job? = null

    /** Per-conversation draft/attachment cache so switching chats never destroys typed prompts. */
    private val savedDraftsByKey = mutableMapOf<String, Pair<String, List<DraftAttachment>>>()
    private val uploadJobsByLocalId = mutableMapOf<String, Job>()

    private var openConversationJob: Job? = null
    private var overviewJob: Job? = null
    private var artifactJob: Job? = null
    private var pendingTurnGraceJob: Job? = null
    private var inFlightSendCount: Int = 0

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
        val displayItems: List<ChatDisplayItem>,
        val hasOlderCached: Boolean,
        val isLoading: Boolean,
    )

    private val loadedTranscriptFlow: Flow<LoadedTranscript> =
        combine(activeConversationIdFlow, _transcriptWindowLimit) { convId, limit ->
            convId to limit
        }.flatMapLatest { (conversationId, limit) ->
            if (conversationId == null) {
                flowOf(
                    LoadedTranscript(
                        conversationId = null,
                        steps = emptyList(),
                        displayItems = emptyList(),
                        hasOlderCached = false,
                        isLoading = false,
                    ),
                )
            } else {
                repository.observeRecentTranscript(conversationId, limit)
                    .map { steps ->
                        val displayItems = TranscriptDisplayNormalizer.buildDisplayItems(steps)
                        val oldestIdx = steps.firstOrNull()?.stepIndex ?: 0
                        LoadedTranscript(
                            conversationId = conversationId,
                            steps = steps,
                            displayItems = displayItems,
                            hasOlderCached = steps.size >= limit && oldestIdx > 0,
                            isLoading = false,
                        )
                    }
                    .flowOn(Dispatchers.Default)
                    .onStart {
                        emit(
                            LoadedTranscript(
                                conversationId = conversationId,
                                steps = emptyList(),
                                displayItems = emptyList(),
                                hasOlderCached = false,
                                isLoading = true,
                            ),
                        )
                    }
            }
        }

    val transcriptState: StateFlow<ChatTranscriptState> = combine(
        loadedTranscriptFlow,
        _pendingMessages,
        _isLoadingOlder,
        _hasOlderOnBridge,
    ) { loaded, pending, loadingOlder, hasOlderBridge ->
        val relevantPending = pending.filter { msg ->
            msg.conversationId == loaded.conversationId
        }
        val persistedUserContents = loaded.steps
            .asSequence()
            .filter { it.role == "user" }
            .mapNotNull { it.content?.trim() }
            .toList()
        val reconciledPending = relevantPending.filter { msg ->
            if (msg.status == PendingSendStatus.FAILED) {
                true
            } else {
                val tailUsers = persistedUserContents.takeLast(6)
                val expected = msg.content.trim()
                tailUsers.none { persisted ->
                    persisted == expected ||
                        persisted.startsWith(expected) ||
                        persisted.endsWith(expected) ||
                        persisted.replace("@[Quote]", "").trim() == expected
                }
            }
        }

        ChatTranscriptState(
            conversationId = loaded.conversationId,
            steps = loaded.steps,
            displayItems = loaded.displayItems,
            pendingMessages = reconciledPending,
            hasOlderSteps = loaded.hasOlderCached || hasOlderBridge,
            isLoadingOlder = loadingOlder,
            isLoading = loaded.isLoading && loaded.steps.isEmpty() && reconciledPending.isEmpty(),
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ChatTranscriptState(),
        )

    val streamingState: StateFlow<TranscriptStep?> = _streamingStep.asStateFlow()

    /** Lean boolean for root lifecycle & background monitor keep-alive (avoids recomposing root on draft/queue changes). */
    val hasActiveSessionWork: StateFlow<Boolean> = combine(
        _isPendingTurn,
        _isSending,
        _activityPhase,
        _activeBackgroundTaskCount,
    ) { pendingTurn, sending, phase, bgCount ->
        pendingTurn || sending || phase != ActivityPhase.IDLE || bgCount > 0
    }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = false,
        )

    val draftState: StateFlow<ChatDraftState> = combine(
        _draft,
        _attachments,
        _draftQuotes,
        _isSending,
    ) { draft, attachments, quotes, isSending ->
        ChatDraftState(
            draft = draft,
            attachments = attachments,
            quotes = quotes,
            isSending = isSending,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatDraftState(),
    )

    private data class ActivityBundle(
        val phase: ActivityPhase,
        val bgCount: Int,
        val permissionMode: PermissionMode,
        val isFromSettings: Boolean,
        val contextUsage: ContextUsage?,
        val queuedMessages: List<QueuedMessageItem>,
    )

    private val activityBundleFlow: Flow<ActivityBundle> = combine(
        _activityPhase,
        _activeBackgroundTaskCount,
        combine(_sessionPermissionMode, settingsStore.settings) { sessionMode, settings ->
            val effective = sessionMode ?: settings.defaultPermissionMode
            val fromSettings = sessionMode == null || sessionMode == settings.defaultPermissionMode
            effective to fromSettings
        },
        _contextUsage,
        _queuedMessages,
    ) { phase, bgCount, (permMode, fromSettings), usage, queue ->
        ActivityBundle(
            phase = phase,
            bgCount = bgCount,
            permissionMode = permMode,
            isFromSettings = fromSettings,
            contextUsage = usage,
            queuedMessages = queue,
        )
    }

    val chromeState: StateFlow<ChatChromeState> = combine(
        activeConversationIdFlow,
        _selectedEngine,
        combine(_awaitingDesktopInput, _isPendingTurn) { a, p -> a to p },
        combine(_overview, _snackbarMessage) { ov, msg -> (ov?.artifacts?.size ?: 0) to msg },
        activityBundleFlow,
    ) { convId, engine, (awaitingDesktop, pendingTurn), (artifactCount, snackbar), activity ->
        ChatChromeState(
            activeConversationId = convId,
            selectedEngine = engine,
            activityPhase = activity.phase,
            activeBackgroundTaskCount = activity.bgCount,
            permissionMode = activity.permissionMode,
            isPermissionModeFromSettings = activity.isFromSettings,
            contextUsage = activity.contextUsage,
            queuedMessages = activity.queuedMessages,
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
        combine(_openedArtifact, _openedSubagent, _lightboxImage) { art, sub, img -> Triple(art, sub, img) },
        combine(_permissionQueue, _elicitationQueue, _isSubmittingInteractive, _isRollingBack) { perms, elicits, busy, rolling ->
            Quad(perms, elicits, busy, rolling)
        },
        _recoveringTimerId,
    ) { overview, loadingOverview, (artifact, subagent, lightbox), (perms, elicits, busy, rolling), recoveringId ->
        ChatOverlayState(
            overview = overview,
            isLoadingOverview = loadingOverview,
            openedArtifact = artifact,
            openedSubagent = subagent,
            lightboxImage = lightbox,
            pendingPermission = perms.firstOrNull(),
            pendingPermissionCount = perms.size,
            pendingElicitation = elicits.firstOrNull(),
            pendingElicitationCount = elicits.size,
            isSubmittingInteractive = busy,
            isRollingBack = rolling,
            recoveringTimerId = recoveringId,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatOverlayState(),
    )

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    init {
        // Reset all conversation/draft state cleanly on unpair/logout OR host profile hotswap
        viewModelScope.launch {
            var lastHostKey: String? = null
            repository.connection.collect { config ->
                val currentKey = if (config.isPaired) {
                    "${config.activeProfileId.orEmpty()}|${config.baseUrl}|${config.deviceId.orEmpty()}"
                } else {
                    null
                }
                if (lastHostKey != null && currentKey != lastHostKey) {
                    resetAllOnLogout()
                }
                lastHostKey = currentKey
            }
        }

        viewModelScope.launch {
            repository.liveFrames.collect { frame ->
                handleLiveFrame(frame)
            }
        }

        // Side-effect-free reconciliation of optimistic pending bubbles & streaming handoff
        viewModelScope.launch {
            loadedTranscriptFlow.collect { loaded ->
                if (loaded.isLoading) return@collect
                val convId = loaded.conversationId
                val currentPending = _pendingMessages.value.filter {
                    it.conversationId == convId && it.status == PendingSendStatus.SENDING
                }
                if (currentPending.isNotEmpty()) {
                    val tailUsers = loaded.steps
                        .asSequence()
                        .filter { it.role == "user" }
                        .mapNotNull { it.content?.trim() }
                        .toList()
                        .takeLast(6)
                    val matchedIds = currentPending.mapNotNull { msg ->
                        val expected = msg.content.trim()
                        val matched = tailUsers.any { persisted ->
                            persisted == expected ||
                                persisted.startsWith(expected) ||
                                persisted.endsWith(expected) ||
                                persisted.replace("@[Quote]", "").trim() == expected
                        }
                        if (matched) msg.localId else null
                    }.toHashSet()
                    if (matchedIds.isNotEmpty()) {
                        _pendingMessages.update { list -> list.filterNot { it.localId in matchedIds } }
                    }
                }

                val maxAssistantIdx = loaded.steps
                    .asSequence()
                    .filter { it.role == "assistant" }
                    .maxOfOrNull { it.stepIndex } ?: -1
                if (awaitingPersistedHandoff) {
                    if (maxAssistantIdx > lastPersistedAssistantStepIndex) {
                        clearStreamingBuffer()
                    }
                } else {
                    lastPersistedAssistantStepIndex = maxAssistantIdx
                }
            }
        }
    }

    private fun handleLiveFrame(frame: ServerFrame) {
        val activeId = activeConversationIdFlow.value
        when (frame) {
            is ServerFrame.ConversationStateFrame -> {
                if (frame.conversationId == activeId) {
                    _awaitingDesktopInput.value = frame.awaitingDesktopInput
                    val resolvedPhase = frame.activityPhase ?: when {
                        frame.runState == RunState.RUNNING -> ActivityPhase.FOREGROUND_BUSY
                        frame.activeBackgroundTaskCount > 0 -> ActivityPhase.BACKGROUND_ONLY
                        else -> ActivityPhase.IDLE
                    }
                    _activityPhase.value = resolvedPhase
                    _activeBackgroundTaskCount.value = frame.activeBackgroundTaskCount
                    if (frame.permissionMode != null) {
                        _sessionPermissionMode.value = frame.permissionMode
                    }
                    if (frame.contextUsage != null) {
                        _contextUsage.value = frame.contextUsage
                    }
                    if (resolvedPhase == ActivityPhase.FOREGROUND_BUSY) {
                        clearPendingTurnGrace()
                    } else {
                        clearPendingTurnGrace()
                        clearStreamingBuffer()
                        if (resolvedPhase == ActivityPhase.IDLE) {
                            _permissionQueue.value = emptyList()
                            _elicitationQueue.value = emptyList()
                        }
                        if (inFlightSendCount == 0) {
                            _isSending.value = false
                        }
                    }
                }
            }

            is ServerFrame.ConversationQueueUpdatedFrame -> {
                if (frame.conversationId == activeId) {
                    _queuedMessages.value = frame.items
                }
            }

            is ServerFrame.TranscriptResetFrame -> {
                if (frame.conversationId == activeId) {
                    clearStreamingBuffer()
                    _permissionQueue.value = emptyList()
                    _elicitationQueue.value = emptyList()
                    lastPersistedAssistantStepIndex = frame.steps
                        .asSequence()
                        .filter { it.role == "assistant" }
                        .maxOfOrNull { it.stepIndex } ?: -1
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
                                    val expected = it.content.trim()
                                    it.conversationId == activeId &&
                                        it.status == PendingSendStatus.SENDING &&
                                        (stepText == expected || stepText.startsWith(expected))
                                }
                            }
                        }
                    } else if (frame.step.role == "assistant") {
                        clearPendingTurnGrace()
                        frame.step.contextUsage?.let { usage ->
                            if (usage.usedTokens > 0) _contextUsage.value = usage
                        }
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
            // Already open: trigger quiet incremental transcript catch-up + live run-state check
            viewModelScope.launch {
                launch { repository.refreshConversation(id) }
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
        subagentJob?.cancel()
        loadOlderJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()

        _transcriptWindowLimit.value = INITIAL_TRANSCRIPT_WINDOW
        _isLoadingOlder.value = false
        _hasOlderOnBridge.value = false
        activeConversationIdFlow.value = id
        restoreDraft(id)
        _draftQuotes.value = emptyList()
        _awaitingDesktopInput.value = false
        _activityPhase.value = ActivityPhase.IDLE
        _activeBackgroundTaskCount.value = 0
        _sessionPermissionMode.value = null
        _contextUsage.value = null
        _queuedMessages.value = emptyList()
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _overview.value = null
        _openedArtifact.value = null
        _openedSubagent.value = null
        _lightboxImage.value = null
        _isLoadingOverview.value = false
        lastPersistedAssistantStepIndex = -1

        openConversationJob = viewModelScope.launch {
            val summary = repository.conversations.first().firstOrNull { it.id == id }
            if (summary != null && activeConversationIdFlow.value == id) {
                _selectedEngine.value = summary.engine
                _activityPhase.value = summary.activityPhase ?: if (summary.runState == RunState.RUNNING) {
                    ActivityPhase.FOREGROUND_BUSY
                } else if (summary.activeBackgroundTaskCount > 0) {
                    ActivityPhase.BACKGROUND_ONLY
                } else {
                    ActivityPhase.IDLE
                }
                _activeBackgroundTaskCount.value = summary.activeBackgroundTaskCount
                summary.permissionMode?.let { _sessionPermissionMode.value = it }
                summary.contextUsage?.let { _contextUsage.value = it }
            }

            // When WS is CONNECTED, subscribe pushes fresh conversation.state & queue_updated automatically;
            // only fire parallel REST metadata/queue fetches when WS is disconnected or summary is missing.
            val socketLive = repository.socketState.value == SocketState.CONNECTED
            if (!socketLive || summary == null) {
                launch {
                    repository.refreshConversation(id).onSuccess { fresh ->
                        if (activeConversationIdFlow.value == id) {
                            _selectedEngine.value = fresh.engine
                            _activityPhase.value = fresh.activityPhase ?: if (fresh.runState == RunState.RUNNING) {
                                ActivityPhase.FOREGROUND_BUSY
                            } else if (fresh.activeBackgroundTaskCount > 0) {
                                ActivityPhase.BACKGROUND_ONLY
                            } else {
                                ActivityPhase.IDLE
                            }
                            _activeBackgroundTaskCount.value = fresh.activeBackgroundTaskCount
                            fresh.permissionMode?.let { _sessionPermissionMode.value = it }
                            fresh.contextUsage?.let { _contextUsage.value = it }
                        }
                    }
                }
                launch {
                    repository.listQueue(id).onSuccess { items ->
                        if (activeConversationIdFlow.value == id) {
                            _queuedMessages.value = items
                        }
                    }
                }
            }

            // Sequential: REST catch-up updates step cursor BEFORE WS subscribe so zero duplicate replay occurs
            repository.refreshTranscript(id).onSuccess { steps ->
                if (activeConversationIdFlow.value == id && _contextUsage.value == null) {
                    steps.lastOrNull { it.contextUsage != null && it.contextUsage.usedTokens > 0 }?.contextUsage
                        ?.let { _contextUsage.value = it }
                }
            }.onFailure { err ->
                if (activeConversationIdFlow.value == id) {
                    _snackbarMessage.value = err.message ?: "Failed to load transcript."
                }
            }
            if (activeConversationIdFlow.value == id) {
                repository.watchConversation(id)
            }
        }
    }

    fun loadOlderMessages() {
        val activeId = activeConversationIdFlow.value ?: return
        if (_isLoadingOlder.value) return
        loadOlderJob?.cancel()
        loadOlderJob = viewModelScope.launch {
            _isLoadingOlder.value = true
            try {
                val currentLimit = _transcriptWindowLimit.value
                val nextLimit = currentLimit + TRANSCRIPT_WINDOW_PAGE_STEP
                val cachedCount = repository.getCachedStepCount(activeId)
                val oldestVisibleIdx = transcriptState.value.steps.firstOrNull()?.stepIndex ?: 0
                if (cachedCount <= currentLimit && oldestVisibleIdx > 0) {
                    repository.loadOlderTranscriptSteps(
                        conversationId = activeId,
                        beforeStepIndex = oldestVisibleIdx,
                        limit = TRANSCRIPT_WINDOW_PAGE_STEP,
                    ).onSuccess { hasMore ->
                        _hasOlderOnBridge.value = hasMore
                    }
                }
                _transcriptWindowLimit.value = nextLimit
            } finally {
                _isLoadingOlder.value = false
            }
        }
    }

    fun refreshActiveTranscriptIfOpen() {
        val activeId = activeConversationIdFlow.value ?: return
        viewModelScope.launch {
            if (repository.socketState.value != SocketState.CONNECTED) {
                launch { repository.refreshConversation(activeId) }
            }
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
        subagentJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()

        activeConversationIdFlow.value = null
        restoreDraft(NEW_CONVERSATION_DRAFT_KEY)
        _draftQuotes.value = emptyList()
        _awaitingDesktopInput.value = false
        _activityPhase.value = ActivityPhase.IDLE
        _activeBackgroundTaskCount.value = 0
        _sessionPermissionMode.value = null
        _contextUsage.value = null
        _queuedMessages.value = emptyList()
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _overview.value = null
        _openedArtifact.value = null
        _openedSubagent.value = null
        _lightboxImage.value = null
        _isLoadingOverview.value = false
        inFlightSendCount = 0
        _isSending.value = false
        lastPersistedAssistantStepIndex = -1
    }

    fun setEngine(engine: EngineKind) {
        _selectedEngine.value = engine
    }

    fun updateDraft(text: String) {
        _draft.value = text
    }

    fun addDraftQuote(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val singleLine = cleaned.replace(Regex("\\s+"), " ")
        val preview = if (singleLine.length <= 46) singleLine else singleLine.take(45).trimEnd() + "…"
        _draftQuotes.update { it + StepQuoteInput(preview = preview, text = cleaned) }
    }

    fun removeDraftQuote(index: Int) {
        _draftQuotes.update { list ->
            if (index in list.indices) list.filterIndexed { idx, _ -> idx != index } else list
        }
    }

    fun setPermissionMode(mode: PermissionMode) {
        _sessionPermissionMode.value = mode
        if (mode == PermissionMode.TURBO) {
            _permissionQueue.value = emptyList()
        }
        val activeId = activeConversationIdFlow.value ?: return
        if (_selectedEngine.value != EngineKind.ACP) return
        viewModelScope.launch {
            repository.setPermissionMode(activeId, mode)
                .onSuccess {
                    _snackbarMessage.value = "Permissions set to ${mode.label}."
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to update permission mode."
                }
        }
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
        defaultPermissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
        forceImmediate: Boolean = false,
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
        // Intercept user-initiated /akagi summon slash command
        if (rawPrompt.equals("/akagi", ignoreCase = true) && uploadIds.isEmpty()) {
            _draft.value = ""
            savedDraftsByKey.remove(activeConversationIdFlow.value ?: NEW_CONVERSATION_DRAFT_KEY)
            summonAkagi(
                projectId = projectId,
                modelId = modelId,
                effort = effort,
                defaultPermissionMode = defaultPermissionMode,
            )
            return
        }
        val currentQuotes = _draftQuotes.value
        val prompt = rawPrompt.ifEmpty { "Please inspect the attached file(s)." }
        val targetConversationId = activeConversationIdFlow.value

        // If foreground agent work is actively running, 1-tap Send queues into the message card (native Agy 2.0 UX)
        val shouldQueue = targetConversationId != null &&
            !forceImmediate &&
            _activityPhase.value == ActivityPhase.FOREGROUND_BUSY

        // Clear composer immediately (<16ms feedback)
        _draft.value = ""
        _attachments.value = emptyList()
        _draftQuotes.value = emptyList()
        savedDraftsByKey.remove(targetConversationId ?: NEW_CONVERSATION_DRAFT_KEY)

        if (shouldQueue && targetConversationId != null) {
            viewModelScope.launch {
                repository.sendMessage(
                    conversationId = targetConversationId,
                    content = prompt,
                    model = modelId,
                    effort = effort?.wireValue,
                    attachmentIds = uploadIds,
                    deliveryMode = "queue",
                    quotes = currentQuotes,
                ).onSuccess { res ->
                    res.queuedItem?.let { item ->
                        _queuedMessages.update { list ->
                            if (list.any { it.id == item.id }) list else list + item
                        }
                    }
                }.onFailure { err ->
                    _draft.value = prompt
                    _attachments.value = currentAttachments
                    _draftQuotes.value = currentQuotes
                    _snackbarMessage.value = err.message ?: "Failed to queue message."
                }
            }
            return
        }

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
        val effectivePermMode = _sessionPermissionMode.value ?: defaultPermissionMode
        dispatchPendingMessage(
            message = optimistic,
            quotes = currentQuotes,
            permissionMode = effectivePermMode,
        )
    }

    fun sendDelayedPrompt(
        projectId: String?,
        modelId: String?,
        effort: EffortLevel?,
        delaySeconds: Int,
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
        val activeId = activeConversationIdFlow.value
        if (activeId == null) {
            _snackbarMessage.value = "Start a conversation first to schedule a delayed message."
            return
        }
        val currentQuotes = _draftQuotes.value
        val prompt = rawPrompt.ifEmpty { "Please inspect the attached file(s)." }

        _draft.value = ""
        _attachments.value = emptyList()
        _draftQuotes.value = emptyList()
        savedDraftsByKey.remove(activeId)

        viewModelScope.launch {
            repository.sendMessage(
                conversationId = activeId,
                content = prompt,
                model = modelId,
                effort = effort?.wireValue,
                attachmentIds = uploadIds,
                deliveryMode = "delayed",
                delaySeconds = delaySeconds.coerceIn(5, 86_400),
                quotes = currentQuotes,
            ).onSuccess { res ->
                res.queuedItem?.let { item ->
                    _queuedMessages.update { list ->
                        if (list.any { it.id == item.id }) list else list + item
                    }
                }
            }.onFailure { err ->
                _draft.value = prompt
                _attachments.value = currentAttachments
                _draftQuotes.value = currentQuotes
                _snackbarMessage.value = err.message ?: "Failed to schedule delayed message."
            }
        }
    }

    fun sendQueuedNow(itemId: String) {
        val activeId = activeConversationIdFlow.value ?: return
        viewModelScope.launch {
            repository.sendQueuedNow(activeId, itemId)
                .onSuccess {
                    _queuedMessages.update { list -> list.filterNot { it.id == itemId } }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to send queued message."
                }
        }
    }

    fun editQueuedToComposer(item: QueuedMessageItem) {
        val activeId = activeConversationIdFlow.value ?: return
        viewModelScope.launch {
            repository.cancelQueuedItem(activeId, item.id)
                .onSuccess {
                    _queuedMessages.update { list -> list.filterNot { it.id == item.id } }
                    _draft.value = if (_draft.value.isBlank()) item.content else "${_draft.value}\n${item.content}"
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to edit queued message."
                }
        }
    }

    fun cancelQueuedItem(itemId: String) {
        val activeId = activeConversationIdFlow.value ?: return
        viewModelScope.launch {
            repository.cancelQueuedItem(activeId, itemId)
                .onSuccess {
                    _queuedMessages.update { list -> list.filterNot { it.id == itemId } }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to cancel queued message."
                }
        }
    }

    fun rollbackToStep(targetStepIndex: Int, restoreToComposer: Boolean = true) {
        val activeId = activeConversationIdFlow.value ?: return
        if (_isRollingBack.value) return
        _isRollingBack.value = true
        viewModelScope.launch {
            try {
                repository.rollbackToStep(activeId, targetStepIndex)
                    .onSuccess { res ->
                        clearStreamingBuffer()
                        _permissionQueue.value = emptyList()
                        _elicitationQueue.value = emptyList()
                        _queuedMessages.value = emptyList()
                        _activityPhase.value = ActivityPhase.IDLE
                        _activeBackgroundTaskCount.value = 0
                        if (restoreToComposer && !res.restoredText.isNullOrBlank()) {
                            _draft.value = res.restoredText
                        }
                        _snackbarMessage.value = if (restoreToComposer) {
                            "Rolled back — edit and resend when ready."
                        } else {
                            "Conversation rolled back."
                        }
                    }
                    .onFailure { err ->
                        _snackbarMessage.value = err.message ?: "Unable to roll back message."
                    }
            } finally {
                _isRollingBack.value = false
            }
        }
    }

    suspend fun loadConversationMediaBitmap(
        conversationId: String,
        mediaId: String,
    ): Bitmap? {
        val key = "$conversationId|$mediaId"
        mediaThumbnailCache.get(key)?.let { return it }
        val result = repository.getConversationMediaBytes(conversationId, mediaId).getOrNull() ?: return null
        val bmp = withContext(Dispatchers.Default) { decodeThumbnailBitmap(result.second, maxEdge = 640) }
        if (bmp != null) {
            mediaThumbnailCache.put(key, bmp)
        }
        return bmp
    }

    fun openAttachmentLightbox(
        conversationId: String,
        attachment: StepAttachment,
    ) {
        lightboxJob?.cancel()
        _lightboxImage.value = LightboxImageUi(
            title = attachment.fileName,
            subtitle = attachment.mimeType,
            mimeType = attachment.mimeType,
            isLoading = true,
        )
        lightboxJob = viewModelScope.launch {
            repository.getConversationMediaBytes(conversationId, attachment.mediaId)
                .onSuccess { (mime, bytes) ->
                    val bmp = withContext(Dispatchers.Default) { decodePreviewBitmap(bytes) }
                    _lightboxImage.value = LightboxImageUi(
                        title = attachment.fileName,
                        subtitle = mime,
                        mimeType = mime,
                        bitmap = bmp,
                        rawBytes = bytes,
                        isLoading = false,
                        error = if (bmp == null) "Unable to decode image." else null,
                    )
                }
                .onFailure { err ->
                    _lightboxImage.value = LightboxImageUi(
                        title = attachment.fileName,
                        subtitle = attachment.mimeType,
                        mimeType = attachment.mimeType,
                        isLoading = false,
                        error = err.message ?: "Failed to load image.",
                    )
                }
        }
    }

    fun openLocalImageLightbox(context: Context, uriString: String, fileName: String) {
        lightboxJob?.cancel()
        val appContext = context.applicationContext
        _lightboxImage.value = LightboxImageUi(title = fileName, isLoading = true)
        lightboxJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(Uri.parse(uriString))?.use { it.readBytes() }
                    bytes
                }.getOrNull()
            }
            val bmp = loaded?.let { withContext(Dispatchers.Default) { decodePreviewBitmap(it) } }
            _lightboxImage.value = LightboxImageUi(
                title = fileName,
                bitmap = bmp,
                rawBytes = loaded,
                isLoading = false,
                error = if (bmp == null) "Unable to open local preview." else null,
            )
        }
    }

    fun openProjectImageLightbox(projectId: String, relativePath: String) {
        lightboxJob?.cancel()
        val fileName = relativePath.substringAfterLast('/').ifBlank { relativePath }
        _lightboxImage.value = LightboxImageUi(
            title = fileName,
            subtitle = relativePath,
            isLoading = true,
        )
        lightboxJob = viewModelScope.launch {
            repository.getProjectFileRawBytes(projectId, relativePath)
                .onSuccess { (mime, bytes) ->
                    val bmp = withContext(Dispatchers.Default) { decodePreviewBitmap(bytes) }
                    _lightboxImage.value = LightboxImageUi(
                        title = fileName,
                        subtitle = relativePath,
                        mimeType = mime,
                        bitmap = bmp,
                        rawBytes = bytes,
                        isLoading = false,
                        error = if (bmp == null) "Unable to decode image ($mime)." else null,
                    )
                }
                .onFailure { err ->
                    _lightboxImage.value = LightboxImageUi(
                        title = fileName,
                        subtitle = relativePath,
                        isLoading = false,
                        error = err.message ?: "Failed to load image.",
                    )
                }
        }
    }

    fun closeLightbox() {
        lightboxJob?.cancel()
        lightboxJob = null
        _lightboxImage.value = null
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

    private fun dispatchPendingMessage(
        message: PendingUserMessage,
        quotes: List<StepQuoteInput> = emptyList(),
        permissionMode: PermissionMode? = null,
    ) {
        val uploadIds = readyUploadIds(message.attachments)
        viewModelScope.launch {
            inFlightSendCount += 1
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
                        permissionMode = if (_selectedEngine.value == EngineKind.ACP) permissionMode else null,
                        prompt = message.content,
                        attachmentIds = uploadIds,
                        quotes = quotes,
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
                        } else {
                            created.permissionMode?.let { _sessionPermissionMode.value = it }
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
                        deliveryMode = "immediate",
                        quotes = quotes,
                    ).onSuccess {
                        if (_selectedEngine.value == EngineKind.LIVE_AGY2) {
                            startPendingTurnGrace()
                        }
                        // When WS is CONNECTED, transcript.step streams directly; skip redundant REST round-trip
                        if (repository.socketState.value != SocketState.CONNECTED) {
                            repository.refreshTranscript(activeId)
                        }
                    }.onFailure { err ->
                        markPendingFailed(
                            message.localId,
                            err.message ?: "Failed to send message.",
                        )
                    }
                }
            } finally {
                inFlightSendCount = (inFlightSendCount - 1).coerceAtLeast(0)
                _isSending.value = inFlightSendCount > 0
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

    fun openSubagent(subagent: SubagentItem) {
        val parentId = activeConversationIdFlow.value ?: return
        val subId = subagent.conversationId?.takeIf { it.isNotBlank() } ?: return
        subagentJob?.cancel()
        _openedSubagent.value = OpenedSubagentUi(
            conversationId = subId,
            role = subagent.role,
            typeName = subagent.typeName,
            status = subagent.status,
            isLoading = true,
        )
        subagentJob = viewModelScope.launch {
            repository.getSubagentDetail(parentId, subId)
                .onSuccess { detail ->
                    if (activeConversationIdFlow.value != parentId) return@onSuccess
                    _openedSubagent.value = OpenedSubagentUi(
                        conversationId = subId,
                        role = detail.role,
                        typeName = detail.typeName ?: subagent.typeName,
                        status = detail.status,
                        detail = detail,
                        isLoading = false,
                    )
                }
                .onFailure { err ->
                    if (activeConversationIdFlow.value != parentId) return@onFailure
                    _openedSubagent.value = OpenedSubagentUi(
                        conversationId = subId,
                        role = subagent.role,
                        typeName = subagent.typeName,
                        status = subagent.status,
                        isLoading = false,
                        error = err.message ?: "Failed to load subagent activity.",
                    )
                }
        }
    }

    fun refreshOpenedSubagent() {
        val current = _openedSubagent.value ?: return
        openSubagent(
            SubagentItem(
                id = current.conversationId,
                role = current.role,
                typeName = current.typeName,
                status = current.status,
                conversationId = current.conversationId,
            ),
        )
    }

    fun closeSubagent() {
        subagentJob?.cancel()
        subagentJob = null
        _openedSubagent.value = null
    }

    fun summonAkagi(
        projectId: String? = null,
        modelId: String? = null,
        effort: EffortLevel? = null,
        defaultPermissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
        roomName: String? = null,
    ) {
        val activeId = activeConversationIdFlow.value
        if (activeId != null && _selectedEngine.value != EngineKind.ACP) {
            _snackbarMessage.value =
                "Summon Akagi works in Interactive ACP rooms. Start a new ACP chat to summon her."
            return
        }
        viewModelScope.launch {
            if (activeId != null) {
                repository.summonAkagi(roomId = activeId, name = roomName)
                    .onSuccess {
                        _snackbarMessage.value = "Summoned Akagi into this room (heartbeat unchanged)."
                        repository.refreshTranscript(activeId)
                    }
                    .onFailure { err ->
                        _snackbarMessage.value = err.message ?: "Failed to summon Akagi."
                    }
            } else {
                _selectedEngine.value = EngineKind.ACP
                val effectiveProjectId = projectId?.takeIf {
                    it.isNotBlank() && it != AppViewModel.UNASSIGNED_PROJECT_ID
                }
                repository.createConversation(
                    engine = EngineKind.ACP,
                    projectId = effectiveProjectId,
                    title = roomName ?: "Akagi Room",
                    model = modelId,
                    effort = effort?.wireValue,
                    permissionMode = _sessionPermissionMode.value ?: defaultPermissionMode,
                ).onSuccess { created ->
                    activeConversationIdFlow.value = created.id
                    repository.watchConversation(created.id)
                    repository.summonAkagi(roomId = created.id, name = roomName ?: created.title)
                        .onSuccess {
                            _snackbarMessage.value = "Created ACP room & summoned Akagi (heartbeat unchanged)."
                            repository.refreshTranscript(created.id)
                        }
                        .onFailure { err ->
                            _snackbarMessage.value = err.message ?: "Room created, but summon failed."
                        }
                }.onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to create Interactive ACP room."
                }
            }
        }
    }

    fun recoverTimer(timerId: String) {
        if (_recoveringTimerId.value != null) return
        viewModelScope.launch {
            _recoveringTimerId.value = timerId
            try {
                akagiTimerEngine.recoverTimer(timerId)
                    .onSuccess { msg ->
                        _snackbarMessage.value = msg
                        refreshOverview()
                    }
                    .onFailure { err ->
                        _snackbarMessage.value = err.message ?: "Unable to recover timer."
                    }
            } finally {
                _recoveringTimerId.value = null
            }
        }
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
        subagentJob?.cancel()
        lightboxJob?.cancel()
        loadOlderJob?.cancel()
        clearPendingTurnGrace()
        clearStreamingBuffer()
        uploadJobsByLocalId.values.forEach { it.cancel() }
        uploadJobsByLocalId.clear()
        savedDraftsByKey.clear()
        mediaThumbnailCache.evictAll()

        _transcriptWindowLimit.value = INITIAL_TRANSCRIPT_WINDOW
        _isLoadingOlder.value = false
        _hasOlderOnBridge.value = false
        activeConversationIdFlow.value = null
        _selectedEngine.value = EngineKind.LIVE_AGY2
        _activityPhase.value = ActivityPhase.IDLE
        _activeBackgroundTaskCount.value = 0
        _sessionPermissionMode.value = null
        _contextUsage.value = null
        _queuedMessages.value = emptyList()
        _draft.value = ""
        _attachments.value = emptyList()
        _draftQuotes.value = emptyList()
        _pendingMessages.value = emptyList()
        inFlightSendCount = 0
        _isSending.value = false
        _awaitingDesktopInput.value = false
        _overview.value = null
        _openedArtifact.value = null
        _openedSubagent.value = null
        _lightboxImage.value = null
        _isLoadingOverview.value = false
        _permissionQueue.value = emptyList()
        _elicitationQueue.value = emptyList()
        _isSubmittingInteractive.value = false
        _isRollingBack.value = false
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        activeConversationIdFlow.value?.let { repository.unwatchConversation(it) }
        super.onCleared()
    }

    private fun decodeThumbnailBitmap(bytes: ByteArray, maxEdge: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / 2 >= maxEdge) {
            sample *= 2
            longest /= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()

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
        const val STREAM_FLUSH_INTERVAL_MS = 16L
        const val PENDING_TURN_GRACE_MS = 4_000L
        const val INITIAL_TRANSCRIPT_WINDOW = 80
        const val TRANSCRIPT_WINDOW_PAGE_STEP = 80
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
