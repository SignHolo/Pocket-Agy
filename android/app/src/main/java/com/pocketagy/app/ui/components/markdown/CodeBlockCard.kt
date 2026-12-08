package com.pocketagy.app.ui.components.markdown

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.pocketagy.app.ui.theme.CodeTextStyle
import kotlinx.coroutines.delay

@Composable
fun CodeBlockCard(
    code: String,
    language: String? = null,
    modifier: Modifier = Modifier,
) {
    val clipboardManager = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val keywordColor = MaterialTheme.colorScheme.primary
    val stringColor = MaterialTheme.colorScheme.secondary
    val commentColor = MaterialTheme.colorScheme.onSurfaceVariant
    val baseColor = MaterialTheme.colorScheme.onSurface

    val highlightedCode = remember(code, language, keywordColor, stringColor, commentColor, baseColor) {
        highlightCode(
            code = code,
            language = language,
            keywordColor = keywordColor,
            stringColor = stringColor,
            commentColor = commentColor,
        )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language?.takeIf { it.isNotBlank() }?.lowercase() ?: "code",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    AnimatedVisibility(visible = copied) {
                        Text(
                            text = "Copied",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 2.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(code))
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            copied = true
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy code",
                            tint = if (copied) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(
                    text = highlightedCode,
                    style = CodeTextStyle,
                    color = baseColor,
                )
            }
        }
    }
}

private fun highlightCode(
    code: String,
    language: String?,
    keywordColor: Color,
    stringColor: Color,
    commentColor: Color,
): AnnotatedString {
    val usesHashComment = language?.lowercase() in HASH_COMMENT_LANGS
    return buildAnnotatedString {
        var i = 0
        val len = code.length
        while (i < len) {
            val ch = code[i]

            // Line comment // or #
            if ((ch == '/' && i + 1 < len && code[i + 1] == '/') || (usesHashComment && ch == '#')) {
                val end = code.indexOf('\n', i).let { if (it < 0) len else it }
                withStyle(SpanStyle(color = commentColor)) {
                    append(code.substring(i, end))
                }
                i = end
                continue
            }

            // Block comment /* ... */
            if (ch == '/' && i + 1 < len && code[i + 1] == '*') {
                val close = code.indexOf("*/", i + 2)
                val end = if (close < 0) len else close + 2
                withStyle(SpanStyle(color = commentColor)) {
                    append(code.substring(i, end))
                }
                i = end
                continue
            }

            // String literal "..." or '...'
            if (ch == '"' || ch == '\'') {
                var j = i + 1
                while (j < len) {
                    if (code[j] == '\\' && j + 1 < len) {
                        j += 2
                        continue
                    }
                    if (code[j] == ch) {
                        j++
                        break
                    }
                    if (code[j] == '\n') break
                    j++
                }
                withStyle(SpanStyle(color = stringColor)) {
                    append(code.substring(i, j))
                }
                i = j
                continue
            }

            // Identifier / keyword
            if (ch.isLetter() || ch == '_') {
                var j = i + 1
                while (j < len && (code[j].isLetterOrDigit() || code[j] == '_')) {
                    j++
                }
                val word = code.substring(i, j)
                if (word in KEYWORDS) {
                    withStyle(SpanStyle(color = keywordColor)) {
                        append(word)
                    }
                } else {
                    append(word)
                }
                i = j
                continue
            }

            append(ch)
            i++
        }
    }
}

private val HASH_COMMENT_LANGS = setOf("py", "python", "sh", "bash", "zsh", "yaml", "yml", "toml", "rb", "ruby")

private val KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "sealed", "data", "enum",
    "return", "if", "else", "when", "for", "while", "import", "package", "private",
    "public", "internal", "override", "suspend", "const", "typealias", "true", "false",
    "null", "function", "let", "async", "await", "export", "from", "def", "None",
    "True", "False", "try", "catch", "throw", "in", "is", "as",
)
