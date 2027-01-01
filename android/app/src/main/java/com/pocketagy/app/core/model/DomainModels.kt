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

@Serializable
enum class ActivityPhase {
    @SerialName("idle")
    IDLE,

    @SerialName("foreground_busy")
    FOREGROUND_BUSY,

    @SerialName("background_only")
    BACKGROUND_ONLY,
}

@Serializable
enum class PermissionMode(val wireValue: String, val label: String, val description: String) {
    @SerialName("request_review")
    REQUEST_REVIEW(
        wireValue = "request_review",
        label = "Request Review",
        description = "Run commands in sandbox; ask before sensitive operations.",
    ),

    @SerialName("auto")
    AUTO(
        wireValue = "auto",
        label = "Auto",
        description = "Automatically decide if commands run.",
    ),

    @SerialName("turbo")
    TURBO(
        wireValue = "turbo",
        label = "Turbo",
        description = "Run all commands without restrictions.",
    ),
    ;

    companion object {
        fun fromWireValue(raw: String?): PermissionMode = when (raw?.trim()?.lowercase()) {
            "auto" -> AUTO
            "turbo" -> TURBO
            else -> REQUEST_REVIEW
        }
    }
}

@Immutable
@Serializable
data class ContextUsage(
    val usedTokens: Int = 0,
    val maxTokens: Int = 1_048_576,
    val fraction: Double = 0.0,
)

@Immutable
@Serializable
data class StepAttachment(
    val id: String = "",
    val fileName: String = "",
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long? = null,
    val mediaId: String = "",
)

@Immutable
@Serializable
data class StepQuoteInput(
    val preview: String? = null,
    val text: String,
)

@Immutable
@Serializable
data class StepQuote(
    val index: Int = 0,
    val preview: String = "",
    val fullText: String = "",
)

@Immutable
@Serializable
data class QueuedMessageItem(
    val id: String,
    val conversationId: String,
    val content: String,
    val model: String? = null,
    val effort: String? = null,
    val attachmentCount: Int = 0,
    val deliveryMode: String = "queue",
    val createdAt: String = "",
    val sendAt: String? = null,
)

@Serializable
data class QueuedMessagesResponse(
    val conversationId: String = "",
    val items: List<QueuedMessageItem> = emptyList(),
)

@Serializable
data class UpdateQueueItemRequest(
    val content: String,
)

@Serializable
data class SetPermissionModeRequest(
    val permissionMode: PermissionMode,
)

@Serializable
data class RollbackRequest(
    val targetStepIndex: Int,
)

@Serializable
data class RollbackResponse(
    val conversationId: String = "",
    val rolledBackToStepIndex: Int = 0,
    val restoredText: String? = null,
    val steps: List<TranscriptStep> = emptyList(),
)

@Immutable
@Serializable
data class BackgroundTaskItem(
    val id: String,
    val kind: String = "schedule",
    val title: String = "Background Task",
    val status: String = "running",
    val summary: String? = null,
    val durationSeconds: Int? = null,
    val cronExpression: String? = null,
    val startedAt: String? = null,
    val firesAt: String? = null,
)

@Immutable
@Serializable
data class HostProfile(
    val id: String,
    val label: String,
    val lanUrl: String,
    val remoteUrl: String = "",
    val useRemoteEndpoint: Boolean = false,
    val hostName: String? = null,
    val deviceId: String? = null,
    val isPaired: Boolean = false,
    val lastUsedAtMs: Long = 0L,
) {
    val activeBaseUrl: String
        get() = if (useRemoteEndpoint && remoteUrl.isNotBlank()) remoteUrl else lanUrl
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
    val serverTime: String? = null,
    val serverEpochMs: Long? = null,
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
    val activityPhase: ActivityPhase? = null,
    val activeBackgroundTaskCount: Int = 0,
    val activeSubagentCount: Int = 0,
    val awaitingDesktopInput: Boolean = false,
    val permissionMode: PermissionMode? = null,
    val contextUsage: ContextUsage? = null,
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
    val isCompleteSnapshot: Boolean = false,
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
    val attachments: List<StepAttachment> = emptyList(),
    val quotes: List<StepQuote> = emptyList(),
    val canRollback: Boolean = false,
    val contextUsage: ContextUsage? = null,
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
    val activeProfileId: String? = null,
    val profileLabel: String? = null,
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
    val permissionMode: PermissionMode? = null,
    val prompt: String? = null,
    val attachmentIds: List<String> = emptyList(),
    val quotes: List<StepQuoteInput> = emptyList(),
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
    val deliveryMode: String? = null,
    val delaySeconds: Int? = null,
    val quotes: List<StepQuoteInput> = emptyList(),
)

@Serializable
data class SendMessageResponse(
    val accepted: Boolean = true,
    val conversationId: String = "",
    val queuedItem: QueuedMessageItem? = null,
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
    val typeName: String? = null,
    val conversationId: String? = null,
    val model: String? = null,
    val promptPreview: String? = null,
    val resultPreview: String? = null,
    val startedAt: String? = null,
    val updatedAt: String? = null,
    val source: String = "tool_call",
    val artifactCount: Int = 0,
    val stepCount: Int = 0,
)

@Immutable
@Serializable
data class AgentStepItem(
    val title: String,
    val status: String = "pending",
)

@Immutable
@Serializable
data class ToolActivitySummaryItem(
    val id: String? = null,
    val name: String,
    val status: String = "done",
    val summary: String? = null,
    val createdAt: String? = null,
    val errorPreview: String? = null,
)

@Immutable
@Serializable
data class ToolActivityStats(
    val totalCalls: Int = 0,
    val runningCount: Int = 0,
    val errorCount: Int = 0,
    val recentTools: List<ToolActivitySummaryItem> = emptyList(),
)

@Immutable
@Serializable
data class OverviewGitFileItem(
    val path: String,
    val status: String = "M",
    val additions: Int = 0,
    val deletions: Int = 0,
)

@Immutable
@Serializable
data class OverviewGitSummary(
    val branch: String? = null,
    val totalFiles: Int = 0,
    val additions: Int = 0,
    val deletions: Int = 0,
    val files: List<OverviewGitFileItem> = emptyList(),
)

@Immutable
@Serializable
data class SubagentDetailResponse(
    val parentConversationId: String,
    val conversationId: String,
    val role: String = "Subagent",
    val typeName: String? = null,
    val status: String = "done",
    val model: String? = null,
    val summary: String? = null,
    val startedAt: String? = null,
    val updatedAt: String? = null,
    val steps: List<TranscriptStep> = emptyList(),
    val artifacts: List<ArtifactItem> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
)

@Immutable
@Serializable
data class AkagiTimer(
    val id: String,
    val kind: String = "alarm",
    val roomId: String,
    val fireAt: String,
    val prompt: String,
    val label: String = "",
    val onLate: String = "deliver",
    val maxLateMinutes: Int? = null,
    val status: String = "pending",
    val createdAt: String = "",
    val deliveredAt: String? = null,
    val resolvedAt: String? = null,
    val lateByMinutes: Int? = null,
    val skipReason: String? = null,
    val interruptedReason: String? = null,
    val resetAt: String? = null,
)

@Immutable
@Serializable
data class AkagiPulseOp(
    val opId: String,
    val seq: Int = 0,
    val cmd: String,
    val createdAt: String = "",
    val timer: AkagiTimer? = null,
    val id: String? = null,
    val roomId: String? = null,
)

@Serializable
data class AkagiPendingOpsResponse(
    val ops: List<AkagiPulseOp> = emptyList(),
)

@Serializable
data class AkagiPulseAckRequest(
    val ackedOpIds: List<String> = emptyList(),
    val timers: List<AkagiTimer> = emptyList(),
)

@Serializable
data class AkagiTimersSyncRequest(
    val timers: List<AkagiTimer> = emptyList(),
)

@Serializable
data class AkagiTimerDeliverRequest(
    val timerId: String,
    val kind: String,
    val roomId: String,
    val fireAt: String,
    val prompt: String,
    val label: String = "",
    val lateByMinutes: Int = 0,
    val deliveryKey: String,
    val manualRecover: Boolean = false,
    val recoveryReason: String? = null,
    val clientClockOffsetMs: Long? = null,
    val lateBySeconds: Int? = null,
    val triggerSource: String? = null,
)

@Serializable
data class AkagiTimerDeliverResponse(
    val status: String,
    val duplicate: Boolean = false,
    val deliveredAt: String? = null,
    val deliveredToRoomId: String? = null,
    val retryAfterSeconds: Int? = null,
    val window: String? = null,
    val resetAt: String? = null,
    val groupName: String? = null,
    val message: String? = null,
    val fallbackNotified: Boolean = false,
)

@Immutable
@Serializable
data class AkagiRoomInfo(
    val id: String,
    val conversationId: String? = null,
    val name: String,
    val purpose: String = "",
    val tone: String = "",
    val lastActive: String? = null,
    val brief: String = "",
) {
    val resolvedConversationId: String
        get() = conversationId?.takeIf { it.isNotBlank() } ?: id
}

@Immutable
@Serializable
data class AkagiRoomsSnapshot(
    val version: Int = 1,
    val currentRoomId: String? = null,
    val heartbeatRoomId: String? = null,
    val nextHeartbeatFireAt: String? = null,
    val rooms: List<AkagiRoomInfo> = emptyList(),
) {
    fun resolveConversationId(roomId: String): String {
        val matched = rooms.firstOrNull { it.id == roomId || it.conversationId == roomId }
        return matched?.resolvedConversationId ?: roomId
    }
}

@Serializable
data class AkagiSummonRequest(
    val name: String? = null,
    val tailCount: Int? = null,
)

@Serializable
data class AkagiSummonResponse(
    val accepted: Boolean = true,
    val roomId: String = "",
    val tailCount: Int = 0,
    val message: String = "",
)

@Immutable
@Serializable
data class ConversationOverview(
    val conversationId: String,
    val artifacts: List<ArtifactItem> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
    val subagents: List<SubagentItem> = emptyList(),
    val backgroundTasks: List<BackgroundTaskItem> = emptyList(),
    val focus: String? = null,
    val steps: List<AgentStepItem> = emptyList(),
    val toolStats: ToolActivityStats? = null,
    val gitSummary: OverviewGitSummary? = null,
    val queuedMessages: List<QueuedMessageItem> = emptyList(),
    val pendingPermissionsCount: Int = 0,
    val pendingElicitationsCount: Int = 0,
    val contextUsage: ContextUsage? = null,
    val permissionMode: PermissionMode? = null,
    val activityPhase: ActivityPhase? = null,
    val persistentTimers: List<AkagiTimer> = emptyList(),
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
    val mimeType: String? = null,
) {
    val isImage: Boolean
        get() = mimeType?.startsWith("image/", ignoreCase = true) == true ||
            name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    companion object {
        val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif")
    }
}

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
    val truncated: Boolean = false,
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
