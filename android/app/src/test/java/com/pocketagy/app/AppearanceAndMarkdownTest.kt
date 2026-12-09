package com.pocketagy.app

import com.pocketagy.app.core.media.WallpaperStorage
import com.pocketagy.app.ui.components.markdown.CalloutKind
import com.pocketagy.app.ui.components.markdown.MarkdownParser
import com.pocketagy.app.ui.components.markdown.MdBlock
import com.pocketagy.app.ui.components.markdown.TableAlignment
import com.pocketagy.app.ui.components.markdown.TaskItem
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.WallpaperKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceAndMarkdownTest {

    @Test
    fun parsesGitHubStyleCalloutsSeparatelyFromRegularQuotes() {
        val md = """
            > [!TIP]
            > Keep blur subtle for sharper typography.

            > [!WARNING] Heads up
            > High brightness can lower contrast.

            > Plain editorial quote
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(3, blocks.size)
        assertEquals(
            MdBlock.Callout(
                kind = CalloutKind.TIP,
                title = null,
                body = "Keep blur subtle for sharper typography.",
            ),
            blocks[0],
        )
        assertEquals(
            MdBlock.Callout(
                kind = CalloutKind.WARNING,
                title = "Heads up",
                body = "High brightness can lower contrast.",
            ),
            blocks[1],
        )
        assertEquals(MdBlock.Quote("Plain editorial quote"), blocks[2])
    }

    @Test
    fun parsesTaskChecklistsSeparatelyFromRegularBullets() {
        val md = """
            - [x] Ship wallpaper blur
            - [ ] Add custom fonts
            - [X] Polish syntax colors

            - Regular bullet
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(2, blocks.size)
        assertEquals(
            MdBlock.TaskList(
                listOf(
                    TaskItem(checked = true, text = "Ship wallpaper blur"),
                    TaskItem(checked = false, text = "Add custom fonts"),
                    TaskItem(checked = true, text = "Polish syntax colors"),
                ),
            ),
            blocks[0],
        )
        assertEquals(MdBlock.BulletList(listOf("Regular bullet")), blocks[1])
    }

    @Test
    fun parsesTableColumnAlignmentsFromSeparatorRow() {
        val md = """
            | Left | Center | Right |
            | :--- | :---: | ---: |
            | A | B | C |
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(
            listOf(TableAlignment.START, TableAlignment.CENTER, TableAlignment.END),
            table.alignments,
        )
    }

    @Test
    fun normalizesAppearanceConfigBoundsAndWallpaperPresence() {
        val outOfRange = AppearanceConfig(
            wallpaperKind = WallpaperKind.CUSTOM_PHOTO,
            customWallpaperPath = null,
            wallpaperBlurDp = 999f,
            wallpaperBrightness = -2f,
            bubbleOpacity = 0.05f,
            bubbleCornerRadiusDp = 80f,
            fontScale = 3.5f,
            lineHeightMultiplier = 0.2f,
        ).normalized()

        assertFalse(outOfRange.hasActiveWallpaper)
        assertEquals(AppearanceConfig.MAX_BLUR_DP, outOfRange.wallpaperBlurDp, 0.001f)
        assertEquals(AppearanceConfig.MIN_BRIGHTNESS, outOfRange.wallpaperBrightness, 0.001f)
        assertEquals(AppearanceConfig.MIN_BUBBLE_OPACITY, outOfRange.bubbleOpacity, 0.001f)
        assertEquals(AppearanceConfig.MAX_BUBBLE_RADIUS_DP, outOfRange.bubbleCornerRadiusDp, 0.001f)
        assertEquals(AppearanceConfig.MAX_FONT_SCALE, outOfRange.fontScale, 0.001f)
        assertEquals(AppearanceConfig.MIN_LINE_HEIGHT, outOfRange.lineHeightMultiplier, 0.001f)

        val presetActive = outOfRange.copy(wallpaperKind = WallpaperKind.PRESET)
        assertTrue(presetActive.hasActiveWallpaper)
    }

    @Test
    fun calculatesDownsamplingPowerOfTwoSafely() {
        assertEquals(1, WallpaperStorage.calculateInSampleSize(1080, 1920, 1920))
        assertEquals(2, WallpaperStorage.calculateInSampleSize(4000, 3000, 1920))
        assertEquals(4, WallpaperStorage.calculateInSampleSize(8000, 6000, 1920))
    }
}
