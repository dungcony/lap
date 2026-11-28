# Laptop & PC Checker

Ứng dụng desktop bằng **Java 21 (Swing + FlatLaf)** đóng gói thành **1 file `.exe` Portable** duy nhất cho Windows 10/11 (64-bit), dùng để kiểm tra phần cứng toàn diện, phát hiện linh kiện giả, đánh giá stress/đào coin/nguồn, test màn hình, test ngoại vi và kiểm tra khóa doanh nghiệp/giấy tờ.

## Tính năng chính
1. **Tổng quan & Tương thích**: Nhận diện Laptop hay PC Desktop, đọc SMBIOS/CPU/GPU/RAM/Ổ cứng/Pin; kiểm tra **GPU Fake** qua PCI Device ID & VRAM thực tế; đối chiếu cấu hình Laptop với DB mẫu offline; kiểm tra Dual-Channel, bus RAM thực tế, cân bằng CPU–GPU, PCIe lanes và công suất nguồn PSU tối thiểu.
2. **Ổ cứng / SSD**: Đọc `SMART`, số giờ chạy, `TBW`, nhiệt độ, bad sector qua `smartctl`; benchmark tốc độ đọc/ghi **uncached** (`FILE_FLAG_NO_BUFFERING`) so sánh với chuẩn NSX/giao thức; **Deep Fake-Capacity Check** (kiểu H2testw) phát hiện ổ fake dung lượng.
3. **Pin**: Đọc dung lượng thiết kế vs dung lượng sạc đầy thực tế, `% chai pin`, số lần sạc (`Cycle Count`), điện áp (trên PC Desktop hiển thị không có pin).
4. **CPU / GPU / RAM & Stress Test**: Stress đa luồng CPU + kiểm tra bit RAM off-heap + stress Direct3D 11 GPU/VRAM, biểu đồ nhiệt độ real-time, tự động ngắt bảo vệ khi quá nhiệt (`98°C`), đánh giá **chỉ số rủi ro card từng đào coin** (Core/Hotspot/VRAM delta, quạt PWM/RPM, VBIOS) và **độ ổn định điện áp PSU** (`+12V/+5V/+3.3V`).
5. **Màn hình**: Đọc thông số panel EDID/DisplayMode + trình test toàn màn hình (`Đỏ`, `Xanh lá`, `Xanh dương`, `Đen` hở sáng, `Trắng` ám màu, `Xám 50%` burn-in, `Gradient`, `Lưới kẻ`) và bảng tick Đạt/Lỗi.
6. **Ngoại vi**: Kiểm tra Device Manager/Driver/Wi-Fi + test tương tác: sơ đồ bàn phím trực quan, touchpad/chuột, loa trái/phải/stereo, thu âm & nghe lại mic với VU meter, live preview webcam (`Media Foundation`), và theo dõi cắm/rút cổng USB (**Plug & Detect**).
7. **Giấy tờ & Khóa máy**: Đọc Serial/SKU/Model, tự động copy Serial & mở trang tra cứu bảo hành/cấu hình gốc chính hãng; kiểm tra khóa **MDM/Intune**, **Windows Autopilot**, **Azure AD/Domain Join**, **Computrace/Absolute**, **BitLocker**, và **BIOS Password** (WMI Dell/Lenovo/HP hoặc hướng dẫn check tay).
8. **Driver (Kiểm tra & Cài đặt)**: Quét toàn bộ thiết bị PnP & chữ ký driver để phát hiện thiết bị thiếu driver (`Code 28`), driver lỗi (`Code 43/10/52...`), driver mặc định sai chuẩn (`Microsoft Basic Display Adapter`, PS/2 chuột cơ bản, HDAudio mặc định), giải mã `Hardware ID`; hỗ trợ cài đặt 3 lớp qua **Windows Update API**, tải & cài gói `.cab` từ **Microsoft Update Catalog**, cài từ thư mục `.inf` trên USB (`pnputil`) hoặc mở trang tải chính hãng.

## Cấu trúc mã nguồn
- `src/main/java/com/laptopchecker/`: Mã nguồn Java (UI FlatLaf, Services, SpecDatabase, Models).
- `src/main/resources/db/`: Cơ sở dữ liệu JSON nhúng (`gpus.json`, `cpus.json`, `ssds.json`, `laptops.json`).
- `native/sensor-helper/`: Helper `.NET Framework 4.8` dùng `LibreHardwareMonitorLib` xuất JSON cảm biến.
- `native/gpu-stress/`: Helper C++ Direct3D 11 ép tải GPU/VRAM và đọc DXGI adapter.
- `native/camera-helper/`: Helper C++ Windows Media Foundation stream webcam preview.
- `native/bootstrapper/`: Launcher C++ Win32 gộp runtime + app + tools thành 1 file `.exe` Portable (tự yêu cầu UAC Admin, tự giải nén tạm và dọn khi thoát).
- `.github/workflows/build-windows.yml`: Pipeline GitHub Actions build tự động ra `LaptopChecker-Portable-x64.exe`.

## Build & Kiểm thử
- Chạy unit test & đóng gói JAR cục bộ (Linux/Windows, yêu cầu JDK 21 + Maven):
  ```bash
  mvn -B clean test package
  ```
- Đẩy code lên GitHub (hoặc tạo tag `v1.0.0`): GitHub Actions trên `windows-latest` sẽ tự động biên dịch toàn bộ Java + C# + C++ + `jlink` + `smartctl` thành 1 file `LaptopChecker-Portable-x64.exe` tại mục **Artifacts** / **Releases**.
