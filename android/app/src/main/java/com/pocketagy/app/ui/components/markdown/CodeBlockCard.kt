package com.pocketagy.app.ui.components.markdown

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.WrapText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.theme.CodeThemePreset
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.codeTextStyleFor
import kotlinx.coroutines.delay

@Immutable
data class CodePalette(
    val background: Color,
    val headerBackground: Color,
    val border: Color,
    val baseText: Color,
    val gutterText: Color,
    val keyword: Color,
    val string: Color,
    val number: Color,
    val type: Color,
    val annotation: Color,
    val comment: Color,
)

@Composable
fun codePaletteFor(preset: CodeThemePreset): CodePalette {
    val scheme = MaterialTheme.colorScheme
    return when (preset) {
        CodeThemePreset.ADAPTIVE -> CodePalette(
            background = scheme.surfaceVariant,
            headerBackground = scheme.surface,
            border = scheme.outline,
            baseText = scheme.onSurface,
            gutterText = scheme.onSurfaceVariant.copy(alpha = 0.65f),
            keyword = scheme.primary,
            string = scheme.secondary,
            number = Color(0xFFFBBF24),
            type = Color(0xFF38BDF8),
            annotation = Color(0xFF34D399),
            comment = scheme.onSurfaceVariant,
        )

        CodeThemePreset.TOKYO_NIGHT -> CodePalette(
            background = Color(0xFF1A1B26),
            headerBackground = Color(0xFF16161E),
            border = Color(0xFF292E42),
            baseText = Color(0xFFC0CAF5),
            gutterText = Color(0xFF565F89),
            keyword = Color(0xFFBB9AF7),
            string = Color(0xFF9ECE6A),
            number = Color(0xFFFF9E64),
            type = Color(0xFF2AC3DE),
            annotation = Color(0xFFE0AF68),
            comment = Color(0xFF565F89),
        )

        CodeThemePreset.CATPPUCCIN -> CodePalette(
            background = Color(0xFF1E1E2E),
            headerBackground = Color(0xFF181825),
            border = Color(0xFF313244),
            baseText = Color(0xFFCDD6F4),
            gutterText = Color(0xFF6C7086),
            keyword = Color(0xFFCBA6F7),
            string = Color(0xFFA6E3A1),
            number = Color(0xFFFAB387),
            type = Color(0xFF89DCEB),
            annotation = Color(0xFFF9E2AF),
            comment = Color(0xFF6C7086),
        )

        CodeThemePreset.DRACULA -> CodePalette(
            background = Color(0xFF282A36),
            headerBackground = Color(0xFF21222C),
            border = Color(0xFF44475A),
            baseText = Color(0xFFF8F8F2),
            gutterText = Color(0xFF6272A4),
            keyword = Color(0xFFFF79C6),
            string = Color(0xFFF1FA8C),
            number = Color(0xFFBD93F9),
            type = Color(0xFF8BE9FD),
            annotation = Color(0xFF50FA7B),
            comment = Color(0xFF6272A4),
        )

        CodeThemePreset.GITHUB_LIGHT -> CodePalette(
            background = Color(0xFFF6F8FA),
            headerBackground = Color(0xFFEAEEF2),
            border = Color(0xFFD0D7DE),
            baseText = Color(0xFF1F2328),
            gutterText = Color(0xFF6E7781),
            keyword = Color(0xFFCF222E),
            string = Color(0xFF0A3069),
            number = Color(0xFF0550AE),
            type = Color(0xFF953800),
            annotation = Color(0xFF8250DF),
            comment = Color(0xFF6E7781),
        )
    }
}

@Composable
fun CodeBlockCard(
    code: String,
    language: String? = null,
    modifier: Modifier = Modifier,
    deferHighlight: Boolean = false,
) {
    val appearance = LocalAppearanceConfig.current
    val palette = codePaletteFor(appearance.codeTheme)
    val codeStyle = remember(appearance.fontScale, appearance.lineHeightMultiplier) {
        codeTextStyleFor(appearance)
    }

    val clipboardManager = LocalClipboardManager.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }
    var wrapLines by remember(appearance.wrapCodeLines) { mutableStateOf(appearance.wrapCodeLines) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val lineCount = remember(code) {
        if (code.isEmpty()) 1 else code.count { it == '\n' } + 1
    }

    val surfaceAlpha = if (appearance.hasActiveWallpaper) {
        (appearance.bubbleOpacity + 0.08f).coerceAtMost(0.98f)
    } else {
        1f
    }
    val cardRadius = (appearance.bubbleCornerRadiusDp * 0.68f).coerceIn(8f, 16f).dp

    Surface(
        shape = RoundedCornerShape(cardRadius),
        color = palette.background.copy(alpha = surfaceAlpha),
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header bar: language badge + line count + wrap toggle + copy button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.headerBackground.copy(alpha = surfaceAlpha))
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = language?.takeIf { it.isNotBlank() }?.lowercase() ?: "code",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.baseText.copy(alpha = 0.85f),
                    )
                    Text(
                        text = "$lineCount ${if (lineCount == 1) "line" else "lines"}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = palette.gutterText,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    AnimatedVisibility(visible = copied) {
                        Text(
                            text = "Copied",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.keyword,
                            modifier = Modifier.padding(end = 2.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            wrapLines = !wrapLines
                            view.performPocketHaptic(HapticCue.TICK)
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WrapText,
                            contentDescription = if (wrapLines) "Disable line wrap" else "Wrap long lines",
                            tint = if (wrapLines) palette.keyword else palette.gutterText,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(code))
                            view.performPocketHaptic(HapticCue.COPY)
                            copied = true
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy code",
                            tint = if (copied) palette.keyword else palette.gutterText,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = palette.border)

            val showLineNumbers = appearance.showCodeLineNumbers
            val gutterDigits = lineCount.toString().length.coerceAtLeast(2)
            val gutterWidth = (gutterDigits * 9 + 14).dp
            val skipHighlight = deferHighlight ||
                code.length > MAX_HIGHLIGHT_CHARS ||
                lineCount > MAX_HIGHLIGHT_LINES

            if (wrapLines) {
                // Only compute per-line highlights when wrap mode is active
                val highlightedLines = remember(code, language, palette, skipHighlight) {
                    if (skipHighlight) {
                        code.split('\n').map { AnnotatedString(it) }
                    } else {
                        highlightCodeLines(
                            code = code,
                            language = language,
                            palette = palette,
                        )
                    }
                }
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                    ) {
                        highlightedLines.forEachIndexed { index, annotatedLine ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = if (showLineNumbers) 6.dp else 14.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                if (showLineNumbers) {
                                    Text(
                                        text = "${index + 1}",
                                        style = codeStyle.copy(
                                            fontFeatureSettings = "tnum",
                                            textAlign = TextAlign.End,
                                        ),
                                        color = palette.gutterText,
                                        modifier = Modifier
                                            .width(gutterWidth)
                                            .padding(end = 10.dp),
                                    )
                                }
                                Text(
                                    text = annotatedLine,
                                    style = codeStyle,
                                    color = palette.baseText,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            } else {
                // Single-pass layout (no IntrinsicSize.Min double measure!)
                val combined = remember(code, language, palette, skipHighlight) {
                    if (skipHighlight) {
                        AnnotatedString(code)
                    } else {
                        highlightCode(code = code, language = language, palette = palette)
                    }
                }
                val dividerBorderColor = palette.border.copy(alpha = 0.65f)
                Row(modifier = Modifier.fillMaxWidth()) {
                    if (showLineNumbers) {
                        val lineNumbersText = remember(lineCount) {
                            (1..lineCount).joinToString("\n")
                        }
                        Box(
                            modifier = Modifier
                                .background(palette.headerBackground.copy(alpha = surfaceAlpha * 0.65f))
                                .drawBehind {
                                    drawLine(
                                        color = dividerBorderColor,
                                        start = Offset(size.width - 0.5.dp.toPx(), 0f),
                                        end = Offset(size.width - 0.5.dp.toPx(), size.height),
                                        strokeWidth = 1.dp.toPx(),
                                    )
                                }
                                .padding(start = 8.dp, end = 9.dp, top = 12.dp, bottom = 12.dp),
                        ) {
                            Text(
                                text = lineNumbersText,
                                style = codeStyle.copy(
                                    fontFeatureSettings = "tnum",
                                    textAlign = TextAlign.End,
                                ),
                                color = palette.gutterText,
                                modifier = Modifier.width((gutterDigits * 9 + 4).dp),
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                text = combined,
                                style = codeStyle,
                                color = palette.baseText,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_HIGHLIGHT_CHARS = 20_000
private const val MAX_HIGHLIGHT_LINES = 300

internal fun highlightCodeLines(
    code: String,
    language: String?,
    palette: CodePalette,
): List<AnnotatedString> {
    val usesHashComment = language?.lowercase() in HASH_COMMENT_LANGS
    return code.split('\n').map { line ->
        highlightSinglePass(
            code = line,
            usesHashComment = usesHashComment,
            palette = palette,
        )
    }
}

internal fun highlightCode(
    code: String,
    language: String?,
    palette: CodePalette,
): AnnotatedString {
    val usesHashComment = language?.lowercase() in HASH_COMMENT_LANGS
    return highlightSinglePass(
        code = code,
        usesHashComment = usesHashComment,
        palette = palette,
    )
}

private fun highlightSinglePass(
    code: String,
    usesHashComment: Boolean,
    palette: CodePalette,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val len = code.length
    while (i < len) {
        val ch = code[i]

        // Line comment // or #
        if ((ch == '/' && i + 1 < len && code[i + 1] == '/') || (usesHashComment && ch == '#')) {
            val end = code.indexOf('\n', i).let { if (it < 0) len else it }
            withStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)) {
                append(code.substring(i, end))
            }
            i = end
            continue
        }

        // Block comment /* ... */
        if (ch == '/' && i + 1 < len && code[i + 1] == '*') {
            val close = code.indexOf("*/", i + 2)
            val end = if (close < 0) len else close + 2
            withStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)) {
                append(code.substring(i, end))
            }
            i = end
            continue
        }

        // Annotation / Decorator (@Composable, @Inject, etc.)
        if (ch == '@' && i + 1 < len && code[i + 1].isLetter()) {
            var j = i + 1
            while (j < len && (code[j].isLetterOrDigit() || code[j] == '_')) {
                j++
            }
            withStyle(SpanStyle(color = palette.annotation)) {
                append(code.substring(i, j))
            }
            i = j
            continue
        }

        // String literal "...", '...', `...`
        if (ch == '"' || ch == '\'' || ch == '`') {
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
                if (ch != '`' && code[j] == '\n') break
                j++
            }
            withStyle(SpanStyle(color = palette.string)) {
                append(code.substring(i, j))
            }
            i = j
            continue
        }

        // Number literal (int, float, hex)
        if (ch.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit() && code[i - 1] != '_')) {
            var j = i + 1
            while (j < len && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) {
                j++
            }
            withStyle(SpanStyle(color = palette.number)) {
                append(code.substring(i, j))
            }
            i = j
            continue
        }

        // Identifier / keyword / PascalCase type
        if (ch.isLetter() || ch == '_') {
            var j = i + 1
            while (j < len && (code[j].isLetterOrDigit() || code[j] == '_')) {
                j++
            }
            val word = code.substring(i, j)
            when {
                word in KEYWORDS -> {
                    withStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium)) {
                        append(word)
                    }
                }
                word.length >= 2 && word[0].isUpperCase() && word.any { it.isLowerCase() } -> {
                    withStyle(SpanStyle(color = palette.type)) {
                        append(word)
                    }
                }
                else -> append(word)
            }
            i = j
            continue
        }

        append(ch)
        i++
    }
}

private val HASH_COMMENT_LANGS = setOf("py", "python", "sh", "bash", "zsh", "yaml", "yml", "toml", "rb", "ruby")

private val KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "sealed", "data", "enum",
    "return", "if", "else", "when", "for", "while", "do", "break", "continue",
    "import", "package", "private", "public", "protected", "internal", "override",
    "suspend", "inline", "companion", "const", "typealias", "true", "false", "null",
    "this", "super", "try", "catch", "finally", "throw", "in", "is", "as", "by",
    "function", "let", "async", "await", "export", "from", "default", "new", "typeof",
    "def", "lambda", "None", "True", "False", "elif", "with", "yield", "pass",
    "fn", "mut", "pub", "impl", "struct", "trait", "match", "use", "mod",
    "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "JOIN",
)
