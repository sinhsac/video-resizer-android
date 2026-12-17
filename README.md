# Video Resizer Android

Ứng dụng Android giúp **sửa tỷ lệ khung hình & resize video hàng loạt**, giữ tối đa độ phân giải, chống crash và tự động bỏ qua file đã xử lý nhờ **SHA-256 Hash + Room SQLite Database**.

## Tính năng chính

- **Sửa video bị ép khung (ví dụ 16:9 bị biến thành vuông 1:1) & định dạng phổ biến:**
  - Các tỷ lệ đích phổ biến: `16:9` (mặc định), `9:16` (TikTok/Reels), `4:3`, `3:4`, `4:5` (Instagram), `1:1`, `21:9` (Cinema), `2:3`.
  - 3 chế độ xử lý:
    - **Sửa tỷ lệ (Kéo khung — mặc định):** kéo khớp tỷ lệ đích, không cắt hình, không viền đen — tối ưu cho video đáng lẽ 16:9 nhưng bị ép thành vuông.
    - **Vừa khung (Viền đen):** giữ nguyên tỷ lệ nội dung gốc và thêm viền đen.
    - **Cắt vừa khung:** cắt giữa cho khớp tỷ lệ đích mà không làm méo hình.
- **Giữ tối đa kích thước (Max Resolution):**
  - Ví dụ video vuông `1080×1080` chuyển sang `16:9` → xuất ra **`1920×1080`** (giữ nguyên chiều cao 1080p, mở rộng chiều ngang, không làm giảm nét).
  - Tự động đọc giới hạn phần cứng encoder (`MediaCodecList`) và căn chẵn kích thước để đảm bảo không bao giờ crash codec.
- **Resize hàng loạt ổn định, tránh crash:**
  - Chọn nhiều video cùng lúc hoặc chọn cả thư mục qua Storage Access Framework (SAF).
  - Xử lý tuần tự trong **Foreground Service** (kèm thông báo tiến trình & nút Dừng) dùng **AndroidX Media3 Transformer** tăng tốc phần cứng.
  - Tự động kiểm tra dung lượng trống, tự động hạ độ phân giải fallback an toàn nếu codec thiết bị từ chối độ phân giải quá cao, tự động dọn file tạm.
  - Xuất video thành phẩm thẳng vào Thư viện (`Movies/VideoResizer/`).
- **Tránh làm lại file bằng Hash SHA-256 + Database (Room):**
  - Tính mã **SHA-256 dạng streaming** (chỉ tốn ~64KB RAM kể cả với file video nhiều GB).
  - Lưu `(sourceHash, targetAspectRatio, resizeMode)` trong cơ sở dữ liệu SQLite (Room).
  - Nếu chọn lại file đã xử lý (kể cả khi đã đổi tên hoặc copy sang thư mục khác) cùng tỷ lệ & chế độ, app tự động **bỏ qua** và liên kết thẳng tới file đầu ra cũ.
  - Có tab **Lịch sử (Hash DB)** để xem lại, mở phát hoặc xóa từng bản ghi nếu muốn xử lý lại.

## Tải APK (Build tự động theo Commit + QR Code)

Mỗi commit đẩy lên `main` sẽ tự động được GitHub Actions kiểm thử, build APK mang tên theo Commit ID (`VideoResizer-<commit_id>.apk`) và phát hành lên **GitHub Releases** kèm **mã QR** để quét tải trực tiếp trên điện thoại Android.

👉 Xem bản phát hành mới nhất tại mục **Releases** của repository này.
