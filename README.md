# Dịch Nhanh (`com.kien.snaptranslate`) — v4.0

Ứng dụng Android dịch màn hình dùng **`MediaProjection API` chụp đúng 1 khung hình vào RAM rồi tự hủy** (không dùng quyền Trợ năng, không dùng Assist API, tương thích 100% Android 14–17 & MagicOS) kết hợp động cơ dịch **Lai (OCR Offline + Gemini 3.5 Flash-Lite + Auto-Fallback Offline)**.

## Tính năng nổi bật (v4.0)
- **Chụp màn hình 1 khung hình siêu tốc bằng `MediaProjection` (Android 14–17)**:
  - Hoàn toàn **không dùng `AccessibilityService`** hay `VoiceInteractionService` — an toàn 100% với App Ngân hàng / Ví điện tử / VNeID, không chạy ngầm tốn pin.
  - Bấm nút **Dịch Nhanh** trên Control Center (`TranslateTileService`) → mở `CaptureRequestActivity` (mặc định toàn màn hình qua `MediaProjectionConfig.createConfigForDefaultDisplay()` trên API 34+) → `ScreenCaptureService` (`foregroundServiceType="mediaProjection"`) chụp đúng 1 khung hình vào RAM (`ScreenshotHolder`), tự giải phóng & tự hủy ngay lập tức.
- **Động cơ dịch Lai (Hybrid)**:
  - **ML Kit Chinese OCR (`16.0.1`)** chạy 100% offline trên máy (tuyệt đối không upload ảnh lên mạng).
  - Gom toàn bộ khối chữ thành mảng JSON gửi **`gemini-3.5-flash-lite`** (dự phòng **`gemini-3.5-flash`** khi gặp 404, timeout 10s/15s) kèm từ điển chuyên ngành 5 mảng + Sàn TMĐT Trung Quốc.
  - **Auto-Fallback Offline**: Tự động chuyển sang **ML Kit Translate Offline (`17.0.3`)** kèm hiển thị rõ mã lỗi thực tế và nút **`Test Key`** kiểm tra ngay trong cài đặt.
- **Tự động quy đổi giá Tệ (`¥`, `￥`, `元`) → VNĐ**: Tỷ giá mặc định `1 CNY = 4.000 VNĐ`, hoạt động cả ở chế độ AI lẫn Offline.
- **Màn hình dịch Edge-to-Edge (`TranslateOverlayActivity` + `TranslatedImageView`)**: Vẽ đè kiểu Google Translate, đổi nhanh `VI`/`EN` trên ảnh trong RAM, nút con mắt nhấn giữ soi ảnh gốc, vuốt Back giải phóng RAM (`bitmap.recycle()`) và đóng không hiệu ứng.

## Build APK
### Trên GitHub Actions
Đẩy mã nguồn lên nhánh `main` (hoặc chạy thủ công workflow **Build Debug APK**), sau đó tải tệp `app-debug.apk` từ mục **Artifacts**.

### Trên máy cục bộ
```bash
chmod +x gradlew
./gradlew assembleDebug
```
APK đầu ra: `app/build/outputs/apk/debug/app-debug.apk`.
