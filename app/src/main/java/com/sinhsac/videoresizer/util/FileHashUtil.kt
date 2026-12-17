package com.sinhsac.videoresizer.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

object FileHashUtil {

    private const val BUFFER_SIZE = 64 * 1024 // 64 KB streaming buffer - safe for multi-GB videos

    /**
     * Computes full SHA-256 hex digest of the content at [uri] using streaming I/O
     * so memory usage stays constant (~64KB) even for multi-gigabyte video files.
     */
    suspend fun sha256(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Không thể đọc dữ liệu file video")

        BufferedInputStream(inputStream, BUFFER_SIZE).use { stream ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val bytesRead = stream.read(buffer)
                if (bytesRead <= 0) break
                digest.update(buffer, 0, bytesRead)
            }
        }

        bytesToHex(digest.digest())
    }

    fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }
}
