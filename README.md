# NotiFixer (Android • Shizuku)

Ứng dụng hỗ trợ khắc phục lỗi trễ/mất thông báo và mất bong bóng chat trên máy nội địa Trung (HyperOS, ColorOS, Realme UI 7.0, OriginOS, MagicOS) cho:
- **Zalo** (`com.zing.zalo`)
- **Messenger** (`com.facebook.orca`)
- **Facebook** (`com.facebook.katana`)
- **Telegram** (`org.telegram.messenger`)
- **Viber** (`com.viber.voip`)
- **WhatsApp** (`com.whatsapp`)

## Cách 1: Build APK trên mây bằng GitHub Actions (dùng ngay trên điện thoại)
1. Giải nén file zip và tạo một repository mới trên GitHub.
2. Upload toàn bộ thư mục này (đảm bảo có `.github/workflows/build-apk.yml`) lên nhánh `main`.
3. Mở tab **Actions** trên GitHub -> chọn **Build NotiFixer APK** -> chờ khoảng 2–4 phút.
4. Tải file artifact **NotiFixer-debug-apk** về điện thoại, giải nén lấy `app-debug.apk` rồi cài đặt.

## Cách 2: Build APK bằng Android Studio (trên máy tính)
1. Mở thư mục `NotiFixer` bằng Android Studio.
2. Chờ Gradle Sync hoàn tất.
3. Chọn **Build** -> **Build Bundle(s) / APK(s)** -> **Build APK(s)**.
4. Lấy file tại `app/build/outputs/apk/debug/app-debug.apk`.

## Cách sử dụng sau khi cài đặt
1. Cài và khởi động **Shizuku** (bật **Gỡ lỗi không dây / Wireless Debugging** trong Tùy chọn nhà phát triển).
2. Mở **NotiFixer** -> bấm **Kết nối Shizuku** -> **Cho phép**.
3. Bấm **Fix tất cả 1 chạm** và **Bật Notification Bubbles (Android 11+)**.
4. Làm theo thẻ nhắc **Cần hoàn tất quyền hệ thống** để bật **Tự khởi chạy theo hãng** và **Quyền nghe thông báo**.
5. Dùng nút **Test thông báo (5s)** rồi chuyển vào game/thoát app để kiểm tra banner nổi và nhật ký.
