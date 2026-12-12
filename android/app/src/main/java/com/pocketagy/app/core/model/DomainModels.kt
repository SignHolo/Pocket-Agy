package com.pocketagy.app.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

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

@Immutable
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

@Immutable
@Serializable
data class ProjectItem(
    val id: String,
    val name: String,
    val folders: List<String> = emptyList(),
    val isWorkspaceOnly: Boolean = false,
    val pinned: Boolean = false,
    val starred: Boolean = false,
)

@Serializable
data class UpdateProjectRequest(
    val pinned: Boolean? = null,
    val starred: Boolean? = null,
)

@Serializable
data class ProjectsResponse(
    val projects: List<ProjectItem> = emptyList(),
)

@Immutable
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

@Immutable
@Serializable
data class ToolCallItem(
    val id: String? = null,
    val name: String,
    val summary: String? = null,
    val argsJson: String? = null,
    val outputPreview: String? = null,
    val status: String = "done",
)

@Immutable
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

@Immutable
@Serializable
data class ArtifactItem(
    val path: String,
    val name: String,
    val mimeType: String? = null,
    val sizeBytes: Long = 0L,
    val updatedAt: String,
)

@Immutable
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
    val deviceId: String? = null,
) {
    val isPaired: Boolean
        get() = !accessToken.isNullOrBlank()

    companion object {
        const val DEFAULT_BRIDGE_URL = "http://192.168.1.6:7842"
    }
}

@Serializable
data class HostStatus(
    val hostName: String = "",
    val advertiseHost: String = "",
    val port: Int = 7842,
    val hostMode: String = "standalone",
    val agyVersion: String? = null,
    val engines: EngineReadiness = EngineReadiness(liveAgy2Ready = false, acpReady = false),
)

@Serializable
data class PairedDevice(
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android",
    val createdAt: String = "",
    val lastSeenAt: String = "",
)

@Serializable
data class DevicesResponse(
    val devices: List<PairedDevice> = emptyList(),
)

@Serializable
data class CreateConversationRequest(
    val engine: EngineKind = EngineKind.LIVE_AGY2,
    val projectId: String? = null,
    val title: String? = null,
    val model: String? = null,
    val effort: String? = null,
    val prompt: String? = null,
    val attachmentIds: List<String> = emptyList(),
)

@Serializable
data class UpdateConversationRequest(
    val title: String? = null,
    val pinned: Boolean? = null,
    val starred: Boolean? = null,
    val archived: Boolean? = null,
)

@Serializable
data class SendMessageRequest(
    val content: String,
    val model: String? = null,
    val effort: String? = null,
    val attachmentIds: List<String> = emptyList(),
)

@Serializable
data class SendMessageResponse(
    val accepted: Boolean = true,
    val conversationId: String = "",
)

@Immutable
@Serializable
data class TranscriptResponse(
    val conversationId: String,
    val steps: List<TranscriptStep> = emptyList(),
    val hasMore: Boolean = false,
)

@Immutable
@Serializable
data class SubagentItem(
    val id: String,
    val role: String,
    val status: String = "done",
)

@Immutable
@Serializable
data class ConversationOverview(
    val conversationId: String,
    val artifacts: List<ArtifactItem> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
    val subagents: List<SubagentItem> = emptyList(),
)

@Immutable
@Serializable
data class ModelOption(
    val id: String,
    val displayName: String,
    val family: String? = null,
    val effort: String? = null,
    val provider: String? = null,
    val availableOnLiveAgy2: Boolean = true,
    val availableOnAcp: Boolean = true,
)

@Serializable
data class ModelsResponse(
    val models: List<ModelOption> = emptyList(),
)

@Immutable
@Serializable
data class QuotaGroup(
    val name: String,
    val buckets: List<QuotaBucket> = emptyList(),
)

@Immutable
@Serializable
data class QuotaSnapshot(
    val fetchedAt: String = "",
    val groups: List<QuotaGroup> = emptyList(),
)

@Serializable
data class StagedUpload(
    val uploadId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
)

@Serializable
data class ApiError(
    val error: String,
    val message: String? = null,
)

@Serializable
data class PermissionDecisionRequest(
    val decision: String,
)

@Serializable
data class ElicitationQuestion(
    val id: String = "answer",
    val question: String = "",
    val options: List<String> = emptyList(),
    val isMultiSelect: Boolean = false,
)

@Serializable
data class ElicitationAnswerRequest(
    val answers: Map<String, JsonElement> = emptyMap(),
)

@Serializable
data class AutomationItem(
    val id: String,
    val displayName: String,
    val description: String = "",
    val enabled: Boolean = false,
    val isScheduled: Boolean = false,
    val cronExpression: String? = null,
    val restartPolicy: String = "always",
    val projectId: String? = null,
    val isSelf: Boolean = false,
)

@Serializable
data class AutomationsResponse(
    val automations: List<AutomationItem> = emptyList(),
)

@Serializable
data class ToggleAutomationRequest(
    val enabled: Boolean,
)

@Serializable
data class PluginItem(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String? = null,
    val enabled: Boolean = true,
    val hasUiPanel: Boolean = false,
)

@Serializable
data class PluginsResponse(
    val plugins: List<PluginItem> = emptyList(),
)

@Serializable
data class CrowdControlRunItem(
    val runId: String,
    val projectId: String,
    val projectName: String,
    val status: String = "UNKNOWN",
    val updatedAt: String = "",
    val summaryMarkdown: String = "",
)

@Serializable
data class CrowdControlRunsResponse(
    val runs: List<CrowdControlRunItem> = emptyList(),
)

@Serializable
data class WorkspaceFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean = false,
    val sizeBytes: Long = 0L,
)

@Serializable
data class WorkspaceFilesResponse(
    val projectId: String,
    val path: String = "",
    val entries: List<WorkspaceFileEntry> = emptyList(),
)

@Serializable
data class WorkspaceFileContent(
    val relativePath: String,
    val content: String = "",
    val sizeBytes: Long = 0L,
)

@Serializable
data class GitDiffFile(
    val path: String,
    val status: String = "M",
    val additions: Int = 0,
    val deletions: Int = 0,
    val unifiedDiff: String = "",
)

@Serializable
data class ProjectDiffResponse(
    val projectId: String,
    val branch: String? = null,
    val files: List<GitDiffFile> = emptyList(),
)
