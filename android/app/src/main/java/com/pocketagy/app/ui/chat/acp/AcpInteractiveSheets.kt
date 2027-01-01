package com.pocketagy.app.ui.chat.acp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.ui.theme.CodeTextStyle
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusWarning
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Normalized, deduplicated presentation fields for an ACP tool permission card.
 * Guarantees long shell commands or file payloads never blow up the header or repeat 2x-3x.
 */
data class PermissionDisplayContent(
    val toolLabel: String,
    val summaryText: String,
    val commandText: String?,
)

fun resolvePermissionDisplay(
    request: ServerFrame.AcpPermissionRequestFrame,
): PermissionDisplayContent {
    val rawTool = request.toolName.trim()
    val rawSummary = request.summary.trim()
    val rawCmd = request.commandOrPath?.trim()?.takeIf { it.isNotEmpty() }

    val looksLongOrMultiline: (String) -> Boolean = { text ->
        text.length > 72 || text.contains('\n')
    }

    val effectiveCommand = rawCmd
        ?: rawSummary.takeIf(looksLongOrMultiline)
        ?: rawTool.takeIf(looksLongOrMultiline)

    val toolDuplicatesCommand = effectiveCommand != null &&
        (rawTool == effectiveCommand || rawTool.startsWith(effectiveCommand.take(40)))
    val toolLabel = when {
        rawTool.isEmpty() -> "Tool Action"
        toolDuplicatesCommand || looksLongOrMultiline(rawTool) -> inferShortToolLabel(rawTool, effectiveCommand)
        else -> rawTool
    }

    val summaryDuplicatesCommand = effectiveCommand != null &&
        (rawSummary == effectiveCommand || rawSummary.startsWith(effectiveCommand.take(40)))
    val summaryDuplicatesTool = rawSummary.equals(toolLabel, ignoreCase = true) ||
        rawSummary.equals(rawTool, ignoreCase = true)
    val summaryText = when {
        rawSummary.isEmpty() || summaryDuplicatesCommand || summaryDuplicatesTool -> {
            if (effectiveCommand != null) {
                "Review and approve this command or action before running."
            } else {
                "Allow $toolLabel to run?"
            }
        }
        rawSummary.length > 220 -> rawSummary.take(217).trimEnd() + "…"
        else -> rawSummary
    }

    return PermissionDisplayContent(
        toolLabel = toolLabel,
        summaryText = summaryText,
        commandText = effectiveCommand,
    )
}

private fun inferShortToolLabel(rawTool: String, command: String?): String {
    val sample = (command ?: rawTool).trim()
    val firstLine = sample.lineSequence().firstOrNull()?.trim().orEmpty()
    val firstToken = firstLine.substringBefore(' ').lowercase()
    return when {
        firstToken in setOf(
            "python", "python3", "py", "node", "npm", "pnpm", "yarn", "git", "gh",
            "bash", "sh", "pwsh", "powershell", "cmd", "curl", "adb", "gradlew", "./gradlew",
        ) -> "Run Command ($firstToken)"
        sample.contains(";") || sample.contains("&&") || sample.contains(" --") -> "Run Command"
        sample.contains('/') || sample.contains('\\') -> "File / Command Action"
        firstLine.length > 48 -> firstLine.take(45).trimEnd() + "…"
        firstLine.isNotEmpty() -> firstLine
        else -> "Tool Action"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AcpPermissionSheet(
    request: ServerFrame.AcpPermissionRequestFrame,
    isSubmitting: Boolean,
    queueCount: Int = 1,
    onDecision: (String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxSheetHeight = (screenHeightDp * 0.84f).dp.coerceAtLeast(320.dp)
    val maxCodeHeight = (screenHeightDp * 0.32f).dp.coerceIn(120.dp, 260.dp)

    val display = remember(request.requestId, request.toolName, request.summary, request.commandOrPath) {
        resolvePermissionDisplay(request)
    }
    var copied by remember(request.requestId) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { false },
    )

    ModalBottomSheet(
        onDismissRequest = {},
        sheetState = sheetState,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .heightIn(max = maxSheetHeight),
        ) {
            // 1. Pinned Header (concise, single-line tool label — never blows up or overlaps status bar)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = StatusWarning,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tool Permission Requested",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = display.toolLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (queueCount > 1) {
                    QueueCountBadge(count = queueCount)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

            // 2. Bounded Scrollable Middle Body (approval buttons stay pinned even on 100-line commands)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = display.summaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (!display.commandText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
                                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Command / Target",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(display.commandText))
                                        copied = true
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                        contentDescription = if (copied) "Copied" else "Copy command",
                                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp, max = maxCodeHeight)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = display.commandText,
                                    style = CodeTextStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

            // 3. Sticky Approval Footer — ALWAYS visible & tappable at the bottom of the sheet
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDecision("deny")
                        },
                        enabled = !isSubmitting,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, StatusError.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 46.dp),
                    ) {
                        Text("Deny", color = StatusError, fontWeight = FontWeight.Medium)
                    }

                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDecision("allow_once")
                        },
                        enabled = !isSubmitting,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 46.dp),
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text("Allow Once", fontWeight = FontWeight.Medium)
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDecision("allow_always")
                    },
                    enabled = !isSubmitting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                ) {
                    Text("Allow Always for Session")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AcpElicitationSheet(
    request: ServerFrame.AcpElicitationRequestFrame,
    isSubmitting: Boolean,
    queueCount: Int = 1,
    onSubmit: (Map<String, JsonElement>) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxSheetHeight = (screenHeightDp * 0.84f).dp.coerceAtLeast(320.dp)

    val singleAnswers = remember(request.requestId) { mutableStateMapOf<String, String>() }
    val multiAnswers = remember(request.requestId) { mutableStateMapOf<String, Set<String>>() }
    val freeTextAnswers = remember(request.requestId) { mutableStateMapOf<String, String>() }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { false },
    )

    ModalBottomSheet(
        onDismissRequest = {},
        sheetState = sheetState,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .heightIn(max = maxSheetHeight),
        ) {
            // 1. Pinned Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Agent Needs Your Input",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (queueCount > 1) {
                    QueueCountBadge(count = queueCount)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

            // 2. Bounded Scrollable Questions Body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                request.questions.forEach { q ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = q.question,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        if (q.options.isNotEmpty()) {
                            if (q.isMultiSelect) {
                                val current = multiAnswers[q.id].orEmpty()
                                q.options.forEach { option ->
                                    val checked = option in current
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                val updated = if (checked) current - option else current + option
                                                multiAnswers[q.id] = updated
                                            }
                                            .padding(vertical = 4.dp, horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { isChecked ->
                                                multiAnswers[q.id] = if (isChecked) current + option else current - option
                                            },
                                        )
                                        Text(
                                            text = option,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            } else {
                                val selected = singleAnswers[q.id]
                                q.options.forEach { option ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { singleAnswers[q.id] = option }
                                            .padding(vertical = 4.dp, horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        RadioButton(
                                            selected = selected == option,
                                            onClick = { singleAnswers[q.id] = option },
                                        )
                                        Text(
                                            text = option,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = freeTextAnswers[q.id].orEmpty(),
                                onValueChange = { freeTextAnswers[q.id] = it },
                                placeholder = { Text("Enter your response…") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

            // 3. Sticky Submit Footer — ALWAYS visible above keyboard & nav bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val payload = buildMap<String, JsonElement> {
                            request.questions.forEach { q ->
                                when {
                                    q.options.isEmpty() -> {
                                        put(q.id, JsonPrimitive(freeTextAnswers[q.id].orEmpty()))
                                    }

                                    q.isMultiSelect -> {
                                        val chosen = multiAnswers[q.id].orEmpty().map { JsonPrimitive(it) }
                                        put(q.id, JsonArray(chosen))
                                    }

                                    else -> {
                                        val chosen = singleAnswers[q.id] ?: q.options.firstOrNull().orEmpty()
                                        put(q.id, JsonPrimitive(chosen))
                                    }
                                }
                            }
                        }
                        onSubmit(payload)
                    },
                    enabled = !isSubmitting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text("Submit Answer", fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCountBadge(count: Int) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Text(
            text = "1 of $count",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
