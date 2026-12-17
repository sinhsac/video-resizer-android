package com.sinhsac.videoresizer.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtil {

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "0:00"
        val totalSec = durationMs / 1000L
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatTimestamp(epochMs: Long): String {
        return try {
            SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))
        } catch (_: Throwable) {
            ""
        }
    }

    fun shortHash(hash: String?): String {
        if (hash.isNullOrBlank()) return ""
        return if (hash.length > 12) hash.substring(0, 12) else hash
    }

    fun formatTargetStorageIdForDisplay(storageId: String): String {
        return when {
            storageId == "swap" -> "Đảo Rộng↔Cao"
            storageId.startsWith("px:") -> "${storageId.removePrefix("px:").replace("x", "×")} px"
            storageId.startsWith("ratio:") -> storageId.removePrefix("ratio:").replace("x", ":")
            else -> storageId
        }
    }

    fun buildOutputFileName(sourceName: String, targetStorageId: String, modeId: String): String {
        val base = sourceName
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "video" }
            .take(60)
        val safeTarget = targetStorageId
            .removePrefix("px:")
            .removePrefix("ratio:")
            .replace(":", "x")
            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val modeTag = modeId.lowercase(Locale.US)
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "${base}_${safeTarget}_${modeTag}_${ts}.mp4"
    }
}
