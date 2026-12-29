# BTC Voice Alert

Ứng dụng Android theo dõi BTCUSDT Perpetual trên Binance Futures USD-M. WebSocket `@miniTicker` được ưu tiên; nếu stream không có dữ liệu hoặc bị gián đoạn quá 3 giây, app lấy Last Price qua Binance Futures REST API mỗi giây.

## Tải APK

Mỗi lần cập nhật nhánh `main` hoặc chạy thủ công workflow **Build & Release Android APK**, GitHub Actions sẽ build APK debug và đính kèm vào một GitHub Release. Mở tab **Releases** để tải file `BtcVoiceAlert-v1.x.apk`.

## Build thủ công

Yêu cầu JDK 17 và Gradle 8.7:

```sh
gradle assembleDebug
```

APK được tạo tại `app/build/outputs/apk/debug/app-debug.apk`.

## Sử dụng và chẩn đoán

Cài APK, mở ứng dụng, cấp quyền thông báo nếu được hỏi, rồi chọn **Bắt đầu theo dõi & đọc giá**. Bảng **Chẩn đoán kết nối** hiển thị trạng thái WebSocket, nguồn giá hiện dùng, thời điểm/cặp giá nhận gần nhất và trạng thái TTS. Bật **Thông báo giờ tròn** để ứng dụng xếp câu “Bây giờ là [giờ] giờ” vào hàng đợi đọc ở đầu mỗi giờ địa phương tiếp theo; tùy chọn này được lưu khi ứng dụng đóng lại và chỉ phát khi dịch vụ theo dõi đang chạy. Chọn **Dừng theo dõi** để dừng dịch vụ. Tùy chỉnh quyền chạy nền trong cài đặt pin của điện thoại nếu hệ điều hành giới hạn ứng dụng.
