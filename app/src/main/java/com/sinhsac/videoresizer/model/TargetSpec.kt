package com.sinhsac.videoresizer.model

/**
 * Represents the destination sizing configuration chosen by the user:
 * - [Preset]: popular aspect ratio preset (e.g. 16:9), keeping maximum resolution.
 * - [SwapDimensions]: swaps source width and height per video (e.g. 960x1080 -> 1080x960).
 * - [CustomRatio]: user-entered aspect ratio (e.g. 16:10), keeping maximum resolution.
 * - [CustomPixels]: user-entered exact target pixel dimensions (e.g. 1080 x 960).
 */
sealed class TargetSpec {
    abstract val storageId: String
    abstract val shortLabel: String
    abstract val description: String

    data class Preset(val preset: AspectRatioPreset) : TargetSpec() {
        override val storageId: String get() = preset.id
        override val shortLabel: String get() = preset.displayLabel
        override val description: String get() = preset.description
    }

    data object SwapDimensions : TargetSpec() {
        override val storageId: String get() = "swap"
        override val shortLabel: String get() = "Đảo Rộng↔Cao"
        override val description: String
            get() = "Đảo chiều Rộng ↔ Cao của từng video (VD: 960×1080 → 1080×960)"
    }

    data class CustomRatio(
        val widthRatio: Int,
        val heightRatio: Int
    ) : TargetSpec() {
        val ratio: Double
            get() = widthRatio.coerceAtLeast(1).toDouble() / heightRatio.coerceAtLeast(1).toDouble()

        override val storageId: String get() = "ratio:${widthRatio}x${heightRatio}"
        override val shortLabel: String get() = "$widthRatio:$heightRatio"
        override val description: String
            get() = "Tỷ lệ tự nhập $widthRatio:$heightRatio (giữ tối đa kích thước)"
    }

    data class CustomPixels(
        val width: Int,
        val height: Int
    ) : TargetSpec() {
        override val storageId: String get() = "px:${width}x${height}"
        override val shortLabel: String get() = "${width}×${height} px"
        override val description: String
            get() = "Kích thước tự nhập cố định ${width} × ${height} px"
    }
}
