package com.pocketagy.app.ui.chat.composer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ContextUsage
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.StepQuoteInput
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PillComposer(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    selectedModelLabel: String,
    isTurnActive: Boolean,
    canStop: Boolean,
    enabled: Boolean,
    slashCommands: List<SlashCommand>,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onMic: () -> Unit,
    onOpenModelPicker: () -> Unit,
    modifier: Modifier = Modifier,
    attachments: List<DraftAttachment> = emptyList(),
    onRemoveAttachment: (String) -> Unit = {},
    isListeningVoice: Boolean = false,
    isAcpEngine: Boolean = false,
    canScheduleDelayed: Boolean = false,
    permissionMode: PermissionMode = PermissionMode.REQUEST_REVIEW,
    isPermissionModeFromSettings: Boolean = true,
    contextUsage: ContextUsage? = null,
    queuedMessages: List<QueuedMessageItem> = emptyList(),
    draftQuotes: List<StepQuoteInput> = emptyList(),
    onSendDelayed: (Int) -> Unit = {},
    onSendQueuedNow: (String) -> Unit = {},
    onEditQueued: (QueuedMessageItem) -> Unit = {},
    onCancelQueued: (String) -> Unit = {},
    onSelectPermissionMode: (PermissionMode) -> Unit = {},
    onRemoveDraftQuote: (Int) -> Unit = {},
) {
    val view = LocalView.current
    var showPermissionMenu by remember { mutableStateOf(false) }
    var showContextTooltip by remember { mutableStateOf(false) }
    var showDelayedSendModal by remember { mutableStateOf(false) }

    // Keep cursor position stable across normal edits and snap cleanly to end on programmatic updates
    var textFieldValueState by remember {
        mutableStateOf(TextFieldValue(text = value, selection = TextRange(value.length)))
    }
    val textFieldValue = if (textFieldValueState.text == value) {
        textFieldValueState
    } else {
        TextFieldValue(text = value, selection = TextRange(value.length))
    }
    SideEffect {
        if (textFieldValueState.text != value) {
            textFieldValueState = textFieldValue
        }
    }

    val showSlashPopup = enabled &&
        value.startsWith("/") &&
        !value.contains(' ') &&
        !value.contains('\n')

    val filteredCommands = remember(showSlashPopup, value, slashCommands) {
        if (!showSlashPopup) {
            emptyList()
        } else {
            val query = value.drop(1)
            slashCommands.filter { it.name.contains(query, ignoreCase = true) }
        }
    }

    val uploadsPending = remember(attachments) { hasPendingUploads(attachments) }
    val hasReadyAttachment = remember(attachments) {
        attachments.any { it.status == AttachmentUploadStatus.READY }
    }
    val hasDraftPayload = value.isNotBlank() || hasReadyAttachment || draftQuotes.isNotEmpty()
    // Never hide Send when user has typed a message/attachment; Stop shows only when actively busy with empty draft
    val showStop = isTurnActive && canStop && !hasDraftPayload
    val canSend = enabled && !uploadsPending && hasDraftPayload

    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        AnimatedVisibility(visible = queuedMessages.isNotEmpty()) {
            QueuedMessagesCard(
                items = queuedMessages,
                onSendNow = { id ->
                    view.performPocketHaptic(HapticCue.SEND)
                    onSendQueuedNow(id)
                },
                onEdit = { item ->
                    view.performPocketHaptic(HapticCue.TICK)
                    onEditQueued(item)
                },
                onCancel = { id ->
                    view.performPocketHaptic(HapticCue.TICK)
                    onCancelQueued(id)
                },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(visible = showSlashPopup && filteredCommands.isNotEmpty()) {
            SlashCommandPopup(
                commands = filteredCommands,
                onSelect = { cmd ->
                    val inserted = "/${cmd.name} "
                    textFieldValueState = TextFieldValue(
                        text = inserted,
                        selection = TextRange(inserted.length),
                    )
                    view.performPocketHaptic(HapticCue.TICK)
                    onValueChange(inserted)
                },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        val appearance = LocalAppearanceConfig.current
        val composerAlpha = if (appearance.hasActiveWallpaper) {
            appearance.bubbleOpacity.coerceIn(0.74f, 0.96f)
        } else {
            1f
        }
        val composerRadius = (appearance.bubbleCornerRadiusDp + 4f).coerceIn(14f, 28f).dp

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(composerRadius))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = composerAlpha))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f), RoundedCornerShape(composerRadius))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            AnimatedVisibility(visible = draftQuotes.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(draftQuotes) { index, quote ->
                        DraftQuoteChip(
                            preview = quote.preview?.takeIf { it.isNotBlank() } ?: quote.text,
                            onRemove = {
                                view.performPocketHaptic(HapticCue.TICK)
                                onRemoveDraftQuote(index)
                            },
                        )
                    }
                }
            }

            AnimatedVisibility(visible = attachments.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(attachments, key = { it.localId }) { attachment ->
                        AttachmentChip(
                            attachment = attachment,
                            onRemove = {
                                view.performPocketHaptic(HapticCue.TICK)
                                onRemoveAttachment(attachment.localId)
                            },
                        )
                    }
                }
            }

            BasicTextField(
                value = textFieldValue,
                onValueChange = { updated ->
                    textFieldValueState = updated
                    if (updated.text != value) {
                        onValueChange(updated.text)
                    }
                },
                enabled = enabled,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = if (isListeningVoice) "Listening…" else placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isListeningVoice) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                },
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = {
                            view.performPocketHaptic(HapticCue.TICK)
                            onAttach()
                        },
                        enabled = enabled,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = "Attach Photo or File",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = enabled) {
                                view.performPocketHaptic(HapticCue.TICK)
                                onOpenModelPicker()
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 9.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = selectedModelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = "Select Model",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }

                    if (isAcpEngine) {
                        Box {
                            PermissionModePill(
                                mode = permissionMode,
                                enabled = enabled,
                                onClick = {
                                    view.performPocketHaptic(HapticCue.TICK)
                                    showPermissionMenu = true
                                },
                            )
                            LocalPermissionsPopupMenu(
                                expanded = showPermissionMenu,
                                selectedMode = permissionMode,
                                isFromSettings = isPermissionModeFromSettings,
                                onSelectMode = { mode ->
                                    showPermissionMenu = false
                                    view.performPocketHaptic(HapticCue.TICK)
                                    onSelectPermissionMode(mode)
                                },
                                onDismiss = { showPermissionMenu = false },
                            )
                        }
                    }

                    if (contextUsage != null && contextUsage.maxTokens > 0) {
                        Box {
                            ContextWindowRingButton(
                                usage = contextUsage,
                                onClick = {
                                    view.performPocketHaptic(HapticCue.TICK)
                                    showContextTooltip = true
                                },
                            )
                            ContextUsageTooltipMenu(
                                expanded = showContextTooltip,
                                usage = contextUsage,
                                onDismiss = { showContextTooltip = false },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    VoiceMicButton(
                        isListening = isListeningVoice,
                        enabled = enabled,
                        onClick = {
                            view.performPocketHaptic(HapticCue.TICK)
                            onMic()
                        },
                    )

                    val actionActive = showStop || canSend
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                enabled = actionActive,
                                onClick = {
                                    view.performPocketHaptic(HapticCue.SEND)
                                    if (showStop) {
                                        onStop()
                                    } else {
                                        onSend()
                                    }
                                },
                                onLongClick = {
                                    if (!showStop && canSend && canScheduleDelayed) {
                                        view.performPocketHaptic(HapticCue.LONG_PRESS)
                                        showDelayedSendModal = true
                                    }
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (actionActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = showStop,
                                transitionSpec = {
                                    (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith
                                        (fadeOut() + scaleOut(targetScale = 0.8f))
                                },
                                label = "send_stop_morph",
                            ) { stopping ->
                                if (stopping) {
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = "Stop Generation",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = if (isTurnActive) {
                                            "Queue Message (Long-press to schedule)"
                                        } else {
                                            "Send Prompt (Long-press to schedule)"
                                        },
                                        tint = if (canSend) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDelayedSendModal) {
        DelayedSendTimerSheet(
            onSchedule = { delaySeconds ->
                showDelayedSendModal = false
                view.performPocketHaptic(HapticCue.SEND)
                onSendDelayed(delaySeconds)
            },
            onDismiss = { showDelayedSendModal = false },
        )
    }
}

@Composable
private fun PermissionModePill(
    mode: PermissionMode,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shortLabel = when (mode) {
        PermissionMode.REQUEST_REVIEW -> "Review"
        PermissionMode.AUTO -> "Auto"
        PermissionMode.TURBO -> "Turbo"
    }
    val icon = when (mode) {
        PermissionMode.REQUEST_REVIEW -> Icons.Rounded.Lock
        PermissionMode.AUTO -> Icons.Rounded.Shield
        PermissionMode.TURBO -> Icons.Rounded.GppMaybe
    }
    val accentTint = when (mode) {
        PermissionMode.TURBO -> StatusWarning
        PermissionMode.AUTO -> MaterialTheme.colorScheme.primary
        PermissionMode.REQUEST_REVIEW -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        border = BorderStroke(
            width = 1.dp,
            color = if (mode == PermissionMode.TURBO) {
                StatusWarning.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
            },
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 7.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = "Local Permissions: ${mode.label}",
                tint = accentTint,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = shortLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Icon(
                imageVector = Icons.Rounded.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun LocalPermissionsPopupMenu(
    expanded: Boolean,
    selectedMode: PermissionMode,
    isFromSettings: Boolean,
    onSelectMode: (PermissionMode) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = (-140).dp, y = (-8).dp),
        shape = RoundedCornerShape(14.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.width(292.dp),
    ) {
        Text(
            text = "Local Permissions",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        )
        PermissionMode.entries.forEach { mode ->
            val selected = mode == selectedMode
            val icon = when (mode) {
                PermissionMode.REQUEST_REVIEW -> Icons.Rounded.Lock
                PermissionMode.AUTO -> Icons.Rounded.Shield
                PermissionMode.TURBO -> Icons.Rounded.GppMaybe
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected && isFromSettings) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = "From settings",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = mode.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContextWindowRingButton(
    usage: ContextUsage,
    onClick: () -> Unit,
) {
    val fraction = usage.fraction.toFloat().coerceIn(0f, 1f)
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val arcColor = when {
        fraction >= 0.90f -> StatusError
        fraction >= 0.70f -> StatusWarning
        else -> MaterialTheme.colorScheme.primary
    }

    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(17.dp)) {
            val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke,
            )
            drawArc(
                color = arcColor,
                startAngle = -90f,
                sweepAngle = (fraction * 360f).coerceIn(10f, 360f),
                useCenter = false,
                style = stroke,
            )
        }
    }
}

@Composable
private fun ContextUsageTooltipMenu(
    expanded: Boolean,
    usage: ContextUsage,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = (-160).dp, y = (-8).dp),
        shape = RoundedCornerShape(12.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.width(220.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Context Window",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatContextUsageSummary(usage),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (usage.fraction >= 0.70) {
                Text(
                    text = "Tip: use /compact to free context space.",
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusWarning,
                )
            }
        }
    }
}

@Composable
private fun QueuedMessagesCard(
    items: List<QueuedMessageItem>,
    onSendNow: (String) -> Unit,
    onEdit: (QueuedMessageItem) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasDelayed = remember(items) {
        items.any { it.deliveryMode == "delayed" && !it.sendAt.isNullOrBlank() }
    }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasDelayed) {
        if (!hasDelayed) return@LaunchedEffect
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val visibleItems = items.take(3)
            visibleItems.forEach { item ->
                val isDelayed = item.deliveryMode == "delayed"
                val statusLabel = if (isDelayed) {
                    formatDelayedCountdown(item.sendAt, nowMillis)
                } else {
                    "Queued · sends when ready"
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (isDelayed) Icons.Rounded.Schedule else Icons.Rounded.HourglassTop,
                        contentDescription = null,
                        tint = if (isDelayed) StatusBackgroundTask else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDelayed) StatusBackgroundTask else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.content.replace('\n', ' ').trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSendNow(item.id) },
                    ) {
                        Text(
                            text = "Send now",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable { onEdit(item) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Edit queued message",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable { onCancel(item.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Cancel queued message",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
            if (items.size > visibleItems.size) {
                Text(
                    text = "+${items.size - visibleItems.size} more queued",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 21.dp),
                )
            }
        }
    }
}

@Composable
private fun DraftQuoteChip(
    preview: String,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = StatusBackgroundTask.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, StatusBackgroundTask.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 220.dp)
                .padding(start = 7.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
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
                text = preview,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove Quote",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DelayedSendTimerSheet(
    onSchedule: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val presets = remember {
        listOf(
            "1m" to 60,
            "5m" to 300,
            "15m" to 900,
            "30m" to 1800,
            "1h" to 3600,
            "2h" to 7200,
        )
    }
    var selectedSeconds by remember { mutableIntStateOf(300) }
    var customMinutesText by remember { mutableStateOf("") }

    val effectiveSeconds = remember(selectedSeconds, customMinutesText) {
        val custom = customMinutesText.trim().toIntOrNull()
        if (custom != null && custom > 0) (custom * 60).coerceAtMost(86_400) else selectedSeconds
    }
    val fireTimeFormatted = remember(effectiveSeconds) {
        val fireInstant = Instant.now().plusSeconds(effectiveSeconds.toLong())
        DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
            .withZone(ZoneId.systemDefault())
            .format(fireInstant)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = StatusBackgroundTask,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Schedule Delayed Send",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { (label, secs) ->
                    FilterChip(
                        selected = customMinutesText.isBlank() && selectedSeconds == secs,
                        onClick = {
                            customMinutesText = ""
                            selectedSeconds = secs
                        },
                        label = { Text(label) },
                    )
                }
            }

            OutlinedTextField(
                value = customMinutesText,
                onValueChange = { input ->
                    customMinutesText = input.filter(Char::isDigit).take(4)
                },
                label = { Text("Custom delay (minutes)") },
                placeholder = { Text("e.g. 10") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            Text(
                text = "Will send around $fireTimeFormatted · Scheduled on your laptop host so it fires even if your phone sleeps.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = { onSchedule(effectiveSeconds) },
                enabled = effectiveSeconds >= 5,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text("Schedule Send")
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun VoiceMicButton(
    isListening: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    if (isListening) {
        val transition = rememberInfiniteTransition(label = "voice_pulse")
        val pulseAlpha by transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 600),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "voice_alpha",
        )
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .graphicsLayer { alpha = pulseAlpha }
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "Stop Voice Dictation",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    } else {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = "Voice Dictation",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun AttachmentChip(
    attachment: DraftAttachment,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val isFailed = attachment.status == AttachmentUploadStatus.FAILED
    val isImage = attachment.mimeType.startsWith("image/", ignoreCase = true)

    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = attachment.previewUri,
        key2 = isImage,
    ) {
        val uriStr = attachment.previewUri
        if (isImage && !uriStr.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = Uri.parse(uriStr)
                    val resolver = context.contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    var sample = 1
                    var longest = maxOf(bounds.outWidth, bounds.outHeight)
                    while (longest / 2 >= 96) {
                        sample *= 2
                        longest /= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                }.getOrNull()
            }
        }
    }
    val thumbImage = remember(thumbnailBitmap) { thumbnailBitmap?.asImageBitmap() }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isFailed) StatusError.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 204.dp)
                .padding(start = if (thumbImage != null) 6.dp else 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (thumbImage != null) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = thumbImage,
                        contentDescription = attachment.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(26.dp),
                    )
                    if (attachment.status == AttachmentUploadStatus.UPLOADING) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                strokeWidth = 1.8.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            } else {
                when (attachment.status) {
                    AttachmentUploadStatus.UPLOADING -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    AttachmentUploadStatus.FAILED -> {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = "Upload Failed",
                            tint = StatusError,
                            modifier = Modifier.size(15.dp),
                        )
                    }

                    AttachmentUploadStatus.READY -> {
                        Icon(
                            imageVector = if (isImage) Icons.Rounded.Image else Icons.Rounded.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            Text(
                text = attachment.fileName,
                style = MaterialTheme.typography.labelSmall,
                color = if (isFailed) StatusError else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )

            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove Attachment",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

internal fun formatCompactTokens(tokens: Int): String {
    val safe = tokens.coerceAtLeast(0)
    return when {
        safe >= 1_000_000 -> String.format(Locale.US, "%.1fM", safe / 1_000_000.0)
        safe >= 100_000 -> "${safe / 1_000}k"
        safe >= 1_000 -> String.format(Locale.US, "%.1fk", safe / 1_000.0)
        else -> safe.toString()
    }
}

internal fun formatContextUsageSummary(usage: ContextUsage): String {
    val pct = (usage.fraction * 100.0).coerceIn(0.0, 100.0)
    return "${formatCompactTokens(usage.usedTokens)} / ${formatCompactTokens(usage.maxTokens)} (${String.format(Locale.US, "%.1f", pct)}%)"
}

private fun formatDelayedCountdown(sendAtIso: String?, nowMillis: Long): String {
    if (sendAtIso.isNullOrBlank()) return "Scheduled"
    val targetMs = runCatching { Instant.parse(sendAtIso).toEpochMilli() }.getOrNull() ?: return "Scheduled"
    val remainSec = ((targetMs - nowMillis) / 1000L).coerceAtLeast(0L)
    if (remainSec <= 0L) return "Sending shortly…"
    val hours = remainSec / 3600L
    val mins = (remainSec % 3600L) / 60L
    val secs = remainSec % 60L
    val span = when {
        hours > 0L -> "${hours}h ${mins}m"
        mins > 0L -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
    return "Sending in $span"
}
