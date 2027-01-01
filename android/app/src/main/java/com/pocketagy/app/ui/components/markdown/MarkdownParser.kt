package com.pocketagy.app.ui.components.markdown

enum class CalloutKind(val defaultTitle: String) {
    NOTE("Note"),
    TIP("Tip"),
    IMPORTANT("Important"),
    WARNING("Warning"),
    CAUTION("Caution"),
}

enum class TableAlignment {
    START,
    CENTER,
    END,
}

data class TaskItem(
    val checked: Boolean,
    val text: String,
)

/**
 * Block-level AST nodes produced by [MarkdownParser.parse].
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class BulletList(
        val items: List<String>,
        val indents: List<Int> = emptyList(),
    ) : MdBlock
    data class TaskList(val items: List<TaskItem>) : MdBlock
    data class OrderedList(val start: Int, val items: List<String>) : MdBlock
    data class CodeBlock(val language: String?, val code: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Callout(
        val kind: CalloutKind,
        val title: String? = null,
        val body: String,
    ) : MdBlock
    data class Table(
        val header: List<String>,
        val rows: List<List<String>>,
        val alignments: List<TableAlignment> = emptyList(),
    ) : MdBlock
    data object Divider : MdBlock
}

/**
 * Inline AST nodes produced by [MarkdownParser.parseInlines].
 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Bold(val text: String) : MdInline
    data class Italic(val text: String) : MdInline
    data class Code(val text: String) : MdInline
    data class Link(val label: String, val url: String) : MdInline
    data class Strike(val text: String) : MdInline
}

/**
 * Dependency-free, streaming-safe Markdown parser supporting GFM constructs,
 * task checklists, table column alignment, and GitHub-style callout admonitions.
 */
object MarkdownParser {

    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
    private val TASK_REGEX = Regex("""^\s*[-*+]\s+\[([ xX])\]\s+(.*)$""")
    private val BULLET_REGEX = Regex("""^\s*[-*+]\s+(.*)$""")
    private val ORDERED_REGEX = Regex("""^\s*(\d+)\.\s+(.*)$""")
    private val DIVIDER_REGEX = Regex("""^([-*_])(?:\s*\1){2,}\s*$""")
    private val TABLE_SEP_CELL_REGEX = Regex("""^:?-{1,}:?$""")
    private val TRUNCATED_MARKER_REGEX = Regex(
        """^<truncated\s+\d+\s+bytes>$""",
        RegexOption.IGNORE_CASE,
    )
    private val CALLOUT_HEADER_REGEX = Regex(
        """^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\](?:\s+(.*))?$""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(source: String): List<MdBlock> {
        if (source.isBlank()) return emptyList()

        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = mutableListOf<MdBlock>()
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                val joined = buildString {
                    paragraphLines.forEachIndexed { idx, rawLine ->
                        if (idx > 0) {
                            val prev = paragraphLines[idx - 1]
                            val hardBreak = prev.endsWith("  ") || prev.endsWith("\\")
                            append(if (hardBreak) '\n' else ' ')
                        }
                        val cleaned = rawLine.trimStart().let { s ->
                            when {
                                s.endsWith("\\") && idx < paragraphLines.lastIndex ->
                                    s.dropLast(1).trimEnd()
                                else -> s.trimEnd()
                            }
                        }
                        append(cleaned)
                    }
                }
                blocks += MdBlock.Paragraph(joined)
                paragraphLines.clear()
            }
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()

            // 1. Fenced code block (including unterminated fence while streaming)
            if (trimmed.startsWith("```")) {
                flushParagraph()
                val fenceTicks = trimmed.takeWhile { it == '`' }.length
                val language = trimmed.substring(fenceTicks).trim().takeIf { it.isNotEmpty() }
                val codeLines = mutableListOf<String>()
                var sawTruncatedMarker = false
                index++
                while (index < lines.size) {
                    val codeLine = lines[index]
                    val codeTrimmed = codeLine.trim()
                    if (isClosingFence(codeTrimmed, fenceTicks)) {
                        index++
                        break
                    }
                    if (TRUNCATED_MARKER_REGEX.matches(codeTrimmed)) {
                        sawTruncatedMarker = true
                        codeLines += codeLine
                        index++
                        continue
                    }
                    // Defensive recovery: if an upstream truncated transcript deleted a closing
                    // fence, close the code block cleanly before subsequent top-level Markdown.
                    if (sawTruncatedMarker && isTruncatedFenceBreakBoundary(codeTrimmed)) {
                        while (codeLines.isNotEmpty() && codeLines.last().isBlank()) {
                            codeLines.removeAt(codeLines.lastIndex)
                        }
                        break
                    }
                    codeLines += codeLine
                    index++
                }
                blocks += MdBlock.CodeBlock(language = language, code = codeLines.joinToString("\n"))
                continue
            }

            // 2. Blank line separates blocks
            if (trimmed.isEmpty()) {
                flushParagraph()
                index++
                continue
            }

            // 3. ATX Heading (#..######)
            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                val level = headingMatch.groupValues[1].length
                val text = stripTrailingHeadingHashes(headingMatch.groupValues[2].trim())
                blocks += MdBlock.Heading(level = level, text = text)
                index++
                continue
            }

            // 4. GFM pipe table (header row + separator row)
            if (trimmed.contains('|') && index + 1 < lines.size && isTableSeparator(lines[index + 1])) {
                flushParagraph()
                val header = parseTableRow(line)
                val alignments = parseTableAlignments(lines[index + 1])
                index += 2 // skip header and separator
                val rows = mutableListOf<List<String>>()
                while (index < lines.size) {
                    val rowLine = lines[index]
                    val rowTrimmed = rowLine.trim()
                    if (rowTrimmed.isEmpty() ||
                        !rowTrimmed.contains('|') ||
                        rowTrimmed.startsWith("```") ||
                        HEADING_REGEX.matches(rowTrimmed) ||
                        rowTrimmed.startsWith(">") ||
                        TASK_REGEX.matches(rowLine) ||
                        BULLET_REGEX.matches(rowLine) ||
                        ORDERED_REGEX.matches(rowLine)
                    ) {
                        break
                    }
                    rows += parseTableRow(rowLine)
                    index++
                }
                blocks += MdBlock.Table(
                    header = header,
                    rows = rows,
                    alignments = alignments,
                )
                continue
            }

            // 5. Horizontal divider (---, ***, ___)
            if (DIVIDER_REGEX.matches(trimmed)) {
                flushParagraph()
                blocks += MdBlock.Divider
                index++
                continue
            }

            // 6. Blockquote (> ...) or GitHub Callout (> [!NOTE|TIP|IMPORTANT|WARNING|CAUTION])
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (index < lines.size) {
                    val qTrimmed = lines[index].trim()
                    if (!qTrimmed.startsWith(">")) break
                    val stripped = qTrimmed.removePrefix(">").let {
                        if (it.startsWith(" ")) it.substring(1) else it
                    }
                    quoteLines += stripped
                    index++
                }
                val firstLine = quoteLines.firstOrNull()?.trim().orEmpty()
                val calloutMatch = CALLOUT_HEADER_REGEX.matchEntire(firstLine)
                if (calloutMatch != null) {
                    val kind = CalloutKind.valueOf(calloutMatch.groupValues[1].uppercase())
                    val customTitle = calloutMatch.groupValues[2].trim().takeIf { it.isNotEmpty() }
                    val body = quoteLines.drop(1).joinToString("\n").trim()
                    blocks += MdBlock.Callout(
                        kind = kind,
                        title = customTitle,
                        body = body,
                    )
                } else {
                    blocks += MdBlock.Quote(quoteLines.joinToString("\n"))
                }
                continue
            }

            // 7. Task checklist (- [ ] / - [x])
            val taskMatch = TASK_REGEX.matchEntire(line)
            if (taskMatch != null) {
                flushParagraph()
                val items = mutableListOf<TaskItem>()
                while (index < lines.size) {
                    val match = TASK_REGEX.matchEntire(lines[index]) ?: break
                    val checked = match.groupValues[1].equals("x", ignoreCase = true)
                    items += TaskItem(checked = checked, text = match.groupValues[2].trim())
                    index++
                }
                blocks += MdBlock.TaskList(items)
                continue
            }

            // 8. Bullet list (-, *, +) with optional nesting depth
            val bulletMatch = BULLET_REGEX.matchEntire(line)
            if (bulletMatch != null) {
                flushParagraph()
                val items = mutableListOf<String>()
                val rawIndents = mutableListOf<Int>()
                while (index < lines.size) {
                    val raw = lines[index]
                    if (TASK_REGEX.matches(raw)) break
                    val match = BULLET_REGEX.matchEntire(raw) ?: break
                    val leadingSpaces = raw.takeWhile { it == ' ' || it == '\t' }
                        .fold(0) { acc, c -> acc + if (c == '\t') 4 else 1 }
                    items += match.groupValues[1].trim()
                    rawIndents += (leadingSpaces / 2).coerceIn(0, 3)
                    index++
                }
                val normalizedIndents = if (rawIndents.any { it > 0 }) rawIndents else emptyList()
                blocks += MdBlock.BulletList(items = items, indents = normalizedIndents)
                continue
            }

            // 9. Ordered list (1. ...)
            val orderedMatch = ORDERED_REGEX.matchEntire(line)
            if (orderedMatch != null) {
                flushParagraph()
                val start = orderedMatch.groupValues[1].toIntOrNull() ?: 1
                val items = mutableListOf<String>()
                while (index < lines.size) {
                    val match = ORDERED_REGEX.matchEntire(lines[index]) ?: break
                    items += match.groupValues[2].trim()
                    index++
                }
                blocks += MdBlock.OrderedList(start = start, items = items)
                continue
            }

            // 10. Plain paragraph line (preserve trailing double-space for hard break detection)
            paragraphLines += line.trimStart()
            index++
        }

        flushParagraph()
        return blocks
    }

    fun parseInlines(text: String): List<MdInline> {
        if (text.isEmpty()) return emptyList()

        val result = mutableListOf<MdInline>()
        val plainBuffer = StringBuilder()

        fun flushPlain() {
            if (plainBuffer.isNotEmpty()) {
                result += MdInline.Text(plainBuffer.toString())
                plainBuffer.clear()
            }
        }

        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]

            // Backslash escape for markdown punctuation (preserve Windows paths like C:\Users\...)
            if (ch == '\\' && i + 1 < len && text[i + 1] in ESCAPABLE_CHARS) {
                plainBuffer.append(text[i + 1])
                i += 2
                continue
            }

            // Inline code: `code`
            if (ch == '`') {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1) {
                    flushPlain()
                    result += MdInline.Code(text.substring(i + 1, close))
                    i = close + 1
                    continue
                }
            }

            // Image link: ![alt](url) -> clickable link pill
            if (ch == '!' && i + 1 < len && text[i + 1] == '[') {
                val imgParsed = tryParseLink(text, i + 1, allowEmptyLabel = true)
                if (imgParsed != null) {
                    flushPlain()
                    val link = imgParsed.first
                    result += link.copy(label = link.label.ifBlank { "Image" })
                    i = imgParsed.second
                    continue
                }
            }

            // Link: [label](url)
            if (ch == '[') {
                val linkParsed = tryParseLink(text, i)
                if (linkParsed != null) {
                    flushPlain()
                    result += linkParsed.first
                    i = linkParsed.second
                    continue
                }
            }

            // Bold + Italic: ***text***
            if (ch == '*' && i + 2 < len && text[i + 1] == '*' && text[i + 2] == '*') {
                val close = text.indexOf("***", startIndex = i + 3)
                if (close > i + 3) {
                    flushPlain()
                    result += MdInline.Bold("*${text.substring(i + 3, close)}*")
                    i = close + 3
                    continue
                }
            }

            // Bold: **text**
            if (ch == '*' && i + 1 < len && text[i + 1] == '*') {
                val close = text.indexOf("**", startIndex = i + 2)
                if (close > i + 2) {
                    flushPlain()
                    result += MdInline.Bold(text.substring(i + 2, close))
                    i = close + 2
                    continue
                }
            }

            // Strikethrough: ~~text~~
            if (ch == '~' && i + 1 < len && text[i + 1] == '~') {
                val close = text.indexOf("~~", startIndex = i + 2)
                if (close > i + 2) {
                    flushPlain()
                    result += MdInline.Strike(text.substring(i + 2, close))
                    i = close + 2
                    continue
                }
            }

            // Italic with asterisk: *text*
            if (ch == '*' && (i + 1 >= len || text[i + 1] != '*')) {
                val close = findClosingItalicStar(text, i + 1)
                if (close > i + 1) {
                    flushPlain()
                    result += MdInline.Italic(text.substring(i + 1, close))
                    i = close + 1
                    continue
                }
            }

            // Italic with underscore: _text_ (avoid matching snake_case identifiers)
            if (ch == '_' && (i == 0 || !text[i - 1].isLetterOrDigit())) {
                val close = findClosingItalicUnderscore(text, i + 1)
                if (close > i + 1) {
                    flushPlain()
                    result += MdInline.Italic(text.substring(i + 1, close))
                    i = close + 1
                    continue
                }
            }

            plainBuffer.append(ch)
            i++
        }

        flushPlain()
        return result
    }

    private fun isClosingFence(trimmedLine: String, openTicks: Int): Boolean {
        if (!trimmedLine.startsWith("`")) return false
        val tickCount = trimmedLine.takeWhile { it == '`' }.length
        return tickCount >= openTicks && trimmedLine.substring(tickCount).isBlank()
    }

    private fun isTruncatedFenceBreakBoundary(trimmedLine: String): Boolean {
        if (trimmedLine.isEmpty()) return false
        return DIVIDER_REGEX.matches(trimmedLine) ||
            HEADING_REGEX.matches(trimmedLine) ||
            trimmedLine.startsWith("> [!")
    }

    private fun stripTrailingHeadingHashes(text: String): String {
        val trimmed = text.trimEnd()
        val withoutHashes = trimmed.trimEnd { it == '#' }
        return if (withoutHashes.length < trimmed.length && withoutHashes.endsWith(' ')) {
            withoutHashes.trimEnd()
        } else {
            trimmed
        }
    }

    private fun isTableSeparator(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains('|')) return false
        val cells = parseTableRow(trimmed)
        return cells.isNotEmpty() && cells.all { cell ->
            cell.isNotEmpty() && TABLE_SEP_CELL_REGEX.matches(cell)
        }
    }

    private fun parseTableAlignments(line: String): List<TableAlignment> {
        return parseTableRow(line).map { cell ->
            val left = cell.startsWith(':')
            val right = cell.endsWith(':')
            when {
                left && right -> TableAlignment.CENTER
                right -> TableAlignment.END
                else -> TableAlignment.START
            }
        }
    }

    private fun parseTableRow(line: String): List<String> {
        var trimmed = line.trim()
        if (trimmed.startsWith('|')) trimmed = trimmed.substring(1)
        if (trimmed.endsWith('|')) trimmed = trimmed.substring(0, trimmed.length - 1)
        return trimmed.split('|').map { it.trim() }
    }

    private fun tryParseLink(
        text: String,
        startIndex: Int,
        allowEmptyLabel: Boolean = false,
    ): Pair<MdInline.Link, Int>? {
        // Support inline code brackets inside link labels cleanly
        var closeBracket = -1
        var j = startIndex + 1
        var inBacktick = false
        while (j < text.length) {
            val c = text[j]
            if (c == '`') inBacktick = !inBacktick
            else if (c == ']' && !inBacktick) {
                closeBracket = j
                break
            } else if (c == '\n') {
                return null
            }
            j++
        }
        if (closeBracket < 0 || closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') {
            return null
        }
        val urlStart = closeBracket + 2
        var depth = 1
        var cursor = urlStart
        while (cursor < text.length && depth > 0) {
            when (text[cursor]) {
                '(' -> depth++
                ')' -> depth--
                '\n' -> return null
            }
            if (depth > 0) cursor++
        }
        if (depth != 0) return null
        val label = text.substring(startIndex + 1, closeBracket)
        val url = text.substring(urlStart, cursor).trim()
        if ((!allowEmptyLabel && label.isEmpty()) || url.isEmpty()) return null
        return MdInline.Link(label = label, url = url) to (cursor + 1)
    }

    private fun findClosingItalicStar(text: String, start: Int): Int {
        if (start >= text.length || text[start].isWhitespace()) return -1
        var i = start
        while (i < text.length) {
            if (text[i] == '*') {
                val isDouble = (i + 1 < text.length && text[i + 1] == '*')
                if (!isDouble && !text[i - 1].isWhitespace()) {
                    return i
                }
            }
            i++
        }
        return -1
    }

    private fun findClosingItalicUnderscore(text: String, start: Int): Int {
        if (start >= text.length || text[start].isWhitespace()) return -1
        var i = start
        while (i < text.length) {
            if (text[i] == '_') {
                val validFollow = (i + 1 == text.length || !text[i + 1].isLetterOrDigit())
                if (validFollow && !text[i - 1].isWhitespace()) {
                    return i
                }
            }
            i++
        }
        return -1
    }

    private val ESCAPABLE_CHARS = setOf('\\', '*', '_', '`', '[', ']', '~')
}
