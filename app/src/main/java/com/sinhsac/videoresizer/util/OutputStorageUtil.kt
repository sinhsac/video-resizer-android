package com.sinhsac.videoresizer.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class SavedOutput(
    val uriString: String,
    val displayName: String
)

object OutputStorageUtil {

    private const val TAG = "OutputStorageUtil"
    private const val OUTPUT_SUBFOLDER = "VideoResizer"
    private const val COPY_BUFFER_SIZE = 64 * 1024
    private const val MIN_REQUIRED_FREE_BYTES = 50L * 1024L * 1024L // 50 MB safety cushion

    fun getTempDir(context: Context): File {
        val dir = File(context.cacheDir, "video_resize_tmp")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun cleanupStaleTempFiles(context: Context) {
        try {
            val dir = File(context.cacheDir, "video_resize_tmp")
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { file ->
                    try {
                        file.delete()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun hasEnoughFreeSpace(context: Context, sourceSizeBytes: Long): Boolean {
        return try {
            val dir = getTempDir(context)
            val stat = StatFs(dir.absolutePath)
            val available = stat.availableBytes
            val needed = maxOf(MIN_REQUIRED_FREE_BYTES, (sourceSizeBytes * 1.5).toLong())
            available >= needed
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * Copies a completed temp MP4 file into the public Gallery (Movies/VideoResizer).
     * Uses MediaStore Scoped Storage on Android 10+ and public Movies (or app Movies fallback) on Android 8-9.
     */
    suspend fun saveVideoToGallery(
        context: Context,
        tempFile: File,
        desiredFileName: String
    ): SavedOutput = withContext(Dispatchers.IO) {
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            throw IOException("File tạm không tồn tại hoặc bị rỗng")
        }

        val finalName = if (desiredFileName.endsWith(".mp4", ignoreCase = true)) {
            desiredFileName
        } else {
            "$desiredFileName.mp4"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, tempFile, finalName)
        } else {
            saveLegacy(context, tempFile, finalName)
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        tempFile: File,
        fileName: String
    ): SavedOutput {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}/$OUTPUT_SUBFOLDER"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Không thể tạo file đầu ra trong Thư viện (MediaStore)")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tempFile).use { input ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            } ?: throw IOException("Không thể mở luồng ghi MediaStore")

            val doneValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)

            return SavedOutput(uriString = uri.toString(), displayName = fileName)
        } catch (t: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context,
        tempFile: File,
        fileName: String
    ): SavedOutput {
        val targetDir = try {
            val publicMovies = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                OUTPUT_SUBFOLDER
            )
            if (publicMovies.exists() || publicMovies.mkdirs()) {
                publicMovies
            } else {
                fallbackAppMoviesDir(context)
            }
        } catch (_: Throwable) {
            fallbackAppMoviesDir(context)
        }

        val destFile = File(targetDir, fileName)
        try {
            FileInputStream(tempFile).use { input ->
                FileOutputStream(destFile).use { out ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Public storage write failed; retrying in app Movies directory", t)
            if (destFile.exists()) destFile.delete()
            val fallbackFile = File(fallbackAppMoviesDir(context), fileName)
            tempFile.copyTo(fallbackFile, overwrite = true)
            MediaScannerConnection.scanFile(
                context,
                arrayOf(fallbackFile.absolutePath),
                arrayOf("video/mp4"),
                null
            )
            return SavedOutput(
                uriString = Uri.fromFile(fallbackFile).toString(),
                displayName = fallbackFile.name
            )
        }

        MediaScannerConnection.scanFile(
            context,
            arrayOf(destFile.absolutePath),
            arrayOf("video/mp4"),
            null
        )

        return SavedOutput(
            uriString = Uri.fromFile(destFile).toString(),
            displayName = destFile.name
        )
    }

    private fun fallbackAppMoviesDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val dir = File(base, OUTPUT_SUBFOLDER)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}
