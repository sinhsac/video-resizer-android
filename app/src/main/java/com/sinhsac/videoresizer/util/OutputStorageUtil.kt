package com.sinhsac.videoresizer.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class SavedOutput(
    val uriString: String,
    val displayName: String,
    val locationLabel: String,
    val usedFallback: Boolean = false
)

object OutputStorageUtil {

    private const val TAG = "OutputStorageUtil"
    const val DEFAULT_FOLDER_LABEL = "Movies/VideoResizer"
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
     * Resolves a human-readable label for a SAF tree URI (e.g., "Movies/Resized" or "Download").
     */
    fun resolveTreeFolderLabel(context: Context, treeUri: Uri): String {
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            if (!docId.isNullOrBlank()) {
                val cleaned = docId.substringAfter(':', docId).trim('/')
                if (cleaned.isNotBlank()) return cleaned
            }
        } catch (_: Throwable) {
        }
        return try {
            DocumentFile.fromTreeUri(context, treeUri)?.name?.takeIf { it.isNotBlank() }
                ?: "Thư mục đã chọn"
        } catch (_: Throwable) {
            "Thư mục đã chọn"
        }
    }

    /**
     * Checks whether a persisted custom output folder URI is still accessible and writable.
     */
    fun isTreeWritable(context: Context, treeUriString: String?): Boolean {
        if (treeUriString.isNullOrBlank()) return false
        return try {
            val doc = DocumentFile.fromTreeUri(context, Uri.parse(treeUriString))
            doc != null && doc.exists() && doc.isDirectory && doc.canWrite()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Saves [tempFile] into the user's chosen output folder ([customOutputTreeUri]) if configured
     * and accessible; otherwise saves to default Gallery folder (Movies/VideoResizer).
     */
    suspend fun saveVideo(
        context: Context,
        tempFile: File,
        desiredFileName: String,
        customOutputTreeUri: String?,
        customFolderLabel: String?
    ): SavedOutput = withContext(Dispatchers.IO) {
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            throw IOException("File tạm không tồn tại hoặc bị rỗng")
        }

        val finalName = if (desiredFileName.endsWith(".mp4", ignoreCase = true)) {
            desiredFileName
        } else {
            "$desiredFileName.mp4"
        }

        if (!customOutputTreeUri.isNullOrBlank()) {
            try {
                return@withContext saveToCustomTree(
                    context = context,
                    tempFile = tempFile,
                    fileName = finalName,
                    treeUri = Uri.parse(customOutputTreeUri),
                    folderLabel = customFolderLabel
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Custom output folder write failed; falling back to default Movies/VideoResizer", t)
                val fallback = saveVideoToDefaultGallery(context, tempFile, finalName)
                return@withContext fallback.copy(usedFallback = true)
            }
        }

        saveVideoToDefaultGallery(context, tempFile, finalName)
    }

    private fun saveToCustomTree(
        context: Context,
        tempFile: File,
        fileName: String,
        treeUri: Uri,
        folderLabel: String?
    ): SavedOutput {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Không thể truy cập thư mục đích đã chọn")
        if (!tree.exists() || !tree.isDirectory || !tree.canWrite()) {
            throw IOException("Thư mục đích không còn tồn tại hoặc mất quyền ghi")
        }

        val nameWithoutExt = fileName.removeSuffix(".mp4").removeSuffix(".MP4")
        val created = tree.createFile("video/mp4", nameWithoutExt)
            ?: throw IOException("Không thể tạo file mới trong thư mục đích")

        try {
            context.contentResolver.openOutputStream(created.uri)?.use { out ->
                FileInputStream(tempFile).use { input ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            } ?: throw IOException("Không thể mở luồng ghi vào thư mục đích")

            return SavedOutput(
                uriString = created.uri.toString(),
                displayName = created.name ?: fileName,
                locationLabel = folderLabel?.takeIf { it.isNotBlank() } ?: resolveTreeFolderLabel(context, treeUri),
                usedFallback = false
            )
        } catch (t: Throwable) {
            try {
                created.delete()
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    private fun saveVideoToDefaultGallery(
        context: Context,
        tempFile: File,
        finalName: String
    ): SavedOutput {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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

            return SavedOutput(
                uriString = uri.toString(),
                displayName = fileName,
                locationLabel = DEFAULT_FOLDER_LABEL
            )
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
                displayName = fallbackFile.name,
                locationLabel = DEFAULT_FOLDER_LABEL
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
            displayName = destFile.name,
            locationLabel = DEFAULT_FOLDER_LABEL
        )
    }

    private fun fallbackAppMoviesDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val dir = File(base, OUTPUT_SUBFOLDER)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}
