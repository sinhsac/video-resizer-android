package com.sinhsac.videoresizer.model

enum class ResizeMode(
    val id: String,
    val label: String,
    val description: String
) {
    STRETCH(
        id = "STRETCH",
        label = "Sửa tỷ lệ (Kéo khung)",
        description = "Kéo khớp khung hình, không cắt, không viền đen — phù hợp video 16:9 bị ép thành vuông"
    ),
    FIT(
        id = "FIT",
        label = "Vừa khung (Viền đen)",
        description = "Giữ nguyên hình ảnh gốc, thêm viền đen để khớp tỷ lệ đích"
    ),
    CROP(
        id = "CROP",
        label = "Cắt vừa khung",
        description = "Cắt giữa để lấp đầy khung hình đích, không kéo giãn và không viền đen"
    );

    companion object {
        fun fromId(id: String?): ResizeMode =
            entries.firstOrNull { it.id == id } ?: STRETCH
    }
}
