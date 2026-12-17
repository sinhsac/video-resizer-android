package com.sinhsac.videoresizer.util

import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log
import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.TargetSpec

object CodecCapabilitiesUtil {

    private const val TAG = "CodecCapabilitiesUtil"
    private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val SAFE_CAP_MAX_WIDTH = 3840
    private const val SAFE_CAP_MAX_HEIGHT = 3840

    data class EncoderLimits(
        val maxWidth: Int,
        val maxHeight: Int,
        val widthAlignment: Int,
        val heightAlignment: Int
    )

    @Volatile
    private var cachedLimits: EncoderLimits? = null

    fun getAvcEncoderLimits(): EncoderLimits {
        cachedLimits?.let { return it }

        val computed = try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            var bestMaxW = 1920
            var bestMaxH = 1080
            var bestWAlign = 2
            var bestHAlign = 2

            for (info in codecList.codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MIME_AVC, ignoreCase = true) }) continue

                val caps = try {
                    info.getCapabilitiesForType(MIME_AVC)?.videoCapabilities
                } catch (_: Throwable) {
                    null
                } ?: continue

                val upperW = caps.supportedWidths.upper.coerceAtMost(SAFE_CAP_MAX_WIDTH)
                val upperH = caps.supportedHeights.upper.coerceAtMost(SAFE_CAP_MAX_HEIGHT)

                if (upperW.toLong() * upperH.toLong() > bestMaxW.toLong() * bestMaxH.toLong()) {
                    bestMaxW = upperW
                    bestMaxH = upperH
                    bestWAlign = caps.widthAlignment.coerceIn(2, 16)
                    bestHAlign = caps.heightAlignment.coerceIn(2, 16)
                }
            }

            EncoderLimits(
                maxWidth = bestMaxW,
                maxHeight = bestMaxH,
                widthAlignment = bestWAlign,
                heightAlignment = bestHAlign
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to inspect AVC encoder capabilities; using safe 1080p limits", t)
            EncoderLimits(1920, 1080, 2, 2)
        }

        cachedLimits = computed
        return computed
    }

    fun calculateSafeTargetSize(
        displayWidth: Int,
        displayHeight: Int,
        preset: AspectRatioPreset,
        mode: ResizeMode
    ): VideoSize = calculateSafeTargetSize(
        displayWidth = displayWidth,
        displayHeight = displayHeight,
        targetSpec = TargetSpec.Preset(preset),
        mode = mode
    )

    /**
     * Computes target resolution for the given video and [targetSpec], and verifies
     * against device AVC encoder VideoCapabilities.isSizeSupported so MediaCodec
     * never fails with unsupported resolution errors.
     */
    fun calculateSafeTargetSize(
        displayWidth: Int,
        displayHeight: Int,
        targetSpec: TargetSpec,
        mode: ResizeMode
    ): VideoSize {
        val limits = getAvcEncoderLimits()
        val align = maxOf(limits.widthAlignment, limits.heightAlignment, 2)
        var candidate = DimensionCalculator.calculateForTarget(
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            targetSpec = targetSpec,
            mode = mode,
            maxEncoderWidth = limits.maxWidth,
            maxEncoderHeight = limits.maxHeight,
            alignment = align
        )

        if (isAnyAvcEncoderSupporting(candidate.width, candidate.height)) {
            return candidate
        }

        // Step down gracefully while preserving aspect ratio until supported
        val fallbackEdges = intArrayOf(2560, 1920, 1600, 1280, 960, 720)
        for (edge in fallbackEdges) {
            val scaled = DimensionCalculator.scaleDownToMaxEdge(candidate, edge, align)
            if (isAnyAvcEncoderSupporting(scaled.width, scaled.height)) {
                return scaled
            }
            candidate = scaled
        }

        return candidate
    }

    private fun isAnyAvcEncoderSupporting(width: Int, height: Int): Boolean {
        return try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in codecList.codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MIME_AVC, ignoreCase = true) }) continue
                val caps = try {
                    info.getCapabilitiesForType(MIME_AVC)?.videoCapabilities
                } catch (_: Throwable) {
                    null
                } ?: continue

                if (caps.isSizeSupported(width, height)) {
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            true
        }
    }
}
