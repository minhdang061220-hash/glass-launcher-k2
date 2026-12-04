# Glass Launcher (KEY2 / Android 8.1+)

Launcher kiểu iOS 27 + Liquid Glass cho BlackBerry KEY2. Kotlin, không phụ thuộc thư viện nặng
(chỉ androidx.viewpager).

## Build
1. Cài Android Studio (Hedgehog trở lên, JDK 17), mở thư mục này, đợi Gradle sync.
2. Cắm KEY2 (bật USB debugging) -> Run. Hoặc Build > Build APK(s) rồi cài file APK.
3. Bấm nút Home -> chọn "Glass Launcher" -> "Luôn luôn".
4. Cấp quyền "Lưu trữ" khi được hỏi, để launcher đọc được hình nền (không cấp thì dùng nền gradient dự phòng).

## Cử chỉ
| Thao tác | Kết quả |
|---|---|
| Vuốt trái/phải | Chuyển trang, trang cuối là App Library |
| Vuốt xuống trên màn hình chính | Spotlight Search, kéo theo ngón tay |
| Vuốt lên khi đang search | Đóng search |
| Gõ phím bất kỳ trên bàn phím KEY2 | Mở search với chữ vừa gõ |
| Nhấn giữ icon | Menu kính: Edit Home Screen / App Info / Remove App |
| Nhấn giữ nền | Chế độ chỉnh sửa (icon rung, có nút Done) |
| Chế độ chỉnh sửa: giữ rồi kéo icon | Sắp xếp, kéo sát mép để sang trang, thả xuống dock để đổi icon dock |
| Nút "-" trên icon | Gỡ cài đặt app |
| Home / Back | Quay về trang đầu / đóng lớp phủ |

## Không làm được trong launcher
Control Center, thanh thông báo, màn hình khóa và app switcher thuộc về hệ thống Android 8.1 nên launcher không thay được.
Chưa có: widget, thư mục, Today View, Undo/Redo của iOS 27, thanh trượt độ trong Liquid Glass.
