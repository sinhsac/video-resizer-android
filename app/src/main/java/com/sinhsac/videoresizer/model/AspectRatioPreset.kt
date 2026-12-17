package com.sinhsac.videoresizer.model

enum class AspectRatioPreset(
    val id: String,
    val widthRatio: Int,
    val heightRatio: Int,
    val displayLabel: String,
    val description: String
) {
    RATIO_16_9("16:9", 16, 9, "16:9", "Ngang chuẩn (YouTube / Sửa video vuông)"),
    RATIO_9_16("9:16", 9, 16, "9:16", "Dọc (TikTok / Reels / Shorts)"),
    RATIO_4_3("4:3", 4, 3, "4:3", "Ngang cổ điển (iPad / TV)"),
    RATIO_3_4("3:4", 3, 4, "3:4", "Dọc cổ điển"),
    RATIO_4_5("4:5", 4, 5, "4:5", "Dọc mạng xã hội (Instagram / FB)"),
    RATIO_1_1("1:1", 1, 1, "1:1", "Vuông (Square)"),
    RATIO_21_9("21:9", 21, 9, "21:9", "Siêu rộng điện ảnh (Cinema)"),
    RATIO_2_3("2:3", 2, 3, "2:3", "Dọc khung ảnh");

    val ratio: Double
        get() = widthRatio.toDouble() / heightRatio.toDouble()

    companion object {
        fun fromId(id: String?): AspectRatioPreset =
            entries.firstOrNull { it.id == id } ?: RATIO_16_9
    }
}
