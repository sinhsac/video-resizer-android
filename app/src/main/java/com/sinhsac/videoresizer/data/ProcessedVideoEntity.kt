package com.sinhsac.videoresizer.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "processed_videos",
    indices = [
        Index(
            value = ["sourceHash", "targetAspectRatioId", "resizeMode"],
            unique = true
        ),
        Index(value = ["processedAt"])
    ]
)
data class ProcessedVideoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sourceHash: String,
    val sourceFileName: String,
    val sourceSizeBytes: Long,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val targetAspectRatioId: String,
    val resizeMode: String,
    val targetWidth: Int,
    val targetHeight: Int,
    val outputFileName: String,
    val outputUri: String,
    val outputSizeBytes: Long = 0L,
    val durationMs: Long,
    val processedAt: Long = System.currentTimeMillis()
)
