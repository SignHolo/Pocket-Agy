package com.pocketagy.app.core.network

import com.pocketagy.app.core.media.AttachmentReader
import com.pocketagy.app.core.model.AkagiPendingOpsResponse
import com.pocketagy.app.core.model.AkagiPulseAckRequest
import com.pocketagy.app.core.model.AkagiRoomsSnapshot
import com.pocketagy.app.core.model.AkagiSummonRequest
import com.pocketagy.app.core.model.AkagiSummonResponse
import com.pocketagy.app.core.model.AkagiTimerDeliverRequest
import com.pocketagy.app.core.model.AkagiTimerDeliverResponse
import com.pocketagy.app.core.model.AkagiTimersSyncRequest
import com.pocketagy.app.core.model.ApiError
import com.pocketagy.app.core.model.AutomationItem
import com.pocketagy.app.core.model.AutomationsResponse
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.ConversationsResponse
import com.pocketagy.app.core.model.CreateConversationRequest
import com.pocketagy.app.core.model.CrowdControlRunsResponse
import com.pocketagy.app.core.model.DevicesResponse
import com.pocketagy.app.core.model.ElicitationAnswerRequest
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.HostStatus
import com.pocketagy.app.core.model.ModelsResponse
import com.pocketagy.app.core.model.PairExchangeRequest
import com.pocketagy.app.core.model.PairExchangeResponse
import com.pocketagy.app.core.model.PermissionDecisionRequest
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.PluginsResponse
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.ProjectsResponse
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.QueuedMessagesResponse
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.RollbackRequest
import com.pocketagy.app.core.model.RollbackResponse
import com.pocketagy.app.core.model.SendMessageRequest
import com.pocketagy.app.core.model.SendMessageResponse
import com.pocketagy.app.core.model.SetPermissionModeRequest
import com.pocketagy.app.core.model.StagedUpload
import com.pocketagy.app.core.model.SubagentDetailResponse
import com.pocketagy.app.core.model.ToggleAutomationRequest
import com.pocketagy.app.core.model.TranscriptResponse
import com.pocketagy.app.core.model.UpdateConversationRequest
import com.pocketagy.app.core.model.UpdateProjectRequest
import com.pocketagy.app.core.model.UpdateQueueItemRequest
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Coroutine-safe replacement for [runCatching] that always rethrows [CancellationException]
 * so structured concurrency cancellation is never converted into a synthetic failure.
 */
inline fun <T> suspendRunCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}

class BridgeApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String,
) : IOException(message)

class BridgeApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    private val healthClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    // Dedicated bounded HTTP client for background micro-task timer sync & delivery
    private val timerClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .build()

    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> =
        executeJson(
            serializer = HealthResponse.serializer(),
            client = healthClient,
        ) {
            Request.Builder()
                .url(urlBuilder(baseUrl, "health").build())
                .get()
                .build()
        }

    suspend fun exchangePin(
        baseUrl: String,
        pin: String,
        deviceName: String,
    ): Result<PairExchangeResponse> =
        executeJson(serializer = PairExchangeResponse.serializer()) {
            val payload = json.encodeToString(
                PairExchangeRequest.serializer(),
                PairExchangeRequest(pin = pin, deviceName = deviceName),
            )
            Request.Builder()
                .url(urlBuilder(baseUrl, "api", "v1", "pair", "exchange").build())
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getStatus(
        baseUrl: String,
        accessToken: String,
    ): Result<HostStatus> =
        executeJson(serializer = HostStatus.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "status").build(), accessToken)
                .get()
                .build()
        }

    suspend fun listDevices(
        baseUrl: String,
        accessToken: String,
    ): Result<DevicesResponse> =
        executeJson(serializer = DevicesResponse.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "devices").build(), accessToken)
                .get()
                .build()
        }

    suspend fun revokeDevice(
        baseUrl: String,
        accessToken: String,
        deviceId: String,
    ): Result<Unit> =
        executeEmpty {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "devices", deviceId).build(),
                accessToken,
            )
                .delete()
                .build()
        }

    suspend fun fetchProjects(
        baseUrl: String,
        accessToken: String,
    ): Result<ProjectsResponse> =
        executeJson(serializer = ProjectsResponse.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "projects").build(), accessToken)
                .get()
                .build()
        }

    suspend fun updateProject(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        body: UpdateProjectRequest,
    ): Result<ProjectItem> =
        executeJson(serializer = ProjectItem.serializer()) {
            val payload = json.encodeToString(UpdateProjectRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "projects", projectId).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun listConversations(
        baseUrl: String,
        accessToken: String,
        projectId: String? = null,
        includeArchived: Boolean = false,
        pageSize: Int = 50,
        pageToken: String? = null,
        engine: EngineKind? = null,
    ): Result<ConversationsResponse> =
        executeJson(serializer = ConversationsResponse.serializer()) {
            val url = urlBuilder(baseUrl, "api", "v1", "conversations").apply {
                if (!projectId.isNullOrBlank()) {
                    addQueryParameter("projectId", projectId)
                }
                if (engine != null) {
                    addQueryParameter(
                        "engine",
                        when (engine) {
                            EngineKind.LIVE_AGY2 -> "live_agy2"
                            EngineKind.ACP -> "acp"
                        },
                    )
                }
                addQueryParameter("includeArchived", includeArchived.toString())
                addQueryParameter("pageSize", pageSize.coerceIn(1, 100).toString())
                if (!pageToken.isNullOrBlank()) {
                    addQueryParameter("pageToken", pageToken)
                }
            }.build()
            authedBuilder(url, accessToken).get().build()
        }

    suspend fun createConversation(
        baseUrl: String,
        accessToken: String,
        body: CreateConversationRequest,
    ): Result<ConversationSummary> =
        executeJson(serializer = ConversationSummary.serializer()) {
            val payload = json.encodeToString(CreateConversationRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<ConversationSummary> =
        executeJson(serializer = ConversationSummary.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun updateConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        body: UpdateConversationRequest,
    ): Result<ConversationSummary> =
        executeJson(serializer = ConversationSummary.serializer()) {
            val payload = json.encodeToString(UpdateConversationRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun deleteConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<Unit> =
        executeEmpty {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .delete()
                .build()
        }

    suspend fun getTranscript(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        afterStepIndex: Int = -1,
        beforeStepIndex: Int? = null,
        limit: Int? = null,
    ): Result<TranscriptResponse> =
        executeJson(serializer = TranscriptResponse.serializer()) {
            val url = urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "transcript")
                .addQueryParameter("afterStepIndex", afterStepIndex.coerceAtLeast(-1).toString())
                .apply {
                    if (beforeStepIndex != null) {
                        addQueryParameter("beforeStepIndex", beforeStepIndex.toString())
                    }
                    if (limit != null && limit > 0) {
                        addQueryParameter("limit", limit.toString())
                    }
                }
                .build()
            authedBuilder(url, accessToken).get().build()
        }

    suspend fun sendMessage(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        body: SendMessageRequest,
    ): Result<SendMessageResponse> =
        executeJson(serializer = SendMessageResponse.serializer()) {
            val payload = json.encodeToString(SendMessageRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "messages").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getOverview(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<ConversationOverview> =
        executeJson(serializer = ConversationOverview.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "artifacts").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun getSubagentDetail(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        subagentConversationId: String,
    ): Result<SubagentDetailResponse> =
        executeJson(serializer = SubagentDetailResponse.serializer()) {
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "subagents",
                    subagentConversationId,
                ).build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun getAkagiPendingOps(
        baseUrl: String,
        accessToken: String,
    ): Result<AkagiPendingOpsResponse> =
        executeJson(
            serializer = AkagiPendingOpsResponse.serializer(),
            client = timerClient,
        ) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "pulse", "pending").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun ackAkagiPulseOps(
        baseUrl: String,
        accessToken: String,
        body: AkagiPulseAckRequest,
    ): Result<Unit> =
        executeEmpty(client = timerClient) {
            val payload = json.encodeToString(AkagiPulseAckRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "pulse", "ack").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun syncAkagiTimers(
        baseUrl: String,
        accessToken: String,
        body: AkagiTimersSyncRequest,
    ): Result<Unit> =
        executeEmpty(client = timerClient) {
            val payload = json.encodeToString(AkagiTimersSyncRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "timers", "sync").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun deliverAkagiTimer(
        baseUrl: String,
        accessToken: String,
        body: AkagiTimerDeliverRequest,
    ): Result<AkagiTimerDeliverResponse> =
        executeJson(
            serializer = AkagiTimerDeliverResponse.serializer(),
            client = timerClient,
        ) {
            val payload = json.encodeToString(AkagiTimerDeliverRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "timers", "deliver").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getAkagiRooms(
        baseUrl: String,
        accessToken: String,
    ): Result<AkagiRoomsSnapshot> =
        executeJson(serializer = AkagiRoomsSnapshot.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "rooms").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun summonAkagi(
        baseUrl: String,
        accessToken: String,
        roomId: String,
        body: AkagiSummonRequest = AkagiSummonRequest(),
    ): Result<AkagiSummonResponse> =
        executeJson(serializer = AkagiSummonResponse.serializer()) {
            val payload = json.encodeToString(AkagiSummonRequest.serializer(), body)
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "akagi", "rooms", roomId, "summon").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getArtifactContent(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val url = urlBuilder(
                baseUrl,
                "api",
                "v1",
                "conversations",
                conversationId,
                "artifacts",
                "content",
            )
                .addQueryParameter("path", path)
                .build()
            val request = authedBuilder(url, accessToken).get().build()
            httpClient.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string().orEmpty()
                    throw parseError(response.code, errorBody)
                }
                val rawContentType = response.header("Content-Type")
                    ?: response.body?.contentType()?.toString()
                    ?: "application/octet-stream"
                val mimeType = rawContentType.substringBefore(';').trim()
                    .ifEmpty { "application/octet-stream" }
                val bytes = response.body?.byteStream()?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_ARTIFACT_BYTES) {
                            throw BridgeApiException(
                                statusCode = 413,
                                errorCode = "ARTIFACT_TOO_LARGE",
                                message = "Artifact exceeds mobile preview limit (${MAX_ARTIFACT_BYTES / (1024 * 1024)} MB).",
                            )
                        }
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                mimeType to bytes
            }
        }
    }

    suspend fun cancelTurn(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<Unit> =
        executeEmpty {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "cancel").build(),
                accessToken,
            )
                .post(ByteArray(0).toRequestBody(null))
                .build()
        }

    suspend fun respondToPermission(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        requestId: String,
        decision: String,
    ): Result<Unit> =
        executeEmpty {
            val payload = json.encodeToString(
                PermissionDecisionRequest.serializer(),
                PermissionDecisionRequest(decision = decision),
            )
            val url = urlBuilder(
                baseUrl,
                "api",
                "v1",
                "conversations",
                conversationId,
                "permissions",
                requestId,
            ).build()
            authedBuilder(url, accessToken)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun respondToElicitation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        requestId: String,
        body: ElicitationAnswerRequest,
    ): Result<Unit> =
        executeEmpty {
            val payload = json.encodeToString(ElicitationAnswerRequest.serializer(), body)
            val url = urlBuilder(
                baseUrl,
                "api",
                "v1",
                "conversations",
                conversationId,
                "elicitations",
                requestId,
            ).build()
            authedBuilder(url, accessToken)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun listQueue(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<QueuedMessagesResponse> =
        executeJson(serializer = QueuedMessagesResponse.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "queue").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun sendQueuedNow(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        itemId: String,
    ): Result<Unit> =
        executeEmpty {
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "queue",
                    itemId,
                    "send-now",
                ).build(),
                accessToken,
            )
                .post(ByteArray(0).toRequestBody(null))
                .build()
        }

    suspend fun updateQueuedItem(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        itemId: String,
        content: String,
    ): Result<QueuedMessageItem> =
        executeJson(serializer = QueuedMessageItem.serializer()) {
            val payload = json.encodeToString(
                UpdateQueueItemRequest.serializer(),
                UpdateQueueItemRequest(content = content),
            )
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "queue",
                    itemId,
                ).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun cancelQueuedItem(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        itemId: String,
    ): Result<Unit> =
        executeEmpty {
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "queue",
                    itemId,
                ).build(),
                accessToken,
            )
                .delete()
                .build()
        }

    suspend fun setPermissionMode(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        mode: PermissionMode,
    ): Result<ConversationSummary> =
        executeJson(serializer = ConversationSummary.serializer()) {
            val payload = json.encodeToString(
                SetPermissionModeRequest.serializer(),
                SetPermissionModeRequest(permissionMode = mode),
            )
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "permissions",
                    "mode",
                ).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun rollbackToStep(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        targetStepIndex: Int,
    ): Result<RollbackResponse> =
        executeJson(serializer = RollbackResponse.serializer()) {
            val payload = json.encodeToString(
                RollbackRequest.serializer(),
                RollbackRequest(targetStepIndex = targetStepIndex),
            )
            authedBuilder(
                urlBuilder(
                    baseUrl,
                    "api",
                    "v1",
                    "conversations",
                    conversationId,
                    "rollback",
                ).build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun getConversationMedia(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        mediaId: String,
    ): Result<Pair<String, ByteArray>> = fetchBinary(
        url = urlBuilder(
            baseUrl,
            "api",
            "v1",
            "conversations",
            conversationId,
            "media",
            mediaId,
        ).build(),
        accessToken = accessToken,
        maxBytes = MAX_MEDIA_BYTES,
    )

    suspend fun getProjectFileRaw(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = fetchBinary(
        url = urlBuilder(baseUrl, "api", "v1", "projects", projectId, "files", "raw")
            .addQueryParameter("path", path)
            .build(),
        accessToken = accessToken,
        maxBytes = MAX_MEDIA_BYTES,
    )

    private suspend fun fetchBinary(
        url: HttpUrl,
        accessToken: String,
        maxBytes: Long,
    ): Result<Pair<String, ByteArray>> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val request = authedBuilder(url, accessToken).get().build()
            httpClient.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string().orEmpty()
                    throw parseError(response.code, errorBody)
                }
                val rawContentType = response.header("Content-Type")
                    ?: response.body?.contentType()?.toString()
                    ?: "application/octet-stream"
                val mimeType = rawContentType.substringBefore(';').trim()
                    .ifEmpty { "application/octet-stream" }
                val bytes = response.body?.byteStream()?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw BridgeApiException(
                                statusCode = 413,
                                errorCode = "MEDIA_TOO_LARGE",
                                message = "Media exceeds mobile preview limit (${maxBytes / (1024 * 1024)} MB).",
                            )
                        }
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                mimeType to bytes
            }
        }
    }

    suspend fun listModels(
        baseUrl: String,
        accessToken: String,
        forceRefresh: Boolean = false,
    ): Result<ModelsResponse> =
        executeJson(serializer = ModelsResponse.serializer()) {
            val url = urlBuilder(baseUrl, "api", "v1", "models").apply {
                if (forceRefresh) {
                    addQueryParameter("refresh", "true")
                }
            }.build()
            authedBuilder(url, accessToken)
                .get()
                .build()
        }

    suspend fun getQuota(
        baseUrl: String,
        accessToken: String,
    ): Result<QuotaSnapshot> =
        executeJson(serializer = QuotaSnapshot.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "quota").build(), accessToken)
                .get()
                .build()
        }

    suspend fun listAutomations(
        baseUrl: String,
        accessToken: String,
    ): Result<AutomationsResponse> =
        executeJson(serializer = AutomationsResponse.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "automations").build(), accessToken)
                .get()
                .build()
        }

    suspend fun setAutomationEnabled(
        baseUrl: String,
        accessToken: String,
        automationId: String,
        enabled: Boolean,
    ): Result<AutomationItem> =
        executeJson(serializer = AutomationItem.serializer()) {
            val payload = json.encodeToString(
                ToggleAutomationRequest.serializer(),
                ToggleAutomationRequest(enabled = enabled),
            )
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "automations", automationId).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }

    suspend fun listPlugins(
        baseUrl: String,
        accessToken: String,
    ): Result<PluginsResponse> =
        executeJson(serializer = PluginsResponse.serializer()) {
            authedBuilder(urlBuilder(baseUrl, "api", "v1", "plugins").build(), accessToken)
                .get()
                .build()
        }

    suspend fun listCrowdControlRuns(
        baseUrl: String,
        accessToken: String,
    ): Result<CrowdControlRunsResponse> =
        executeJson(serializer = CrowdControlRunsResponse.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "plugins", "crowd-control", "runs").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun listProjectFiles(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        path: String = "",
    ): Result<WorkspaceFilesResponse> =
        executeJson(serializer = WorkspaceFilesResponse.serializer()) {
            val url = urlBuilder(baseUrl, "api", "v1", "projects", projectId, "files").apply {
                if (path.isNotBlank()) {
                    addQueryParameter("path", path)
                }
            }.build()
            authedBuilder(url, accessToken).get().build()
        }

    suspend fun readProjectFile(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        path: String,
    ): Result<WorkspaceFileContent> =
        executeJson(serializer = WorkspaceFileContent.serializer()) {
            val url = urlBuilder(baseUrl, "api", "v1", "projects", projectId, "files", "content")
                .addQueryParameter("path", path)
                .build()
            authedBuilder(url, accessToken).get().build()
        }

    suspend fun getProjectDiff(
        baseUrl: String,
        accessToken: String,
        projectId: String,
    ): Result<ProjectDiffResponse> =
        executeJson(serializer = ProjectDiffResponse.serializer()) {
            authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "projects", projectId, "diff").build(),
                accessToken,
            )
                .get()
                .build()
        }

    suspend fun uploadFile(
        baseUrl: String,
        accessToken: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedUpload> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val mediaType = mimeType.toMediaTypeOrNull() ?: OCTET_STREAM_MEDIA_TYPE
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, bytes.toRequestBody(mediaType))
                .build()
            val url = urlBuilder(baseUrl, "api", "v1", "uploads").build()
            val request = authedBuilder(url, accessToken)
                .post(multipart)
                .build()
            httpClient.newCall(request).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseError(response.code, body)
                }
                json.decodeFromString(StagedUpload.serializer(), body)
            }
        }
    }

    /**
     * Streams an attachment directly from an [InputStream] into OkHttp's multipart sink
     * in 64KB chunks, preventing 50-90MB heap spikes when uploading large images or PDFs.
     */
    suspend fun uploadStream(
        baseUrl: String,
        accessToken: String,
        fileName: String,
        mimeType: String,
        contentLength: Long = -1L,
        openStream: () -> InputStream?,
    ): Result<StagedUpload> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val mediaType = mimeType.toMediaTypeOrNull() ?: OCTET_STREAM_MEDIA_TYPE
            val streamingBody = object : RequestBody() {
                override fun contentType(): MediaType = mediaType
                override fun contentLength(): Long = if (contentLength > 0L) contentLength else -1L
                override fun isOneShot(): Boolean = false

                override fun writeTo(sink: BufferedSink) {
                    val stream = openStream() ?: throw IOException("Unable to open selected file.")
                    stream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            AttachmentReader.validateSize(total).getOrThrow()
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            }

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, streamingBody)
                .build()
            val url = urlBuilder(baseUrl, "api", "v1", "uploads").build()
            val request = authedBuilder(url, accessToken)
                .post(multipart)
                .build()
            httpClient.newCall(request).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseError(response.code, body)
                }
                json.decodeFromString(StagedUpload.serializer(), body)
            }
        }
    }

    private suspend fun <T> executeJson(
        serializer: KSerializer<T>,
        client: OkHttpClient = httpClient,
        buildRequest: () -> Request,
    ): Result<T> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val request = buildRequest()
            client.newCall(request).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseError(response.code, body)
                }
                json.decodeFromString(serializer, body)
            }
        }
    }

    private suspend fun executeEmpty(
        client: OkHttpClient = httpClient,
        buildRequest: () -> Request,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val request = buildRequest()
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    throw parseError(response.code, body)
                }
            }
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            runCatching { cancel() }
        }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!cont.isActive) {
                        response.close()
                        return
                    }
                    try {
                        cont.resume(response)
                    } catch (_: IllegalStateException) {
                        response.close()
                    }
                }
            },
        )
    }

    private fun urlBuilder(baseUrl: String, vararg pathSegments: String): HttpUrl.Builder {
        val builder = baseUrl.trim().trimEnd('/').toHttpUrl().newBuilder()
        for (segment in pathSegments) {
            builder.addPathSegment(segment)
        }
        return builder
    }

    private fun authedBuilder(url: HttpUrl, accessToken: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")

    private fun parseError(statusCode: Int, body: String): BridgeApiException {
        val parsed = runCatching {
            if (body.isBlank()) null else json.decodeFromString(ApiError.serializer(), body)
        }.getOrNull()
        val errorCode = if (statusCode == 401) {
            parsed?.error?.takeIf { it.isNotBlank() } ?: "UNAUTHORIZED"
        } else {
            parsed?.error?.takeIf { it.isNotBlank() } ?: "HTTP_$statusCode"
        }
        val message = parsed?.message?.takeIf { it.isNotBlank() }
            ?: "Bridge request failed with HTTP $statusCode."
        return BridgeApiException(
            statusCode = statusCode,
            errorCode = errorCode,
            message = message,
        )
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        const val MAX_ARTIFACT_BYTES = 8L * 1024L * 1024L
        const val MAX_MEDIA_BYTES = 16L * 1024L * 1024L
    }
}
