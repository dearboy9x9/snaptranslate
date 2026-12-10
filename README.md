# Dịch Nhanh (`com.kien.snaptranslate`)

Ứng dụng Android dịch màn hình **100% Offline** từ tiếng Trung sang tiếng Việt hoặc tiếng Anh, tối ưu cho Android 14–17 (`minSdk = 30`, `compileSdk = 35`, `targetSdk = 35`).

## Tính năng nổi bật
- **Quick Settings Tile (`TranslateTileService`)**: Bấm trực tiếp từ Control Center (`startActivityAndCollapse(PendingIntent)` chuẩn API 34+), thu gọn bảng điều khiển và chờ 400ms để hiệu ứng mờ biến mất hoàn toàn.
- **Chụp màn hình thẳng vào RAM (`TranslateAccessibilityService`)**: Dùng `takeScreenshot`, chuyển sang software `ARGB_8888` Bitmap, đóng ngay `HardwareBuffer` và lưu trong `ScreenshotHolder` (RAM) — tuyệt đối không ghi ảnh ra bộ nhớ hay MediaStore.
- **Dịch 100% Offline**: ML Kit Chinese OCR (`16.0.1`) + ML Kit Translate (`17.0.3`), hỗ trợ `Trung → Việt` và `Trung → Anh`.
- **Vẽ đè kiểu Google Translate (`TranslatedImageView`)**: Tự lấy màu nền 4 góc `boundingBox`, chọn màu chữ đen/trắng theo độ tương phản, tự co giãn cỡ chữ bằng `StaticLayout`.
- **Thanh công cụ nổi gọn nhẹ**: Nút đổi nhanh `VI`/`EN` dịch lại ngay trên ảnh trong RAM; nút hình con mắt nhấn giữ để soi ảnh gốc.
- **Vuốt Back là sạch dấu vết**: Tự động `recycle()` Bitmap, xóa RAM và đóng không hiệu ứng.

## Build APK
### Trên GitHub Actions
Đẩy mã nguồn lên nhánh `main` (hoặc chạy thủ công workflow **Build Debug APK**), sau đó tải tệp `app-debug.apk` từ mục **Artifacts**.

### Trên máy cục bộ
```bash
chmod +x gradlew
./gradlew assembleDebug
```
APK đầu ra: `app/build/outputs/apk/debug/app-debug.apk`.
