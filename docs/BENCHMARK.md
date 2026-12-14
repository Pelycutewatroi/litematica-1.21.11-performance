# Benchmark Litematica 0.26.17

## Nguồn và JAR đối chứng

| Thành phần | Phiên bản hoặc mã xác định |
| --- | --- |
| Minecraft | 1.21.11 |
| Litematica upstream | [d1bd3ea91bd32c42a8dbecd0ab64385027f63d6d](https://github.com/sakura-ryoko/litematica/commit/d1bd3ea91bd32c42a8dbecd0ab64385027f63d6d) |
| JAR dùng để đo | [Modrinth GonKJCVX](https://modrinth.com/mod/litematica/version/GonKJCVX) |
| SHA-256 JAR Modrinth | `7524ec104cc062ba7f599e9de53f0f609af24e7780f1e7569c671c47ef09b976` |
| Artifact của chính upstream | [Run 46527153046](https://github.com/sakura-ryoko/litematica/actions/runs/46527153046/artifacts/15430632336) |
| SHA-256 JAR artifact upstream | `6748147965a11574b67647da80eab398ee8c0d569ad85daef6188fa0c49569dc` |
| Java chạy game | Temurin 21 |
| Fabric Loader | 0.19.5 |
| MaLiLib | [0.27.21, LqY0Qpks](https://modrinth.com/mod/malilib/version/LqY0Qpks) |
| Fabric API | [0.141.3+1.21.11, i5tSkVBH](https://modrinth.com/mod/fabric-api/version/i5tSkVBH) |

Upstream không có tag 0.26.17. Run upstream dùng đúng commit ở bảng. Hai JAR có cùng tập 689 tệp, gồm 489 class trùng byte. 118 tệp văn bản chênh kiểu xuống dòng CRLF/LF. Phép đo tải JAR Modrinth nguyên bản và xác minh SHA-256 trước khi chạy.

## Phương pháp

Dùng workflow `litematica-benchmark.yml` trên GitHub Actions. Job đặt hai CPU logic bằng `taskset` và `ActiveProcessorCount=2`, heap 512–2.048 MiB, độ phân giải 960 × 540 và tắt VSync. Scene sinh từ mã nguồn trong `bench/`. Mỗi phép đo chạy một JVM riêng trên world phẳng có seed cố định. Bản đo chính dùng `en_us` nhất quán. Backend OpenGL của runner đã quan sát là Mesa llvmpipe. Khi có dữ liệu với backend khác, báo cáo theo từng backend.

Chạy ở chế độ `smoke` để xác minh luồng đo. Chế độ `full` có ba JVM độc lập cho mỗi scene. Khi chạy cặp, đổi thứ tự JAR chính thức và ứng viên giữa các lượt, cùng job và cùng renderer. Dùng raw frame time, bỏ giai đoạn warm-up khỏi steady-state, tính FPS bằng số frame chia tổng thời gian. 1% low là nghịch đảo thời gian trung bình của 1% frame chậm nhất. Kết quả đầu ra gồm CSV, JFR, mẫu RSS/PSS, checkpoint của renderer nếu có và ảnh ở pose cố định.

Ứng viên cần cho thấy lợi ích vượt nhiễu lặp lại. Mốc ban đầu là cải thiện ít nhất 5% về FPS hoặc frame time, hoặc 10% về bộ nhớ. Chỉ giữ ứng viên khi chất lượng hình ảnh, thời gian hoàn thành mesh, render mờ và tương thích không hồi quy đáng kể.

## Việt hóa

Nguồn bản dịch nằm trên nhánh [locale/vi-vn](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/tree/locale/vi-vn). Actions đã kiểm tập 1.214 khóa, JSON, placeholder, mã màu, số dòng, CRC và nội dung từng mục JAR gốc. JAR Việt hóa thử nghiệm được lắp từ JAR Modrinth bằng cách thêm duy nhất `assets/litematica/lang/vi_vn.json`. [Run kiểm chứng cấu trúc](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49233437634).
