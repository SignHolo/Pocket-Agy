package com.pocketagy.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

enum class ThemeMode {
    OBSIDIAN,
    OLED,
    LIGHT,
    SYSTEM,
}

private val ObsidianColorScheme = darkColorScheme(
    primary = ObsidianAccent,
    onPrimary = ObsidianOnAccent,
    secondary = AcpBadgeAccent,
    background = ObsidianCanvas,
    onBackground = ObsidianTextPrimary,
    surface = ObsidianSurface,
    onSurface = ObsidianTextPrimary,
    surfaceVariant = ObsidianSurfaceElevated,
    onSurfaceVariant = ObsidianTextSecondary,
    outline = ObsidianHairline,
    outlineVariant = ObsidianHairline,
    error = StatusError,
)

private val OledColorScheme = darkColorScheme(
    primary = OledAccent,
    onPrimary = ObsidianOnAccent,
    secondary = AcpBadgeAccent,
    background = OledCanvas,
    onBackground = OledTextPrimary,
    surface = OledSurface,
    onSurface = OledTextPrimary,
    surfaceVariant = OledSurfaceElevated,
    onSurfaceVariant = OledTextSecondary,
    outline = OledHairline,
    outlineVariant = OledHairline,
    error = StatusError,
)

private val LightColorScheme = lightColorScheme(
    primary = LightAccent,
    onPrimary = LightOnAccent,
    secondary = AcpBadgeAccent,
    background = LightCanvas,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = LightTextSecondary,
    outline = LightHairline,
    outlineVariant = LightHairline,
    error = StatusError,
)

@Composable
fun PocketAgyTheme(
    themeMode: ThemeMode = ThemeMode.OBSIDIAN,
    dynamicColor: Boolean = false,
    appearance: AppearanceConfig = AppearanceConfig.Default,
    content: @Composable () -> Unit,
) {
    val normalizedAppearance = remember(appearance) { appearance.normalized() }
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.OBSIDIAN, ThemeMode.OLED -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }

    val baseScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        themeMode == ThemeMode.OLED -> OledColorScheme
        themeMode == ThemeMode.LIGHT -> LightColorScheme
        themeMode == ThemeMode.SYSTEM && !systemDark -> LightColorScheme
        else -> ObsidianColorScheme
    }

    val colorScheme = remember(baseScheme, normalizedAppearance.accentPreset, useDark) {
        val accent = normalizedAppearance.accentPreset
        if (accent == AccentPreset.DEFAULT) {
            baseScheme
        } else {
            baseScheme.copy(
                primary = if (useDark) accent.darkPrimary else accent.lightPrimary,
                onPrimary = if (useDark) accent.darkOnPrimary else accent.lightOnPrimary,
            )
        }
    }

    val typography = remember(
        normalizedAppearance.fontFamily,
        normalizedAppearance.fontScale,
        normalizedAppearance.lineHeightMultiplier,
    ) {
        buildPocketAgyTypography(normalizedAppearance)
    }

    CompositionLocalProvider(LocalAppearanceConfig provides normalizedAppearance) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
