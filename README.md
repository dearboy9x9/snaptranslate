# Dịch Nhanh (`com.kien.snaptranslate`) — v3.0

Ứng dụng Android dịch màn hình **không cần quyền Trợ năng (Assist API giống Circle to Search)** kết hợp động cơ dịch **Lai (OCR Offline + Gemini 3.5 Flash-Lite + Auto-Fallback Offline)** từ tiếng Trung sang tiếng Việt hoặc tiếng Anh, tối ưu cho Android 14–17 (`minSdk = 30`, `compileSdk = 35`, `targetSdk = 35`).

## Tính năng nổi bật (v3.0)
- **Cơ chế Digital Assistant (`VoiceInteractionService` / Assist API)**:
  - Xóa bỏ hoàn toàn `AccessibilityService` — **tuyệt đối không xung đột App Ngân hàng / Ví điện tử / VNeID**, không chạy ngầm tốn pin.
  - Bấm nút **Dịch Nhanh** trên Control Center (`TranslateTileService`) → thu gọn bảng điều khiển qua `TrampolineActivity` (chờ 400ms) → gọi `showSession(..., SHOW_WITH_SCREENSHOT)` → nhận Bitmap thẳng vào RAM (`ScreenshotHolder`), không lưu tệp rác/MediaStore.
- **Động cơ dịch Lai (Hybrid)**:
  - **ML Kit Chinese OCR (`16.0.1`)** chạy 100% offline trên máy (tuyệt đối không upload ảnh lên mạng).
  - Gom toàn bộ khối chữ thành mảng JSON gửi **`gemini-3.5-flash-lite`** (dự phòng **`gemini-3.5-flash`** khi gặp 404, timeout 10s/15s) kèm System Prompt chuyên ngành 5 mảng + Sàn TMĐT Trung Quốc.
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
