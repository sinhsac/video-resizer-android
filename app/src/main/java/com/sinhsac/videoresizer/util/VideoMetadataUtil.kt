package com.sinhsac.videoresizer.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class VideoMeta(
    val fileName: String,
    val sizeBytes: Long,
    val bitrateBps: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val rotationDegrees: Int,
    val durationMs: Long,
    val isValidVideo: Boolean
)

object VideoMetadataUtil {

    private const val TAG = "VideoMetadataUtil"

    suspend fun extractMetadata(context: Context, uri: Uri): VideoMeta = withContext(Dispatchers.IO) {
        var fileName = "video_${System.currentTimeMillis()}.mp4"
        var sizeBytes = 0L

        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        val queried = cursor.getString(nameIdx)
                        if (!queried.isNullOrBlank()) fileName = queried
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed querying OpenableColumns for $uri", t)
        }

        var rawW = 0
        var rawH = 0
        var rotation = 0
        var durationMs = 0L
        var bitrateBps = 0
        var hasVideo = false

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull() ?: 0
            val hasVideoTrack = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            hasVideo = (rawW > 0 && rawH > 0) || hasVideoTrack.equals("yes", ignoreCase = true)
        } catch (t: Throwable) {
            Log.w(TAG, "MediaMetadataRetriever failed for $uri", t)
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }

        val display = DimensionCalculator.applyRotation(rawW, rawH, rotation)

        VideoMeta(
            fileName = fileName,
            sizeBytes = sizeBytes,
            bitrateBps = bitrateBps,
            displayWidth = display.width,
            displayHeight = display.height,
            rotationDegrees = rotation,
            durationMs = durationMs,
            isValidVideo = hasVideo && display.width > 0 && display.height > 0
        )
    }

    /**
     * Checks whether a previously created output URI (content:// or file://) still exists and is readable.
     */
    suspend fun uriExists(context: Context, uriString: String?): Boolean = withContext(Dispatchers.IO) {
        if (uriString.isNullOrBlank()) return@withContext false
        try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                val path = uri.path ?: return@withContext false
                val file = File(path)
                return@withContext file.exists() && file.length() > 0L
            }
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length != 0L
            } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Reads exact byte size of an existing output URI (content:// or file://), or 0 if unavailable.
     */
    suspend fun getUriFileSize(context: Context, uriString: String?): Long = withContext(Dispatchers.IO) {
        if (uriString.isNullOrBlank()) return@withContext 0L
        try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                val path = uri.path ?: return@withContext 0L
                return@withContext File(path).length().coerceAtLeast(0L)
            }
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        val size = cursor.getLong(idx)
                        if (size > 0L) return@withContext size
                    }
                }
            }
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length.coerceAtLeast(0L)
            } ?: 0L
        } catch (_: Throwable) {
            0L
        }
    }
}
