package com.sinhsac.videoresizer

import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.TargetSpec
import com.sinhsac.videoresizer.util.DimensionCalculator
import com.sinhsac.videoresizer.util.FileHashUtil
import com.sinhsac.videoresizer.util.FileSizeEstimator
import com.sinhsac.videoresizer.util.FormatUtil
import com.sinhsac.videoresizer.util.VideoSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DimensionCalculatorTest {

    @Test
    fun square1080To16x9StretchPreservesMaxHeightAndExpandsWidth() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 1080,
            displayHeight = 1080,
            preset = AspectRatioPreset.RATIO_16_9,
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1920, 1080), result)
    }

    @Test
    fun swapDimensionsConverts960x1080To1080x960() {
        val result = DimensionCalculator.calculateForTarget(
            displayWidth = 960,
            displayHeight = 1080,
            targetSpec = TargetSpec.SwapDimensions,
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1080, 960), result)
    }

    @Test
    fun square720To16x9StretchProduces1280x720() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 720,
            displayHeight = 720,
            preset = AspectRatioPreset.RATIO_16_9,
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1280, 720), result)
    }

    @Test
    fun square1080To9x16StretchProduces1080x1920() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 1080,
            displayHeight = 1080,
            preset = AspectRatioPreset.RATIO_9_16,
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1080, 1920), result)
    }

    @Test
    fun square1080To4x3StretchProduces1440x1080() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 1080,
            displayHeight = 1080,
            preset = AspectRatioPreset.RATIO_4_3,
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1440, 1080), result)
    }

    @Test
    fun square1080To16x9CropDoesNotUpscaleAndStaysEven() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 1080,
            displayHeight = 1080,
            preset = AspectRatioPreset.RATIO_16_9,
            mode = ResizeMode.CROP
        )
        assertEquals(1080, result.width)
        assertEquals(608, result.height)
        assertEquals(0, result.width % 2)
        assertEquals(0, result.height % 2)
    }

    @Test
    fun customPixelsRoundsToEvenAndRespectsEncoderBounds() {
        val exact = DimensionCalculator.calculateForTarget(
            displayWidth = 960,
            displayHeight = 1080,
            targetSpec = TargetSpec.CustomPixels(1080, 960),
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1080, 960), exact)

        val oddRounded = DimensionCalculator.calculateForTarget(
            displayWidth = 1080,
            displayHeight = 1080,
            targetSpec = TargetSpec.CustomPixels(1921, 1079),
            mode = ResizeMode.STRETCH
        )
        assertEquals(0, oddRounded.width % 2)
        assertEquals(0, oddRounded.height % 2)
        assertEquals(VideoSize(1922, 1080), oddRounded)

        val clamped = DimensionCalculator.calculateForTarget(
            displayWidth = 1080,
            displayHeight = 1080,
            targetSpec = TargetSpec.CustomPixels(3840, 2160),
            mode = ResizeMode.STRETCH,
            maxEncoderWidth = 1920,
            maxEncoderHeight = 1080
        )
        assertEquals(VideoSize(1920, 1080), clamped)
    }

    @Test
    fun customRatio16x10PreservesMaxHeight() {
        val result = DimensionCalculator.calculateForTarget(
            displayWidth = 1080,
            displayHeight = 1080,
            targetSpec = TargetSpec.CustomRatio(16, 10),
            mode = ResizeMode.STRETCH
        )
        assertEquals(VideoSize(1728, 1080), result)
    }

    @Test
    fun clampsProportionallyToEncoderMaxLimits() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 2160,
            displayHeight = 2160,
            preset = AspectRatioPreset.RATIO_16_9,
            mode = ResizeMode.STRETCH,
            maxEncoderWidth = 1920,
            maxEncoderHeight = 1080
        )
        assertEquals(VideoSize(1920, 1080), result)
    }

    @Test
    fun rotationSwapsWidthAndHeightFor90And270() {
        assertEquals(VideoSize(1080, 1920), DimensionCalculator.applyRotation(1920, 1080, 90))
        assertEquals(VideoSize(1080, 1920), DimensionCalculator.applyRotation(1920, 1080, 270))
        assertEquals(VideoSize(1920, 1080), DimensionCalculator.applyRotation(1920, 1080, 180))
        assertEquals(VideoSize(1920, 1080), DimensionCalculator.applyRotation(1920, 1080, 0))
    }

    @Test
    fun invalidZeroDimensionsFallbackSafelyToEvenNonZero() {
        val result = DimensionCalculator.calculateMaxDimensions(
            displayWidth = 0,
            displayHeight = 0,
            preset = AspectRatioPreset.RATIO_16_9,
            mode = ResizeMode.STRETCH
        )
        assertTrue(result.width >= DimensionCalculator.MIN_DIMENSION)
        assertTrue(result.height >= DimensionCalculator.MIN_DIMENSION)
        assertEquals(0, result.width % 2)
        assertEquals(0, result.height % 2)
    }

    @Test
    fun fileSizeEstimatorScalesReasonablyForSwapUpscaleAndDownscale() {
        val srcBytes = 20L * 1024L * 1024L // 20 MB
        val durationMs = 30_000L

        val swapEst = FileSizeEstimator.estimate(
            sourceSizeBytes = srcBytes,
            sourceBitrateBps = 0,
            durationMs = durationMs,
            sourceWidth = 960,
            sourceHeight = 1080,
            targetWidth = 1080,
            targetHeight = 960
        )
        assertTrue(swapEst.estimatedBytes in (srcBytes * 9 / 10)..(srcBytes * 11 / 10))

        val upscaleEst = FileSizeEstimator.estimate(
            sourceSizeBytes = srcBytes,
            sourceBitrateBps = 0,
            durationMs = durationMs,
            sourceWidth = 1080,
            sourceHeight = 1080,
            targetWidth = 1920,
            targetHeight = 1080
        )
        assertTrue(upscaleEst.estimatedBytes > swapEst.estimatedBytes)

        val downscaleEst = FileSizeEstimator.estimate(
            sourceSizeBytes = srcBytes,
            sourceBitrateBps = 0,
            durationMs = durationMs,
            sourceWidth = 1920,
            sourceHeight = 1080,
            targetWidth = 960,
            targetHeight = 540
        )
        assertTrue(downscaleEst.estimatedBytes < srcBytes)
    }

    @Test
    fun formatTargetStorageIdForDisplayFormatsAllTypes() {
        assertEquals("16:9", FormatUtil.formatTargetStorageIdForDisplay("16:9"))
        assertEquals("Đảo Rộng↔Cao", FormatUtil.formatTargetStorageIdForDisplay("swap"))
        assertEquals("1080×960 px", FormatUtil.formatTargetStorageIdForDisplay("px:1080x960"))
        assertEquals("16:10", FormatUtil.formatTargetStorageIdForDisplay("ratio:16x10"))
    }

    @Test
    fun bytesToHexFormatsLowercaseCorrectly() {
        val hex = FileHashUtil.bytesToHex(byteArrayOf(0x00, 0x0f, 0x7a, 0xff.toByte()))
        assertEquals("000f7aff", hex)
    }
}
