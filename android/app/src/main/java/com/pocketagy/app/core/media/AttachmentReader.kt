package com.pocketagy.app.core.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

data class InspectedAttachment(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
)

data class ReadAttachment(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReadAttachment) return false
        return fileName == other.fileName &&
            mimeType == other.mimeType &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

object AttachmentReader {
    const val MAX_UPLOAD_BYTES: Long = 25L * 1024L * 1024L

    fun validateSize(sizeBytes: Long): Result<Unit> {
        if (sizeBytes < 0L) {
            return Result.failure(IllegalArgumentException("Invalid attachment size."))
        }
        if (sizeBytes > MAX_UPLOAD_BYTES) {
            val maxMb = MAX_UPLOAD_BYTES / (1024L * 1024L)
            return Result.failure(
                IllegalArgumentException("Attachment exceeds maximum size of $maxMb MB."),
            )
        }
        return Result.success(Unit)
    }

    fun inferFallbackFileName(mimeType: String, nowMs: Long): String {
        val ext = when (mimeType.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/pdf" -> "pdf"
            "text/plain" -> "txt"
            "text/markdown" -> "md"
            "application/json" -> "json"
            else -> "bin"
        }
        return "attachment_$nowMs.$ext"
    }

    /**
     * Reads only URI metadata (name, mime, reported size) without loading file contents
     * into heap memory, enabling zero-copy streaming uploads via ContentResolver.
     */
    suspend fun inspectUri(
        context: Context,
        uri: Uri,
    ): Result<InspectedAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: "application/octet-stream"

            var displayName: String? = null
            var reportedSize = -1L

            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        displayName = cursor.getString(nameIndex)
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        reportedSize = cursor.getLong(sizeIndex)
                    }
                }
            }

            if (reportedSize > 0L) {
                validateSize(reportedSize).getOrThrow()
            }

            val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: inferFallbackFileName(mimeType, System.currentTimeMillis())

            InspectedAttachment(
                fileName = resolvedName,
                mimeType = mimeType,
                sizeBytes = reportedSize.coerceAtLeast(0L),
            )
        }
    }

    suspend fun readFromUri(
        context: Context,
        uri: Uri,
    ): Result<ReadAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: "application/octet-stream"

            var displayName: String? = null
            var reportedSize = -1L

            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        displayName = cursor.getString(nameIndex)
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        reportedSize = cursor.getLong(sizeIndex)
                    }
                }
            }

            if (reportedSize > 0L) {
                validateSize(reportedSize).getOrThrow()
            }

            val bytes = resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    validateSize(total).getOrThrow()
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: throw IOException("Unable to open selected file.")

            val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: inferFallbackFileName(mimeType, System.currentTimeMillis())

            ReadAttachment(
                fileName = resolvedName,
                mimeType = mimeType,
                bytes = bytes,
            )
        }
    }
}
