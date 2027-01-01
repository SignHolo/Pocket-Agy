package com.pocketagy.app.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Safely imports a user-selected Photo Picker wallpaper into app-private storage,
 * downsampling to avoid OOM on high-megapixel photos and removing stale files.
 */
object WallpaperStorage {

    private const val WALLPAPER_DIR = "wallpapers"
    private const val MAX_DIMENSION_PX = 1920
    private const val JPEG_QUALITY = 90
    private const val CACHE_MAX_KB = 16 * 1024

    private val bitmapCache = object : LruCache<String, Bitmap>(CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            max(1, value.byteCount / 1024)
    }

    fun fileCacheKey(path: String, maxDimension: Int = MAX_DIMENSION_PX, fallbackBlurRadius: Int = 0): String =
        "file:$path|$maxDimension|$fallbackBlurRadius"

    fun resourceCacheKey(resId: Int, blurRadius: Int): String =
        "res:$resId|$blurRadius"

    fun getCachedBitmap(key: String): Bitmap? =
        bitmapCache.get(key)?.takeIf { !it.isRecycled }

    fun clearCache() {
        bitmapCache.evictAll()
    }

    suspend fun importFromUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val decoded = decodeScaledBitmap(context, uri)
                ?: error("Failed to decode selected wallpaper image.")

            val dir = File(context.filesDir, WALLPAPER_DIR).apply { mkdirs() }
            dir.listFiles()?.forEach { oldFile ->
                runCatching { oldFile.delete() }
            }
            clearCache()

            val outputFile = File(dir, "custom_wallpaper_${System.currentTimeMillis()}.jpg")
            try {
                FileOutputStream(outputFile).use { fos ->
                    if (!decoded.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)) {
                        error("Failed to save wallpaper image.")
                    }
                }
            } finally {
                decoded.recycle()
            }
            outputFile.absolutePath
        }
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver

        // Prefer ImageDecoder on Android 9+ (single-pass stream, automatic EXIF rotation, HEIC/AVIF/WebP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decodedViaImageDecoder = runCatching {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width
                    val srcH = info.size.height
                    val longest = max(srcW, srcH)
                    if (longest > MAX_DIMENSION_PX && srcW > 0 && srcH > 0) {
                        val scale = MAX_DIMENSION_PX.toFloat() / longest.toFloat()
                        val targetW = max(1, (srcW * scale).roundToInt())
                        val targetH = max(1, (srcH * scale).roundToInt())
                        decoder.setTargetSize(targetW, targetH)
                    }
                }
            }.getOrNull()
            if (decodedViaImageDecoder != null) {
                return decodedViaImageDecoder
            }
        }

        // Fallback for API 26-27 (or providers where ImageDecoder fails)
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        val boundsRead = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
            true
        } ?: false
        if (!boundsRead) {
            error("Unable to open selected image.")
        }

        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
            error("Selected file is not a supported image.")
        }

        val sampleSize = calculateInSampleSize(
            width = boundsOptions.outWidth,
            height = boundsOptions.outHeight,
            maxDimension = MAX_DIMENSION_PX,
        )

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        return resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        }
    }

    suspend fun loadBitmapFromFile(
        path: String,
        maxDimension: Int = MAX_DIMENSION_PX,
        fallbackBlurRadius: Int = 0,
    ): Bitmap? {
        val key = fileCacheKey(path, maxDimension, fallbackBlurRadius)
        getCachedBitmap(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (!file.exists()) return@runCatching null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

                val opts = BitmapFactory.Options().apply {
                    inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bitmap = BitmapFactory.decodeFile(path, opts) ?: return@runCatching null
                val result = if (fallbackBlurRadius > 0) {
                    val blurred = fastBoxBlur(bitmap, fallbackBlurRadius)
                    if (blurred !== bitmap) bitmap.recycle()
                    blurred
                } else {
                    bitmap
                }
                bitmapCache.put(key, result)
                result
            }.getOrNull()
        }
    }

    suspend fun loadScaledResource(
        context: Context,
        resId: Int,
        maxDimension: Int = MAX_DIMENSION_PX,
    ): Bitmap? {
        val key = "res_scaled:$resId|$maxDimension"
        getCachedBitmap(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(context.resources, resId, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val bitmap = BitmapFactory.decodeResource(context.resources, resId, opts)
                    ?: return@runCatching null
                bitmapCache.put(key, bitmap)
                bitmap
            }.getOrNull()
        }
    }

    suspend fun loadBlurredResource(
        context: Context,
        resId: Int,
        blurRadius: Int,
    ): Bitmap? {
        val key = resourceCacheKey(resId, blurRadius)
        getCachedBitmap(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(context.resources, resId, bounds)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, 480)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bitmap = BitmapFactory.decodeResource(context.resources, resId, opts)
                    ?: return@runCatching null
                val result = if (blurRadius > 0) {
                    val blurred = fastBoxBlur(bitmap, blurRadius)
                    if (blurred !== bitmap) bitmap.recycle()
                    blurred
                } else {
                    bitmap
                }
                bitmapCache.put(key, result)
                result
            }.getOrNull()
        }
    }

    fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var inSampleSize = 1
        var currentMax = max(width, height)
        while (currentMax / 2 >= maxDimension) {
            inSampleSize *= 2
            currentMax /= 2
        }
        return inSampleSize
    }

    /**
     * Lightweight two-pass downscaled box blur fallback for Android 8-11 (API 26-30)
     * where RenderEffect hardware Modifier.blur is unavailable.
     */
    fun fastBoxBlur(source: Bitmap, radiusInput: Int): Bitmap {
        val radius = radiusInput.coerceIn(1, 24)
        val scale = if (max(source.width, source.height) > 360) 0.35f else 0.6f
        val w = max(8, (source.width * scale).toInt())
        val h = max(8, (source.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)

        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        val r = max(1, (radius * scale).toInt())
        val window = r * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            val rowOffset = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (dx in -r..r) {
                val px = pixels[rowOffset + dx.coerceIn(0, w - 1)]
                sumR += (px shr 16) and 0xFF
                sumG += (px shr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (x in 0 until w) {
                temp[rowOffset + x] = (0xFF shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)

                val removePx = pixels[rowOffset + (x - r).coerceIn(0, w - 1)]
                val addPx = pixels[rowOffset + (x + r + 1).coerceIn(0, w - 1)]
                sumR += ((addPx shr 16) and 0xFF) - ((removePx shr 16) and 0xFF)
                sumG += ((addPx shr 8) and 0xFF) - ((removePx shr 8) and 0xFF)
                sumB += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (dy in -r..r) {
                val px = temp[dy.coerceIn(0, h - 1) * w + x]
                sumR += (px shr 16) and 0xFF
                sumG += (px shr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)

                val removePx = temp[(y - r).coerceIn(0, h - 1) * w + x]
                val addPx = temp[min(h - 1, y + r + 1) * w + x]
                sumR += ((addPx shr 16) and 0xFF) - ((removePx shr 16) and 0xFF)
                sumG += ((addPx shr 8) and 0xFF) - ((removePx shr 8) and 0xFF)
                sumB += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== source) scaled.recycle()
        return out
    }
}
