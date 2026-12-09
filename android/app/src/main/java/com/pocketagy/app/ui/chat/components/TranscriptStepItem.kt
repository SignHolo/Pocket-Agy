package com.pocketagy.app.ui.chat.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.components.markdown.MarkdownText
import com.pocketagy.app.ui.theme.BubbleStyle
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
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
    val appearance = LocalAppearanceConfig.current
    val density = appearance.messageDensity
    val radius = appearance.bubbleCornerRadiusDp
    val opacity = appearance.bubbleOpacity

    when (step.role.lowercase()) {
        "user" -> {
            val scheme = MaterialTheme.colorScheme
            val effectiveRadius = when (appearance.bubbleStyle) {
                BubbleStyle.COMPACT -> radius.coerceAtMost(12f)
                else -> radius
            }
            val userShape = when (appearance.bubbleStyle) {
                BubbleStyle.GLASS, BubbleStyle.ELEVATED -> RoundedCornerShape(
                    topStart = effectiveRadius.dp,
                    topEnd = effectiveRadius.dp,
                    bottomStart = effectiveRadius.dp,
                    bottomEnd = (effectiveRadius * 0.32f).coerceAtLeast(5f).dp,
                )
                BubbleStyle.MINIMAL, BubbleStyle.COMPACT -> RoundedCornerShape(effectiveRadius.dp)
            }

            val userContainerColor: Color = when (appearance.bubbleStyle) {
                BubbleStyle.MINIMAL -> scheme.surfaceVariant.copy(alpha = opacity)
                BubbleStyle.GLASS -> scheme.primary.copy(alpha = 0.22f)
                    .compositeOver(scheme.surface.copy(alpha = (opacity * 0.78f).coerceIn(0.45f, 0.92f)))
                BubbleStyle.ELEVATED -> scheme.primary.copy(alpha = opacity.coerceAtLeast(0.84f))
                BubbleStyle.COMPACT -> scheme.surfaceVariant.copy(alpha = opacity)
            }

            val userTextColor: Color = when (appearance.bubbleStyle) {
                BubbleStyle.ELEVATED -> scheme.onPrimary
                else -> scheme.onSurface
            }

            val userBorder: BorderStroke? = when (appearance.bubbleStyle) {
                BubbleStyle.GLASS -> BorderStroke(1.dp, scheme.primary.copy(alpha = 0.45f))
                BubbleStyle.COMPACT -> BorderStroke(1.dp, scheme.outline)
                BubbleStyle.MINIMAL -> if (appearance.hasActiveWallpaper) {
                    BorderStroke(1.dp, scheme.outline.copy(alpha = 0.7f))
                } else {
                    null
                }
                BubbleStyle.ELEVATED -> null
            }

            val userShadow = when (appearance.bubbleStyle) {
                BubbleStyle.ELEVATED -> 3.dp
                else -> 0.dp
            }

            val padH = if (appearance.bubbleStyle == BubbleStyle.COMPACT) {
                (density.bubblePaddingH - 3f).coerceAtLeast(10f)
            } else {
                density.bubblePaddingH
            }
            val padV = if (appearance.bubbleStyle == BubbleStyle.COMPACT) {
                (density.bubblePaddingV - 3f).coerceAtLeast(7f)
            } else {
                density.bubblePaddingV
            }

            Box(
                modifier = modifier.fillMaxWidth(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Surface(
                    shape = userShape,
                    color = userContainerColor,
                    border = userBorder,
                    shadowElevation = userShadow,
                    modifier = Modifier.widthIn(max = 316.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = step.content.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = userTextColor,
                            modifier = Modifier.padding(horizontal = padH.dp, vertical = padV.dp),
                        )
                    }
                }
            }
        }

        "assistant" -> {
            val artifactFileNames = remember(step.toolCalls) {
                extractArtifactFileNames(step.toolCalls)
            }
            val scheme = MaterialTheme.colorScheme
            val innerSpacing = (density.stepSpacingDp * 0.62f).coerceIn(8f, 14f).dp

            val assistantContent: @Composable () -> Unit = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(innerSpacing),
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
                            color = if (appearance.assistantBubbleEnabled) {
                                scheme.onSurface
                            } else {
                                scheme.onBackground
                            },
                        )
                    }
                }
            }

            if (appearance.assistantBubbleEnabled) {
                val effectiveRadius = when (appearance.bubbleStyle) {
                    BubbleStyle.COMPACT -> radius.coerceAtMost(12f)
                    else -> radius
                }
                val assistantShape = when (appearance.bubbleStyle) {
                    BubbleStyle.GLASS, BubbleStyle.ELEVATED -> RoundedCornerShape(
                        topStart = effectiveRadius.dp,
                        topEnd = effectiveRadius.dp,
                        bottomStart = (effectiveRadius * 0.32f).coerceAtLeast(5f).dp,
                        bottomEnd = effectiveRadius.dp,
                    )
                    BubbleStyle.MINIMAL, BubbleStyle.COMPACT -> RoundedCornerShape(effectiveRadius.dp)
                }

                val assistantBg = when (appearance.bubbleStyle) {
                    BubbleStyle.GLASS -> scheme.surface.copy(alpha = (opacity * 0.78f).coerceIn(0.45f, 0.92f))
                    BubbleStyle.ELEVATED -> scheme.surface.copy(alpha = opacity.coerceAtLeast(0.85f))
                    BubbleStyle.COMPACT -> scheme.surface.copy(alpha = opacity)
                    BubbleStyle.MINIMAL -> scheme.surface.copy(alpha = (opacity * 0.85f).coerceIn(0.45f, 0.95f))
                }
                val assistantBorder = when (appearance.bubbleStyle) {
                    BubbleStyle.GLASS -> BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.14f))
                    BubbleStyle.ELEVATED -> BorderStroke(1.dp, scheme.outline.copy(alpha = 0.85f))
                    BubbleStyle.COMPACT -> BorderStroke(1.dp, scheme.outline)
                    BubbleStyle.MINIMAL -> BorderStroke(1.dp, scheme.outline.copy(alpha = 0.55f))
                }
                val padH = if (appearance.bubbleStyle == BubbleStyle.COMPACT) 12.dp else density.bubblePaddingH.dp
                val padV = if (appearance.bubbleStyle == BubbleStyle.COMPACT) 10.dp else (density.bubblePaddingV + 2f).dp

                Surface(
                    shape = assistantShape,
                    color = assistantBg,
                    border = assistantBorder,
                    shadowElevation = if (appearance.bubbleStyle == BubbleStyle.ELEVATED) 2.dp else 0.dp,
                    modifier = modifier.fillMaxWidth(),
                ) {
                    Box(modifier = Modifier.padding(horizontal = padH, vertical = padV)) {
                        assistantContent()
                    }
                }
            } else {
                Box(modifier = modifier.fillMaxWidth()) {
                    assistantContent()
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
