package com.sinhsac.videoresizer

import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.util.DimensionCalculator
import com.sinhsac.videoresizer.util.FileHashUtil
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
    fun bytesToHexFormatsLowercaseCorrectly() {
        val hex = FileHashUtil.bytesToHex(byteArrayOf(0x00, 0x0f, 0x7a, 0xff.toByte()))
        assertEquals("000f7aff", hex)
    }
}
