package com.pocketagy.app.core.network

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
import com.pocketagy.app.core.model.PluginsResponse
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.ProjectsResponse
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.SendMessageRequest
import com.pocketagy.app.core.model.SendMessageResponse
import com.pocketagy.app.core.model.StagedUpload
import com.pocketagy.app.core.model.ToggleAutomationRequest
import com.pocketagy.app.core.model.TranscriptResponse
import com.pocketagy.app.core.model.UpdateConversationRequest
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class BridgeApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String,
) : IOException(message)

class BridgeApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> =
        executeJson(
            request = Request.Builder()
                .url(urlBuilder(baseUrl, "health").build())
                .get()
                .build(),
            serializer = HealthResponse.serializer(),
        )

    suspend fun exchangePin(
        baseUrl: String,
        pin: String,
        deviceName: String,
    ): Result<PairExchangeResponse> {
        val payload = json.encodeToString(
            PairExchangeRequest.serializer(),
            PairExchangeRequest(pin = pin, deviceName = deviceName),
        )
        return executeJson(
            request = Request.Builder()
                .url(urlBuilder(baseUrl, "api", "v1", "pair", "exchange").build())
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
            serializer = PairExchangeResponse.serializer(),
        )
    }

    suspend fun getStatus(
        baseUrl: String,
        accessToken: String,
    ): Result<HostStatus> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "status").build(), accessToken)
                .get()
                .build(),
            serializer = HostStatus.serializer(),
        )

    suspend fun listDevices(
        baseUrl: String,
        accessToken: String,
    ): Result<DevicesResponse> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "devices").build(), accessToken)
                .get()
                .build(),
            serializer = DevicesResponse.serializer(),
        )

    suspend fun revokeDevice(
        baseUrl: String,
        accessToken: String,
        deviceId: String,
    ): Result<Unit> =
        executeEmpty(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "devices", deviceId).build(),
                accessToken,
            )
                .delete()
                .build(),
        )

    suspend fun fetchProjects(
        baseUrl: String,
        accessToken: String,
    ): Result<ProjectsResponse> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "projects").build(), accessToken)
                .get()
                .build(),
            serializer = ProjectsResponse.serializer(),
        )

    suspend fun listConversations(
        baseUrl: String,
        accessToken: String,
        projectId: String? = null,
        includeArchived: Boolean = false,
        pageSize: Int = 30,
        pageToken: String? = null,
        engine: EngineKind? = null,
    ): Result<ConversationsResponse> {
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

        return executeJson(
            request = authedBuilder(url, accessToken).get().build(),
            serializer = ConversationsResponse.serializer(),
        )
    }

    suspend fun createConversation(
        baseUrl: String,
        accessToken: String,
        body: CreateConversationRequest,
    ): Result<ConversationSummary> {
        val payload = json.encodeToString(CreateConversationRequest.serializer(), body)
        return executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
            serializer = ConversationSummary.serializer(),
        )
    }

    suspend fun getConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<ConversationSummary> =
        executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .get()
                .build(),
            serializer = ConversationSummary.serializer(),
        )

    suspend fun updateConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        body: UpdateConversationRequest,
    ): Result<ConversationSummary> {
        val payload = json.encodeToString(UpdateConversationRequest.serializer(), body)
        return executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
            serializer = ConversationSummary.serializer(),
        )
    }

    suspend fun deleteConversation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<Unit> =
        executeEmpty(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId).build(),
                accessToken,
            )
                .delete()
                .build(),
        )

    suspend fun getTranscript(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        afterStepIndex: Int = -1,
    ): Result<TranscriptResponse> {
        val url = urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "transcript")
            .addQueryParameter("afterStepIndex", afterStepIndex.coerceAtLeast(-1).toString())
            .build()
        return executeJson(
            request = authedBuilder(url, accessToken).get().build(),
            serializer = TranscriptResponse.serializer(),
        )
    }

    suspend fun sendMessage(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        body: SendMessageRequest,
    ): Result<SendMessageResponse> {
        val payload = json.encodeToString(SendMessageRequest.serializer(), body)
        return executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "messages").build(),
                accessToken,
            )
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
            serializer = SendMessageResponse.serializer(),
        )
    }

    suspend fun getOverview(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<ConversationOverview> =
        executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "artifacts").build(),
                accessToken,
            )
                .get()
                .build(),
            serializer = ConversationOverview.serializer(),
        )

    suspend fun getArtifactContent(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = withContext(Dispatchers.IO) {
        runCatching {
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
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string().orEmpty()
                    throw parseError(response.code, errorBody)
                }
                val rawContentType = response.header("Content-Type")
                    ?: response.body?.contentType()?.toString()
                    ?: "application/octet-stream"
                val mimeType = rawContentType.substringBefore(';').trim()
                    .ifEmpty { "application/octet-stream" }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                mimeType to bytes
            }
        }
    }

    suspend fun cancelTurn(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
    ): Result<Unit> =
        executeEmpty(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "conversations", conversationId, "cancel").build(),
                accessToken,
            )
                .post(ByteArray(0).toRequestBody(null))
                .build(),
        )

    suspend fun respondToPermission(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        requestId: String,
        decision: String,
    ): Result<Unit> {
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
        return executeEmpty(
            request = authedBuilder(url, accessToken)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
        )
    }

    suspend fun respondToElicitation(
        baseUrl: String,
        accessToken: String,
        conversationId: String,
        requestId: String,
        body: ElicitationAnswerRequest,
    ): Result<Unit> {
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
        return executeEmpty(
            request = authedBuilder(url, accessToken)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
        )
    }

    suspend fun listModels(
        baseUrl: String,
        accessToken: String,
    ): Result<ModelsResponse> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "models").build(), accessToken)
                .get()
                .build(),
            serializer = ModelsResponse.serializer(),
        )

    suspend fun getQuota(
        baseUrl: String,
        accessToken: String,
    ): Result<QuotaSnapshot> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "quota").build(), accessToken)
                .get()
                .build(),
            serializer = QuotaSnapshot.serializer(),
        )

    suspend fun listAutomations(
        baseUrl: String,
        accessToken: String,
    ): Result<AutomationsResponse> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "automations").build(), accessToken)
                .get()
                .build(),
            serializer = AutomationsResponse.serializer(),
        )

    suspend fun setAutomationEnabled(
        baseUrl: String,
        accessToken: String,
        automationId: String,
        enabled: Boolean,
    ): Result<AutomationItem> {
        val payload = json.encodeToString(
            ToggleAutomationRequest.serializer(),
            ToggleAutomationRequest(enabled = enabled),
        )
        return executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "automations", automationId).build(),
                accessToken,
            )
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build(),
            serializer = AutomationItem.serializer(),
        )
    }

    suspend fun listPlugins(
        baseUrl: String,
        accessToken: String,
    ): Result<PluginsResponse> =
        executeJson(
            request = authedBuilder(urlBuilder(baseUrl, "api", "v1", "plugins").build(), accessToken)
                .get()
                .build(),
            serializer = PluginsResponse.serializer(),
        )

    suspend fun listCrowdControlRuns(
        baseUrl: String,
        accessToken: String,
    ): Result<CrowdControlRunsResponse> =
        executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "plugins", "crowd-control", "runs").build(),
                accessToken,
            )
                .get()
                .build(),
            serializer = CrowdControlRunsResponse.serializer(),
        )

    suspend fun listProjectFiles(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        path: String = "",
    ): Result<WorkspaceFilesResponse> {
        val url = urlBuilder(baseUrl, "api", "v1", "projects", projectId, "files").apply {
            if (path.isNotBlank()) {
                addQueryParameter("path", path)
            }
        }.build()
        return executeJson(
            request = authedBuilder(url, accessToken).get().build(),
            serializer = WorkspaceFilesResponse.serializer(),
        )
    }

    suspend fun readProjectFile(
        baseUrl: String,
        accessToken: String,
        projectId: String,
        path: String,
    ): Result<WorkspaceFileContent> {
        val url = urlBuilder(baseUrl, "api", "v1", "projects", projectId, "files", "content")
            .addQueryParameter("path", path)
            .build()
        return executeJson(
            request = authedBuilder(url, accessToken).get().build(),
            serializer = WorkspaceFileContent.serializer(),
        )
    }

    suspend fun getProjectDiff(
        baseUrl: String,
        accessToken: String,
        projectId: String,
    ): Result<ProjectDiffResponse> =
        executeJson(
            request = authedBuilder(
                urlBuilder(baseUrl, "api", "v1", "projects", projectId, "diff").build(),
                accessToken,
            )
                .get()
                .build(),
            serializer = ProjectDiffResponse.serializer(),
        )

    suspend fun uploadFile(
        baseUrl: String,
        accessToken: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedUpload> = withContext(Dispatchers.IO) {
        runCatching {
            val mediaType = mimeType.toMediaTypeOrNull() ?: OCTET_STREAM_MEDIA_TYPE
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, bytes.toRequestBody(mediaType))
                .build()
            val url = urlBuilder(baseUrl, "api", "v1", "uploads").build()
            val request = authedBuilder(url, accessToken)
                .post(multipart)
                .build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseError(response.code, body)
                }
                json.decodeFromString(StagedUpload.serializer(), body)
            }
        }
    }

    private suspend fun <T> executeJson(
        request: Request,
        serializer: KSerializer<T>,
    ): Result<T> = withContext(Dispatchers.IO) {
        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseError(response.code, body)
                }
                json.decodeFromString(serializer, body)
            }
        }
    }

    private suspend fun executeEmpty(
        request: Request,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    throw parseError(response.code, body)
                }
            }
        }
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
    }
}
