# 🀄 Dịch Nhanh (SnapTranslate) — Dịch màn hình săn đồ Trung Quốc siêu tốc

Ứng dụng Android dịch màn hình **Trung → Việt** và **Trung → Anh** tối ưu cho **Android 14–17** (bao gồm MagicOS, HyperOS, OneUI, Pixel), thiết kế chuyên biệt cho nhu cầu săn đồ trên **Taobao, Pinduoduo, 1688, Xianyu**.

> 📥 **Tải bản cài đặt APK mới nhất:** https://github.com/dearboy9x9/snaptranslate/releases/latest

---

## ✨ Tính năng nổi bật

- **⚡ Gọi nhanh từ Control Center:** Thêm nút **Dịch Nhanh** vào bảng Cài đặt nhanh (Quick Settings Tile) để dịch tức thì trên mọi màn hình sản phẩm.
- **🏦 An toàn 100% với App Ngân hàng & Không tốn pin nền:** Dùng chuẩn **MediaProjection API** chụp đúng **1 khung hình** rồi tự ngắt dịch vụ ngay lập tức — **hoàn toàn không dùng quyền Trợ năng (`AccessibilityService`)**, không chạy ngầm, không xung đột với VCB, Techcombank, MB, BIDV, MoMo, VNeID…
- **🧹 Chụp thẳng vào RAM — Không để lại ảnh rác:** Ảnh màn hình chỉ giữ tạm trong RAM (`ScreenshotHolder`), tuyệt đối không ghi xuống bộ nhớ hay MediaStore. **Vuốt Back** là xóa sạch RAM (`bitmap.recycle()`) và đóng màn hình dịch không hiệu ứng.
- **🧠 Động cơ dịch Lai (Hybrid AI + Auto-Fallback Offline):**
  - **ML Kit Chinese OCR** chạy **100% Offline trên máy** (không bao giờ tải ảnh màn hình lên mạng).
  - Gom văn bản thành JSON gửi **Gemini AI** (`gemini-3.5-flash-lite`, tự dự phòng `gemini-3.5-flash`) kèm **từ điển chuyên ngành 5 mảng + tiếng lóng sàn TMĐT Trung Quốc**:
    - 🛒 *Sàn TMĐT:* 包邮 (Freeship), 拍下 (Đặt mua), 券后 (Giá sau mã), 现货 (Có sẵn), 预售 (Đặt trước/Order)…
    - 🏸 *Cầu lông:* 手胶 (Quấn cán), 羽线 (Cước), 磅数 (Mức căng lbs), 空拍 (Vợt chưa đan), 头重 (Nặng đầu), 中杆 (Đũa vợt)…
    - 📱 *Điện thoại & Công nghệ:* 凯夫拉 (Ốp Kevlar/Aramid), 钢化膜 (Kính cường lực), 快充 (Sạc nhanh), 全包 (Full viền), 原装 (Chính hãng/Zin)…
    - 👕 *Thời trang & Đồ thể thao:* 速干 (Vải nhanh khô), 冰丝 (Vải lụa băng), 精梳棉 (Cotton chải kỹ), 宽松 (Form rộng/Oversize), 尺码偏小/偏大 (Form nhỏ/Form to)…
    - 👟 *Giày dép:* 宽楦 (Form chân bè), 偏小一码 (Form nhỏ hơn 1 size), 减震/缓震 (Giảm chấn/Đệm êm), 抗扭 (Chống xoắn), 碳板 (Tấm Carbon), 生胶底 (Đế cao su sống/kếp)…
    - 💻 *Linh kiện & Phụ kiện PC/Laptop:* 显卡 (VGA), 主板 (Mainboard), 电源 (Nguồn PSU), 轴体 (Switch), 热插拔 (Hot-swap), 三模 (3 chế độ), 氮化镓 (Sạc GaN), 全新散片 (Hàng Tray mới)…
  - **Tự lùi về ML Kit Offline** ngay lập tức nếu mất mạng, tắt AI hoặc API lỗi (hiển thị rõ mã lỗi thực tế), kèm nút **`Test Key`** kiểm tra kết nối trực tiếp trong ứng dụng.
- **💴 Tự động quy đổi giá Tệ (`¥`, `￥`, `元`) → VNĐ:** Mặc định **`1 CNY = 4.000 VNĐ`** (tùy chỉnh tỷ giá và bật/tắt dễ dàng), ghi chú gọn ngay cạnh giá gốc (ví dụ `¥199 (~796k)`, `¥1200 (~4.8tr)`), hoạt động ở **cả chế độ AI lẫn Offline**.
- **🎯 Thanh công cụ nổi siêu gọn (Edge-to-Edge):**
  - Nút **`VI / EN`**: Chuyển ngôn ngữ dịch lại ngay trên ảnh đang có trong RAM, không cần chụp lại.
  - **Nút hình con mắt 👁️**: Nhấn giữ để tạm ẩn chữ dịch và soi ảnh gốc tiếng Trung; thả tay ra lại hiện bản dịch.

---

## 📲 Hướng dẫn cài đặt (5 bước)

1. **Tải APK:** Mở trang phát hành chính thức tại https://github.com/dearboy9x9/snaptranslate/releases/latest và tải tệp `DichNhanh-v*.apk` về điện thoại Android (Android 11 / API 30 trở lên, tối ưu cho Android 14–17).
2. **Cài đặt ứng dụng:** Chạm vào tệp APK vừa tải và cho phép cài đặt từ nguồn không xác định nếu hệ thống hỏi.
3. **Thiết lập ban đầu trong app Dịch Nhanh:**
   - Nhập **Gemini API Key** → bấm **`Lưu Key`** → bấm **`Test Key`** để kiểm tra kết nối (hoặc tắt AI nếu muốn chạy 100% Offline).
   - Chỉnh **tỷ giá Tệ → VNĐ** nếu cần (mặc định `4000`) và bấm **Tải gói ngôn ngữ Offline** (qua Wi-Fi) để làm dự phòng khi mất mạng.
4. **Thêm nút ra Control Center:** Vuốt thanh Cài đặt nhanh xuống → chạm biểu tượng **Chỉnh sửa (bút chì)** → kéo nút **Dịch Nhanh** lên khu vực hiển thị rồi bấm Xong.
5. **Bắt đầu dịch:** Khi đang xem sản phẩm trên Taobao / Pinduoduo / 1688 / Xianyu, kéo Control Center xuống → bấm **Dịch Nhanh** → chọn **Bắt đầu**. Xem xong chỉ cần **vuốt Back** để xóa sạch ảnh trong RAM và quay lại app mua sắm tức thì.

---

## 🛠️ Tự biên dịch từ mã nguồn

```bash
chmod +x gradlew
./gradlew assembleDebug
```

Tệp APK đầu ra nằm tại `app/build/outputs/apk/debug/app-debug.apk`.
