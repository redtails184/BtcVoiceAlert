# BTC Voice Alert

Ứng dụng Android theo dõi BTCUSDT trên Binance Futures USD-M qua WebSocket (`@miniTicker`, Last Price), thông báo và đọc tiếng Việt khi giá đạt các mốc 100 USD. Có vùng đệm hysteresis và cooldown để hạn chế lặp cảnh báo.

## Tải APK

Mỗi lần cập nhật nhánh `main` hoặc chạy thủ công workflow **Build & Release Android APK**, GitHub Actions sẽ build APK debug và đính kèm vào một GitHub Release. Mở tab **Releases** để tải file `BtcVoiceAlert-v1.x.apk`.

## Build thủ công

Yêu cầu JDK 17 và Gradle 8.7:

```sh
gradle assembleDebug
```

APK được tạo tại `app/build/outputs/apk/debug/app-debug.apk`.

## Sử dụng

Cài APK, mở ứng dụng, cấp quyền thông báo nếu được hỏi, rồi chọn **Bắt đầu theo dõi & đọc giá**. Chọn **Dừng theo dõi** để dừng dịch vụ. Tùy chỉnh quyền chạy nền trong cài đặt pin của điện thoại nếu hệ điều hành giới hạn ứng dụng.
