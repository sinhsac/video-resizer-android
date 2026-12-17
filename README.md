# Video Resizer Android

Ứng dụng Android giao diện sáng hiện đại giúp **sửa tỷ lệ khung hình & resize video hàng loạt**, hỗ trợ chọn thư mục đích (tự nhớ cho các lần sau), selectbox chọn kích thước hoặc tự nhập, giữ tối đa độ phân giải, chống crash và tự động bỏ qua file đã xử lý nhờ **SHA-256 Hash + Room SQLite Database**.

## Tính năng chính

- **SelectBox kích thước & tự nhập linh hoạt:**
  - Chọn nhanh các tỷ lệ đích phổ biến (giữ tối đa độ phân giải): `16:9` *(mặc định — sửa video 16:9 bị ép thành vuông)*, `9:16` (TikTok/Reels), `4:3`, `3:4`, `4:5` (Instagram), `1:1`, `21:9` (Cinema), `2:3`.
  - **Đảo chiều Rộng ↔ Cao:** đảo trực tiếp chiều của từng video (VD: `960×1080 → 1080×960`).
  - **Tự nhập kích thước (Rộng × Cao px)** (kèm nút đảo nhanh `⇄`) hoặc **Tự nhập tỷ lệ** (ví dụ `16 : 10`).
  - 3 chế độ xử lý: **Sửa tỷ lệ (Kéo khung — mặc định)**, **Vừa khung (Viền đen)**, và **Cắt vừa khung**.
- **Ước lượng & cập nhật dung lượng file đích chính xác:**
  - Trước khi chạy, mỗi video trong hàng đợi hiển thị sẵn độ phân giải đích và dung lượng dự kiến (`45.2 MB → ~52.0 MB`), kèm tổng dung lượng dự kiến của cả hàng đợi.
  - Sau khi hoàn tất, cập nhật dung lượng thực tế chính xác của file đầu ra (`45.2 MB → 49.8 MB`) và lưu vào lịch sử Room DB.
- **Chọn thư mục đích & tự động lưu nhớ:**
  - Cho phép chọn bất kỳ thư mục lưu kết quả nào trên máy (SAF) và tự động ghi nhớ cho các lần mở app sau (có nút đặt lại về mặc định `Movies/VideoResizer`).
- **Giao diện sáng (Light Mode):**
  - Thiết kế Material 3 tông sáng rõ ràng, không bị đảo màu bởi Dark Mode hệ thống.
- **Resize hàng loạt ổn định, tránh crash:**
  - Chọn nhiều video cùng lúc hoặc quét cả thư mục nguồn qua Storage Access Framework (SAF).
  - Xử lý tuần tự trong **Foreground Service** (kèm thông báo tiến trình & nút Dừng) dùng **AndroidX Media3 Transformer** tăng tốc phần cứng.
  - Tự động đọc giới hạn phần cứng encoder (`MediaCodecList`), kiểm tra dung lượng trống, tự động hạ độ phân giải fallback nếu codec từ chối và dọn file tạm.
- **Tránh làm lại file bằng Hash SHA-256 + Database (Room):**
  - Tính mã **SHA-256 dạng streaming** (~64KB RAM kể cả với file video nhiều GB).
  - Lưu `(sourceHash, targetSpec, resizeMode)` trong Room SQLite để tự động bỏ qua các file đã xử lý trùng lặp.
  - Tab **Lịch sử (Hash DB)** cho phép xem lại, mở phát hoặc xóa từng bản ghi để xử lý lại.

## Tải APK (Build tự động theo Commit + QR Code)

Mỗi commit đẩy lên `main` sẽ tự động được GitHub Actions kiểm thử, build APK mang tên theo Commit ID (`VideoResizer-<commit_id>.apk`) và phát hành lên **GitHub Releases** kèm **mã QR** để quét tải trực tiếp trên điện thoại Android.

👉 Xem bản phát hành mới nhất tại mục **Releases** của repository này.
