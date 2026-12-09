package com.pocketagy.app.data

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
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.network.BridgeApiException
import com.pocketagy.app.core.network.BridgeWebSocket
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.storage.CachedConversationEntity
import com.pocketagy.app.core.storage.CachedProjectEntity
import com.pocketagy.app.core.storage.CachedTranscriptStepEntity
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.PocketAgyDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PocketAgyRepository @Inject constructor(
    private val api: BridgeApiClient,
    private val socket: BridgeWebSocket,
    private val connectionStore: ConnectionStore,
    private val db: PocketAgyDatabase,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = db.dao()
    private val stringListSerializer = ListSerializer(String.serializer())

    val connection: Flow<ConnectionConfig> = connectionStore.connectionFlow
    val socketState: StateFlow<SocketState> = socket.connectionState
    val liveFrames: SharedFlow<ServerFrame> = socket.frames

    val projects: Flow<List<ProjectItem>> = dao.observeProjects().map { entities ->
        entities.map { it.toDomain() }
    }

    val conversations: Flow<List<ConversationSummary>> = dao.observeActiveConversations().map { entities ->
        entities.map { it.toDomain() }
    }

    init {
        scope.launch {
            socket.frames.collect { frame ->
                handleIncomingFrame(frame)
            }
        }
    }

    fun observeTranscript(conversationId: String): Flow<List<TranscriptStep>> =
        dao.observeSteps(conversationId).map { entities ->
            entities.mapNotNull { entity ->
                runCatching {
                    json.decodeFromString(TranscriptStep.serializer(), entity.payloadJson)
                }.getOrNull()
            }
        }

    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> =
        runCatching {
            val normalizedUrl = baseUrl.trim().trimEnd('/')
            api.checkHealth(normalizedUrl).getOrThrow()
        }

    suspend fun pair(
        baseUrl: String,
        pin: String,
        deviceName: String,
    ): Result<PairExchangeResponse> = runCatching {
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

    suspend fun startSocket(): Result<Unit> = runCatching {
        val config = connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank()) {
            socket.connect(config.baseUrl, token)
        }
    }

    suspend fun logout(): Result<Unit> = runCatching {
        socket.disconnect()
        connectionStore.clearToken()
        dao.clearAll()
    }

    suspend fun switchBaseUrl(newBaseUrl: String): Result<Unit> = runCatching {
        val normalized = newBaseUrl.trim().trimEnd('/')
        connectionStore.updateBaseUrl(normalized)
        val config = connectionStore.connectionFlow.first()
        val token = config.accessToken
        socket.disconnect()
        if (!token.isNullOrBlank()) {
            socket.connect(normalized, token)
        }
    }

    suspend fun refreshProjects(): Result<List<ProjectItem>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.fetchProjects(baseUrl, token).getOrThrow()
        val nowMs = System.currentTimeMillis()
        dao.replaceProjects(response.projects.map { it.toEntity(nowMs) })
        response.projects
    }

    suspend fun refreshConversations(
        projectId: String? = null,
        includeArchived: Boolean = false,
        pageSize: Int = 50,
        pageToken: String? = null,
    ): Result<List<ConversationSummary>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.listConversations(
            baseUrl = baseUrl,
            accessToken = token,
            projectId = projectId,
            includeArchived = includeArchived,
            pageSize = pageSize,
            pageToken = pageToken,
        ).getOrThrow()
        dao.upsertConversations(response.conversations.map { it.toEntity() })
        response.conversations
    }

    suspend fun refreshTranscript(conversationId: String): Result<List<TranscriptStep>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        val afterStepIndex = dao.maxStepIndex(conversationId) ?: -1
        val response = api.getTranscript(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            afterStepIndex = afterStepIndex,
        ).getOrThrow()
        if (response.steps.isNotEmpty()) {
            dao.upsertSteps(
                response.steps.map { step ->
                    CachedTranscriptStepEntity(
                        conversationId = conversationId,
                        stepIndex = step.stepIndex,
                        payloadJson = json.encodeToString(TranscriptStep.serializer(), step),
                    )
                },
            )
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
    ): Result<ConversationSummary> = runCatching {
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
    ): Result<SendMessageResponse> = runCatching {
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
    ): Result<ConversationSummary> = runCatching {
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

    suspend fun deleteConversation(conversationId: String): Result<Unit> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.deleteConversation(baseUrl, token, conversationId).getOrThrow()
        socket.unsubscribe(conversationId)
        dao.deleteStepsForConversation(conversationId)
        dao.deleteConversation(conversationId)
    }

    suspend fun getOverview(conversationId: String): Result<ConversationOverview> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.getOverview(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun getArtifactContent(
        conversationId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.getArtifactContent(baseUrl, token, conversationId, path).getOrThrow()
    }

    suspend fun listModels(): Result<List<ModelOption>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listModels(baseUrl, token).getOrThrow().models
    }

    suspend fun getQuota(): Result<QuotaSnapshot> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.getQuota(baseUrl, token).getOrThrow()
    }

    suspend fun getStatus(): Result<HostStatus> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.getStatus(baseUrl, token).getOrThrow()
    }

    suspend fun listDevices(): Result<List<PairedDevice>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listDevices(baseUrl, token).getOrThrow().devices
    }

    suspend fun revokeDevice(deviceId: String): Result<Unit> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.revokeDevice(baseUrl, token, deviceId).getOrThrow()
    }

    suspend fun uploadFile(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedUpload> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.uploadFile(baseUrl, token, fileName, mimeType, bytes).getOrThrow()
    }

    suspend fun cancelTurn(conversationId: String): Result<Unit> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.cancelTurn(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun respondToPermission(
        conversationId: String,
        requestId: String,
        decision: String,
    ): Result<Unit> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToPermission(baseUrl, token, conversationId, requestId, decision).getOrThrow()
    }

    suspend fun respondToElicitation(
        conversationId: String,
        requestId: String,
        answers: Map<String, JsonElement>,
    ): Result<Unit> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToElicitation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            requestId = requestId,
            body = ElicitationAnswerRequest(answers = answers),
        ).getOrThrow()
    }

    suspend fun listAutomations(): Result<List<AutomationItem>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listAutomations(baseUrl, token).getOrThrow().automations
    }

    suspend fun setAutomationEnabled(
        automationId: String,
        enabled: Boolean,
    ): Result<AutomationItem> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.setAutomationEnabled(baseUrl, token, automationId, enabled).getOrThrow()
    }

    suspend fun listPlugins(): Result<List<PluginItem>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listPlugins(baseUrl, token).getOrThrow().plugins
    }

    suspend fun listCrowdControlRuns(): Result<List<CrowdControlRunItem>> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listCrowdControlRuns(baseUrl, token).getOrThrow().runs
    }

    suspend fun listProjectFiles(
        projectId: String,
        path: String = "",
    ): Result<WorkspaceFilesResponse> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.listProjectFiles(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun readProjectFile(
        projectId: String,
        path: String,
    ): Result<WorkspaceFileContent> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.readProjectFile(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun getProjectDiff(projectId: String): Result<ProjectDiffResponse> = runCatching {
        val (baseUrl, token) = requireCredentials()
        api.getProjectDiff(baseUrl, token, projectId).getOrThrow()
    }

    suspend fun watchConversation(conversationId: String): Result<Unit> = runCatching {
        val lastStepIndex = dao.maxStepIndex(conversationId) ?: -1
        val config = connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank() && socket.connectionState.value == SocketState.DISCONNECTED) {
            socket.connect(config.baseUrl, token)
        }
        socket.subscribe(conversationId, lastStepIndex)
    }

    fun unwatchConversation(conversationId: String) {
        socket.unsubscribe(conversationId)
    }

    private suspend fun handleIncomingFrame(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.TranscriptStepFrame -> {
                runCatching {
                    val entity = CachedTranscriptStepEntity(
                        conversationId = frame.conversationId,
                        stepIndex = frame.step.stepIndex,
                        payloadJson = json.encodeToString(TranscriptStep.serializer(), frame.step),
                    )
                    dao.upsertSteps(listOf(entity))
                }
            }

            is ServerFrame.ConversationStateFrame -> {
                runCatching {
                    dao.updateConversationState(
                        id = frame.conversationId,
                        runState = frame.runState.toWireValue(),
                        title = frame.title,
                        updatedAtIso = frame.updatedAt,
                    )
                }
            }

            else -> Unit
        }
    }

    private suspend fun requireCredentials(): Pair<String, String> {
        val config = connectionStore.connectionFlow.first()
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
}
