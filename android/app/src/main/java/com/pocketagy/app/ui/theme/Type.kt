package com.pocketagy.app.ui.theme

import androidx.annotation.FontRes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.pocketagy.app.R

@OptIn(ExperimentalTextApi::class)
private fun variableFontFamily(@FontRes resId: Int): FontFamily = FontFamily(
    Font(
        resId = resId,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Normal.weight)),
    ),
    Font(
        resId = resId,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Medium.weight)),
    ),
    Font(
        resId = resId,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.SemiBold.weight)),
    ),
    Font(
        resId = resId,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Bold.weight)),
    ),
)

val PlusJakartaSansFamily: FontFamily = variableFontFamily(R.font.plus_jakarta_sans)

val NewsreaderSerifFamily: FontFamily = variableFontFamily(R.font.newsreader)

val JetBrainsMonoFamily: FontFamily = variableFontFamily(R.font.jetbrains_mono)

fun fontFamilyFor(choice: AppFontFamily): FontFamily = when (choice) {
    AppFontFamily.SYSTEM -> FontFamily.SansSerif
    AppFontFamily.PLUS_JAKARTA_SANS -> PlusJakartaSansFamily
    AppFontFamily.NEWSREADER_SERIF -> NewsreaderSerifFamily
    AppFontFamily.JETBRAINS_MONO -> JetBrainsMonoFamily
}

fun buildPocketAgyTypography(appearance: AppearanceConfig): Typography {
    val family = fontFamilyFor(appearance.fontFamily)
    val scale = appearance.fontScale.coerceIn(AppearanceConfig.MIN_FONT_SCALE, AppearanceConfig.MAX_FONT_SCALE)
    val chromeScale = (1f + (scale - 1f) * 0.45f).coerceIn(0.92f, 1.15f)
    val lineMult = appearance.lineHeightMultiplier.coerceIn(
        AppearanceConfig.MIN_LINE_HEIGHT,
        AppearanceConfig.MAX_LINE_HEIGHT,
    )

    val headlineSize = 21f * scale
    val titleMediumSize = 15.5f * chromeScale
    val titleSmallSize = 13.8f * chromeScale
    val bodyLargeSize = 14.8f * scale
    val bodyMediumSize = 13.8f * scale
    val bodySmallSize = 12.2f * scale
    val labelMediumSize = 12f * chromeScale
    val labelSmallSize = 11f * chromeScale

    return Typography(
        headlineSmall = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.SemiBold,
            fontSize = headlineSize.sp,
            lineHeight = (headlineSize * (lineMult * 0.88f).coerceAtLeast(1.2f)).sp,
            letterSpacing = (-0.2).sp,
        ),
        titleMedium = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.SemiBold,
            fontSize = titleMediumSize.sp,
            lineHeight = (titleMediumSize * 1.35f).sp,
        ),
        titleSmall = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Medium,
            fontSize = titleSmallSize.sp,
            lineHeight = (titleSmallSize * 1.4f).sp,
        ),
        bodyLarge = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Normal,
            fontSize = bodyLargeSize.sp,
            lineHeight = (bodyLargeSize * lineMult).sp,
        ),
        bodyMedium = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Normal,
            fontSize = bodyMediumSize.sp,
            lineHeight = (bodyMediumSize * lineMult).sp,
        ),
        bodySmall = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Normal,
            fontSize = bodySmallSize.sp,
            lineHeight = (bodySmallSize * (lineMult * 0.96f)).sp,
        ),
        labelMedium = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Medium,
            fontSize = labelMediumSize.sp,
            lineHeight = (labelMediumSize * 1.35f).sp,
            letterSpacing = 0.2.sp,
        ),
        labelSmall = TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.Medium,
            fontSize = labelSmallSize.sp,
            lineHeight = (labelSmallSize * 1.3f).sp,
            letterSpacing = 0.3.sp,
        ),
    )
}

fun codeTextStyleFor(appearance: AppearanceConfig): TextStyle {
    val scale = appearance.fontScale.coerceIn(AppearanceConfig.MIN_FONT_SCALE, AppearanceConfig.MAX_FONT_SCALE)
    val lineMult = appearance.lineHeightMultiplier.coerceIn(
        AppearanceConfig.MIN_LINE_HEIGHT,
        AppearanceConfig.MAX_LINE_HEIGHT,
    )
    val size = 12.8f * scale
    return TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = size.sp,
        lineHeight = (size * (lineMult * 1.04f)).sp,
    )
}

val PocketAgyTypography: Typography = buildPocketAgyTypography(AppearanceConfig.Default)

val CodeTextStyle: TextStyle = codeTextStyleFor(AppearanceConfig.Default)
