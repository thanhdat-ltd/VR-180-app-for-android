# VR180 Player cho Android

Xem video VR180 dạng 2 màn hình trái/phải (side-by-side) trên điện thoại, quay đầu để nhìn quanh, dùng được với kính cardboard.

## Tính năng

- Phát file mp4 trong máy
- Chế độ 1 mắt hoặc 2 mắt
- Xoay góc nhìn theo cảm biến của điện thoại, có nút căn giữa
- Chỉnh méo thấu kính (mặc định theo Google Cardboard 2), chỉnh được độ cong, khoảng cách và độ phóng
- Điều khiển bằng mắt nhìn trong chế độ 2 mắt, không cần tháo điện thoại khỏi kính

## Điều khiển bằng mắt nhìn

1. Cúi nhìn xuống (quá 50°) để thấy icon bàn phím.
2. Đặt chấm trắng vào icon 2 giây để mở bảng nút.
3. Nhìn vào một nút 2 giây để bấm. Các nút tua và chỉnh kính tự bấm lặp khi còn nhìn.
4. Nhìn vào dấu X để đóng bảng.

## Nếu xem bị mỏi hoặc đau mắt

- **Xem 2D**: hai mắt xem cùng một hình, dễ chịu nhất với video quay rất gần.
- **Đẩy xa** / **Kéo gần**: giữ 3D nhưng đổi cảm giác vật ở xa hay gần.
- **Gần nhau** / **Xa nhau**: chỉnh khoảng cách hai hình cho khớp với kính.

Yêu cầu Android 11 trở lên và cảm biến con quay hồi chuyển.

## Build

Mở thư mục bằng Android Studio, hoặc chạy:

```
gradlew.bat assembleDebug
```

Cần JDK 17 trở lên (có thể trỏ `JAVA_HOME` tới thư mục `jbr` của Android Studio). File cài đặt nằm ở `app/build/outputs/apk/debug/app-debug.apk`.

## Chuyển video

Một số điện thoại không giải mã được video ngang hơn 1920 pixel bằng phần cứng nên bị giật (ví dụ OPPO A74 với video 2160x1080).

1. Tải ffmpeg cho Windows (https://ffmpeg.org/download.html) và đặt `ffmpeg.exe` vào thư mục `tools`.
2. Kéo file mp4 thả vào `Chuyen video.bat`.
3. Chép file `_dienthoai.mp4` vừa tạo sang điện thoại.
