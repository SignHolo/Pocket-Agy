package com.pocketagy.app.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onBackground,
) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    val uriHandler = LocalUriHandler.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    val codeColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val headingStyle = headingStyleFor(block.level)
                    val annotated = remember(block.text, primaryColor, codeBackground, codeColor) {
                        buildInlineAnnotatedString(
                            text = block.text,
                            linkColor = primaryColor,
                            codeBackground = codeBackground,
                            codeColor = codeColor,
                            uriHandler = uriHandler,
                        )
                    }
                    Text(
                        text = annotated,
                        style = headingStyle,
                        color = color,
                    )
                }

                is MdBlock.Paragraph -> {
                    val annotated = remember(block.text, primaryColor, codeBackground, codeColor) {
                        buildInlineAnnotatedString(
                            text = block.text,
                            linkColor = primaryColor,
                            codeBackground = codeBackground,
                            codeColor = codeColor,
                            uriHandler = uriHandler,
                        )
                    }
                    Text(
                        text = annotated,
                        style = MaterialTheme.typography.bodyLarge,
                        color = color,
                    )
                }

                is MdBlock.BulletList -> {
                    val annotatedItems = remember(block.items, primaryColor, codeBackground, codeColor) {
                        block.items.map { item ->
                            buildInlineAnnotatedString(
                                text = item,
                                linkColor = primaryColor,
                                codeBackground = codeBackground,
                                codeColor = codeColor,
                                uriHandler = uriHandler,
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        annotatedItems.forEach { annotated ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = mutedColor,
                                    modifier = Modifier.padding(start = 4.dp, end = 10.dp),
                                )
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = color,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                is MdBlock.OrderedList -> {
                    val annotatedItems = remember(block.items, primaryColor, codeBackground, codeColor) {
                        block.items.map { item ->
                            buildInlineAnnotatedString(
                                text = item,
                                linkColor = primaryColor,
                                codeBackground = codeBackground,
                                codeColor = codeColor,
                                uriHandler = uriHandler,
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        annotatedItems.forEachIndexed { index, annotated ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "${block.start + index}.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = mutedColor,
                                    modifier = Modifier
                                        .widthIn(min = 24.dp)
                                        .padding(start = 2.dp, end = 8.dp),
                                )
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = color,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                is MdBlock.CodeBlock -> {
                    CodeBlockCard(
                        code = block.code,
                        language = block.language,
                    )
                }

                is MdBlock.Quote -> {
                    val annotated = remember(block.text, primaryColor, codeBackground, codeColor) {
                        buildInlineAnnotatedString(
                            text = block.text,
                            linkColor = primaryColor,
                            codeBackground = codeBackground,
                            codeColor = codeColor,
                            uriHandler = uriHandler,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(
                                    color = primaryColor.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(2.dp),
                                ),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            color = mutedColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MdBlock.Table -> {
                    MarkdownTable(
                        table = block,
                        textColor = color,
                        linkColor = primaryColor,
                        codeBackground = codeBackground,
                        codeColor = codeColor,
                        uriHandler = uriHandler,
                    )
                }

                MdBlock.Divider -> {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(
    table: MdBlock.Table,
    textColor: Color,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    uriHandler: UriHandler,
) {
    val columnCount = remember(table) {
        maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)
    }
    if (columnCount == 0) return

    val columnWidths: List<Dp> = remember(table, columnCount) {
        (0 until columnCount).map { col ->
            val headerLen = table.header.getOrNull(col)?.length ?: 0
            val maxRowLen = table.rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
            val maxChars = maxOf(headerLen, maxRowLen)
            (maxChars * 8 + 24).coerceIn(88, 220).dp
        }
    }

    val headerCells = remember(table, columnCount, linkColor, codeBackground, codeColor) {
        (0 until columnCount).map { col ->
            buildInlineAnnotatedString(
                text = table.header.getOrElse(col) { "" },
                linkColor = linkColor,
                codeBackground = codeBackground,
                codeColor = codeColor,
                uriHandler = uriHandler,
            )
        }
    }

    val bodyRows = remember(table, columnCount, linkColor, codeBackground, codeColor) {
        table.rows.map { row ->
            (0 until columnCount).map { col ->
                buildInlineAnnotatedString(
                    text = row.getOrElse(col) { "" },
                    linkColor = linkColor,
                    codeBackground = codeBackground,
                    codeColor = codeColor,
                    uriHandler = uriHandler,
                )
            }
        }
    }

    val outlineColor = MaterialTheme.colorScheme.outline
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, outlineColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                // Header row
                Row(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
                    for (col in 0 until columnCount) {
                        Box(
                            modifier = Modifier
                                .width(columnWidths[col])
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = headerCells[col],
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                // Body rows
                bodyRows.forEach { rowCells ->
                    HorizontalDivider(color = outlineColor)
                    Row {
                        for (col in 0 until columnCount) {
                            Box(
                                modifier = Modifier
                                    .width(columnWidths[col])
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = rowCells[col],
                                    style = MaterialTheme.typography.bodySmall,
                                    color = textColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun headingStyleFor(level: Int): TextStyle = when (level) {
    1 -> MaterialTheme.typography.headlineSmall
    2 -> MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp)
    3 -> MaterialTheme.typography.titleMedium
    else -> MaterialTheme.typography.titleSmall
}

private fun buildInlineAnnotatedString(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    uriHandler: UriHandler,
): AnnotatedString {
    val inlines = MarkdownParser.parseInlines(text)
    return buildAnnotatedString {
        inlines.forEach { inline ->
            when (inline) {
                is MdInline.Text -> append(inline.text)
                is MdInline.Bold -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(inline.text)
                    }
                }

                is MdInline.Italic -> {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(inline.text)
                    }
                }

                is MdInline.Code -> {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = codeColor,
                            background = codeBackground,
                        ),
                    ) {
                        append(" ${inline.text} ")
                    }
                }

                is MdInline.Strike -> {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        append(inline.text)
                    }
                }

                is MdInline.Link -> {
                    val annotation = LinkAnnotation.Url(
                        url = inline.url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ),
                        linkInteractionListener = LinkInteractionListener {
                            runCatching { uriHandler.openUri(inline.url) }
                        },
                    )
                    withLink(annotation) {
                        append(inline.label)
                    }
                }
            }
        }
    }
}
