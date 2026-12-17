package com.sinhsac.videoresizer.util

import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import kotlin.math.min
import kotlin.math.roundToInt

data class VideoSize(
    val width: Int,
    val height: Int
)

object DimensionCalculator {

    const val DEFAULT_MAX_WIDTH = 3840
    const val DEFAULT_MAX_HEIGHT = 2160
    const val MIN_DIMENSION = 16

    /**
     * Converts raw encoded video width/height to displayed width/height
     * after accounting for rotation metadata (90 or 270 degrees swaps axes).
     */
    fun applyRotation(rawWidth: Int, rawHeight: Int, rotationDegrees: Int): VideoSize {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        return if (normalized == 90 || normalized == 270) {
            VideoSize(rawHeight, rawWidth)
        } else {
            VideoSize(rawWidth, rawHeight)
        }
    }

    /**
     * Computes target (width, height) that maximizes preserved resolution for the chosen
     * destination aspect ratio and resize mode, while staying strictly within hardware encoder
     * bounds and even-pixel alignment required by H.264/HEVC codecs.
     */
    fun calculateMaxDimensions(
        displayWidth: Int,
        displayHeight: Int,
        preset: AspectRatioPreset,
        mode: ResizeMode,
        maxEncoderWidth: Int = DEFAULT_MAX_WIDTH,
        maxEncoderHeight: Int = DEFAULT_MAX_HEIGHT,
        alignment: Int = 2
    ): VideoSize {
        val safeAlignment = alignment.coerceIn(2, 16)
        val safeMaxW = floorToMultiple(maxEncoderWidth.coerceAtLeast(64), safeAlignment)
        val safeMaxH = floorToMultiple(maxEncoderHeight.coerceAtLeast(64), safeAlignment)

        val srcW = if (displayWidth > 0) displayWidth else 1080
        val srcH = if (displayHeight > 0) displayHeight else 1080

        val targetRatio = preset.ratio
        val srcRatio = srcW.toDouble() / srcH.toDouble()

        var rawW: Double
        var rawH: Double

        when (mode) {
            ResizeMode.STRETCH, ResizeMode.FIT -> {
                // Keep maximum size: never shrink either side below source unless encoder limit requires it.
                if (srcRatio < targetRatio) {
                    rawH = srcH.toDouble()
                    rawW = rawH * targetRatio
                } else {
                    rawW = srcW.toDouble()
                    rawH = rawW / targetRatio
                }
            }
            ResizeMode.CROP -> {
                // Keep maximum native pixels without upscaling.
                if (srcRatio < targetRatio) {
                    rawW = srcW.toDouble()
                    rawH = rawW / targetRatio
                } else {
                    rawH = srcH.toDouble()
                    rawW = rawH * targetRatio
                }
            }
        }

        // Clamp proportionally to hardware encoder limits while preserving exact target aspect ratio.
        if (rawW > safeMaxW || rawH > safeMaxH) {
            val scale = min(safeMaxW / rawW, safeMaxH / rawH)
            rawW *= scale
            rawH *= scale
        }

        val outW = roundToMultiple(rawW, safeAlignment)
            .coerceIn(MIN_DIMENSION, safeMaxW)
        val outH = roundToMultiple(rawH, safeAlignment)
            .coerceIn(MIN_DIMENSION, safeMaxH)

        return VideoSize(outW, outH)
    }

    /**
     * Scales a size down to fit inside [maxLongEdge] while maintaining aspect ratio and even alignment.
     * Used as an automatic safe fallback if a specific device codec rejects a high resolution.
     */
    fun scaleDownToMaxEdge(
        size: VideoSize,
        maxLongEdge: Int,
        alignment: Int = 2
    ): VideoSize {
        val currentLong = maxOf(size.width, size.height)
        if (currentLong <= maxLongEdge) return size
        val scale = maxLongEdge.toDouble() / currentLong.toDouble()
        val safeAlign = alignment.coerceIn(2, 16)
        val newW = roundToMultiple(size.width * scale, safeAlign).coerceAtLeast(MIN_DIMENSION)
        val newH = roundToMultiple(size.height * scale, safeAlign).coerceAtLeast(MIN_DIMENSION)
        return VideoSize(newW, newH)
    }

    private fun roundToMultiple(value: Double, multiple: Int): Int {
        return ((value / multiple).roundToInt() * multiple)
    }

    private fun floorToMultiple(value: Int, multiple: Int): Int {
        return (value / multiple) * multiple
    }
}
