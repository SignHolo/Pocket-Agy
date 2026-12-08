package com.pocketagy.app.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.ui.theme.CodeTextStyle
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolCallPills(
    toolCalls: List<ToolCallItem>,
    modifier: Modifier = Modifier,
) {
    if (toolCalls.isEmpty()) return

    var expandedKey by remember { mutableStateOf<String?>(null) }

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
    val isRunning = normalized == "running" || normalized == "in_progress" || normalized == "pending"
    val dotColor = when {
        normalized == "error" || normalized == "failed" -> StatusError
        normalized == "warning" || normalized == "awaiting_approval" -> StatusWarning
        else -> StatusRunning
    }

    val pulseAlpha = if (isRunning) {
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
        alpha
    } else {
        1f
    }

    Box(
        modifier = Modifier
            .size(7.dp)
            .alpha(pulseAlpha)
            .background(color = dotColor, shape = CircleShape),
    )
}

@Composable
private fun ToolCallDetailCard(toolCall: ToolCallItem) {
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
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = toolCall.name,
                    style = MaterialTheme.typography.labelMedium,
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
            }

            if (!toolCall.argsJson.isNullOrBlank()) {
                Text(
                    text = "Arguments",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        text = toolCall.argsJson,
                        style = CodeTextStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (!toolCall.outputPreview.isNullOrBlank()) {
                Text(
                    text = "Output",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        text = toolCall.outputPreview,
                        style = CodeTextStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (toolCall.argsJson.isNullOrBlank() && toolCall.outputPreview.isNullOrBlank()) {
                Text(
                    text = "No arguments or output recorded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
