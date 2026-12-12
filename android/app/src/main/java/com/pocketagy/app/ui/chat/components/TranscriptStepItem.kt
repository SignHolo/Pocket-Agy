package com.pocketagy.app.ui.chat.components

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.chat.composer.ModelDisplayFormatter
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.formatRelativeTime
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.components.markdown.MarkdownText
import com.pocketagy.app.ui.theme.BubbleStyle
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.viewmodel.PendingSendStatus
import com.pocketagy.app.ui.viewmodel.PendingUserMessage
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
fun TranscriptStepItem(
    step: TranscriptStep,
    isStreaming: Boolean,
    onOpenArtifact: (String) -> Unit,
    onOpenFileLink: ((String) -> Unit)? = null,
    modelLabelResolver: (String?) -> String? = { raw ->
        ModelDisplayFormatter.resolveModelDisplayName(raw, emptyList())
    },
    modifier: Modifier = Modifier,
) {
    val appearance = LocalAppearanceConfig.current
    val density = appearance.messageDensity
    val radius = appearance.bubbleCornerRadiusDp
    val opacity = appearance.bubbleOpacity

    when (step.role.lowercase()) {
        "user" -> {
            UserMessageBubble(
                content = step.content.orEmpty(),
                modifier = modifier,
            )
        }

        "assistant" -> {
            val artifactFileNames = remember(step.toolCalls) {
                extractArtifactFileNames(step.toolCalls)
            }
            val scheme = MaterialTheme.colorScheme
            val innerSpacing = (density.stepSpacingDp * 0.62f).coerceIn(8f, 14f).dp
            val stepKey = remember(step.stepIndex, step.createdAt) {
                "step_${step.stepIndex}_${step.createdAt}"
            }
            val isActivelyThinking = isStreaming &&
                step.content.isNullOrBlank() &&
                step.toolCalls.isEmpty()

            val assistantContent: @Composable () -> Unit = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(innerSpacing),
                ) {
                    if (!step.thinking.isNullOrBlank()) {
                        ThoughtAccordion(
                            thinking = step.thinking,
                            isStreaming = isStreaming,
                            isActivelyThinking = isActivelyThinking,
                            stepKey = stepKey,
                        )
                    }

                    if (step.toolCalls.isNotEmpty()) {
                        if (step.toolCalls.size >= 3 && step.content.isNullOrBlank()) {
                            ToolActivityGroupCard(
                                toolCalls = step.toolCalls,
                                groupKey = stepKey,
                            )
                        } else {
                            ToolCallPills(
                                toolCalls = step.toolCalls,
                                stepKey = stepKey,
                            )
                        }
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
                        val proseColor = if (appearance.assistantBubbleEnabled) {
                            scheme.onSurface
                        } else {
                            scheme.onBackground
                        }
                        if (isStreaming) {
                            MarkdownText(
                                markdown = step.content,
                                color = proseColor,
                                onOpenFileLink = onOpenFileLink,
                            )
                        } else {
                            SelectionContainer {
                                MarkdownText(
                                    markdown = step.content,
                                    color = proseColor,
                                    onOpenFileLink = onOpenFileLink,
                                )
                            }
                        }

                        if (!isStreaming) {
                            AssistantMessageActionBar(
                                content = step.content,
                                modelName = modelLabelResolver(step.model),
                                createdAtIso = step.createdAt,
                            )
                        }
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
                val stepKey = "tool_${step.stepIndex}_${step.createdAt}"
                ToolCallPills(
                    toolCalls = step.toolCalls,
                    stepKey = stepKey,
                    modifier = modifier,
                )
            } else if (!step.content.isNullOrBlank()) {
                ExpandableSystemNotice(
                    text = step.content.trim(),
                    modifier = modifier,
                )
            }
        }
    }
}

/**
 * Renders an immediate optimistic user bubble (<16ms on send) with quiet sending status
 * or an inline Retry / Edit strip if delivery failed, ensuring drafts are never lost.
 */
@Composable
fun OptimisticUserMessageItem(
    message: PendingUserMessage,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        UserMessageBubble(
            content = message.content,
            attachmentCount = message.attachmentCount,
            isPendingSending = message.status == PendingSendStatus.SENDING,
            isFailed = message.status == PendingSendStatus.FAILED,
        )

        if (message.status == PendingSendStatus.SENDING) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(end = 6.dp),
            ) {
                CircularProgressIndicator(
                    strokeWidth = 1.5.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(11.dp),
                )
                Text(
                    text = "Sending…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = StatusError.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, StatusError.copy(alpha = 0.35f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = StatusError,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = message.errorMessage ?: "Not delivered",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusError,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 170.dp),
                    )
                    TextButton(onClick = onRetry) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Retry",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(start = 3.dp),
                        )
                    }
                    TextButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Edit",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(start = 3.dp),
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss failed message",
                            tint = StatusError,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserMessageBubble(
    content: String,
    attachmentCount: Int = 0,
    isPendingSending: Boolean = false,
    isFailed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val appearance = LocalAppearanceConfig.current
    val density = appearance.messageDensity
    val radius = appearance.bubbleCornerRadiusDp
    val opacity = appearance.bubbleOpacity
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

    val effectiveAlpha = if (isPendingSending) (opacity * 0.85f).coerceAtLeast(0.55f) else opacity
    val userContainerColor: Color = when (appearance.bubbleStyle) {
        BubbleStyle.MINIMAL -> scheme.surfaceVariant.copy(alpha = effectiveAlpha)
        BubbleStyle.GLASS -> scheme.primary.copy(alpha = 0.22f)
            .compositeOver(scheme.surface.copy(alpha = (effectiveAlpha * 0.78f).coerceIn(0.45f, 0.92f)))
        BubbleStyle.ELEVATED -> scheme.primary.copy(alpha = effectiveAlpha.coerceAtLeast(0.84f))
        BubbleStyle.COMPACT -> scheme.surfaceVariant.copy(alpha = effectiveAlpha)
    }

    val userTextColor: Color = when (appearance.bubbleStyle) {
        BubbleStyle.ELEVATED -> scheme.onPrimary
        else -> scheme.onSurface
    }

    val userBorder: BorderStroke? = when {
        isFailed -> BorderStroke(1.dp, StatusError.copy(alpha = 0.65f))
        appearance.bubbleStyle == BubbleStyle.GLASS -> BorderStroke(1.dp, scheme.primary.copy(alpha = 0.45f))
        appearance.bubbleStyle == BubbleStyle.COMPACT -> BorderStroke(1.dp, scheme.outline)
        appearance.bubbleStyle == BubbleStyle.MINIMAL && appearance.hasActiveWallpaper ->
            BorderStroke(1.dp, scheme.outline.copy(alpha = 0.7f))
        else -> null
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
            Column(
                modifier = Modifier.padding(horizontal = padH.dp, vertical = padV.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (attachmentCount > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = null,
                            tint = userTextColor.copy(alpha = 0.72f),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "$attachmentCount ${if (attachmentCount == 1) "attachment" else "attachments"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = userTextColor.copy(alpha = 0.72f),
                        )
                    }
                }
                SelectionContainer {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = userTextColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantMessageActionBar(
    content: String,
    modelName: String?,
    createdAtIso: String,
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val metaLabel = remember(modelName, createdAtIso) {
        val shortModel = modelName?.trim()?.takeIf { it.isNotEmpty() }
            ?.substringAfterLast('/')
        val timeLabel = formatRelativeTime(createdAtIso, System.currentTimeMillis())
        listOfNotNull(shortModel, timeLabel.takeIf { it.isNotEmpty() }).joinToString(" · ")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IconButton(
            onClick = {
                clipboardManager.setText(AnnotatedString(content))
                view.performPocketHaptic(HapticCue.COPY)
                copied = true
            },
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = "Copy response",
                tint = if (copied) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                },
                modifier = Modifier.size(16.dp),
            )
        }

        AnimatedVisibility(visible = copied) {
            Text(
                text = "Copied",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 6.dp),
            )
        }

        IconButton(
            onClick = {
                view.performPocketHaptic(HapticCue.TICK)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, content)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(shareIntent, "Share response"))
                }
            },
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = "Share response",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(16.dp),
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (metaLabel.isNotBlank()) {
            Text(
                text = metaLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.58f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ExpandableSystemNotice(
    text: String,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(text) { mutableStateOf(false) }
    val isErrorLike = remember(text) {
        val lower = text.lowercase()
        lower.contains("error") || lower.contains("failed") || lower.contains("denied")
    }
    val tint = if (isErrorLike) StatusError else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { expanded = !expanded }
            .padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isErrorLike) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(14.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = tint,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
