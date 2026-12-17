package com.sinhsac.videoresizer.model

import android.net.Uri
import java.util.UUID

enum class QueueStatus {
    PENDING,
    HASHING,
    PROCESSING,
    DONE,
    SKIPPED,
    FAILED,
    CANCELLED
}

data class VideoQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val sourceUri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val sourceBitrateBps: Int = 0,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val rotationDegrees: Int,
    val durationMs: Long,
    val targetWidth: Int,
    val targetHeight: Int,
    val targetVideoBitrateBps: Int = 0,
    val estimatedOutputBytes: Long = 0L,
    val actualOutputBytes: Long? = null,
    val sourceHash: String? = null,
    val status: QueueStatus = QueueStatus.PENDING,
    val progressPercent: Int = 0,
    val outputUri: String? = null,
    val outputFileName: String? = null,
    val statusMessage: String? = null
)
