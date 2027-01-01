package com.pocketagy.app.ui.chat

import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep

internal sealed interface ChatDisplayItem {
    val stableKey: String
    val contentType: String

    data class SingleStep(
        val step: TranscriptStep,
        val isIntermediateNarration: Boolean = false,
    ) : ChatDisplayItem {
        override val stableKey: String = "step_${step.stepIndex}"
        override val contentType: String = step.role.lowercase()
    }

    data class ToolBatch(
        val firstStepIndex: Int,
        val toolCalls: List<ToolCallItem>,
    ) : ChatDisplayItem {
        override val stableKey: String = "tool_batch_$firstStepIndex"
        override val contentType: String = "tool_batch"
    }
}

/**
 * Normalizes raw Antigravity / ACP transcript steps into clean, calm mobile display items:
 * 1. Folds orphan sequential `role == "tool"` receipt steps (`Created At: ... Completed At: ...`)
 *    into the preceding step's `toolCalls[k].outputPreview` so tool outputs live inside tool pills
 *    rather than cluttering the chat stream as raw `(i)` info rows.
 * 2. Hides internal UI bookkeeping tools (`update_focus`, `update_steps`) from tool pills.
 * 3. Collapses consecutive tool-only turns into a single calm `ToolActivityGroupCard`.
 * 4. Marks intermediate tool-calling narration turns so bulky Copy/Share footers stay quiet
 *    until actual assistant responses.
 */
internal object TranscriptDisplayNormalizer {

    private const val MAX_OUTPUT_PREVIEW_CHARS = 4000

    private val INTERNAL_UI_TOOLS = setOf(
        "update_focus",
        "update_steps",
    )

    private val TIMESTAMP_HEADER_REGEX = Regex(
        pattern = "^(?:Created At:[^\\r\\n]*(?:\\r?\\n|$)|Completed At:[^\\r\\n]*(?:\\r?\\n|$))+",
        option = RegexOption.IGNORE_CASE,
    )

    private val NON_ZERO_EXIT_REGEX = Regex(
        pattern = "Command exited with code\\s+(-?\\d+)",
        option = RegexOption.IGNORE_CASE,
    )

    fun stripTimestampHeader(raw: String): String =
        raw.replace(TIMESTAMP_HEADER_REGEX, "").trim()

    fun buildDisplayItems(rawSteps: List<TranscriptStep>): List<ChatDisplayItem> {
        if (rawSteps.isEmpty()) return emptyList()

        val folded = foldToolResultsAndFilterNoise(rawSteps)
        if (folded.isEmpty()) return emptyList()

        val result = ArrayList<ChatDisplayItem>(folded.size)
        var i = 0
        while (i < folded.size) {
            val current = folded[i]
            if (isToolOnlyStep(current)) {
                val batchCalls = mutableListOf<ToolCallItem>()
                val firstIdx = current.stepIndex
                var j = i
                while (j < folded.size && isToolOnlyStep(folded[j])) {
                    batchCalls.addAll(folded[j].toolCalls)
                    j++
                }
                if (j - i >= 2 || batchCalls.size >= 2) {
                    result.add(
                        ChatDisplayItem.ToolBatch(
                            firstStepIndex = firstIdx,
                            toolCalls = batchCalls,
                        ),
                    )
                } else {
                    result.add(ChatDisplayItem.SingleStep(step = current))
                }
                i = j
            } else {
                val isIntermediateNarration = current.role.equals("assistant", ignoreCase = true) &&
                    current.toolCalls.isNotEmpty()
                result.add(
                    ChatDisplayItem.SingleStep(
                        step = current,
                        isIntermediateNarration = isIntermediateNarration,
                    ),
                )
                i++
            }
        }
        return result
    }

    internal fun foldToolResultsAndFilterNoise(rawSteps: List<TranscriptStep>): List<TranscriptStep> {
        // First pass: attach sequential orphan tool-result steps onto the preceding step's toolCalls
        // BEFORE filtering internal tools so 1-to-1 positional matching stays exact!
        val attached = ArrayList<TranscriptStep>(rawSteps.size)
        var parentIdx = -1
        var toolCursor = 0

        for (step in rawSteps) {
            if (isInternalHarnessSystemNotice(step)) {
                continue
            }
            val isOrphanToolResult = isOrphanToolResultStep(step)
            if (isOrphanToolResult) {
                val rawContent = step.content.orEmpty()
                val hasTimestampHeader = rawContent.trimStart().startsWith("Created At:", ignoreCase = true) ||
                    rawContent.trimStart().startsWith("Completed At:", ignoreCase = true)
                val cleaned = stripTimestampHeader(rawContent)

                if (parentIdx >= 0) {
                    val parent = attached[parentIdx]
                    if (toolCursor < parent.toolCalls.size) {
                        val updatedCalls = parent.toolCalls.toMutableList()
                        val target = updatedCalls[toolCursor]
                        val preview = if (cleaned.length > MAX_OUTPUT_PREVIEW_CHARS) {
                            "${cleaned.take(MAX_OUTPUT_PREVIEW_CHARS)}\n…(truncated)"
                        } else {
                            cleaned
                        }
                        val nextStatus = if (target.status.equals("error", ignoreCase = true) || looksLikeErrorOutput(cleaned)) {
                            "error"
                        } else {
                            target.status
                        }
                        updatedCalls[toolCursor] = target.copy(
                            outputPreview = target.outputPreview ?: preview.takeIf { it.isNotEmpty() },
                            status = nextStatus,
                        )
                        attached[parentIdx] = parent.copy(toolCalls = updatedCalls)
                        toolCursor += 1
                        continue
                    }
                }

                // Drop empty or boilerplate "OK" tool receipts even when orphaned by pagination
                if (cleaned.isEmpty() || (hasTimestampHeader && cleaned.equals("OK", ignoreCase = true))) {
                    continue
                }

                // If it's a timestamped tool receipt with no preceding parent (e.g. tail pagination boundary),
                // drop non-error routine tool stdout rather than leaking raw "(i)" noise into chat
                if (hasTimestampHeader && !looksLikeErrorOutput(cleaned)) {
                    continue
                }

                attached.add(step.copy(content = cleaned))
                continue
            }

            attached.add(step)
            if (step.toolCalls.isNotEmpty()) {
                parentIdx = attached.lastIndex
                toolCursor = 0
            } else if (step.role.equals("user", ignoreCase = true) || step.role.equals("assistant", ignoreCase = true)) {
                parentIdx = -1
                toolCursor = 0
            }
        }

        // Second pass: remove pure internal UI bookkeeping tools (`update_focus`, `update_steps`)
        // and omit steps that become completely empty afterwards.
        val cleaned = ArrayList<TranscriptStep>(attached.size)
        for (step in attached) {
            if (step.toolCalls.isEmpty()) {
                val hasVisibleBody = !step.content.isNullOrBlank() || !step.thinking.isNullOrBlank()
                if (hasVisibleBody) {
                    cleaned.add(step)
                }
                continue
            }

            val visibleTools = step.toolCalls.filterNot { isInternalUiTool(it.name) }
            val hasVisibleBody = !step.content.isNullOrBlank() ||
                !step.thinking.isNullOrBlank() ||
                visibleTools.isNotEmpty()
            if (hasVisibleBody) {
                cleaned.add(
                    if (visibleTools.size == step.toolCalls.size) {
                        step
                    } else {
                        step.copy(toolCalls = visibleTools)
                    },
                )
            }
        }

        return cleaned
    }

    private fun isInternalHarnessSystemNotice(step: TranscriptStep): Boolean {
        if (step.role.equals("user", ignoreCase = true) ||
            step.role.equals("assistant", ignoreCase = true) ||
            step.toolCalls.isNotEmpty()
        ) {
            return false
        }
        val trimmed = step.content?.trimStart().orEmpty()
        return trimmed.startsWith("The following is a <SYSTEM_MESSAGE>", ignoreCase = true) ||
            trimmed.startsWith("<SYSTEM_MESSAGE>", ignoreCase = true)
    }

    private fun isOrphanToolResultStep(step: TranscriptStep): Boolean {
        if (step.toolCalls.isNotEmpty() || !step.thinking.isNullOrBlank()) {
            return false
        }
        val roleLower = step.role.lowercase()
        if (roleLower == "tool") {
            return true
        }
        if (roleLower != "user" && roleLower != "assistant") {
            val trimmed = step.content?.trimStart().orEmpty()
            return trimmed.startsWith("Created At:", ignoreCase = true) ||
                trimmed.startsWith("Completed At:", ignoreCase = true)
        }
        return false
    }

    private fun isInternalUiTool(rawName: String): Boolean {
        val normalized = rawName.substringAfterLast(':').lowercase()
        return normalized in INTERNAL_UI_TOOLS
    }

    private fun isToolOnlyStep(step: TranscriptStep): Boolean =
        !step.role.equals("user", ignoreCase = true) &&
            step.toolCalls.isNotEmpty() &&
            step.content.isNullOrBlank() &&
            step.thinking.isNullOrBlank()

    private fun looksLikeErrorOutput(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("Encountered error", ignoreCase = true) ||
            trimmed.startsWith("Error:", ignoreCase = true)
        ) {
            return true
        }
        val exitMatch = NON_ZERO_EXIT_REGEX.find(trimmed)
        if (exitMatch != null && exitMatch.groupValues.getOrNull(1) != "0") {
            return true
        }
        return false
    }
}
