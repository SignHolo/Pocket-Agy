package com.pocketagy.app.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.CodeTextStyle
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

private val prettyJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
}

/**
 * Collapsible Claude/Antigravity-style activity summary for consecutive tool-only steps,
 * keeping multi-tool research bursts calm and scannable while allowing 1-tap drill-down.
 */
@Composable
fun ToolActivityGroupCard(
    toolCalls: List<ToolCallItem>,
    groupKey: String,
    modifier: Modifier = Modifier,
) {
    if (toolCalls.isEmpty()) return
    val view = LocalView.current
    val hasRunning = remember(toolCalls) {
        toolCalls.any { isRunningToolStatus(it.status) }
    }
    val hasError = remember(toolCalls) {
        toolCalls.any {
            val s = it.status.lowercase()
            s == "error" || s == "failed"
        }
    }
    var expanded by rememberSaveable(groupKey) {
        mutableStateOf(false)
    }

    val summaryLabel = remember(toolCalls, hasRunning) {
        buildActivityGroupSummary(toolCalls, hasRunning)
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "activityGroupChevron",
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = if (expanded) 0.9f else 0.62f),
            border = BorderStroke(
                width = 1.dp,
                color = when {
                    hasError -> StatusError.copy(alpha = 0.45f)
                    hasRunning -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.72f)
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable {
                    expanded = !expanded
                    view.performPocketHaptic(HapticCue.TICK)
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToolStatusDot(
                    status = when {
                        hasError -> "error"
                        hasRunning -> "running"
                        else -> "done"
                    },
                )
                Text(
                    text = summaryLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse tool activity" else "Expand tool activity",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronRotation),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            ToolCallPills(
                toolCalls = toolCalls,
                stepKey = groupKey,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolCallPills(
    toolCalls: List<ToolCallItem>,
    stepKey: String = "",
    modifier: Modifier = Modifier,
) {
    if (toolCalls.isEmpty()) return
    val view = LocalView.current

    var expandedKey by rememberSaveable(stepKey) {
        mutableStateOf<String?>(null)
    }

    val selectedToolCall = remember(toolCalls, expandedKey) {
        toolCalls.withIndex().firstOrNull { (index, item) ->
            pillKey(index, item) == expandedKey
        }?.value
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            toolCalls.forEachIndexed { index, toolCall ->
                val itemKey = pillKey(index, toolCall)
                key(itemKey) {
                    val isSelected = expandedKey == itemKey
                    ToolCallPill(
                        toolCall = toolCall,
                        selected = isSelected,
                        onClick = {
                            expandedKey = if (isSelected) null else itemKey
                            view.performPocketHaptic(HapticCue.TICK)
                        },
                    )
                }
            }
        }

        AnimatedVisibility(visible = selectedToolCall != null) {
            selectedToolCall?.let { toolCall ->
                ToolCallDetailCard(toolCall = toolCall)
            }
        }
    }
}

@Composable
private fun ToolCallPill(
    toolCall: ToolCallItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val label = remember(toolCall.summary, toolCall.name) {
        toolCall.summary?.takeIf { it.isNotBlank() } ?: humanizeToolName(toolCall.name)
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline
            },
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = iconForTool(toolCall.name),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ToolStatusDot(status = toolCall.status)
        }
    }
}

@Composable
private fun ToolStatusDot(status: String) {
    val normalized = status.lowercase()
    val isRunning = isRunningToolStatus(normalized)
    val dotColor = when {
        normalized == "error" || normalized == "failed" -> StatusError
        normalized == "warning" || normalized == "awaiting_approval" -> StatusWarning
        else -> StatusRunning
    }

    val pulseModifier = if (isRunning) {
        val transition = rememberInfiniteTransition(label = "toolStatusPulse")
        val alpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "toolDotAlpha",
        )
        Modifier.graphicsLayer { this.alpha = alpha }
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .size(7.dp)
            .then(pulseModifier)
            .background(color = dotColor, shape = CircleShape),
    )
}

@Composable
private fun ToolCallDetailCard(toolCall: ToolCallItem) {
    val clipboardManager = LocalClipboardManager.current
    val view = LocalView.current
    var copied by remember(toolCall.id, toolCall.name) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    val formattedArgs = remember(toolCall.argsJson) {
        formatJsonOrRaw(toolCall.argsJson)
    }
    val outputText = toolCall.outputPreview?.takeIf { it.isNotBlank() }
    val primaryColor = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val formattedOutput = remember(outputText, toolCall.name, primaryColor, onSurface) {
        if (outputText == null) null else buildToolOutputAnnotated(outputText, primaryColor, onSurface)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = toolCall.name,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = toolCall.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (toolCall.status.lowercase()) {
                        "error", "failed" -> StatusError
                        "running", "in_progress" -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (!formattedArgs.isNullOrBlank() || outputText != null) {
                    IconButton(
                        onClick = {
                            val combined = buildString {
                                append(toolCall.name)
                                if (!formattedArgs.isNullOrBlank()) {
                                    append("\n\nArguments:\n")
                                    append(formattedArgs)
                                }
                                if (outputText != null) {
                                    append("\n\nOutput:\n")
                                    append(outputText)
                                }
                            }
                            clipboardManager.setText(AnnotatedString(combined))
                            view.performPocketHaptic(HapticCue.COPY)
                            copied = true
                        },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy tool details",
                            tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            if (!formattedArgs.isNullOrBlank()) {
                Text(
                    text = "Arguments",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = formattedArgs,
                            style = CodeTextStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (formattedOutput != null) {
                Text(
                    text = "Output",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = formattedOutput,
                            style = CodeTextStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (formattedArgs.isNullOrBlank() && formattedOutput == null) {
                Text(
                    text = "No arguments or output recorded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun isRunningToolStatus(status: String): Boolean {
    val normalized = status.lowercase()
    return normalized == "running" || normalized == "in_progress" || normalized == "pending"
}

private fun buildActivityGroupSummary(toolCalls: List<ToolCallItem>, hasRunning: Boolean): String {
    var reads = 0
    var edits = 0
    var commands = 0
    var searches = 0
    var other = 0

    for (call in toolCalls) {
        val base = call.name.substringAfterLast(':').lowercase()
        when (base) {
            "read_file", "view_file", "view_file_outline", "view_code_item" -> reads++
            "edit_file", "write_file", "write_to_file", "replace_file_content", "multi_replace_file_content" -> edits++
            "run_command", "command_status", "send_command_input" -> commands++
            "search_web", "grep_search", "find_by_name" -> searches++
            else -> other++
        }
    }

    val parts = mutableListOf<String>()
    if (reads > 0) parts += "Read $reads ${if (reads == 1) "file" else "files"}"
    if (searches > 0) parts += "$searches ${if (searches == 1) "search" else "searches"}"
    if (edits > 0) parts += "Edited $edits ${if (edits == 1) "file" else "files"}"
    if (commands > 0) parts += "Ran $commands ${if (commands == 1) "command" else "commands"}"
    if (other > 0) parts += "$other ${if (other == 1) "tool" else "tools"}"

    val prefix = if (hasRunning) "Working · " else ""
    return prefix + parts.joinToString(" · ").ifBlank { "${toolCalls.size} actions" }
}

private fun formatJsonOrRaw(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return trimmed
    return runCatching {
        val elem = prettyJson.parseToJsonElement(trimmed)
        prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), elem)
    }.getOrDefault(trimmed)
}

private fun buildToolOutputAnnotated(
    output: String,
    hunkColor: Color,
    defaultColor: Color,
): AnnotatedString {
    val lines = output.split('\n')
    val looksLikeDiff = lines.any { it.startsWith("@@ ") || it.startsWith("diff --git") }
    if (!looksLikeDiff) return AnnotatedString(output)

    return buildAnnotatedString {
        lines.forEachIndexed { idx, line ->
            if (idx > 0) append('\n')
            when {
                line.startsWith("+") && !line.startsWith("+++") ->
                    withStyle(SpanStyle(color = StatusRunning)) { append(line) }
                line.startsWith("-") && !line.startsWith("---") ->
                    withStyle(SpanStyle(color = StatusError)) { append(line) }
                line.startsWith("@@") ->
                    withStyle(SpanStyle(color = hunkColor, fontWeight = FontWeight.Medium)) { append(line) }
                else ->
                    withStyle(SpanStyle(color = defaultColor)) { append(line) }
            }
        }
    }
}

private fun pillKey(index: Int, item: ToolCallItem): String =
    item.id?.takeIf { it.isNotBlank() } ?: "${index}_${item.name}"

private fun iconForTool(name: String): ImageVector {
    val base = name.substringAfterLast(':').lowercase()
    return when (base) {
        "read_file", "view_file", "view_file_outline", "view_code_item" -> Icons.Rounded.Description
        "run_command", "command_status", "send_command_input" -> Icons.Rounded.Terminal
        "edit_file", "write_file", "write_to_file", "replace_file_content", "multi_replace_file_content" -> Icons.Rounded.Edit
        "search_web", "grep_search", "find_by_name" -> Icons.Rounded.Search
        "invoke_subagent" -> Icons.Rounded.SmartToy
        else -> Icons.Rounded.Build
    }
}

private fun humanizeToolName(rawName: String): String {
    val clean = rawName.substringAfterLast(':')
    return clean
        .split('_', '-')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
        .ifBlank { rawName }
}
