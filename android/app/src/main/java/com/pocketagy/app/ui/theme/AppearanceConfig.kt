package com.pocketagy.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class WallpaperKind {
    NONE,
    PRESET,
    CUSTOM_PHOTO,
}

enum class WallpaperPreset(
    val id: String,
    val label: String,
    val subtitle: String,
    val isLightOptimized: Boolean,
) {
    AURORA(
        id = "aurora",
        label = "Obsidian Aurora",
        subtitle = "Deep indigo mist",
        isLightOptimized = false,
    ),
    TOPOGRAPHY(
        id = "topography",
        label = "Topography",
        subtitle = "Architectural slate",
        isLightOptimized = false,
    ),
    WARM_DUSK(
        id = "warm_dusk",
        label = "Warm Dusk",
        subtitle = "Amber twilight",
        isLightOptimized = false,
    ),
    ALPINE_MIST(
        id = "alpine_mist",
        label = "Alpine Mist",
        subtitle = "Soft Nordic light",
        isLightOptimized = true,
    ),
    ;

    companion object {
        fun fromId(raw: String?): WallpaperPreset =
            entries.firstOrNull { it.id == raw || it.name == raw } ?: AURORA
    }
}

enum class AccentPreset(
    val label: String,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val lightPrimary: Color,
    val lightOnPrimary: Color,
) {
    DEFAULT(
        label = "Theme",
        darkPrimary = ObsidianAccent,
        darkOnPrimary = ObsidianOnAccent,
        lightPrimary = LightAccent,
        lightOnPrimary = LightOnAccent,
    ),
    COBALT(
        label = "Cobalt",
        darkPrimary = Color(0xFF7C9BFF),
        darkOnPrimary = Color(0xFF0B1226),
        lightPrimary = Color(0xFF3B5BDB),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    EMERALD(
        label = "Emerald",
        darkPrimary = Color(0xFF34D399),
        darkOnPrimary = Color(0xFF04261B),
        lightPrimary = Color(0xFF059669),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    AMETHYST(
        label = "Amethyst",
        darkPrimary = Color(0xFFA78BFA),
        darkOnPrimary = Color(0xFF1A0F33),
        lightPrimary = Color(0xFF7C3AED),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    AMBER(
        label = "Amber",
        darkPrimary = Color(0xFFFBBF24),
        darkOnPrimary = Color(0xFF261800),
        lightPrimary = Color(0xFFD97706),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    ROSE(
        label = "Rose",
        darkPrimary = Color(0xFFFB7185),
        darkOnPrimary = Color(0xFF2B0710),
        lightPrimary = Color(0xFFE11D48),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    CYAN(
        label = "Cyan",
        darkPrimary = Color(0xFF38BDF8),
        darkOnPrimary = Color(0xFF041D29),
        lightPrimary = Color(0xFF0284C7),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
    SLATE(
        label = "Mono",
        darkPrimary = Color(0xFFE2E8F0),
        darkOnPrimary = Color(0xFF0F172A),
        lightPrimary = Color(0xFF334155),
        lightOnPrimary = Color(0xFFFFFFFF),
    ),
}

enum class BubbleStyle(
    val label: String,
    val description: String,
) {
    MINIMAL("Editorial", "Clean prose with subtle user pill"),
    GLASS("Frosted Glass", "Translucent cards & crisp hairline"),
    ELEVATED("Elevated", "Tactile contrast-rich cards"),
    COMPACT("Compact", "Tighter layout for dense code"),
}

enum class MessageDensity(
    val label: String,
    val stepSpacingDp: Float,
    val bubblePaddingH: Float,
    val bubblePaddingV: Float,
) {
    COMPACT("Compact", 10f, 12f, 8f),
    COMFORTABLE("Comfortable", 16f, 16f, 11f),
    RELAXED("Relaxed", 22f, 18f, 14f),
}

enum class AppFontFamily(
    val label: String,
    val sampleTag: String,
) {
    SYSTEM("System", "Android Default"),
    PLUS_JAKARTA_SANS("Jakarta Sans", "Geometric UI"),
    NEWSREADER_SERIF("Newsreader", "Editorial Serif"),
    JETBRAINS_MONO("JetBrains Mono", "Developer Mono"),
}

enum class CodeThemePreset(
    val label: String,
) {
    ADAPTIVE("Adaptive"),
    TOKYO_NIGHT("Tokyo Night"),
    CATPPUCCIN("Catppuccin"),
    DRACULA("Dracula"),
    GITHUB_LIGHT("GitHub Light"),
}

@Immutable
data class AppearanceConfig(
    val wallpaperKind: WallpaperKind = WallpaperKind.NONE,
    val wallpaperPreset: WallpaperPreset = WallpaperPreset.AURORA,
    val customWallpaperPath: String? = null,
    val wallpaperBlurDp: Float = 6f,
    val wallpaperBrightness: Float = 0.78f,
    val accentPreset: AccentPreset = AccentPreset.DEFAULT,
    val bubbleStyle: BubbleStyle = BubbleStyle.MINIMAL,
    val bubbleOpacity: Float = 0.88f,
    val bubbleCornerRadiusDp: Float = 18f,
    val assistantBubbleEnabled: Boolean = false,
    val messageDensity: MessageDensity = MessageDensity.COMFORTABLE,
    val fontFamily: AppFontFamily = AppFontFamily.PLUS_JAKARTA_SANS,
    val fontScale: Float = 1.0f,
    val lineHeightMultiplier: Float = 1.45f,
    val codeTheme: CodeThemePreset = CodeThemePreset.ADAPTIVE,
    val showCodeLineNumbers: Boolean = true,
    val wrapCodeLines: Boolean = false,
) {
    val hasActiveWallpaper: Boolean
        get() = when (wallpaperKind) {
            WallpaperKind.NONE -> false
            WallpaperKind.PRESET -> true
            WallpaperKind.CUSTOM_PHOTO -> !customWallpaperPath.isNullOrBlank()
        }

    fun normalized(): AppearanceConfig = copy(
        wallpaperBlurDp = wallpaperBlurDp.coerceIn(MIN_BLUR_DP, MAX_BLUR_DP),
        wallpaperBrightness = wallpaperBrightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS),
        bubbleOpacity = bubbleOpacity.coerceIn(MIN_BUBBLE_OPACITY, MAX_BUBBLE_OPACITY),
        bubbleCornerRadiusDp = bubbleCornerRadiusDp.coerceIn(MIN_BUBBLE_RADIUS_DP, MAX_BUBBLE_RADIUS_DP),
        fontScale = fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE),
        lineHeightMultiplier = lineHeightMultiplier.coerceIn(MIN_LINE_HEIGHT, MAX_LINE_HEIGHT),
    )

    companion object {
        const val MIN_BLUR_DP = 0f
        const val MAX_BLUR_DP = 28f
        const val MIN_BRIGHTNESS = 0.30f
        const val MAX_BRIGHTNESS = 1.15f
        const val MIN_BUBBLE_OPACITY = 0.45f
        const val MAX_BUBBLE_OPACITY = 1.0f
        const val MIN_BUBBLE_RADIUS_DP = 6f
        const val MAX_BUBBLE_RADIUS_DP = 26f
        const val MIN_FONT_SCALE = 0.85f
        const val MAX_FONT_SCALE = 1.35f
        const val MIN_LINE_HEIGHT = 1.15f
        const val MAX_LINE_HEIGHT = 1.75f

        val Default = AppearanceConfig()
    }
}

val LocalAppearanceConfig = staticCompositionLocalOf { AppearanceConfig.Default }
