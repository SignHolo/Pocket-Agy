package com.pocketagy.app.core.model

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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
    ) : ServerFrame()

    data class TranscriptStepFrame(
        val seq: Long,
        val conversationId: String,
        val step: TranscriptStep,
    ) : ServerFrame()

    data class ConversationStateFrame(
        val seq: Long,
        val conversationId: String,
        val runState: RunState,
        val title: String? = null,
        val awaitingDesktopInput: Boolean = false,
        val updatedAt: String,
    ) : ServerFrame()

    data class QuotaUpdated(
        val quota: QuotaSnapshot,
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
            )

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

            "conversation.state" -> {
                val seq = obj.longOrNull("seq") ?: return null
                val conversationId = obj.stringOrNull("conversationId") ?: return null
                val runStateElement = obj["runState"] ?: return null
                val runState = json.decodeFromJsonElement(RunState.serializer(), runStateElement)
                ServerFrame.ConversationStateFrame(
                    seq = seq,
                    conversationId = conversationId,
                    runState = runState,
                    title = obj.stringOrNull("title"),
                    awaitingDesktopInput = obj.booleanOrNull("awaitingDesktopInput") ?: false,
                    updatedAt = obj.stringOrNull("updatedAt") ?: "",
                )
            }

            "quota.updated" -> {
                val quotaElement = obj["quota"] ?: return null
                val quota = json.decodeFromJsonElement(QuotaSnapshot.serializer(), quotaElement)
                ServerFrame.QuotaUpdated(quota = quota)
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

private fun JsonObject.booleanOrNull(key: String): Boolean? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.booleanOrNull
}
