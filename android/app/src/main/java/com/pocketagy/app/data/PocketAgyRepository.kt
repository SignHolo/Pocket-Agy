package com.pocketagy.app.data

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.pocketagy.app.core.model.AutomationItem
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.CreateConversationRequest
import com.pocketagy.app.core.model.CrowdControlRunItem
import com.pocketagy.app.core.model.ElicitationAnswerRequest
import com.pocketagy.app.core.model.EngineCapabilities
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.HostStatus
import com.pocketagy.app.core.model.ModelOption
import com.pocketagy.app.core.model.PairExchangeResponse
import com.pocketagy.app.core.model.PairedDevice
import com.pocketagy.app.core.model.PluginItem
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.SendMessageRequest
import com.pocketagy.app.core.model.SendMessageResponse
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.StagedUpload
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.model.UpdateConversationRequest
import com.pocketagy.app.core.model.UpdateProjectRequest
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.network.BridgeApiException
import com.pocketagy.app.core.network.BridgeWebSocket
import com.pocketagy.app.core.network.NetworkMonitor
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.network.suspendRunCatching
import com.pocketagy.app.core.storage.CachedConversationEntity
import com.pocketagy.app.core.storage.CachedProjectEntity
import com.pocketagy.app.core.storage.CachedTranscriptStepEntity
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.PocketAgyDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PocketAgyRepository @Inject constructor(
    private val api: BridgeApiClient,
    private val socket: BridgeWebSocket,
    private val networkMonitor: NetworkMonitor,
    private val connectionStore: ConnectionStore,
    private val db: PocketAgyDatabase,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = db.dao()
    private val stringListSerializer = ListSerializer(String.serializer())

    /**
     * In-memory decoded TranscriptStep cache keyed by `conversationId|stepIndex|payloadHash`
     * so Room invalidations only JSON-decode newly added or modified steps instead of
     * re-parsing the entire transcript on every step arrival.
     */
    private val decodedStepCache = LruCache<String, TranscriptStep>(512)

    /** Micro-batch queue for incoming WebSocket transcript steps (flushed every ~35ms). */
    private val pendingStepWrites = Channel<CachedTranscriptStepEntity>(Channel.UNLIMITED)

    val connection: SharedFlow<ConnectionConfig> = connectionStore.connectionFlow
    val isConnectionHydrated: StateFlow<Boolean> = connectionStore.isHydrated
    val socketState: StateFlow<SocketState> = socket.connectionState
    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline
    val liveFrames: SharedFlow<ServerFrame> = socket.frames

    val projects: Flow<List<ProjectItem>> = dao.observeProjects()
        .map { entities -> entities.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    val conversations: Flow<List<ConversationSummary>> = dao.observeActiveConversations()
        .map { entities -> entities.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    init {
        scope.launch {
            socket.frames.collect { frame ->
                handleIncomingFrame(frame)
            }
        }
        scope.launch {
            drainStepWriteBatches()
        }
        scope.launch {
            networkMonitor.networkAvailableEvents.collect {
                socket.onNetworkAvailable()
            }
        }
    }

    fun observeTranscript(conversationId: String): Flow<List<TranscriptStep>> =
        dao.observeSteps(conversationId)
            .map { entities ->
                entities.mapNotNull { entity ->
                    val cacheKey = "${entity.conversationId}|${entity.stepIndex}|${entity.payloadJson.hashCode()}"
                    decodedStepCache.get(cacheKey) ?: runCatching {
                        json.decodeFromString(TranscriptStep.serializer(), entity.payloadJson)
                    }.getOrNull()?.also { decoded ->
                        decodedStepCache.put(cacheKey, decoded)
                    }
                }
            }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> =
        suspendRunCatching {
            val normalizedUrl = baseUrl.trim().trimEnd('/')
            api.checkHealth(normalizedUrl).getOrThrow()
        }

    suspend fun pair(
        baseUrl: String,
        pin: String,
        deviceName: String,
    ): Result<PairExchangeResponse> = suspendRunCatching {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        api.checkHealth(normalizedUrl).getOrThrow()
        val exchange = api.exchangePin(
            baseUrl = normalizedUrl,
            pin = pin.trim(),
            deviceName = deviceName.trim(),
        ).getOrThrow()

        connectionStore.saveConnection(
            baseUrl = normalizedUrl,
            accessToken = exchange.accessToken,
            hostName = exchange.hostName,
            deviceId = exchange.deviceId,
        )
        socket.connect(normalizedUrl, exchange.accessToken)
        exchange
    }

    suspend fun startSocket(): Result<Unit> = suspendRunCatching {
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank()) {
            socket.connect(config.baseUrl, token)
        }
    }

    fun pauseSocketForBackground() {
        socket.pauseForBackground()
    }

    fun resumeSocketFromBackground() {
        socket.resumeFromBackground()
    }

    suspend fun logout(): Result<Unit> = suspendRunCatching {
        socket.disconnect()
        connectionStore.clearToken()
        decodedStepCache.evictAll()
        dao.clearAll()
    }

    suspend fun switchBaseUrl(newBaseUrl: String): Result<Unit> = suspendRunCatching {
        val normalized = newBaseUrl.trim().trimEnd('/')
        connectionStore.updateBaseUrl(normalized)
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank()) {
            socket.switchEndpoint(normalized, token)
        } else {
            socket.disconnect()
        }
    }

    suspend fun refreshProjects(): Result<List<ProjectItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.fetchProjects(baseUrl, token).getOrThrow()
        val nowMs = System.currentTimeMillis()
        dao.replaceProjects(response.projects.map { it.toEntity(nowMs) })
        response.projects
    }

    suspend fun updateProject(
        projectId: String,
        pinned: Boolean? = null,
        starred: Boolean? = null,
    ): Result<ProjectItem> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val previous = dao.getProject(projectId)
        if (previous != null) {
            dao.upsertProject(
                previous.copy(
                    pinned = pinned ?: previous.pinned,
                    starred = starred ?: previous.starred,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
        try {
            val updated = api.updateProject(
                baseUrl = baseUrl,
                accessToken = token,
                projectId = projectId,
                body = UpdateProjectRequest(pinned = pinned, starred = starred),
            ).getOrThrow()
            dao.upsertProject(updated.toEntity(System.currentTimeMillis()))
            updated
        } catch (err: Throwable) {
            if (previous != null) {
                runCatching { dao.upsertProject(previous) }
            }
            throw err
        }
    }

    suspend fun refreshConversations(
        projectId: String? = null,
        includeArchived: Boolean = false,
        pageSize: Int = 100,
        pageToken: String? = null,
    ): Result<List<ConversationSummary>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.listConversations(
            baseUrl = baseUrl,
            accessToken = token,
            projectId = projectId,
            includeArchived = includeArchived,
            pageSize = pageSize,
            pageToken = pageToken,
        ).getOrThrow()
        val entities = response.conversations.map { it.toEntity() }
        val isCompleteActiveSnapshot =
            projectId == null && !includeArchived && pageToken == null && response.nextPageToken == null
        if (isCompleteActiveSnapshot) {
            dao.reconcileActiveConversations(entities)
            runCatching { dao.pruneStaleTranscriptSteps(MAX_CACHED_TRANSCRIPT_CONVERSATIONS) }
        } else {
            dao.upsertConversations(entities)
        }
        response.conversations
    }

    suspend fun refreshTranscript(
        conversationId: String,
        limit: Int? = null,
    ): Result<List<TranscriptStep>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val afterStepIndex = dao.maxStepIndex(conversationId) ?: -1
        val response = api.getTranscript(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            afterStepIndex = afterStepIndex,
            limit = limit,
        ).getOrThrow()
        if (response.steps.isNotEmpty()) {
            val entities = response.steps.map { step ->
                val payload = json.encodeToString(TranscriptStep.serializer(), step)
                decodedStepCache.put("$conversationId|${step.stepIndex}|${payload.hashCode()}", step)
                CachedTranscriptStepEntity(
                    conversationId = conversationId,
                    stepIndex = step.stepIndex,
                    payloadJson = payload,
                )
            }
            dao.upsertSteps(entities)
            val maxIndex = response.steps.maxOf { it.stepIndex }
            socket.advanceStepCursor(conversationId, maxIndex)
        } else if (afterStepIndex >= 0) {
            socket.advanceStepCursor(conversationId, afterStepIndex)
        }
        response.steps
    }

    suspend fun createConversation(
        engine: EngineKind = EngineKind.LIVE_AGY2,
        projectId: String? = null,
        title: String? = null,
        model: String? = null,
        effort: String? = null,
        prompt: String? = null,
        attachmentIds: List<String> = emptyList(),
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val created = api.createConversation(
            baseUrl = baseUrl,
            accessToken = token,
            body = CreateConversationRequest(
                engine = engine,
                projectId = projectId,
                title = title,
                model = model,
                effort = effort,
                prompt = prompt,
                attachmentIds = attachmentIds,
            ),
        ).getOrThrow()
        dao.upsertConversation(created.toEntity())
        created
    }

    suspend fun sendMessage(
        conversationId: String,
        content: String,
        model: String? = null,
        effort: String? = null,
        attachmentIds: List<String> = emptyList(),
    ): Result<SendMessageResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.sendMessage(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            body = SendMessageRequest(
                content = content,
                model = model,
                effort = effort,
                attachmentIds = attachmentIds,
            ),
        ).getOrThrow()
    }

    suspend fun updateConversation(
        conversationId: String,
        title: String? = null,
        pinned: Boolean? = null,
        starred: Boolean? = null,
        archived: Boolean? = null,
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val updated = api.updateConversation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            body = UpdateConversationRequest(
                title = title,
                pinned = pinned,
                starred = starred,
                archived = archived,
            ),
        ).getOrThrow()
        dao.upsertConversation(updated.toEntity())
        updated
    }

    suspend fun deleteConversation(conversationId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.deleteConversation(baseUrl, token, conversationId).getOrThrow()
        socket.unsubscribe(conversationId)
        dao.deleteStepsForConversation(conversationId)
        dao.deleteConversation(conversationId)
    }

    suspend fun getOverview(conversationId: String): Result<ConversationOverview> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getOverview(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun getArtifactContent(
        conversationId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getArtifactContent(baseUrl, token, conversationId, path).getOrThrow()
    }

    suspend fun listModels(forceRefresh: Boolean = false): Result<List<ModelOption>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listModels(baseUrl, token, forceRefresh = forceRefresh).getOrThrow().models
    }

    suspend fun getQuota(): Result<QuotaSnapshot> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getQuota(baseUrl, token).getOrThrow()
    }

    suspend fun getStatus(): Result<HostStatus> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getStatus(baseUrl, token).getOrThrow()
    }

    suspend fun listDevices(): Result<List<PairedDevice>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listDevices(baseUrl, token).getOrThrow().devices
    }

    suspend fun revokeDevice(deviceId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.revokeDevice(baseUrl, token, deviceId).getOrThrow()
    }

    suspend fun uploadFile(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedUpload> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.uploadFile(baseUrl, token, fileName, mimeType, bytes).getOrThrow()
    }

    suspend fun uploadFromUri(
        context: Context,
        uri: Uri,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
    ): Result<StagedUpload> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val resolver = context.applicationContext.contentResolver
        api.uploadStream(
            baseUrl = baseUrl,
            accessToken = token,
            fileName = fileName,
            mimeType = mimeType,
            contentLength = sizeBytes,
            openStream = { resolver.openInputStream(uri) },
        ).getOrThrow()
    }

    suspend fun cancelTurn(conversationId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.cancelTurn(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun respondToPermission(
        conversationId: String,
        requestId: String,
        decision: String,
    ): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToPermission(baseUrl, token, conversationId, requestId, decision).getOrThrow()
    }

    suspend fun respondToElicitation(
        conversationId: String,
        requestId: String,
        answers: Map<String, JsonElement>,
    ): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToElicitation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            requestId = requestId,
            body = ElicitationAnswerRequest(answers = answers),
        ).getOrThrow()
    }

    suspend fun listAutomations(): Result<List<AutomationItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listAutomations(baseUrl, token).getOrThrow().automations
    }

    suspend fun setAutomationEnabled(
        automationId: String,
        enabled: Boolean,
    ): Result<AutomationItem> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.setAutomationEnabled(baseUrl, token, automationId, enabled).getOrThrow()
    }

    suspend fun listPlugins(): Result<List<PluginItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listPlugins(baseUrl, token).getOrThrow().plugins
    }

    suspend fun listCrowdControlRuns(): Result<List<CrowdControlRunItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listCrowdControlRuns(baseUrl, token).getOrThrow().runs
    }

    suspend fun listProjectFiles(
        projectId: String,
        path: String = "",
    ): Result<WorkspaceFilesResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listProjectFiles(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun readProjectFile(
        projectId: String,
        path: String,
    ): Result<WorkspaceFileContent> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.readProjectFile(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun getProjectDiff(projectId: String): Result<ProjectDiffResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getProjectDiff(baseUrl, token, projectId).getOrThrow()
    }

    suspend fun watchConversation(conversationId: String): Result<Unit> = suspendRunCatching {
        val lastStepIndex = dao.maxStepIndex(conversationId) ?: -1
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank() && socket.connectionState.value == SocketState.DISCONNECTED) {
            socket.connect(config.baseUrl, token)
        }
        socket.subscribe(conversationId, lastStepIndex)
    }

    fun unwatchConversation(conversationId: String) {
        socket.unsubscribe(conversationId)
    }

    private suspend fun drainStepWriteBatches() {
        val batch = ArrayList<CachedTranscriptStepEntity>(32)
        while (true) {
            val first = pendingStepWrites.receive()
            batch.clear()
            batch.add(first)
            // Coalesce burst transcript replays / rapid steps into a single SQLite transaction
            delay(STEP_BATCH_WINDOW_MS)
            while (batch.size < MAX_STEP_BATCH_SIZE) {
                val next = pendingStepWrites.tryReceive().getOrNull() ?: break
                batch.add(next)
            }
            runCatching {
                dao.upsertSteps(batch.toList())
            }
        }
    }

    private suspend fun handleIncomingFrame(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.TranscriptStepFrame -> {
                runCatching {
                    val payload = json.encodeToString(TranscriptStep.serializer(), frame.step)
                    decodedStepCache.put(
                        "${frame.conversationId}|${frame.step.stepIndex}|${payload.hashCode()}",
                        frame.step,
                    )
                    pendingStepWrites.trySend(
                        CachedTranscriptStepEntity(
                            conversationId = frame.conversationId,
                            stepIndex = frame.step.stepIndex,
                            payloadJson = payload,
                        ),
                    )
                }
            }

            is ServerFrame.ConversationStateFrame -> {
                runCatching {
                    dao.updateConversationState(
                        id = frame.conversationId,
                        runState = frame.runState.toWireValue(),
                        title = frame.title,
                        updatedAtIso = frame.updatedAt,
                        updatedAtMs = parseIsoMillis(frame.updatedAt),
                    )
                }
            }

            is ServerFrame.ConversationsDeltaFrame -> {
                runCatching {
                    dao.applyConversationsDelta(
                        upserted = frame.upserted.map { it.toEntity() },
                        deletedIds = frame.deletedIds,
                    )
                }
            }

            is ServerFrame.ProjectsUpdatedFrame -> {
                runCatching {
                    val nowMs = System.currentTimeMillis()
                    dao.replaceProjects(frame.projects.map { it.toEntity(nowMs) })
                }
            }

            is ServerFrame.SubscribeAckFrame -> {
                if (frame.truncated) {
                    // Replay ring overflowed during a long disconnect — trigger delta REST catch-up
                    scope.launch {
                        refreshTranscript(frame.conversationId)
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun requireCredentials(): Pair<String, String> {
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken?.takeIf { it.isNotBlank() }
            ?: throw BridgeApiException(
                statusCode = 401,
                errorCode = "UNAUTHORIZED",
                message = "Device is not paired with a bridge host.",
            )
        return config.baseUrl to token
    }

    private fun ProjectItem.toEntity(updatedAtMs: Long): CachedProjectEntity =
        CachedProjectEntity(
            id = id,
            name = name,
            primaryFolder = folders.firstOrNull(),
            foldersJson = json.encodeToString(stringListSerializer, folders),
            isWorkspaceOnly = isWorkspaceOnly,
            pinned = pinned,
            starred = starred,
            updatedAtMs = updatedAtMs,
        )

    private fun CachedProjectEntity.toDomain(): ProjectItem {
        val decodedFolders = runCatching {
            json.decodeFromString(stringListSerializer, foldersJson)
        }.getOrNull().orEmpty().ifEmpty {
            listOfNotNull(primaryFolder)
        }
        return ProjectItem(
            id = id,
            name = name,
            folders = decodedFolders,
            isWorkspaceOnly = isWorkspaceOnly,
            pinned = pinned,
            starred = starred,
        )
    }

    private fun ConversationSummary.toEntity(): CachedConversationEntity =
        CachedConversationEntity(
            id = id,
            engine = engine.toWireValue(),
            projectId = projectId,
            title = title,
            summary = summary,
            runState = runState.toWireValue(),
            pinned = pinned,
            starred = starred,
            archived = archived,
            createdAtIso = createdAt,
            updatedAtIso = updatedAt,
            updatedAtMs = parseIsoMillis(updatedAt),
        )

    private fun CachedConversationEntity.toDomain(): ConversationSummary {
        val engineKind = engine.toEngineKind()
        val capabilities = if (engineKind == EngineKind.ACP) {
            EngineCapabilities(
                tokenStreaming = true,
                canApproveTools = true,
                canAnswerQuestions = true,
                canCancelTurn = true,
                canSteerTurn = true,
            )
        } else {
            EngineCapabilities()
        }
        return ConversationSummary(
            id = id,
            engine = engineKind,
            projectId = projectId,
            title = title,
            summary = summary,
            runState = runState.toRunState(),
            pinned = pinned,
            starred = starred,
            archived = archived,
            createdAt = createdAtIso,
            updatedAt = updatedAtIso,
            capabilities = capabilities,
        )
    }

    private fun parseIsoMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    private fun EngineKind.toWireValue(): String = when (this) {
        EngineKind.LIVE_AGY2 -> "live_agy2"
        EngineKind.ACP -> "acp"
    }

    private fun String.toEngineKind(): EngineKind = when (this) {
        "acp", "ACP" -> EngineKind.ACP
        else -> EngineKind.LIVE_AGY2
    }

    private fun RunState.toWireValue(): String = when (this) {
        RunState.IDLE -> "RUN_STATE_IDLE"
        RunState.RUNNING -> "RUN_STATE_RUNNING"
        RunState.CANCELLING -> "RUN_STATE_CANCELLING"
    }

    private fun String.toRunState(): RunState = when (this) {
        "RUN_STATE_RUNNING", "RUNNING" -> RunState.RUNNING
        "RUN_STATE_CANCELLING", "CANCELLING" -> RunState.CANCELLING
        else -> RunState.IDLE
    }

    private companion object {
        const val STEP_BATCH_WINDOW_MS = 35L
        const val MAX_STEP_BATCH_SIZE = 128
        const val MAX_CACHED_TRANSCRIPT_CONVERSATIONS = 80
    }
}
