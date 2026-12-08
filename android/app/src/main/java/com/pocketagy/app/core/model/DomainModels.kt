package com.pocketagy.app.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class EngineKind {
    @SerialName("live_agy2")
    LIVE_AGY2,

    @SerialName("acp")
    ACP,
}

@Serializable
enum class RunState {
    @SerialName("RUN_STATE_IDLE")
    IDLE,

    @SerialName("RUN_STATE_RUNNING")
    RUNNING,

    @SerialName("RUN_STATE_CANCELLING")
    CANCELLING,
}

@Serializable
data class EngineCapabilities(
    val tokenStreaming: Boolean = false,
    val canApproveTools: Boolean = false,
    val canAnswerQuestions: Boolean = false,
    val canCancelTurn: Boolean = false,
    val canSteerTurn: Boolean = false,
)

@Serializable
data class HealthResponse(
    val status: String,
    val service: String,
    val version: String,
    val protocolVersion: String,
    val hostMode: String,
    val engines: EngineReadiness,
)

@Serializable
data class EngineReadiness(
    val liveAgy2Ready: Boolean,
    val acpReady: Boolean,
)

@Serializable
data class PairExchangeRequest(
    val pin: String,
    val deviceName: String,
    val platform: String = "android",
)

@Serializable
data class PairExchangeResponse(
    val deviceId: String,
    val accessToken: String,
    val hostName: String,
    val protocolVersion: String,
)

@Serializable
data class ProjectItem(
    val id: String,
    val name: String,
    val folders: List<String> = emptyList(),
    val isWorkspaceOnly: Boolean = false,
)

@Serializable
data class ProjectsResponse(
    val projects: List<ProjectItem> = emptyList(),
)

@Serializable
data class ConversationSummary(
    val id: String,
    val engine: EngineKind = EngineKind.LIVE_AGY2,
    val projectId: String? = null,
    val title: String,
    val summary: String? = null,
    val runState: RunState = RunState.IDLE,
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val archived: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String,
    val capabilities: EngineCapabilities = EngineCapabilities(),
)

@Serializable
data class ConversationsResponse(
    val conversations: List<ConversationSummary> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
data class ToolCallItem(
    val id: String? = null,
    val name: String,
    val summary: String? = null,
    val argsJson: String? = null,
    val outputPreview: String? = null,
    val status: String = "done",
)

@Serializable
data class TranscriptStep(
    val stepIndex: Int,
    val role: String,
    val type: String,
    val status: String,
    val createdAt: String,
    val model: String? = null,
    val content: String? = null,
    val thinking: String? = null,
    val toolCalls: List<ToolCallItem> = emptyList(),
)

@Serializable
data class ArtifactItem(
    val path: String,
    val name: String,
    val mimeType: String? = null,
    val sizeBytes: Long = 0L,
    val updatedAt: String,
)

@Serializable
data class QuotaBucket(
    val id: String,
    val name: String,
    val window: String,
    val remainingFraction: Double,
    val resetTime: String? = null,
)

@Serializable
data class ConnectionConfig(
    val baseUrl: String = DEFAULT_BRIDGE_URL,
    val accessToken: String? = null,
    val hostName: String? = null,
) {
    val isPaired: Boolean
        get() = !accessToken.isNullOrBlank()

    companion object {
        const val DEFAULT_BRIDGE_URL = "http://192.168.1.6:7842"
    }
}
