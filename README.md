# Robo – Robot trò chuyện bằng giọng nói

Chạm vào robot để nói. Robot nghe (tiếng Việt), hỏi AI Gemini (có tìm kiếm Google) rồi đọc câu trả lời,
mặt robot đổi biểu cảm, phụ đề hiện bên dưới. Nhấn giữ robot để nhập API key / đổi model.

## Lấy file APK bằng GitHub (miễn phí)
1. Tạo repository mới trên github.com, tải toàn bộ thư mục này lên (giữ nguyên thư mục `.github`).
2. Vào tab **Actions** → workflow **Build APK** sẽ tự chạy (hoặc bấm *Run workflow*).
3. Khi chạy xong (~5 phút), mở lần chạy đó → mục **Artifacts** → tải **Robo-apk** (file zip chứa `app-debug.apk`).

## Hoặc dùng Android Studio
Mở thư mục này → Build → Build App Bundle(s)/APK(s) → Build APK(s).

## Dùng app
- Lấy API key miễn phí: https://aistudio.google.com/apikey
- Lần đầu mở app sẽ hỏi API key. Cho phép quyền micro.
- Cần ứng dụng Google trên máy (để nhận dạng giọng nói) và giọng đọc tiếng Việt
  (Cài đặt → Chuyển văn bản thành giọng nói → Google → cài dữ liệu tiếng Việt).
