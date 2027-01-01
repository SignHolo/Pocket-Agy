package com.pocketagy.app.core.model

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

sealed class ServerFrame {
    data class Hello(
        val protocolVersion: String,
        val hostMode: String,
        val serverTime: String,
    ) : ServerFrame()

    data class Pong(
        val ts: Long,
        val serverTs: Long? = null,
    ) : ServerFrame()

    data class SubscribeAckFrame(
        val conversationId: String,
        val lastSeq: Long,
        val replayed: Int,
        val truncated: Boolean,
    ) : ServerFrame()

    data class ConversationsDeltaFrame(
        val upserted: List<ConversationSummary>,
        val deletedIds: List<String>,
    ) : ServerFrame()

    data class ProjectsUpdatedFrame(
        val projects: List<ProjectItem>,
    ) : ServerFrame()

    data class TranscriptStepFrame(
        val seq: Long,
        val conversationId: String,
        val step: TranscriptStep,
    ) : ServerFrame()

    data class TranscriptResetFrame(
        val seq: Long,
        val conversationId: String,
        val steps: List<TranscriptStep>,
        val latestStepIndex: Int,
    ) : ServerFrame()

    data class ConversationStateFrame(
        val seq: Long,
        val conversationId: String,
        val runState: RunState,
        val activityPhase: ActivityPhase? = null,
        val activeBackgroundTaskCount: Int = 0,
        val permissionMode: PermissionMode? = null,
        val contextUsage: ContextUsage? = null,
        val title: String? = null,
        val awaitingDesktopInput: Boolean = false,
        val updatedAt: String,
    ) : ServerFrame()

    data class ConversationQueueUpdatedFrame(
        val seq: Long,
        val conversationId: String,
        val items: List<QueuedMessageItem>,
    ) : ServerFrame()

    data class QuotaUpdated(
        val quota: QuotaSnapshot,
    ) : ServerFrame()

    data class AkagiPulseOpsFrame(
        val ops: List<AkagiPulseOp>,
    ) : ServerFrame()

    data class AkagiTimersRefreshRequestedFrame(
        val requestId: String,
    ) : ServerFrame()

    data class AkagiRoomsUpdatedFrame(
        val snapshot: AkagiRoomsSnapshot,
    ) : ServerFrame()

    data class AkagiTimerInterruptedFrame(
        val timerId: String,
        val deliveryKey: String,
        val reason: String,
        val resetAt: String? = null,
        val message: String? = null,
    ) : ServerFrame()

    data class AcpDeltaFrame(
        val seq: Long,
        val conversationId: String,
        val channel: String,
        val delta: String,
    ) : ServerFrame()

    data class AcpToolCallFrame(
        val seq: Long,
        val conversationId: String,
        val toolCallId: String,
        val name: String,
        val status: String,
        val summary: String? = null,
        val diffPreview: String? = null,
    ) : ServerFrame()

    data class AcpTurnSnapshotFrame(
        val seq: Long,
        val conversationId: String,
        val turnId: Long,
        val text: String,
        val thinking: String,
        val toolCalls: List<ToolCallItem>,
    ) : ServerFrame()

    data class AcpPermissionRequestFrame(
        val seq: Long,
        val conversationId: String,
        val requestId: String,
        val toolName: String,
        val summary: String,
        val commandOrPath: String? = null,
    ) : ServerFrame()

    data class AcpElicitationRequestFrame(
        val seq: Long,
        val conversationId: String,
        val requestId: String,
        val questions: List<ElicitationQuestion>,
    ) : ServerFrame()

    data class ErrorFrame(
        val code: String,
        val message: String,
        val conversationId: String? = null,
    ) : ServerFrame()

    data class Unknown(
        val type: String,
    ) : ServerFrame()
}

fun decodeServerFrame(json: Json, text: String): ServerFrame? {
    val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
    val type = obj.stringOrNull("type") ?: return null

    return runCatching {
        when (type) {
            "hello" -> ServerFrame.Hello(
                protocolVersion = obj.stringOrNull("protocolVersion") ?: "",
                hostMode = obj.stringOrNull("hostMode") ?: "standalone",
                serverTime = obj.stringOrNull("serverTime") ?: "",
            )

            "pong" -> ServerFrame.Pong(
                ts = obj.longOrNull("ts") ?: 0L,
                serverTs = obj.longOrNull("serverTs"),
            )

            "subscribe.ack" -> {
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                ServerFrame.SubscribeAckFrame(
                    conversationId = conversationId,
                    lastSeq = obj.longOrNull("latestSeq") ?: obj.longOrNull("lastSeq") ?: 0L,
                    replayed = obj.intOrNull("replayedCount") ?: obj.intOrNull("replayed") ?: 0,
                    truncated = obj.booleanOrNull("resyncRequired") ?: obj.booleanOrNull("truncated") ?: false,
                )
            }

            "conversations.delta" -> {
                val upserted = obj["upserted"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(ConversationSummary.serializer()), el)
                }.orEmpty()
                val deletedIds = obj["deletedIds"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(String.serializer()), el)
                }.orEmpty()
                ServerFrame.ConversationsDeltaFrame(
                    upserted = upserted,
                    deletedIds = deletedIds,
                )
            }

            "projects.updated" -> {
                val projects = obj["projects"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(ProjectItem.serializer()), el)
                }.orEmpty()
                ServerFrame.ProjectsUpdatedFrame(projects = projects)
            }

            "transcript.step" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val stepElement = obj["step"] ?: return null
                val step = json.decodeFromJsonElement(TranscriptStep.serializer(), stepElement)
                ServerFrame.TranscriptStepFrame(
                    seq = seq,
                    conversationId = conversationId,
                    step = step,
                )
            }

            "transcript.reset" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val steps = obj["steps"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(TranscriptStep.serializer()), el)
                }.orEmpty()
                val latestStepIndex = obj.intOrNull("latestStepIndex") ?: -1
                ServerFrame.TranscriptResetFrame(
                    seq = seq,
                    conversationId = conversationId,
                    steps = steps,
                    latestStepIndex = latestStepIndex,
                )
            }

            "conversation.state" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val runStateElement = obj["runState"] ?: return null
                val runState = json.decodeFromJsonElement(RunState.serializer(), runStateElement)
                val activityPhase = obj["activityPhase"]?.takeUnless { it is JsonNull }?.let { el ->
                    runCatching { json.decodeFromJsonElement(ActivityPhase.serializer(), el) }.getOrNull()
                }
                val permissionMode = obj["permissionMode"]?.takeUnless { it is JsonNull }?.let { el ->
                    runCatching { json.decodeFromJsonElement(PermissionMode.serializer(), el) }.getOrNull()
                }
                val contextUsage = obj["contextUsage"]?.takeUnless { it is JsonNull }?.let { el ->
                    runCatching { json.decodeFromJsonElement(ContextUsage.serializer(), el) }.getOrNull()
                }
                ServerFrame.ConversationStateFrame(
                    seq = seq,
                    conversationId = conversationId,
                    runState = runState,
                    activityPhase = activityPhase,
                    activeBackgroundTaskCount = obj.intOrNull("activeBackgroundTaskCount") ?: 0,
                    permissionMode = permissionMode,
                    contextUsage = contextUsage,
                    title = obj.stringOrNull("title"),
                    awaitingDesktopInput = obj.booleanOrNull("awaitingDesktopInput") ?: false,
                    updatedAt = obj.stringOrNull("updatedAt") ?: "",
                )
            }

            "conversation.queue_updated" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val items = obj["items"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(QueuedMessageItem.serializer()), el)
                }.orEmpty()
                ServerFrame.ConversationQueueUpdatedFrame(
                    seq = seq,
                    conversationId = conversationId,
                    items = items,
                )
            }

            "quota.updated" -> {
                val quotaElement = obj["quota"] ?: return null
                val quota = json.decodeFromJsonElement(QuotaSnapshot.serializer(), quotaElement)
                ServerFrame.QuotaUpdated(quota = quota)
            }

            "akagi.pulse_ops" -> {
                val ops = obj["ops"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(AkagiPulseOp.serializer()), el)
                }.orEmpty()
                ServerFrame.AkagiPulseOpsFrame(ops = ops)
            }

            "akagi.timers_refresh_requested" -> {
                val requestId = obj.stringOrNull("requestId") ?: return null
                ServerFrame.AkagiTimersRefreshRequestedFrame(requestId = requestId)
            }

            "akagi.rooms_updated" -> {
                val snapshotEl = obj["snapshot"] ?: return null
                val snapshot = json.decodeFromJsonElement(AkagiRoomsSnapshot.serializer(), snapshotEl)
                ServerFrame.AkagiRoomsUpdatedFrame(snapshot = snapshot)
            }

            "akagi.timer_interrupted" -> {
                val timerId = obj.stringOrNull("timerId") ?: return null
                val deliveryKey = obj.stringOrNull("deliveryKey") ?: return null
                val reason = obj.stringOrNull("reason") ?: "quota_5h_cooldown"
                ServerFrame.AkagiTimerInterruptedFrame(
                    timerId = timerId,
                    deliveryKey = deliveryKey,
                    reason = reason,
                    resetAt = obj.stringOrNull("resetAt"),
                    message = obj.stringOrNull("message"),
                )
            }

            "acp.delta" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val channel = obj.stringOrNull("channel") ?: "text"
                val delta = obj.stringOrNull("delta") ?: return null
                ServerFrame.AcpDeltaFrame(
                    seq = seq,
                    conversationId = conversationId,
                    channel = channel,
                    delta = delta,
                )
            }

            "acp.tool_call" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val toolCallId = obj.stringOrNull("toolCallId") ?: return null
                val name = obj.stringOrNull("name") ?: "tool"
                val status = obj.stringOrNull("status") ?: "running"
                ServerFrame.AcpToolCallFrame(
                    seq = seq,
                    conversationId = conversationId,
                    toolCallId = toolCallId,
                    name = name,
                    status = status,
                    summary = obj.stringOrNull("summary"),
                    diffPreview = obj.stringOrNull("diffPreview"),
                )
            }

            "acp.turn_snapshot" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val toolCalls = obj["toolCalls"]?.let { el ->
                    json.decodeFromJsonElement(ListSerializer(ToolCallItem.serializer()), el)
                }.orEmpty()
                ServerFrame.AcpTurnSnapshotFrame(
                    seq = seq,
                    conversationId = conversationId,
                    turnId = obj.longOrNull("turnId") ?: 0L,
                    text = obj.stringOrNull("text") ?: "",
                    thinking = obj.stringOrNull("thinking") ?: "",
                    toolCalls = toolCalls,
                )
            }

            "acp.permission_request" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val requestId = obj.stringOrNull("requestId") ?: return null
                val toolName = obj.stringOrNull("toolName") ?: "Tool"
                val summary = obj.stringOrNull("summary") ?: "Allow tool execution?"
                ServerFrame.AcpPermissionRequestFrame(
                    seq = seq,
                    conversationId = conversationId,
                    requestId = requestId,
                    toolName = toolName,
                    summary = summary,
                    commandOrPath = obj.stringOrNull("commandOrPath"),
                )
            }

            "acp.elicitation_request" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val requestId = obj.stringOrNull("requestId") ?: return null
                val questionsEl = obj["questions"] ?: return null
                val questions = json.decodeFromJsonElement(
                    ListSerializer(ElicitationQuestion.serializer()),
                    questionsEl,
                )
                ServerFrame.AcpElicitationRequestFrame(
                    seq = seq,
                    conversationId = conversationId,
                    requestId = requestId,
                    questions = questions,
                )
            }

            "error" -> ServerFrame.ErrorFrame(
                code = obj.stringOrNull("code") ?: "UNKNOWN_ERROR",
                message = obj.stringOrNull("message") ?: "",
                conversationId = obj.stringOrNull("conversationId"),
            )

            else -> ServerFrame.Unknown(type = type)
        }
    }.getOrNull()
}

fun encodeSubscribe(
    conversationId: String,
    lastSeq: Long? = null,
    lastStepIndex: Int? = null,
): String = buildJsonObject {
    put("type", "subscribe")
    put("conversationId", conversationId)
    if (lastSeq != null) {
        put("lastSeq", lastSeq)
    }
    if (lastStepIndex != null) {
        put("lastStepIndex", lastStepIndex)
    }
}.toString()

fun encodeUnsubscribe(conversationId: String): String = buildJsonObject {
    put("type", "unsubscribe")
    put("conversationId", conversationId)
}.toString()

fun encodeSubscribeGlobal(): String = buildJsonObject {
    put("type", "subscribe_global")
}.toString()

fun encodeUnsubscribeGlobal(): String = buildJsonObject {
    put("type", "unsubscribe_global")
}.toString()

fun encodePing(ts: Long): String = buildJsonObject {
    put("type", "ping")
    put("ts", ts)
}.toString()

private fun JsonObject.stringOrNull(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull
}

private fun JsonObject.longOrNull(key: String): Long? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.longOrNull
}

private fun JsonObject.intOrNull(key: String): Int? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.intOrNull
}

private fun JsonObject.booleanOrNull(key: String): Boolean? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.booleanOrNull
}
