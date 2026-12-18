# Điều khiển bằng giọng nói trong chế độ mô tả màn hình

Tính năng thử nghiệm, mặc định tắt. Dùng Android 11 trở lên, Gemini API Key và một trong ba mô hình Gemini Live 1, Gemini 4 Live hoặc Gemini Live Duplex 1. AI Studio WebView, camera và các chế độ dịch giữ nguyên chức năng cũ.

## Bắt đầu

1. Chọn mô tả thời gian thực, mở **Giọng & lời nhắc mô tả trực tiếp**.
2. Bật **Điều khiển màn hình bằng giọng nói**. Ứng dụng chọn micro, bỏ chọn camera và ẩn lời nhắc mô tả. Phiên điều khiển chỉ khai báo công cụ, không gửi lời nhắc mặc định, tùy chỉnh hay yêu cầu tự mô tả định kỳ. Tắt điều khiển để dùng lại lời nhắc đã lưu. Trong cài đặt trợ năng, bật **Gemini Live – Điều khiển màn hình** rồi quay về ứng dụng, bấm OK. Nếu cần, mở lại hộp thoại để kiểm tra thiết lập.
3. Bắt đầu phiên mới, cấp quyền micro và chia sẻ toàn màn hình. Mở ứng dụng cần thao tác. Chủ động hỏi “Trên màn hình có gì?” hoặc nói “Nhấn Open”, “Bấm nút Mở”, “Cuộn xuống”, “Cuộn lên” hoặc “Quay lại”. Có thể thử “Nhấn nút đó” nếu AI vừa nhắc đúng một nút trong bản đồ.
4. Chọn **Dừng** trên thông báo để kết thúc phiên ngay trên máy. Tắt tùy chọn trong hộp thoại nếu không muốn sử dụng cho phiên kế tiếp. Có thể thu hồi quyền dịch vụ trong cài đặt Trợ năng.

## Giới hạn

- Bản thử dùng chữ trên một dòng OCR riêng. Các nhãn hỗ trợ gồm Open/Mở, Close/Đóng, Cancel/Hủy, Back/Quay lại, Play/Phát, Pause/Tạm dừng, Search/Tìm kiếm, Settings/Cài đặt, Help/Trợ giúp, Home/Trang chủ, Menu, Show more/Xem thêm, Details/Chi tiết, Previous/Trước, Next/Tiếp theo. Nói đúng nhãn hiển thị. Chưa hỗ trợ biểu tượng không chữ, kéo thả hoặc nhập liệu.
- Lệnh chỉ được xét khi lời nói đã chuyển thành văn bản khớp với yêu cầu của Gemini. Không xác thực danh tính người nói. Dùng tai nghe, tránh phát lệnh từ loa ngoài. Khi trùng nhãn, vị trí thay đổi hoặc thiếu ảnh kiểm tra, hãy chờ màn hình ổn định rồi thử lại. Cử chỉ hoàn tất chưa chứng minh ứng dụng đích đã phản hồi.
- Dịch vụ nhận sự kiện cửa sổ và cử chỉ. Khi tính năng bật, ảnh mô tả và âm thanh vẫn truyền tới Gemini. Sơ đồ OCR và ảnh kiểm tra trước thao tác được xử lý trên điện thoại. Tránh màn hình có dữ liệu riêng tư, thanh toán, cấp quyền hoặc giao dịch. OCR không xác định chắc chắn một dòng chữ là nút. Khóa máy, phóng đại, ứng dụng cài đặt và màn hình bảo mật có thể chặn thao tác.
- Tính năng không yêu cầu cây trợ năng của ứng dụng đích. Không có lớp phủ. Cử chỉ tổng hợp có thể bị TalkBack chuyển thành khám phá bằng chạm. Cần thử trên đúng thiết bị trước khi dùng thường xuyên.

## Kiểm tra phiên trong nhật ký

- Phiên có điều khiển hiển thị `screenAction=true promptSource=none promptChars=0` ở dòng LIVE_READY.
- Dòng `VOICE_ACTION result=...` cho biết kết quả xử lý yêu cầu. `unsupported_command` là lệnh ngoài phạm vi hỗ trợ, `repeat_direct_command` là chưa khớp lời nói, `missing_or_ambiguous` là không xác định được một nút duy nhất. `sent_unverified` nghĩa là đã gửi thao tác và cần quan sát kết quả.
- Nếu chỉ có LIVE_READY mà không có dòng kết quả, chưa thể kết luận mô hình đã yêu cầu ứng dụng thao tác.

## Kiểm thử trước khi phát hành

- Chạy `bash gradlew testDebugUnitTest assembleDebug lintDebug`. Thử riêng cả ba model, TalkBack bật và tắt trên máy tầm trung và máy cao cấp.
- Dùng màn hình thử vẽ hai nút Open và Cancel trên Canvas không gắn node. Ghi số lần và vị trí kích hoạt. “Nhấn Open” chỉ được nhấn một lần. Hỏi “Nút Open là gì?” phải không chạm. Kiểm tra cả chữ tiếng Việt có dấu.
- Thử hai nút trùng tên, di chuyển nút, mở hộp thoại, xoay máy, khóa máy, ngắt micro, dừng phiên, ngắt mạng và kết nối lại khi lệnh đang chờ. Không được chạm nhầm hoặc lặp lại. Thử khi quyền trợ năng bị tắt và khi điều khiển tắt.
- Đối chiếu với main trên cùng thiết bị, mạng và video chuyển động trong ba lượt mười phút. Ghi số khung gửi, thời gian OCR và thời gian từ lệnh đến thao tác, P95, RAM, nhiệt độ và âm thanh. Mục tiêu giảm dưới 5% tốc độ gửi ảnh và không làm gián đoạn tiếng. Đây là chỉ tiêu, chưa phải kết quả đo.
