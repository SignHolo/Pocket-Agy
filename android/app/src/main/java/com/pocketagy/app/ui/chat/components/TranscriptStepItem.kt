package com.pocketagy.app.ui.chat.components

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.StepAttachment
import com.pocketagy.app.core.model.StepQuote
import com.pocketagy.app.core.model.ToolCallItem
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.ui.chat.composer.DraftAttachment
import com.pocketagy.app.ui.chat.composer.ModelDisplayFormatter
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.formatRelativeTime
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.components.markdown.MarkdownText
import com.pocketagy.app.ui.theme.BubbleStyle
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusWarning
import com.pocketagy.app.ui.viewmodel.PendingSendStatus
import com.pocketagy.app.ui.viewmodel.PendingUserMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
fun TranscriptStepItem(
    step: TranscriptStep,
    isStreaming: Boolean,
    onOpenArtifact: (String) -> Unit,
    conversationId: String? = null,
    onOpenFileLink: ((String) -> Unit)? = null,
    onQuoteText: ((String) -> Unit)? = null,
    onRollbackStep: ((TranscriptStep) -> Unit)? = null,
    onEditFollowUp: ((String) -> Unit)? = null,
    loadMediaBitmap: (suspend (String, String) -> Bitmap?)? = null,
    onOpenAttachmentLightbox: ((String, StepAttachment) -> Unit)? = null,
    showActionBar: Boolean = true,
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
                step = step,
                conversationId = conversationId,
                persistedAttachments = step.attachments,
                quotes = step.quotes,
                loadMediaBitmap = loadMediaBitmap,
                onOpenAttachmentLightbox = onOpenAttachmentLightbox,
                onQuoteText = onQuoteText,
                onRollbackStep = onRollbackStep,
                onEditFollowUp = onEditFollowUp,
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
                        MarkdownText(
                            markdown = step.content,
                            color = proseColor,
                            onOpenFileLink = onOpenFileLink,
                            isStreaming = isStreaming,
                        )

                        if (!isStreaming && showActionBar) {
                            AssistantMessageActionBar(
                                content = step.content,
                                modelName = modelLabelResolver(step.model),
                                createdAtIso = step.createdAt,
                                onQuote = onQuoteText?.let { handler -> { handler(step.content) } },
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
 * Renders an immediate optimistic user bubble (<16ms on send) with local image thumbnails,
 * quiet sending status, or an inline Retry / Edit strip if delivery failed.
 */
@Composable
fun OptimisticUserMessageItem(
    message: PendingUserMessage,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    onOpenLocalImage: ((String, String) -> Unit)? = null,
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
            localAttachments = message.attachments,
            onOpenLocalImage = onOpenLocalImage,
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

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun UserMessageBubble(
    content: String,
    step: TranscriptStep? = null,
    conversationId: String? = null,
    attachmentCount: Int = 0,
    localAttachments: List<DraftAttachment> = emptyList(),
    persistedAttachments: List<StepAttachment> = emptyList(),
    quotes: List<StepQuote> = emptyList(),
    loadMediaBitmap: (suspend (String, String) -> Bitmap?)? = null,
    onOpenAttachmentLightbox: ((String, StepAttachment) -> Unit)? = null,
    onOpenLocalImage: ((String, String) -> Unit)? = null,
    onQuoteText: ((String) -> Unit)? = null,
    onRollbackStep: ((TranscriptStep) -> Unit)? = null,
    onEditFollowUp: ((String) -> Unit)? = null,
    isPendingSending: Boolean = false,
    isFailed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val appearance = LocalAppearanceConfig.current
    val clipboardManager = LocalClipboardManager.current
    val view = LocalView.current
    val density = appearance.messageDensity
    val radius = appearance.bubbleCornerRadiusDp
    val opacity = appearance.bubbleOpacity
    val scheme = MaterialTheme.colorScheme

    var showUserActionsSheet by remember { mutableStateOf(false) }
    var inspectedQuote by remember { mutableStateOf<StepQuote?>(null) }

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

    val segments = remember(content, quotes) {
        UserQuoteParser.parse(content, quotes)
    }

    val persistedImages = remember(persistedAttachments) {
        persistedAttachments.filter { it.mimeType.startsWith("image/", ignoreCase = true) }
    }
    val persistedFiles = remember(persistedAttachments) {
        persistedAttachments.filterNot { it.mimeType.startsWith("image/", ignoreCase = true) }
    }
    val localImages = remember(localAttachments) {
        localAttachments.filter { it.mimeType.startsWith("image/", ignoreCase = true) && !it.previewUri.isNullOrBlank() }
    }
    val localFiles = remember(localAttachments) {
        localAttachments.filterNot { it.mimeType.startsWith("image/", ignoreCase = true) && !it.previewUri.isNullOrBlank() }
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
            modifier = Modifier
                .widthIn(max = 316.dp)
                .clip(userShape)
                .combinedClickable(
                    onClick = {},
                    onLongClick = {
                        view.performPocketHaptic(HapticCue.LONG_PRESS)
                        if (step != null) {
                            showUserActionsSheet = true
                        } else if (content.isNotBlank()) {
                            clipboardManager.setText(AnnotatedString(content))
                            view.performPocketHaptic(HapticCue.COPY)
                        }
                    },
                ),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = padH.dp, vertical = padV.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Persisted sent image thumbnails
                if (persistedImages.isNotEmpty() && !conversationId.isNullOrBlank() && loadMediaBitmap != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val singleImage = persistedImages.size == 1
                        persistedImages.forEach { attachment ->
                            PersistedAttachmentThumbnail(
                                conversationId = conversationId,
                                attachment = attachment,
                                isSingle = singleImage,
                                loadMediaBitmap = loadMediaBitmap,
                                onClick = {
                                    onOpenAttachmentLightbox?.invoke(conversationId, attachment)
                                },
                            )
                        }
                    }
                } else if (localImages.isNotEmpty()) {
                    // Immediate local thumbnails for optimistic bubbles (<16ms)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val singleImage = localImages.size == 1
                        localImages.forEach { attachment ->
                            LocalDraftImageThumbnail(
                                attachment = attachment,
                                isSingle = singleImage,
                                onClick = {
                                    val uri = attachment.previewUri ?: return@LocalDraftImageThumbnail
                                    onOpenLocalImage?.invoke(uri, attachment.fileName)
                                },
                            )
                        }
                    }
                }

                // Non-image persisted or local file chips
                val fileNames = remember(persistedFiles, localFiles) {
                    persistedFiles.map { it.fileName } + localFiles.map { it.fileName }
                }
                if (fileNames.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        fileNames.forEach { name ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = scheme.surface.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.6f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Description,
                                        contentDescription = null,
                                        tint = userTextColor.copy(alpha = 0.8f),
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = userTextColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 190.dp),
                                    )
                                }
                            }
                        }
                    }
                } else if (attachmentCount > 0 && persistedImages.isEmpty() && localImages.isEmpty()) {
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

                // Message body with inline Antigravity-style @[Quote] pills
                if (segments.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        segments.forEach { segment ->
                            when (segment) {
                                is UserMessageSegment.Quote -> {
                                    InlineQuoteBadge(
                                        quote = segment.quote,
                                        onClick = {
                                            if (segment.quote.fullText.isNotBlank()) {
                                                view.performPocketHaptic(HapticCue.TICK)
                                                inspectedQuote = segment.quote
                                            }
                                        },
                                    )
                                }

                                is UserMessageSegment.Text -> {
                                    Text(
                                        text = segment.value,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = userTextColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    inspectedQuote?.let { quote ->
        AlertDialog(
            onDismissRequest = { inspectedQuote = null },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FormatQuote,
                        contentDescription = null,
                        tint = StatusBackgroundTask,
                    )
                    Text("Quoted Excerpt")
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = quote.fullText.ifBlank { quote.preview },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(quote.fullText.ifBlank { quote.preview }))
                        view.performPocketHaptic(HapticCue.COPY)
                        inspectedQuote = null
                    },
                ) {
                    Text("Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { inspectedQuote = null }) {
                    Text("Close")
                }
            },
        )
    }

    if (showUserActionsSheet && step != null) {
        ModalBottomSheet(
            onDismissRequest = { showUserActionsSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Message Actions",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )

                if (step.canRollback && onRollbackStep != null) {
                    UserActionRow(
                        icon = Icons.Rounded.History,
                        iconTint = StatusWarning,
                        title = "Edit & Rollback (Unsent)",
                        subtitle = "Rewinds conversation & tool history back to before this message",
                        onClick = {
                            showUserActionsSheet = false
                            onRollbackStep(step)
                        },
                    )
                }

                if (onQuoteText != null && content.isNotBlank()) {
                    UserActionRow(
                        icon = Icons.Rounded.FormatQuote,
                        iconTint = StatusBackgroundTask,
                        title = "Quote in Reply",
                        subtitle = "Attach this message as a @[Quote] reference",
                        onClick = {
                            showUserActionsSheet = false
                            onQuoteText(content)
                        },
                    )
                }

                if (onEditFollowUp != null && content.isNotBlank()) {
                    UserActionRow(
                        icon = Icons.Rounded.Edit,
                        iconTint = MaterialTheme.colorScheme.primary,
                        title = "Edit as Follow-up",
                        subtitle = "Copy text into the composer to refine and send",
                        onClick = {
                            showUserActionsSheet = false
                            onEditFollowUp(content)
                        },
                    )
                }

                if (content.isNotBlank()) {
                    UserActionRow(
                        icon = Icons.Rounded.ContentCopy,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        title = "Copy Message",
                        subtitle = "Copy raw message text to clipboard",
                        onClick = {
                            showUserActionsSheet = false
                            clipboardManager.setText(AnnotatedString(content))
                            view.performPocketHaptic(HapticCue.COPY)
                        },
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun UserActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InlineQuoteBadge(
    quote: StepQuote,
    onClick: () -> Unit,
) {
    val label = quote.preview.ifBlank { quote.fullText.take(48) }.ifBlank { "Quote" }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = StatusBackgroundTask.copy(alpha = 0.22f),
        border = BorderStroke(1.dp, StatusBackgroundTask.copy(alpha = 0.45f)),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 264.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.FormatQuote,
                contentDescription = null,
                tint = StatusBackgroundTask,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = StatusBackgroundTask,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PersistedAttachmentThumbnail(
    conversationId: String,
    attachment: StepAttachment,
    isSingle: Boolean,
    loadMediaBitmap: suspend (String, String) -> Bitmap?,
    onClick: () -> Unit,
) {
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = conversationId,
        key2 = attachment.mediaId,
    ) {
        value = loadMediaBitmap(conversationId, attachment.mediaId)
    }
    val thumbShape = RoundedCornerShape(if (isSingle) 12.dp else 10.dp)
    val boxModifier = if (isSingle) {
        Modifier
            .widthIn(min = 140.dp, max = 230.dp)
            .heightIn(min = 110.dp, max = 180.dp)
    } else {
        Modifier.size(102.dp)
    }

    Box(
        modifier = boxModifier
            .clip(thumbShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            val imageBitmap = remember(loaded) { loaded.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = attachment.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = attachment.fileName,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun LocalDraftImageThumbnail(
    attachment: DraftAttachment,
    isSingle: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = attachment.previewUri,
    ) {
        val uriStr = attachment.previewUri ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(uriStr)
                val resolver = context.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                var longest = maxOf(bounds.outWidth, bounds.outHeight)
                while (longest / 2 >= 420) {
                    sample *= 2
                    longest /= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
        }
    }

    val thumbShape = RoundedCornerShape(if (isSingle) 12.dp else 10.dp)
    val boxModifier = if (isSingle) {
        Modifier
            .widthIn(min = 140.dp, max = 230.dp)
            .heightIn(min = 110.dp, max = 180.dp)
    } else {
        Modifier.size(102.dp)
    }

    Box(
        modifier = boxModifier
            .clip(thumbShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            val imageBitmap = remember(loaded) { loaded.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = attachment.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = attachment.fileName,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun AssistantMessageActionBar(
    content: String,
    modelName: String?,
    createdAtIso: String,
    onQuote: (() -> Unit)? = null,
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
            .padding(top = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                    clipboardManager.setText(AnnotatedString(content))
                    view.performPocketHaptic(HapticCue.COPY)
                    copied = true
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = "Copy response",
                tint = if (copied) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                },
                modifier = Modifier.size(15.dp),
            )
        }

        AnimatedVisibility(visible = copied) {
            Text(
                text = "Copied",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 4.dp),
            )
        }

        if (onQuote != null) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        view.performPocketHaptic(HapticCue.TICK)
                        onQuote()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FormatQuote,
                    contentDescription = "Quote excerpt",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                    view.performPocketHaptic(HapticCue.TICK)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, content)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(shareIntent, "Share response"))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = "Share response",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(15.dp),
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

internal sealed interface UserMessageSegment {
    data class Text(val value: String) : UserMessageSegment
    data class Quote(val quote: StepQuote) : UserMessageSegment
}

internal object UserQuoteParser {
    private const val QUOTE_TOKEN = "@[Quote]"

    fun parse(content: String, quotes: List<StepQuote>): List<UserMessageSegment> {
        val hasToken = content.contains(QUOTE_TOKEN)
        if (!hasToken && quotes.isEmpty()) {
            val trimmed = content.trim()
            return if (trimmed.isEmpty()) emptyList() else listOf(UserMessageSegment.Text(trimmed))
        }

        val out = mutableListOf<UserMessageSegment>()
        if (!hasToken) {
            quotes.forEach { out += UserMessageSegment.Quote(it) }
            val trimmed = content.trim()
            if (trimmed.isNotEmpty()) {
                out += UserMessageSegment.Text(trimmed)
            }
            return out
        }

        var cursor = 0
        var quoteIdx = 0
        while (cursor < content.length) {
            val matchIndex = content.indexOf(QUOTE_TOKEN, startIndex = cursor)
            if (matchIndex < 0) {
                val tail = content.substring(cursor).trim()
                if (tail.isNotEmpty()) {
                    out += UserMessageSegment.Text(tail)
                }
                break
            }
            if (matchIndex > cursor) {
                val before = content.substring(cursor, matchIndex).trim()
                if (before.isNotEmpty()) {
                    out += UserMessageSegment.Text(before)
                }
            }
            val matchedQuote = quotes.getOrNull(quoteIdx) ?: StepQuote(
                index = quoteIdx,
                preview = "Quote",
                fullText = "",
            )
            out += UserMessageSegment.Quote(matchedQuote)
            quoteIdx += 1
            cursor = matchIndex + QUOTE_TOKEN.length
        }

        // Append any extra quotes that didn't have explicit tokens in content
        if (quoteIdx < quotes.size) {
            val extras = quotes.subList(quoteIdx, quotes.size).map { UserMessageSegment.Quote(it) }
            return extras + out
        }
        return out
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
