package com.sinhsac.videoresizer.util

import kotlin.math.min
import kotlin.math.pow

data class OutputSizeEstimate(
    val targetVideoBitrateBps: Int,
    val estimatedBytes: Long
)

object FileSizeEstimator {

    private const val MIN_VIDEO_BITRATE_BPS = 300_000        // 300 kbps
    private const val MAX_VIDEO_BITRATE_BPS = 24_000_000     // 24 Mbps
    private const val DEFAULT_AUDIO_BITRATE_BPS = 128_000.0  // 128 kbps
    private const val MIN_AUDIO_BITRATE_BPS = 64_000.0       // 64 kbps
    private const val CONTAINER_OVERHEAD_FACTOR = 1.02       // ~2% MP4 container overhead
    private const val PIXEL_SCALING_EXPONENT = 0.75          // Perceptual H.264 bitrate scaling

    /**
     * Estimates target H.264 video bitrate and resulting MP4 file size before transcoding.
     * The returned [OutputSizeEstimate.targetVideoBitrateBps] is also requested on Media3's
     * encoder factory so the actual output size stays close to the pre-run estimate.
     */
    fun estimate(
        sourceSizeBytes: Long,
        sourceBitrateBps: Int,
        durationMs: Long,
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): OutputSizeEstimate {
        val srcPixels = maxOf(1L, sourceWidth.toLong() * sourceHeight.toLong())
        val dstPixels = maxOf(1L, targetWidth.toLong() * targetHeight.toLong())
        val pixelScale = (dstPixels.toDouble() / srcPixels.toDouble()).pow(PIXEL_SCALING_EXPONENT)

        val durationSec = durationMs / 1000.0

        val effectiveTotalBps: Double = when {
            sourceBitrateBps > 0 -> sourceBitrateBps.toDouble()
            sourceSizeBytes > 0L && durationSec > 0.1 -> (sourceSizeBytes * 8.0) / durationSec
            else -> {
                // Fallback baseline: ~0.10 bits/pixel at 30fps (~6.2 Mbps for 1080p)
                (srcPixels * 3.0).coerceIn(1_000_000.0, 12_000_000.0)
            }
        }

        val estimatedAudioBps = min(DEFAULT_AUDIO_BITRATE_BPS, effectiveTotalBps * 0.15)
            .coerceAtLeast(min(MIN_AUDIO_BITRATE_BPS, effectiveTotalBps * 0.25))

        val sourceVideoBps = (effectiveTotalBps - estimatedAudioBps)
            .coerceAtLeast(MIN_VIDEO_BITRATE_BPS.toDouble())

        val targetVideoBps = (sourceVideoBps * pixelScale)
            .toLong()
            .coerceIn(MIN_VIDEO_BITRATE_BPS.toLong(), MAX_VIDEO_BITRATE_BPS.toLong())
            .toInt()

        val estimatedBytes: Long = when {
            durationSec > 0.0 -> {
                (((targetVideoBps.toDouble() + estimatedAudioBps) * durationSec) / 8.0 * CONTAINER_OVERHEAD_FACTOR)
                    .toLong()
                    .coerceAtLeast(1024L)
            }
            sourceSizeBytes > 0L -> {
                (sourceSizeBytes * pixelScale).toLong().coerceAtLeast(1024L)
            }
            else -> 0L
        }

        return OutputSizeEstimate(
            targetVideoBitrateBps = targetVideoBps,
            estimatedBytes = estimatedBytes
        )
    }
}
