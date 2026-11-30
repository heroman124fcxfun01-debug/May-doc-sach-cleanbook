# Văn Âm — Đọc Sách & Sách Nói Ngoại Tuyến (VieNeu-TTS v3 Nano & Turbo)

Ứng dụng Android (Kotlin + Jetpack Compose + Material 3) hỗ trợ nhập sách **EPUB, PDF, TXT**, đọc sách kèm **sáng chữ đồng bộ từng câu**, **Phòng thu nhân bản giọng nói tức thì** từ 3–8 giây ghi âm mẫu bằng **VieNeu-TTS v3 Turbo (48 kHz)** & **VieNeu-TTS v3 Nano (24 kHz)**, trộn nhạc nền và xuất sách nói `.WAV`.

## Tự động tải mô hình VieNeu-TTS v3 & đóng gói APK bằng GitHub Actions

Vì trọng số ONNX của **VieNeu-TTS v3 Nano** (~280 MB), **VieNeu-TTS v3 Turbo** (~420 MB) và **MOSS Audio Tokenizer Nano** (~95 MB) có dung lượng lớn, dự án đã tích hợp sẵn quy trình CI tự động tại:

- `.github/workflows/build-vieneu-apk.yml`
- `scripts/fetch_and_prepare_models.py`

### Cách chạy tự động trên GitHub

1. Đẩy mã nguồn dự án này lên kho lưu trữ GitHub của bạn (nhấn **Push to GitHub** trong menu AI Studio hoặc `git push`).
2. Vào tab **Actions** trên GitHub -> chọn workflow **Build Văn Âm APK with VieNeu-TTS v3**.
3. Nhấn **Run workflow** và chọn gói mô hình mong muốn:
   - `nano` *(khuyên dùng cho điện thoại)*: Tự động tải `pnnbao-ump/VieNeu-TTS-v3-Nano` + `sea-g2p`, lượng tử hoá INT8 và đóng gói thẳng vào APK.
   - `turbo_int8`: Tự động tải `pnnbao-ump/VieNeu-TTS-v3-Turbo` + `OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano` + `sea-g2p`, lượng tử hoá INT8 và đóng gói vào APK.
   - `full_nano_and_turbo`: Đóng gói đầy đủ cả Nano và Turbo.
   - `lite_no_models`: Đóng gói APK siêu nhẹ (tải mô hình trực tiếp trong app từ mục **Mô hình VieNeu-TTS v3**).
4. Sau khi chạy xong, tải file `.apk` cài đặt hoàn chỉnh ngay tại mục **Artifacts** của lần chạy đó.

## Giấy phép mã nguồn mở

- **VieNeu-TTS v3 Turbo & v3 Nano** — Phạm Nguyễn Ngọc Bảo (Apache-2.0)
- **MOSS Audio Tokenizer Nano** — OpenMOSS Team (Apache-2.0)
- **sea-g2p 0.10** — Phạm Nguyễn Ngọc Bảo (Apache-2.0)
