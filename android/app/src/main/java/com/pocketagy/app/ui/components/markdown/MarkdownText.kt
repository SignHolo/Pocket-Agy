package com.pocketagy.app.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagy.app.ui.theme.AcpBadgeAccent
import com.pocketagy.app.ui.theme.JetBrainsMonoFamily
import com.pocketagy.app.ui.theme.LocalAppearanceConfig
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onBackground,
    onOpenFileLink: ((String) -> Unit)? = null,
    isStreaming: Boolean = false,
) {
    val appearance = LocalAppearanceConfig.current
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    val uriHandler = LocalUriHandler.current
    val currentOnOpenFileLink by rememberUpdatedState(onOpenFileLink)
    val stableOpenFileLink: ((String) -> Unit)? = remember(onOpenFileLink != null) {
        if (onOpenFileLink != null) {
            { url -> currentOnOpenFileLink?.invoke(url) }
        } else {
            null
        }
    }
    val primaryColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant.copy(
        alpha = if (appearance.hasActiveWallpaper) 0.56f else 0.68f,
    )
    val codeColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.94f)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val inlineCodeSize = (12.4f * appearance.fontScale).sp
    val blockSpacing = (appearance.messageDensity.stepSpacingDp * 0.58f).coerceIn(7f, 13f).dp

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(blockSpacing),
    ) {
        blocks.forEachIndexed { blockIdx, block ->
            key(blockIdx, block::class) {
                when (block) {
                    is MdBlock.Heading -> {
                        val headingStyle = headingStyleFor(block.level, appearance.fontScale)
                        val annotated = remember(block.text, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            buildInlineAnnotatedString(
                                text = block.text,
                                linkColor = primaryColor,
                                codeBackground = codeBackground,
                                codeColor = codeColor,
                                inlineCodeSize = inlineCodeSize,
                                uriHandler = uriHandler,
                                onOpenFileLink = stableOpenFileLink,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = annotated,
                                style = headingStyle,
                                color = color,
                            )
                            if (block.level == 1) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }

                    is MdBlock.Paragraph -> {
                        val annotated = remember(block.text, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            buildInlineAnnotatedString(
                                text = block.text,
                                linkColor = primaryColor,
                                codeBackground = codeBackground,
                                codeColor = codeColor,
                                inlineCodeSize = inlineCodeSize,
                                uriHandler = uriHandler,
                                onOpenFileLink = stableOpenFileLink,
                            )
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            color = color,
                        )
                    }

                    is MdBlock.TaskList -> {
                        val annotatedItems = remember(block.items, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            block.items.map { item ->
                                item.checked to buildInlineAnnotatedString(
                                    text = item.text,
                                    linkColor = primaryColor,
                                    codeBackground = codeBackground,
                                    codeColor = codeColor,
                                    inlineCodeSize = inlineCodeSize,
                                    uriHandler = uriHandler,
                                    onOpenFileLink = stableOpenFileLink,
                                )
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            annotatedItems.forEach { (checked, annotated) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 3.dp)
                                            .size(18.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(
                                                if (checked) primaryColor else Color.Transparent,
                                            )
                                            .border(
                                                width = 1.5.dp,
                                                color = if (checked) primaryColor else mutedColor.copy(alpha = 0.7f),
                                                shape = RoundedCornerShape(5.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (checked) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = "Completed",
                                                tint = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.size(13.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            textDecoration = if (checked) TextDecoration.LineThrough else TextDecoration.None,
                                        ),
                                        color = if (checked) mutedColor else color,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    is MdBlock.BulletList -> {
                        val annotatedItems = remember(block.items, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            block.items.map { item ->
                                buildInlineAnnotatedString(
                                    text = item,
                                    linkColor = primaryColor,
                                    codeBackground = codeBackground,
                                    codeColor = codeColor,
                                    inlineCodeSize = inlineCodeSize,
                                    uriHandler = uriHandler,
                                    onOpenFileLink = stableOpenFileLink,
                                )
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            annotatedItems.forEachIndexed { itemIdx, annotated ->
                                val indentLevel = block.indents.getOrElse(itemIdx) { 0 }
                                val bulletGlyph = when (indentLevel) {
                                    0 -> "•"
                                    1 -> "◦"
                                    else -> "▪"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = (indentLevel * 16).dp),
                                ) {
                                    Text(
                                        text = bulletGlyph,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = primaryColor.copy(alpha = 0.85f),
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
                        val annotatedItems = remember(block.items, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            block.items.map { item ->
                                buildInlineAnnotatedString(
                                    text = item,
                                    linkColor = primaryColor,
                                    codeBackground = codeBackground,
                                    codeColor = codeColor,
                                    inlineCodeSize = inlineCodeSize,
                                    uriHandler = uriHandler,
                                    onOpenFileLink = stableOpenFileLink,
                                )
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            annotatedItems.forEachIndexed { index, annotated ->
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "${block.start + index}.",
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = primaryColor.copy(alpha = 0.85f),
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
                            deferHighlight = isStreaming && blockIdx == blocks.lastIndex,
                        )
                    }

                    is MdBlock.Callout -> {
                        MarkdownCalloutCard(
                            callout = block,
                            textColor = color,
                            linkColor = primaryColor,
                            codeBackground = codeBackground,
                            codeColor = codeColor,
                            inlineCodeSize = inlineCodeSize,
                            uriHandler = uriHandler,
                            onOpenFileLink = stableOpenFileLink,
                        )
                    }

                    is MdBlock.Quote -> {
                        val annotated = remember(block.text, primaryColor, codeBackground, codeColor, inlineCodeSize) {
                            buildInlineAnnotatedString(
                                text = block.text,
                                linkColor = primaryColor,
                                codeBackground = codeBackground,
                                codeColor = codeColor,
                                inlineCodeSize = inlineCodeSize,
                                uriHandler = uriHandler,
                                onOpenFileLink = stableOpenFileLink,
                            )
                        }
                        val quoteBg = MaterialTheme.colorScheme.surface.copy(
                            alpha = if (appearance.hasActiveWallpaper) 0.55f else 0.7f,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
                                .background(quoteBg)
                                .padding(end = 12.dp, top = 8.dp, bottom = 8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.5.dp)
                                    .fillMaxHeight()
                                    .background(
                                        color = primaryColor.copy(alpha = 0.78f),
                                        shape = RoundedCornerShape(2.dp),
                                    ),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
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
                            inlineCodeSize = inlineCodeSize,
                            uriHandler = uriHandler,
                            onOpenFileLink = stableOpenFileLink,
                        )
                    }

                    MdBlock.Divider -> {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.75f),
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCalloutCard(
    callout: MdBlock.Callout,
    textColor: Color,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    inlineCodeSize: TextUnit,
    uriHandler: UriHandler,
    onOpenFileLink: ((String) -> Unit)?,
) {
    val appearance = LocalAppearanceConfig.current
    val (accent, icon) = when (callout.kind) {
        CalloutKind.NOTE -> MaterialTheme.colorScheme.primary to Icons.Rounded.Info
        CalloutKind.TIP -> StatusRunning to Icons.Rounded.Lightbulb
        CalloutKind.IMPORTANT -> AcpBadgeAccent to Icons.Rounded.AutoAwesome
        CalloutKind.WARNING -> StatusWarning to Icons.Rounded.WarningAmber
        CalloutKind.CAUTION -> StatusError to Icons.Rounded.ErrorOutline
    }

    val bodyAnnotated = remember(callout.body, linkColor, codeBackground, codeColor, inlineCodeSize) {
        buildInlineAnnotatedString(
            text = callout.body,
            linkColor = linkColor,
            codeBackground = codeBackground,
            codeColor = codeColor,
            inlineCodeSize = inlineCodeSize,
            uriHandler = uriHandler,
            onOpenFileLink = onOpenFileLink,
        )
    }

    val containerAlpha = if (appearance.hasActiveWallpaper) 0.24f else 0.12f
    val cornerRadius = (appearance.bubbleCornerRadiusDp * 0.65f).coerceIn(8f, 16.dp.value).dp

    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = accent.copy(alpha = containerAlpha),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(accent),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = callout.kind.defaultTitle,
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = callout.title ?: callout.kind.defaultTitle,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = accent,
                    )
                }
                if (callout.body.isNotBlank()) {
                    Text(
                        text = bodyAnnotated,
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor,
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
    inlineCodeSize: TextUnit,
    uriHandler: UriHandler,
    onOpenFileLink: ((String) -> Unit)?,
) {
    val appearance = LocalAppearanceConfig.current
    val columnCount = remember(table) {
        maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)
    }
    if (columnCount == 0) return

    val columnWidths: List<Dp> = remember(table, columnCount, appearance.fontScale) {
        (0 until columnCount).map { col ->
            val headerLen = table.header.getOrNull(col)?.length ?: 0
            val maxRowLen = table.rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
            val maxChars = maxOf(headerLen, maxRowLen)
            ((maxChars * 8 * appearance.fontScale).toInt() + 26).coerceIn(88, 240).dp
        }
    }

    val headerCells = remember(table, columnCount, linkColor, codeBackground, codeColor, inlineCodeSize) {
        (0 until columnCount).map { col ->
            buildInlineAnnotatedString(
                text = table.header.getOrElse(col) { "" },
                linkColor = linkColor,
                codeBackground = codeBackground,
                codeColor = codeColor,
                inlineCodeSize = inlineCodeSize,
                uriHandler = uriHandler,
                onOpenFileLink = onOpenFileLink,
            )
        }
    }

    val bodyRows = remember(table, columnCount, linkColor, codeBackground, codeColor, inlineCodeSize) {
        table.rows.map { row ->
            (0 until columnCount).map { col ->
                buildInlineAnnotatedString(
                    text = row.getOrElse(col) { "" },
                    linkColor = linkColor,
                    codeBackground = codeBackground,
                    codeColor = codeColor,
                    inlineCodeSize = inlineCodeSize,
                    uriHandler = uriHandler,
                    onOpenFileLink = onOpenFileLink,
                )
            }
        }
    }

    val surfaceAlpha = if (appearance.hasActiveWallpaper) {
        appearance.bubbleOpacity.coerceIn(0.72f, 0.96f)
    } else {
        1f
    }
    val outlineColor = MaterialTheme.colorScheme.outline
    val zebraColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    val tableRadius = (appearance.bubbleCornerRadiusDp * 0.62f).coerceIn(8f, 16f).dp

    Surface(
        shape = RoundedCornerShape(tableRadius),
        color = MaterialTheme.colorScheme.surface.copy(alpha = surfaceAlpha),
        border = BorderStroke(1.dp, outlineColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                // Header row
                Row(
                    modifier = Modifier.background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = surfaceAlpha),
                    ),
                ) {
                    for (col in 0 until columnCount) {
                        val align = table.alignments.getOrNull(col).toTextAlign()
                        Box(
                            modifier = Modifier
                                .width(columnWidths[col])
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = headerCells[col],
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = align,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                // Body rows with subtle alternating zebra stripes
                bodyRows.forEachIndexed { rowIndex, rowCells ->
                    HorizontalDivider(color = outlineColor.copy(alpha = 0.7f))
                    Row(
                        modifier = Modifier.background(
                            if (rowIndex % 2 == 1) zebraColor else Color.Transparent,
                        ),
                    ) {
                        for (col in 0 until columnCount) {
                            val align = table.alignments.getOrNull(col).toTextAlign()
                            Box(
                                modifier = Modifier
                                    .width(columnWidths[col])
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = rowCells[col],
                                    style = MaterialTheme.typography.bodySmall.copy(textAlign = align),
                                    color = textColor,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun TableAlignment?.toTextAlign(): TextAlign = when (this) {
    TableAlignment.CENTER -> TextAlign.Center
    TableAlignment.END -> TextAlign.End
    TableAlignment.START, null -> TextAlign.Start
}

@Composable
private fun headingStyleFor(level: Int, fontScale: Float): TextStyle = when (level) {
    1 -> MaterialTheme.typography.headlineSmall
    2 -> MaterialTheme.typography.titleMedium.copy(
        fontSize = (18.5f * fontScale).sp,
        lineHeight = (24.5f * fontScale).sp,
    )
    3 -> MaterialTheme.typography.titleMedium
    else -> MaterialTheme.typography.titleSmall
}

private fun buildInlineAnnotatedString(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    inlineCodeSize: TextUnit,
    uriHandler: UriHandler,
    onOpenFileLink: ((String) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString {
    appendInlineNodes(
        text = text,
        linkColor = linkColor,
        codeBackground = codeBackground,
        codeColor = codeColor,
        inlineCodeSize = inlineCodeSize,
        uriHandler = uriHandler,
        onOpenFileLink = onOpenFileLink,
        depth = 0,
    )
}

private fun AnnotatedString.Builder.appendInlineNodes(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    codeColor: Color,
    inlineCodeSize: TextUnit,
    uriHandler: UriHandler,
    onOpenFileLink: ((String) -> Unit)?,
    depth: Int,
) {
    val inlines = if (depth < 4) MarkdownParser.parseInlines(text) else listOf(MdInline.Text(text))
    inlines.forEach { inline ->
        when (inline) {
            is MdInline.Text -> append(inline.text)
            is MdInline.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    appendInlineNodes(
                        text = inline.text,
                        linkColor = linkColor,
                        codeBackground = codeBackground,
                        codeColor = codeColor,
                        inlineCodeSize = inlineCodeSize,
                        uriHandler = uriHandler,
                        onOpenFileLink = onOpenFileLink,
                        depth = depth + 1,
                    )
                }
            }

            is MdInline.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineNodes(
                        text = inline.text,
                        linkColor = linkColor,
                        codeBackground = codeBackground,
                        codeColor = codeColor,
                        inlineCodeSize = inlineCodeSize,
                        uriHandler = uriHandler,
                        onOpenFileLink = onOpenFileLink,
                        depth = depth + 1,
                    )
                }
            }

            is MdInline.Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = inlineCodeSize,
                        color = codeColor,
                        background = codeBackground,
                        letterSpacing = (-0.15).sp,
                    ),
                ) {
                    append(" ${inline.text} ")
                }
            }

            is MdInline.Strike -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendInlineNodes(
                        text = inline.text,
                        linkColor = linkColor,
                        codeBackground = codeBackground,
                        codeColor = codeColor,
                        inlineCodeSize = inlineCodeSize,
                        uriHandler = uriHandler,
                        onOpenFileLink = onOpenFileLink,
                        depth = depth + 1,
                    )
                }
            }

            is MdInline.Link -> {
                val isFileCitation = inline.url.startsWith("file://", ignoreCase = true)
                val annotation = LinkAnnotation.Url(
                    url = inline.url,
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = linkColor,
                            fontWeight = if (isFileCitation) FontWeight.Medium else null,
                            textDecoration = if (isFileCitation) TextDecoration.None else TextDecoration.Underline,
                        ),
                    ),
                    linkInteractionListener = LinkInteractionListener {
                        if (isFileCitation && onOpenFileLink != null) {
                            onOpenFileLink(inline.url)
                        } else if (!isFileCitation) {
                            runCatching { uriHandler.openUri(inline.url) }
                        }
                    },
                )
                withLink(annotation) {
                    appendInlineNodes(
                        text = inline.label,
                        linkColor = linkColor,
                        codeBackground = codeBackground,
                        codeColor = codeColor,
                        inlineCodeSize = inlineCodeSize,
                        uriHandler = uriHandler,
                        onOpenFileLink = onOpenFileLink,
                        depth = depth + 1,
                    )
                }
            }
        }
    }
}
