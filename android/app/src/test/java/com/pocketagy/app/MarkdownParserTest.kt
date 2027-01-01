package com.pocketagy.app

import com.pocketagy.app.ui.components.markdown.MarkdownParser
import com.pocketagy.app.ui.components.markdown.MdBlock
import com.pocketagy.app.ui.components.markdown.MdInline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesEmptyAndBlankAsEmptyList() {
        assertEquals(emptyList<MdBlock>(), MarkdownParser.parse(""))
        assertEquals(emptyList<MdBlock>(), MarkdownParser.parse("   \n\n  \t "))
    }

    @Test
    fun parsesHeadingsLevels1Through6() {
        val md = """
            # Heading 1
            ## Heading 2
            ### Heading 3
            #### Heading 4
            ##### Heading 5
            ###### Heading 6
            #NotAHeading
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(7, blocks.size)
        assertEquals(MdBlock.Heading(1, "Heading 1"), blocks[0])
        assertEquals(MdBlock.Heading(2, "Heading 2"), blocks[1])
        assertEquals(MdBlock.Heading(3, "Heading 3"), blocks[2])
        assertEquals(MdBlock.Heading(4, "Heading 4"), blocks[3])
        assertEquals(MdBlock.Heading(5, "Heading 5"), blocks[4])
        assertEquals(MdBlock.Heading(6, "Heading 6"), blocks[5])
        assertEquals(MdBlock.Paragraph("#NotAHeading"), blocks[6])
    }

    @Test
    fun parsesBulletAndOrderedLists() {
        val md = """
            - First bullet
            * Second bullet
            + Third bullet

            3. Third ordered
            4. Fourth ordered
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(2, blocks.size)
        assertEquals(
            MdBlock.BulletList(listOf("First bullet", "Second bullet", "Third bullet")),
            blocks[0],
        )
        assertEquals(
            MdBlock.OrderedList(start = 3, items = listOf("Third ordered", "Fourth ordered")),
            blocks[1],
        )
    }

    @Test
    fun parsesFencedCodeWithLanguageAndUnterminatedFence() {
        val closedMd = """
            ```kotlin
            fun greet() = println("hi")
            ```

            ```
            plain block
            ```
        """.trimIndent()

        val closedBlocks = MarkdownParser.parse(closedMd)
        assertEquals(2, closedBlocks.size)
        assertEquals(
            MdBlock.CodeBlock(language = "kotlin", code = """fun greet() = println("hi")"""),
            closedBlocks[0],
        )
        assertEquals(
            MdBlock.CodeBlock(language = null, code = "plain block"),
            closedBlocks[1],
        )

        val streamingMd = """
            Intro text

            ```typescript
            const x = 1;
            const y = 2;
        """.trimIndent()

        val streamingBlocks = MarkdownParser.parse(streamingMd)
        assertEquals(2, streamingBlocks.size)
        assertEquals(MdBlock.Paragraph("Intro text"), streamingBlocks[0])
        assertEquals(
            MdBlock.CodeBlock(language = "typescript", code = "const x = 1;\nconst y = 2;"),
            streamingBlocks[1],
        )
    }

    @Test
    fun parsesGfmPipeTable() {
        val md = """
            | Name | Role | Status |
            | :--- | :---: | ---: |
            | Bridge | Host | Ready |
            | Android | Client | Phase 2 |
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf("Name", "Role", "Status"), table.header)
        assertEquals(
            listOf(
                listOf("Bridge", "Host", "Ready"),
                listOf("Android", "Client", "Phase 2"),
            ),
            table.rows,
        )
    }

    @Test
    fun parsesQuotesDividersAndParagraphSeparation() {
        val md = """
            First paragraph.

            > Quoted line 1
            > Quoted line 2

            ---

            ***

            Second paragraph.
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(5, blocks.size)
        assertEquals(MdBlock.Paragraph("First paragraph."), blocks[0])
        assertEquals(MdBlock.Quote("Quoted line 1\nQuoted line 2"), blocks[1])
        assertEquals(MdBlock.Divider, blocks[2])
        assertEquals(MdBlock.Divider, blocks[3])
        assertEquals(MdBlock.Paragraph("Second paragraph."), blocks[4])
    }

    @Test
    fun parsesInlineConstructsAndPreservesSnakeCase() {
        val text = "Run **bold**, *italic*, _under_, `code_with_**stars**`, [docs](https://example.com), ~~old~~, and read_file_now."
        val inlines = MarkdownParser.parseInlines(text)

        assertEquals(
            listOf(
                MdInline.Text("Run "),
                MdInline.Bold("bold"),
                MdInline.Text(", "),
                MdInline.Italic("italic"),
                MdInline.Text(", "),
                MdInline.Italic("under"),
                MdInline.Text(", "),
                MdInline.Code("code_with_**stars**"),
                MdInline.Text(", "),
                MdInline.Link("docs", "https://example.com"),
                MdInline.Text(", "),
                MdInline.Strike("old"),
                MdInline.Text(", and read_file_now."),
            ),
            inlines,
        )
    }

    @Test
    fun handlesUnclosedInlineDelimitersGracefully() {
        val inlines = MarkdownParser.parseInlines("Unclosed **bold and `code and [link")
        assertTrue(inlines.size == 1)
        assertEquals(MdInline.Text("Unclosed **bold and `code and [link"), inlines[0])
    }

    @Test
    fun joinsSoftWrappedParagraphLinesAndPreservesNestedBulletsAndImages() {
        val md = """
            Soft wrapped
            paragraph line.

            - Top bullet
              - Nested bullet
                - Deep bullet
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Paragraph("Soft wrapped paragraph line."), blocks[0])
        assertEquals(
            MdBlock.BulletList(
                items = listOf("Top bullet", "Nested bullet", "Deep bullet"),
                indents = listOf(0, 1, 2),
            ),
            blocks[1],
        )

        val inlines = MarkdownParser.parseInlines("See ![Diagram](https://example.com/a.png) and [`ChatScreen.kt`](file:///C:/repo/ChatScreen.kt)")
        assertEquals(
            listOf(
                MdInline.Text("See "),
                MdInline.Link("Diagram", "https://example.com/a.png"),
                MdInline.Text(" and "),
                MdInline.Link("`ChatScreen.kt`", "file:///C:/repo/ChatScreen.kt"),
            ),
            inlines,
        )
    }

    @Test
    fun recoversGracefullyWhenTruncatedMarkerDropsClosingCodeFence() {
        val md = """
            ### 1. Proposed Workspace Structure

            ```text
            Akagi/
            ├── AGENTS.md
            <truncated 5460 bytes>

            ---

            ### 4. Memory Lifecycle

            1. **Always-On Wake-Up:** Immediate context.
               - Distills unconsolidated episodes
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(MdBlock.Heading(3, "1. Proposed Workspace Structure"), blocks[0])
        assertTrue(blocks[1] is MdBlock.CodeBlock)
        assertEquals(MdBlock.Divider, blocks[2])
        assertEquals(MdBlock.Heading(3, "4. Memory Lifecycle"), blocks[3])
        assertEquals(
            MdBlock.OrderedList(start = 1, items = listOf("**Always-On Wake-Up:** Immediate context.")),
            blocks[4],
        )
        assertEquals(
            MdBlock.BulletList(items = listOf("Distills unconsolidated episodes"), indents = listOf(1)),
            blocks[5],
        )
    }
}
