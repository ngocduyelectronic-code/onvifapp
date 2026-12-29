# ONVIF Viewer – ứng dụng Android quản lý và xem camera chuẩn ONVIF

Ứng dụng Android mô phỏng các chức năng cốt lõi của **ONVIF Device Manager (ODM)** trên điện thoại:
tìm thiết bị, đăng nhập, xem thông tin, xem video trực tiếp (hỗ trợ **H.265 và H.264**), điều khiển PTZ.
Hoạt động với mọi camera/đầu ghi có hỗ trợ ONVIF (Uniview, Hikvision, Dahua, Tapo, Reolink, Imou...).

## Chức năng
- **Quét mạng LAN bằng WS-Discovery**: gửi multicast qua từng card mạng, đồng thời dò từng IP trong mạng
  (unicast) để vẫn tìm được khi router chặn multicast. Hiện tên, model, vị trí lấy từ ONVIF scopes.
- **Thêm thủ công** bằng IP/cổng hoặc URL dịch vụ ONVIF.
- **Đăng nhập** bằng WS-Security UsernameToken (PasswordDigest) kèm **đồng bộ giờ với thiết bị**
  (`GetSystemDateAndTime`) nên vẫn đăng nhập được khi đồng hồ camera lệch. Nếu thiết bị đòi HTTP Digest/Basic
  thì tự chuyển sang. Mật khẩu chỉ giữ trong bộ nhớ, **không lưu ra đĩa**.
- **Thông tin thiết bị**: hãng, model, firmware, serial, giao diện mạng, độ lệch giờ, các hồ sơ video.
- **Hồ sơ video**: ưu tiên Media2 (có H.265), tự lùi về Media1 với thiết bị cũ. Mặc định mở hồ sơ nhẹ nhất.
- **Xem trực tiếp RTSP** bằng Media3/ExoPlayer, chọn TCP hoặc UDP, hiện lỗi dễ hiểu (sai mật khẩu, máy không giải mã được...).
- **Chụp ảnh** (PNG) lưu trong `Android/data/com.onvifviewer.app/files/Pictures/ONVIF/`.
- **PTZ** (nhấn giữ để di chuyển, nhả để dừng, 8 hướng + zoom, chỉnh tốc độ) và **preset** (xem, đến, lưu vị trí hiện tại).
- Xoay ngang để xem toàn màn hình.

## Build
1. Mở thư mục này bằng **Android Studio** (Hedgehog 2023.1 trở lên); Studio sẽ tải Gradle 8.2, AGP 8.2.2 và Media3 1.3.1.
2. Chạy trên điện thoại thật hoặc máy ảo (Android 5.0 trở lên). Để quét mạng LAN, điện thoại phải cùng Wi-Fi với camera;
   máy ảo Android thường nằm sau NAT nên khó tìm thấy thiết bị, hãy dùng "Thêm thủ công".
3. Build dòng lệnh: chạy `gradle wrapper` một lần, sau đó `./gradlew assembleDebug`.

## Kiểm thử đã làm
Lớp giao thức nằm trong `app/src/main/java/com/onvifviewer/onvif/` (Java thuần, không phụ thuộc Android) nên chạy thử được trên máy tính:

    ./tools/run_selftest.sh        # cần JDK 11+ và python3

Bộ kiểm thử chạy 36 kiểm tra với một thiết bị ONVIF giả lập (`tools/mock_onvif.py`): công thức digest theo ví dụ
chuẩn của đặc tả, đồng hồ thiết bị lệch +1 giờ, thiết bị Media2/H.265 và thiết bị cũ chỉ có Media1 với XAddr sai IP,
HTTP Digest và HTTP Basic, WS-Discovery (kể cả gói rác), PTZ/preset, chặn XXE, lỗi mạng.
Phần giao diện Android và phát video chưa được chạy trên thiết bị thật: mã đã biên dịch thử với bộ lớp giả lập Android/Media3,
nên khi build thật có thể cần chỉnh nhỏ.

## Giới hạn hiện tại
- Chỉ HTTP, chưa hỗ trợ thiết bị HTTPS dùng chứng chỉ tự ký.
- Phát video do Media3/RTSP đảm nhiệm; H.265 độ phân giải cao phụ thuộc bộ giải mã phần cứng của điện thoại
  (nếu giật hoặc lỗi, chọn hồ sơ phụ). Chưa có âm thanh hai chiều, ghi hình, phát lại (Profile G), phân tích video, sự kiện.
- Chưa có các chức năng cấu hình của ODM bản máy tính (đổi IP, người dùng, ảnh, firmware, khởi động lại). Cố ý chưa làm
  các thao tác có thể làm mất kết nối với thiết bị.
- Tài khoản ONVIF có thể khác tài khoản web của camera; một số hãng (ví dụ Hikvision, Dahua) cần bật ONVIF và tạo
  người dùng ONVIF trong cài đặt camera.

## Nguồn gốc mã
Mã viết lại từ đầu theo đặc tả ONVIF; mã nguồn ODM (GPL v2) chỉ được đọc để đối chiếu cách xác thực, đồng bộ giờ và cách đọc ONVIF scopes,
**không sao chép mã của ODM**. Nếu sau này bạn chép mã từ ODM vào ứng dụng này thì ứng dụng phải tuân theo GPL v2.
