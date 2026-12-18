# Điều khiển màn hình bằng giọng nói

Bản thử cho Android 11 trở lên, qua API Key với Gemini Live 1, Gemini 4 Live hoặc Gemini Live Duplex 1. Chế độ dịch, camera và AI Studio WebView không điều khiển điện thoại.

## Bắt đầu

1. Trong mô tả thời gian thực, mở **Giọng & lời nhắc mô tả trực tiếp**. Bật **Điều khiển màn hình bằng giọng nói**. Ứng dụng chọn micro, bỏ chọn camera và giữ riêng lời nhắc mô tả đã lưu.
2. Mở Trợ năng, bật **Gemini Live – Điều khiển màn hình**, quay lại và bấm OK. Bắt đầu một phiên mới, cho phép dùng micro và chia sẻ toàn màn hình.
3. Mở ứng dụng cần điều khiển. Nói tự nhiên, ví dụ “Nhấn vào hình tròn xanh phía trên”, “Chạm đúp vào bức ảnh”, “Giữ vào biểu tượng đó một giây”, “Kéo thanh này sang trái” hoặc “Về màn hình chính”.
4. Chọn **Dừng** trong thông báo để kết thúc phiên trên thiết bị. Lệnh nói “Dừng” có thể hủy yêu cầu còn chờ khi ứng dụng nhận được bản chép lời, không hoàn tác cử chỉ đã gửi.

## Cách hoạt động

Gemini nhận ảnh, âm thanh và hướng dẫn ngắn ở VoiceTool.GUIDE. Tám công cụ gồm tap, double_tap, long_press, swipe, back, home, get_screen_map và refresh_screen. Tọa độ theo thang 0–1000 trên mỗi trục. Không có danh sách tên nút. Gemini có thể dùng hình ảnh ngay khi không có chữ. Sơ đồ OCR chỉ chứa tối đa 64 dòng kèm vị trí trung tâm, được cung cấp khi Gemini gọi công cụ. Làm mới yêu cầu chuyển khung hình kế tiếp qua luồng chia sẻ, vẫn giữ nhịp gửi tối đa một ảnh mỗi giây.

Android kiểm tra có lời nói gần đây, cửa sổ, kích thước và ảnh mới ngay trước khi thực thi. Ảnh kiểm tra không truyền ra khỏi máy. Khi ứng dụng phát hiện thao tác nhạy cảm, người dùng cần nói “xác nhận” trong 20 giây để thực hiện lại đúng mục tiêu. Màn hình nhận diện được mật khẩu hoặc mã bí mật bị chặn thao tác chạm. Kiểm tra hình ảnh có thể sai, không xác thực danh tính người nói. Hãy dùng tai nghe và tránh chia sẻ dữ liệu riêng tư, màn hình đăng nhập hoặc giao dịch. Không dựa vào ứng dụng để xử lý thanh toán.

## Kiểm thử

- Chạy testDebugUnitTest, assembleDebug và lintDebug. Trên máy thật, thử với cả ba mô hình, TalkBack bật và tắt. Dùng Canvas thử có hình không chữ và hai mục cùng tên. Xác minh vị trí, số lần chạm, kéo, giữ, quay lại và về màn hình chính.
- Thử đặt câu hỏi, phát lệnh từ nội dung màn hình, thay đổi cửa sổ, xoay máy, dừng phiên, kết nối lại và từ chối xác nhận. Theo dõi xem có cử chỉ ngoài ý muốn hay không. TalkBack và chế độ phóng đại có thể ảnh hưởng thao tác.
- Nhật ký LIVE_READY cần có screenAction=true và promptSource=gesture_tools. VOICE_ACTION result=sent_unverified cho biết đã gửi cử chỉ, chưa chứng minh ứng dụng đích đã phản hồi. Nếu gặp scene_changed, đợi giao diện ổn định rồi yêu cầu làm mới. repeat_direct_command cho biết chưa có bản chép lời mới để cho phép cử chỉ.
- So sánh tốc độ gửi ảnh và âm thanh với cùng nội dung trên main. Đo cả độ trễ và tỷ lệ nhấn nhầm trên thiết bị trước khi phát hành.
