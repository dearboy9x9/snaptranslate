# Dịch Nhanh (`com.kien.snaptranslate`) — v2.0

Ứng dụng Android dịch màn hình **Lai (Hybrid: OCR Offline + Gemini 3.5 Flash-Lite + Tự động lùi về Offline)** từ tiếng Trung sang tiếng Việt hoặc tiếng Anh, tối ưu cho Android 14–17 (`minSdk = 30`, `compileSdk = 35`, `targetSdk = 35`).

## Tính năng nổi bật (v2)
- **Động cơ dịch Lai (Hybrid)**:
  - **ML Kit Chinese OCR (`16.0.1`)** chạy 100% offline trên máy (tuyệt đối không upload ảnh lên mạng).
  - Gom toàn bộ khối chữ thành mảng JSON gửi **Gemini 3.5 Flash-Lite** (`responseMimeType = "application/json"`, timeout **5 giây**) kèm System Prompt chuyên ngành (Sàn TMĐT Trung Quốc, Cầu lông, Điện thoại/Công nghệ, Thời trang/Thể thao, Giày dép, Linh kiện PC/Laptop).
  - **Auto-Fallback Offline**: Nếu tắt AI, chưa nhập API Key, mất mạng, quá 5 giây hoặc API lỗi → tự động chuyển sang **ML Kit Translate Offline (`17.0.3`)** tức thì kèm thông báo `"Đang dùng dịch Offline"`.
- **Tự động quy đổi giá Tệ (`¥`, `￥`, `元`) → VNĐ**: Tỷ giá mặc định `1 CNY = 4.000 VNĐ` (tùy chỉnh trong cài đặt), hỗ trợ cả chế độ AI lẫn hậu xử lý Regex ở chế độ Offline (ví dụ `¥199 (~796k)`, `¥1200 (~4.8tr)`).
- **Giữ nguyên 100% lõi siêu nhẹ v1**:
  - **Quick Settings Tile (`TranslateTileService`)** dùng `startActivityAndCollapse(PendingIntent)` (API 34+) + `TrampolineActivity` chờ 400ms.
  - **Chụp thẳng vào RAM (`TranslateAccessibilityService`)** bằng `takeScreenshot()`, đóng ngay `HardwareBuffer`, lưu `ScreenshotHolder` (không lưu tệp rác/MediaStore).
  - **Vẽ đè kiểu Google Translate (`TranslatedImageView`)** Edge-to-Edge, đổi nhanh `VI`/`EN` ngay trên ảnh trong RAM, nút con mắt nhấn giữ soi ảnh gốc, vuốt Back giải phóng RAM (`bitmap.recycle()`) và đóng không hiệu ứng.

## Build APK
### Trên GitHub Actions
Đẩy mã nguồn lên nhánh `main` (hoặc chạy thủ công workflow **Build Debug APK**), sau đó tải tệp `app-debug.apk` từ mục **Artifacts**.

### Trên máy cục bộ
```bash
chmod +x gradlew
./gradlew assembleDebug
```
APK đầu ra: `app/build/outputs/apk/debug/app-debug.apk`.
