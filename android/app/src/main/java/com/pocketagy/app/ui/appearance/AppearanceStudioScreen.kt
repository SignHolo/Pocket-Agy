package com.pocketagy.app.ui.appearance

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagy.app.core.media.WallpaperStorage
import com.pocketagy.app.ui.components.markdown.codePaletteFor
import com.pocketagy.app.ui.components.wallpaperPresetDrawableRes
import com.pocketagy.app.ui.theme.AccentPreset
import com.pocketagy.app.ui.theme.AppFontFamily
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.BubbleStyle
import com.pocketagy.app.ui.theme.CodeThemePreset
import com.pocketagy.app.ui.theme.MessageDensity
import com.pocketagy.app.ui.theme.ThemeMode
import com.pocketagy.app.ui.theme.WallpaperKind
import com.pocketagy.app.ui.theme.WallpaperPreset
import com.pocketagy.app.ui.theme.fontFamilyFor
import kotlin.math.roundToInt

private enum class StudioTab(val label: String, val icon: ImageVector) {
    WALLPAPER("Wallpaper", Icons.Rounded.Wallpaper),
    BUBBLES("Bubbles", Icons.Rounded.ChatBubbleOutline),
    TYPOGRAPHY("Type", Icons.Rounded.FormatSize),
    MARKDOWN("Markdown", Icons.Rounded.Code),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceStudioScreen(
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    appearance: AppearanceConfig,
    snackbarMessage: String?,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onUpdateAppearance: ((AppearanceConfig) -> AppearanceConfig) -> Unit,
    onPickCustomWallpaper: () -> Unit,
    onResetAppearance: () -> Unit,
    onSnackbarShown: () -> Unit,
    onBack: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    var activeTab by rememberSaveable { mutableStateOf(StudioTab.WALLPAPER) }
    var showResetConfirm by remember { mutableStateOf(false) }

    // Responsive local draft state so slider drags update Live Preview at 60fps
    var draft by remember(appearance) { mutableStateOf(appearance) }

    LaunchedEffect(snackbarMessage) {
        if (!snackbarMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMessage)
            onSnackbarShown()
        }
    }

    fun commitDraft(updated: AppearanceConfig) {
        val normalized = updated.normalized()
        draft = normalized
        onUpdateAppearance { normalized }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("appearance_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = { Text("Appearance Studio") },
                actions = {
                    IconButton(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier.testTag("appearance_reset_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = "Reset Appearance",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
        ) {
            // Sticky Live Chat Preview Stage
            AppearancePreviewStage(
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                appearance = draft,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )

            // 4-Tab Control Deck Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StudioTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("appearance_tab_${tab.name.lowercase()}")
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                activeTab = tab
                            },
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Tabbed Control Content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (activeTab) {
                    StudioTab.WALLPAPER -> WallpaperControls(
                        draft = draft,
                        onSelectNone = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(draft.copy(wallpaperKind = WallpaperKind.NONE))
                        },
                        onSelectPreset = { preset ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(
                                draft.copy(
                                    wallpaperKind = WallpaperKind.PRESET,
                                    wallpaperPreset = preset,
                                ),
                            )
                        },
                        onPickPhoto = onPickCustomWallpaper,
                        onBlurDraft = { draft = draft.copy(wallpaperBlurDp = it) },
                        onBlurCommit = { commitDraft(draft) },
                        onBrightnessDraft = { draft = draft.copy(wallpaperBrightness = it) },
                        onBrightnessCommit = { commitDraft(draft) },
                    )

                    StudioTab.BUBBLES -> BubbleControls(
                        themeMode = themeMode,
                        dynamicColor = dynamicColor,
                        draft = draft,
                        onThemeModeChange = onThemeModeChange,
                        onDynamicColorChange = onDynamicColorChange,
                        onSelectAccent = { accent ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(draft.copy(accentPreset = accent))
                        },
                        onSelectBubbleStyle = { style ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val autoAssistantBubble = when (style) {
                                BubbleStyle.GLASS, BubbleStyle.ELEVATED -> true
                                BubbleStyle.MINIMAL -> false
                                BubbleStyle.COMPACT -> draft.assistantBubbleEnabled
                            }
                            commitDraft(
                                draft.copy(
                                    bubbleStyle = style,
                                    assistantBubbleEnabled = autoAssistantBubble,
                                ),
                            )
                        },
                        onAssistantBubbleChange = { enabled ->
                            commitDraft(draft.copy(assistantBubbleEnabled = enabled))
                        },
                        onOpacityDraft = { draft = draft.copy(bubbleOpacity = it) },
                        onOpacityCommit = { commitDraft(draft) },
                        onRadiusDraft = { draft = draft.copy(bubbleCornerRadiusDp = it) },
                        onRadiusCommit = { commitDraft(draft) },
                        onSelectDensity = { density ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(draft.copy(messageDensity = density))
                        },
                    )

                    StudioTab.TYPOGRAPHY -> TypographyControls(
                        draft = draft,
                        onSelectFontFamily = { family ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(draft.copy(fontFamily = family))
                        },
                        onFontScaleDraft = { draft = draft.copy(fontScale = it) },
                        onFontScaleCommit = { commitDraft(draft) },
                        onLineHeightDraft = { draft = draft.copy(lineHeightMultiplier = it) },
                        onLineHeightCommit = { commitDraft(draft) },
                    )

                    StudioTab.MARKDOWN -> MarkdownControls(
                        draft = draft,
                        onSelectCodeTheme = { preset ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitDraft(draft.copy(codeTheme = preset))
                        },
                        onShowLineNumbersChange = { enabled ->
                            commitDraft(draft.copy(showCodeLineNumbers = enabled))
                        },
                        onWrapCodeLinesChange = { enabled ->
                            commitDraft(draft.copy(wrapCodeLines = enabled))
                        },
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Reset appearance?") },
            text = {
                Text("This restores default wallpaper, bubble styling, typography, and code theme settings.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetConfirm = false
                        draft = AppearanceConfig.Default
                        onResetAppearance()
                    },
                ) {
                    Text("Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun WallpaperControls(
    draft: AppearanceConfig,
    onSelectNone: () -> Unit,
    onSelectPreset: (WallpaperPreset) -> Unit,
    onPickPhoto: () -> Unit,
    onBlurDraft: (Float) -> Unit,
    onBlurCommit: () -> Unit,
    onBrightnessDraft: (Float) -> Unit,
    onBrightnessCommit: () -> Unit,
) {
    SectionLabel("Background Gallery")

    val customThumb by produceState<Bitmap?>(initialValue = null, key1 = draft.customWallpaperPath) {
        val path = draft.customWallpaperPath
        value = if (!path.isNullOrBlank()) {
            WallpaperStorage.loadBitmapFromFile(path = path, maxDimension = 320)
        } else {
            null
        }
    }

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        // 1. Solid Theme (None)
        item(key = "wp_none") {
            WallpaperTileCard(
                label = "Solid",
                subtitle = "Theme only",
                selected = draft.wallpaperKind == WallpaperKind.NONE,
                onClick = onSelectNone,
                modifier = Modifier.testTag("wallpaper_option_none"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = "No wallpaper",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        // 2. Device Photo Picker
        item(key = "wp_custom") {
            val isCustomSelected = draft.wallpaperKind == WallpaperKind.CUSTOM_PHOTO &&
                !draft.customWallpaperPath.isNullOrBlank()
            WallpaperTileCard(
                label = if (customThumb != null) "My Photo" else "Pick Photo",
                subtitle = if (customThumb != null) "Tap to change" else "From gallery",
                selected = isCustomSelected,
                onClick = onPickPhoto,
                modifier = Modifier.testTag("wallpaper_option_photo_picker"),
            ) {
                val bmp = customThumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Custom wallpaper",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AddPhotoAlternate,
                            contentDescription = "Pick wallpaper photo",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }

        // 3. Curated Built-in Wallpapers
        items(WallpaperPreset.entries, key = { it.id }) { preset ->
            val selected = draft.wallpaperKind == WallpaperKind.PRESET && draft.wallpaperPreset == preset
            WallpaperTileCard(
                label = preset.label,
                subtitle = preset.subtitle,
                selected = selected,
                onClick = { onSelectPreset(preset) },
                modifier = Modifier.testTag("wallpaper_preset_${preset.id}"),
            ) {
                Image(
                    painter = painterResource(id = wallpaperPresetDrawableRes(preset)),
                    contentDescription = preset.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    StudioCard {
        StudioSliderRow(
            title = "Background Blur",
            valueLabel = "${draft.wallpaperBlurDp.roundToInt()}dp",
            value = draft.wallpaperBlurDp,
            valueRange = AppearanceConfig.MIN_BLUR_DP..AppearanceConfig.MAX_BLUR_DP,
            enabled = draft.hasActiveWallpaper,
            onValueChange = onBlurDraft,
            onValueChangeFinished = onBlurCommit,
            testTag = "wallpaper_blur_slider",
        )

        StudioSliderRow(
            title = "Background Brightness",
            valueLabel = "${(draft.wallpaperBrightness * 100f).roundToInt()}%",
            value = draft.wallpaperBrightness,
            valueRange = AppearanceConfig.MIN_BRIGHTNESS..AppearanceConfig.MAX_BRIGHTNESS,
            enabled = draft.hasActiveWallpaper,
            onValueChange = onBrightnessDraft,
            onValueChangeFinished = onBrightnessCommit,
            testTag = "wallpaper_brightness_slider",
        )

        if (!draft.hasActiveWallpaper) {
            Text(
                text = "Pick a curated wallpaper or gallery photo above to adjust blur and brightness.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WallpaperTileCard(
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artwork: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .width(102.dp)
            .height(132.dp)
            .clip(shape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                shape = shape,
            )
            .clickable(onClick = onClick),
    ) {
        artwork()

        // Bottom caption scrim
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.78f),
                    ),
                )
                .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun BubbleControls(
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    draft: AppearanceConfig,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onSelectAccent: (AccentPreset) -> Unit,
    onSelectBubbleStyle: (BubbleStyle) -> Unit,
    onAssistantBubbleChange: (Boolean) -> Unit,
    onOpacityDraft: (Float) -> Unit,
    onOpacityCommit: () -> Unit,
    onRadiusDraft: (Float) -> Unit,
    onRadiusCommit: () -> Unit,
    onSelectDensity: (MessageDensity) -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    SectionLabel("Theme & Accent")
    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                ThemeMode.OBSIDIAN to "Obsidian",
                ThemeMode.OLED to "OLED",
                ThemeMode.LIGHT to "Light",
                ThemeMode.SYSTEM to "System",
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onThemeModeChange(mode) },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            items(AccentPreset.entries, key = { it.name }) { accent ->
                val selected = draft.accentPreset == accent
                val swatchColor = if (isDark) accent.darkPrimary else accent.lightPrimary
                val checkTint = if (isDark) accent.darkOnPrimary else accent.lightOnPrimary
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectAccent(accent) }
                        .padding(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onBackground
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = accent.label,
                                tint = checkTint,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = accent.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        StudioToggleRow(
            title = "Material You Dynamic Color",
            subtitle = "Blend system wallpaper tones (when Accent is Theme)",
            checked = dynamicColor,
            onCheckedChange = onDynamicColorChange,
        )
    }

    SectionLabel("Chat Bubble Style")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BubbleStyle.entries.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { style ->
                    val selected = draft.bubbleStyle == style
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .testTag("bubble_style_${style.name.lowercase()}")
                            .clickable { onSelectBubbleStyle(style) },
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = style.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = style.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    StudioCard {
        StudioToggleRow(
            title = "Assistant Message Card",
            subtitle = "Wrap AI replies in a subtle container over wallpapers",
            checked = draft.assistantBubbleEnabled,
            onCheckedChange = onAssistantBubbleChange,
        )

        StudioSliderRow(
            title = "Bubble Opacity",
            valueLabel = "${(draft.bubbleOpacity * 100f).roundToInt()}%",
            value = draft.bubbleOpacity,
            valueRange = AppearanceConfig.MIN_BUBBLE_OPACITY..AppearanceConfig.MAX_BUBBLE_OPACITY,
            enabled = true,
            onValueChange = onOpacityDraft,
            onValueChangeFinished = onOpacityCommit,
            testTag = "bubble_opacity_slider",
        )

        StudioSliderRow(
            title = "Corner Radius",
            valueLabel = "${draft.bubbleCornerRadiusDp.roundToInt()}dp",
            value = draft.bubbleCornerRadiusDp,
            valueRange = AppearanceConfig.MIN_BUBBLE_RADIUS_DP..AppearanceConfig.MAX_BUBBLE_RADIUS_DP,
            enabled = true,
            onValueChange = onRadiusDraft,
            onValueChangeFinished = onRadiusCommit,
            testTag = "bubble_radius_slider",
        )

        Text(
            text = "Message Density",
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MessageDensity.entries.forEach { density ->
                FilterChip(
                    selected = draft.messageDensity == density,
                    onClick = { onSelectDensity(density) },
                    label = {
                        Text(
                            text = density.label,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TypographyControls(
    draft: AppearanceConfig,
    onSelectFontFamily: (AppFontFamily) -> Unit,
    onFontScaleDraft: (Float) -> Unit,
    onFontScaleCommit: () -> Unit,
    onLineHeightDraft: (Float) -> Unit,
    onLineHeightCommit: () -> Unit,
) {
    SectionLabel("Font Family")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppFontFamily.entries.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { familyChoice ->
                    val selected = draft.fontFamily == familyChoice
                    val realFamily = fontFamilyFor(familyChoice)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .testTag("font_family_${familyChoice.name.lowercase()}")
                            .clickable { onSelectFontFamily(familyChoice) },
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Aa",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = realFamily,
                                ),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = familyChoice.label,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = realFamily,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = familyChoice.sampleTag,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    SectionLabel("Scale & Rhythm")
    StudioCard {
        val bodySp = (15.5f * draft.fontScale * 10f).roundToInt() / 10f
        StudioSliderRow(
            title = "Font Size",
            valueLabel = "${(draft.fontScale * 100f).roundToInt()}% · ${bodySp}sp",
            value = draft.fontScale,
            valueRange = AppearanceConfig.MIN_FONT_SCALE..AppearanceConfig.MAX_FONT_SCALE,
            enabled = true,
            onValueChange = onFontScaleDraft,
            onValueChangeFinished = onFontScaleCommit,
            testTag = "font_size_slider",
        )

        val formattedLine = ((draft.lineHeightMultiplier * 100f).roundToInt() / 100f)
        StudioSliderRow(
            title = "Line Spacing",
            valueLabel = "${formattedLine}x",
            value = draft.lineHeightMultiplier,
            valueRange = AppearanceConfig.MIN_LINE_HEIGHT..AppearanceConfig.MAX_LINE_HEIGHT,
            enabled = true,
            onValueChange = onLineHeightDraft,
            onValueChangeFinished = onLineHeightCommit,
            testTag = "line_spacing_slider",
        )
    }
}

@Composable
private fun MarkdownControls(
    draft: AppearanceConfig,
    onSelectCodeTheme: (CodeThemePreset) -> Unit,
    onShowLineNumbersChange: (Boolean) -> Unit,
    onWrapCodeLinesChange: (Boolean) -> Unit,
) {
    SectionLabel("Code Block Theme")
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(CodeThemePreset.entries, key = { it.name }) { preset ->
            val selected = draft.codeTheme == preset
            val palette = codePaletteFor(preset)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.background,
                border = BorderStroke(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else palette.border,
                ),
                modifier = Modifier
                    .width(122.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .testTag("code_theme_${preset.name.lowercase()}")
                    .clickable { onSelectCodeTheme(preset) },
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(palette.keyword, palette.string, palette.type, palette.number).forEach { dot ->
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(dot),
                            )
                        }
                    }
                    Text(
                        text = preset.label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.baseText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    SectionLabel("Code & Markdown Renderer")
    StudioCard {
        StudioToggleRow(
            title = "Line Numbers Gutter",
            subtitle = "Show tabular line numbers beside fenced code blocks",
            checked = draft.showCodeLineNumbers,
            onCheckedChange = onShowLineNumbersChange,
        )

        StudioToggleRow(
            title = "Soft Wrap Long Code Lines",
            subtitle = "Wrap code inside viewport instead of horizontal scrolling",
            checked = draft.wrapCodeLines,
            onCheckedChange = onWrapCodeLinesChange,
        )

        Text(
            text = "Rich Markdown enabled: GitHub callouts (Note, Tip, Warning), task checklists, column-aligned zebra tables, and multi-token syntax coloring.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 2.dp),
    )
}

@Composable
private fun StudioCard(
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun StudioSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    testTag: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
        )
    }
}

@Composable
private fun StudioToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}
