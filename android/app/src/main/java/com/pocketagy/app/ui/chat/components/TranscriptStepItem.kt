package com.pocketagy.app.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.components.markdown.MarkdownText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
fun TranscriptStepItem(
    step: TranscriptStep,
    isStreaming: Boolean,
    onOpenArtifact: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (step.role.lowercase()) {
        "user" -> {
            Box(
                modifier = modifier.fillMaxWidth(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = step.content.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        )
                    }
                }
            }
        }

        "assistant" -> {
            val artifactFileNames = remember(step.toolCalls) {
                extractArtifactFileNames(step.toolCalls)
            }

            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!step.thinking.isNullOrBlank()) {
                    ThoughtAccordion(
                        thinking = step.thinking,
                        isStreaming = isStreaming,
                    )
                }

                if (step.toolCalls.isNotEmpty()) {
                    ToolCallPills(toolCalls = step.toolCalls)
                }

                artifactFileNames.forEach { fileName ->
                    key(fileName) {
                        ArtifactCard(
                            name = fileName,
                            subtitle = "Artifact · Markdown",
                            onClick = { onOpenArtifact(fileName) },
                        )
                    }
                }

                if (!step.content.isNullOrBlank()) {
                    MarkdownText(
                        markdown = step.content,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }

        else -> {
            // tool / system
            if (step.toolCalls.isNotEmpty()) {
                ToolCallPills(
                    toolCalls = step.toolCalls,
                    modifier = modifier,
                )
            } else if (!step.content.isNullOrBlank()) {
                Row(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = step.content.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val tolerantJson = Json { ignoreUnknownKeys = true }

private fun extractArtifactFileNames(toolCalls: List<ToolCallItem>): List<String> {
    if (toolCalls.isEmpty()) return emptyList()

    val found = linkedSetOf<String>()
    for (toolCall in toolCalls) {
        val baseName = toolCall.name.substringAfterLast(':').lowercase()
        if (baseName != "write_file" && baseName != "edit_file") continue
        val rawArgs = toolCall.argsJson?.takeIf { it.isNotBlank() } ?: continue

        val path = runCatching {
            val obj = tolerantJson.parseToJsonElement(rawArgs) as? JsonObject ?: return@runCatching null
            val rawValue = obj.entries.firstOrNull { (k, _) ->
                k.equals("Path", ignoreCase = true) ||
                    k.equals("TargetFile", ignoreCase = true) ||
                    k.equals("file_path", ignoreCase = true) ||
                    k.equals("filePath", ignoreCase = true)
            }?.value as? JsonPrimitive
            rawValue?.contentOrNull
        }.getOrNull() ?: continue

        val normalized = path.replace('\\', '/')
        val isArtifactDir = normalized.contains("/brain/", ignoreCase = true) ||
            normalized.startsWith("brain/", ignoreCase = true)
        if (isArtifactDir && normalized.endsWith(".md", ignoreCase = true)) {
            val fileName = normalized.substringAfterLast('/')
            if (fileName.isNotBlank()) {
                found += fileName
            }
        }
    }
    return found.toList()
}
