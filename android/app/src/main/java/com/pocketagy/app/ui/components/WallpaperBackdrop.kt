package com.pocketagy.app.ui.components

import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.pocketagy.app.R
import com.pocketagy.app.core.media.WallpaperStorage
import com.pocketagy.app.ui.theme.AppearanceConfig
import com.pocketagy.app.ui.theme.WallpaperKind
import com.pocketagy.app.ui.theme.WallpaperPreset
import kotlin.math.roundToInt

@DrawableRes
fun wallpaperPresetDrawableRes(preset: WallpaperPreset): Int = when (preset) {
    WallpaperPreset.AURORA -> R.drawable.img_wallpaper_aurora
    WallpaperPreset.TOPOGRAPHY -> R.drawable.img_wallpaper_topography
    WallpaperPreset.WARM_DUSK -> R.drawable.img_wallpaper_warm_dusk
    WallpaperPreset.ALPINE_MIST -> R.drawable.img_wallpaper_alpine_mist
}

/**
 * Renders the personalized chat/preview wallpaper layer with cross-API blur (hardware RenderEffect
 * on Android 12+, fast box-blur fallback on Android 8-11), brightness adjustment, and an adaptive
 * readability scrim that keeps foreground text crisp in both dark and light themes.
 */
@Composable
fun WallpaperBackdrop(
    appearance: AppearanceConfig,
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.background
    val isDarkTheme = bgColor.luminance() < 0.5f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgColor),
    ) {
        if (!appearance.hasActiveWallpaper) return@Box

        val context = LocalContext.current
        val supportsHardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val blurDp = appearance.wallpaperBlurDp.coerceIn(
            AppearanceConfig.MIN_BLUR_DP,
            AppearanceConfig.MAX_BLUR_DP,
        )
        val fallbackBlurRadius = if (!supportsHardwareBlur) blurDp.roundToInt() else 0

        val brightness = appearance.wallpaperBrightness.coerceIn(
            AppearanceConfig.MIN_BRIGHTNESS,
            AppearanceConfig.MAX_BRIGHTNESS,
        )
        val brightnessFilter = remember(brightness) {
            ColorFilter.colorMatrix(
                ColorMatrix().apply {
                    setToScale(brightness, brightness, brightness, 1f)
                },
            )
        }

        val imageModifier = if (supportsHardwareBlur && blurDp > 0.25f) {
            Modifier
                .fillMaxSize()
                .blur(radius = blurDp.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle)
        } else {
            Modifier.fillMaxSize()
        }

        when (appearance.wallpaperKind) {
            WallpaperKind.NONE -> Unit

            WallpaperKind.PRESET -> {
                val resId = wallpaperPresetDrawableRes(appearance.wallpaperPreset)
                if (supportsHardwareBlur || fallbackBlurRadius <= 0) {
                    Image(
                        painter = painterResource(id = resId),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        colorFilter = brightnessFilter,
                        modifier = imageModifier,
                    )
                } else {
                    val resKey = WallpaperStorage.resourceCacheKey(resId, fallbackBlurRadius)
                    val initialCached = remember(resKey) { WallpaperStorage.getCachedBitmap(resKey) }
                    val blurredBitmap by produceState<Bitmap?>(
                        initialValue = initialCached,
                        key1 = resId,
                        key2 = fallbackBlurRadius,
                    ) {
                        value = WallpaperStorage.loadBlurredResource(
                            context = context,
                            resId = resId,
                            blurRadius = fallbackBlurRadius,
                        )
                    }
                    val imageBitmap = remember(blurredBitmap) { blurredBitmap?.asImageBitmap() }
                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            colorFilter = brightnessFilter,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Image(
                            painter = painterResource(id = resId),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            colorFilter = brightnessFilter,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            WallpaperKind.CUSTOM_PHOTO -> {
                val path = appearance.customWallpaperPath
                if (!path.isNullOrBlank()) {
                    val fileKey = WallpaperStorage.fileCacheKey(path = path, fallbackBlurRadius = fallbackBlurRadius)
                    val initialCached = remember(fileKey) { WallpaperStorage.getCachedBitmap(fileKey) }
                    val bitmap by produceState<Bitmap?>(
                        initialValue = initialCached,
                        key1 = path,
                        key2 = fallbackBlurRadius,
                    ) {
                        value = WallpaperStorage.loadBitmapFromFile(
                            path = path,
                            fallbackBlurRadius = fallbackBlurRadius,
                        )
                    }
                    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            colorFilter = brightnessFilter,
                            modifier = imageModifier,
                        )
                    }
                }
            }
        }

        // Subtle readability gradient scrim tailored to dark vs light theme
        val scrimBrush = remember(isDarkTheme) {
            val topAlpha = if (isDarkTheme) 0.28f else 0.22f
            val midAlpha = if (isDarkTheme) 0.16f else 0.14f
            val bottomAlpha = if (isDarkTheme) 0.34f else 0.28f
            val scrimBase = if (isDarkTheme) Color.Black else Color.White
            Brush.verticalGradient(
                0f to scrimBase.copy(alpha = topAlpha),
                0.45f to scrimBase.copy(alpha = midAlpha),
                1f to scrimBase.copy(alpha = bottomAlpha),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimBrush),
        )
    }
}
