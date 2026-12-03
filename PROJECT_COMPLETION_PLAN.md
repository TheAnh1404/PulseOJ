# Kế Hoạch Hoàn Thiện Toàn Bộ Dự Án PulseOJ

> **Phạm vi:** Lộ trình từ trạng thái hiện tại trên nhánh `main` (commit `e137d61`) đến mức sẵn sàng chạy thực tế nhiều máy qua mạng LAN, kết nối Neon PostgreSQL thật và bảo vệ đồ án cuối kỳ.

---

## 1. Hiện trạng đã đạt được (Baseline)

Toàn bộ kiến trúc 3 module (`common`, `backend`, `frontend`) và 4 phân hệ đã được tích hợp trên `main`:

- **Module `common`**: Các DTO tuần tự hóa (`Serializable` + `serialVersionUID = 1L`), enums (`Language`, `Verdict`, `WorkerStatus`), interface RMI (`IMasterSubmissionService`, `IMasterClusterService`, `IJudgeWorkerService`, `IClientCallbackService`), và `NetworkUtils` hỗ trợ lọc card mạng ảo (`utun`, `awdl`, `llw`, `bridge`, `tun`, `tap`, `veth`) và lấy địa chỉ broadcast từng subnet.
- **TV1 — Master Server & Neon DB (`backend.db`, `backend.master`, `frontend.ui.master`)**:
  - `NeonDataSourceConfig` (HikariCP + fallback Mock DB), `ContestantAccountDAO` (BCrypt), `ProblemDAO`, `SubmissionDAO`.
  - `MasterSubmissionServiceImpl` & `MasterClusterServiceImpl` (đăng ký/hủy callback sớm khi login/disconnect, fallback reconnect giữa chừng, split-brain guard khi worker cũ báo trễ).
  - `SubmissionDispatcher` (hàng đợi `LinkedBlockingQueue`, chọn Worker `IDLE` theo CPU thấp nhất, auto-failover khi rớt worker, khôi phục worker `OFFLINE -> IDLE`).
  - `MasterMainFrame` với 4 tab quản trị và phát thông báo phòng thi.
- **TV2 — Judge Worker & Sandbox (`backend.worker`, `frontend.ui.worker`)**:
  - `CodeSandboxExecutor` hút `stdout`/`stderr` song song chống pipe deadlock, giới hạn dung lượng output, đóng `stdin` khi rỗng, hỗ trợ Java / C++ (`-std=c++17`) / Python (`python3`/`python`), áp giới hạn RAM/Timeout và hủy toàn bộ cây tiến trình con khi TLE/abort/crash.
  - `JudgeWorkerServiceImpl` hỗ trợ `abortJob`, chống race condition khi Master giao bài liên tiếp, `WorkerMainFrame` có chế độ Demo Chậm (400ms/test) và nút giả lập sập máy chấm.
- **TV3 — Contestant Client & Bảng xếp hạng ICPC (`backend.client`, `frontend.ui.client`)**:
  - `ClientBackendController` & `ClientCallbackServiceImpl` thiết lập RMI Callback 2 chiều ngay khi đăng nhập và hủy đăng ký an toàn khi thoát.
  - `LanDiscoveryLoginDialog`, `ClientMainFrame` (giữ bản nháp theo bài/ngôn ngữ, banner thông báo không chặn màn hình, thanh tiến độ từng test), `ScoreboardPanel` & `IcpcScoreboardCalculator` (chuẩn ACM-ICPC).
- **TV4 — UDP Discovery, Heartbeat & Monitor (`backend.discovery`, `frontend.ui.monitor`)**:
  - `UdpDiscoveryServer` / `UdpDiscoveryClient` (UDP `:8888`), `UdpHeartbeatSender` / `UdpHeartbeatWatchdog` (UDP `:8889`, ngưỡng timeout 6 giây, xác minh `ping()` bất đồng bộ ngoài luồng nhận UDP trước khi khôi phục `OFFLINE -> IDLE`).
  - `NetworkPacketLogger`, `StressTestGenerator` (20 bài nộp đa luồng), `ClusterMonitorPanel`, `NetworkInspectorPanel`, `WorkerCardPanel`.
- **Kiểm định hiện có:** Biên dịch `javac --release 17` không lỗi/cảnh báo; **83/83** test offline & E2E (`ContestantAccountDAOTest`, `ProblemAndSubmissionDAOTest`, `MasterRmiServicesTest`, `SubmissionDispatcherTest`, `CodeSandboxExecutorTest`, `JudgeWorkerServiceImplTest`, `ClientNetworkCallbackTest`, `IcpcScoreboardCalculatorTest`, `UdpDiscoveryAndHeartbeatTest`, `FullSystemInteractiveE2ETest`) đã pass trong cùng 1 JVM.

---

## 2. Những phần còn thiếu / chưa kiểm chứng thực tế

1. **Chưa chạy với Neon PostgreSQL thật:** Chưa có tệp `.env` (`NEON_DB_URL`) tại môi trường phát triển hiện tại nên `NeonConnectionTest` và các luồng SQL thật trên Cloud DB chưa được xác minh end-to-end.
2. **Chưa chạy qua Maven (`mvn`) chuẩn:** Máy hiện tại chưa cài Maven nên chưa chạy `mvn clean verify` / `mvn install` / `mvn -pl frontend exec:java`.
3. **Chưa test thực thi C++ và Python thật trên Worker:** Máy hiện tại thiếu `g++` và `python3`, nên mới kiểm thử sandbox với Java.
4. **Chưa kiểm thử thủ công UI Swing & mạng LAN nhiều máy thật:** Cần mở trực tiếp 3 cửa sổ (`MasterAppLauncher`, `WorkerAppLauncher`, `ClientAppLauncher`) và test qua Wi-Fi/LAN thực tế (firewall, DHCP, ephemeral RMI callback port).
5. **Chưa dọn nhánh/worktree tạm và chưa có hướng dẫn/script chạy nhanh khi demo.**

---

## 3. Lộ trình hoàn thiện theo từng giai đoạn

### Giai đoạn 1 — Chuẩn bị môi trường & công cụ (Toolchain + `.env`)
- [ ] Cài đặt đồng bộ **JDK 17+** và **Maven 3.9+** trên các máy tham gia chạy/demo.
- [ ] Cài đặt **`g++` (hỗ trợ C++17)** và **`python3`** trên tất cả máy đóng vai trò **Judge Worker**.
- [ ] Trên máy **Master Server** (duy nhất máy Master), tạo tệp `.env` từ `.env.example`:
  - Điền `NEON_DB_URL`, `NEON_DB_USER`, `NEON_DB_PASSWORD` (bắt buộc `sslmode=require`).
  - Đặt `PULSE_OFFLINE_MOCK_DB=false`.
  - Đảm bảo `.env` không bị commit lên Git (đã có trong `.gitignore`).

### Giai đoạn 2 — Xác minh Neon PostgreSQL thật & Maven Build
- [ ] Chạy kiểm tra kết nối và khởi tạo bảng từ `schema.sql` qua `NeonDataSourceConfig.init()` (hoặc chạy `NeonConnectionTest`).
- [ ] Kiểm tra tài khoản mẫu trong `schema.sql` (`student01`, `student02`) hoặc tạo tài khoản mới trực tiếp trên tab **Thí sinh (Neon DB)** của `MasterMainFrame` để chắc chắn đăng nhập BCrypt hoạt động chuẩn với PostgreSQL thật.
- [ ] Chạy full build & test bằng Maven tại thư mục gốc:
  ```bash
  mvn clean verify
  mvn install
  ```
- [ ] Kiểm thử tính bền vững dữ liệu (Persistence): tạo thí sinh, tạo đề bài + test case ẩn, nộp bài, tắt `MasterAppLauncher` rồi mở lại để xác nhận toàn bộ dữ liệu và bảng xếp hạng vẫn khôi phục đầy đủ từ Neon DB.

### Giai đoạn 3 — Kiểm thử đa ngôn ngữ & Giao diện Swing (UI/UX QA)
- [ ] Chạy `CodeSandboxExecutorTest` trên máy có đủ `javac`, `g++`, `python3` để xác nhận chấm **Java, C++17, Python** với đủ 5 verdict (`AC`, `WA`, `TLE`, `CE`, `RE`) và giới hạn bộ nhớ.
- [ ] Khởi chạy lần lượt trên 1 máy để nghiệm thu trực quan toàn bộ UI:
  1. `mvn -pl frontend exec:java` (`MasterAppLauncher`)
  2. `WorkerAppLauncher` (khởi chạy từ IDE hoặc classpath Maven)
  3. `ClientAppLauncher` (khởi chạy từ IDE hoặc classpath Maven)
- [ ] Kiểm tra từng điểm UX quan trọng trên giao diện:
  - `MasterMainFrame`: tạo đơn lẻ & tạo hàng loạt thí sinh, cấp lại mật khẩu, khóa/mở khóa tài khoản (test bị chặn đăng nhập), CRUD đề bài & test case, gửi **Thông báo phòng thi**, kiểm tra bảng **Live Queue** và **Failover Log**.
  - `WorkerMainFrame`: bật/tắt **Chế độ Demo Chậm (400ms/test)**, quan sát `ProcessBuilder Console` và tiến độ từng test, bấm **Giả lập sập máy chấm (Kill Node)** và đóng cửa sổ gọn gàng.
  - `ClientMainFrame`: kiểm tra `LanDiscoveryLoginDialog` (lỗi sai mật khẩu, tài khoản bị khóa, tìm Master), giữ bản nháp code khi chuyển bài/ngôn ngữ, không cắt thụt lề Python, banner thông báo giáo viên không làm gián đoạn gõ code, xem lịch sử nộp bài và cập nhật `ScoreboardPanel`.

### Giai đoạn 4 — Kiểm thử mạng LAN nhiều máy thật (4 Laptop)
- [ ] Chạy trên cùng mạng Wi-Fi/LAN thật (IP động DHCP):
  - **Laptop 1:** `MasterAppLauncher` (giữ `.env` Neon DB).
  - **Laptop 2 & 3:** `WorkerAppLauncher`.
  - **Laptop 4:** `ClientAppLauncher`.
- [ ] Mở/cho phép Firewall trên các máy cho:
  - TCP `1099` (RMI Registry) và các cổng RMI động (hoặc tắt firewall tạm thời trong mạng phòng lab khi demo).
  - UDP `8888` (Discovery Broadcast) và UDP `8889` (Heartbeat Telemetry).
- [ ] Xác minh `NetworkUtils.configureRmiHostname()` lấy đúng IP LAN (không dính `127.0.0.1` hoặc card ảo Docker/VPN).
- [ ] Test kịch bản **mất mạng / rút Wi-Fi Worker giữa chừng**:
  - Bật Demo Chậm trên Worker 1, nộp bài Java/C++ có ~10 test.
  - Ngắt Worker 1 ở test ~4-5 (bằng nút Kill Node hoặc tắt app/ngắt mạng).
  - Xác nhận Master phát hiện mất nhịp tim (>6s) hoặc bắt `RemoteException`, đẩy lại bài về hàng đợi và Worker 2 chấm lại hoàn chỉnh tới `AC`, Client cập nhật đúng kết quả và Bảng xếp hạng.
- [ ] Test **khôi phục Worker**: bật lại Worker 1 -> gửi heartbeat `IDLE` -> Master ping xác minh và tự nhận lại vào cụm.
- [ ] Test **Stress Test 20 bài nộp cùng lúc** từ tab **Giám sát Cụm & UDP** -> quan sát `NetworkInspectorPanel` lọc gói `UDP Discovery`, `UDP Heartbeat`, `RMI Call`, `RMI Callback` và 2 Worker chia tải song song.

### Giai đoạn 5 — Đóng gói, Dọn dẹp Repo & Chuẩn bị Bảo vệ
- [ ] Dọn các worktree và nhánh WIP cũ còn sót trên máy local (nếu không còn dùng):
  ```bash
  git worktree prune
  ```
  và xóa các nhánh `swarm-*-1b9ef149`, `4f443310`, `e193fe81`, `668c9553`.
- [ ] (Khuyến nghị) Tạo script khởi chạy nhanh (`scripts/run-master.sh`, `scripts/run-worker.sh`, `scripts/run-client.sh` hoặc bản `.bat`/Maven profile) và cập nhật `README.md` ở thư mục gốc hướng dẫn cài đặt & demo.
- [ ] Chuẩn bị bộ đề mẫu & code test sẵn cho buổi bảo vệ:
  - Bài `TWO_SUM` / `FACTORIAL` (có 8–10 test để demo tiến độ mượt).
  - 4 đoạn code mẫu của thí sinh: `AC`, `WA`, `CE`, `TLE` (`while(true)`).
- [ ] Diễn tập trọn vẹn kịch bản demo theo đúng thứ tự trong `RULES_AND_TASKS.md` (Phần IV).

---

## 4. Tiêu chí nghiệm thu hoàn chỉnh (Definition of Done)

- [ ] `mvn clean verify` chạy thành công toàn bộ module (`common`, `backend`, `frontend`) với **100% test pass** (bao gồm `NeonConnectionTest` với `.env` thật và test C++/Python).
- [ ] Demo liên thông **4 máy qua LAN thật** không cần nhập tay IP (UDP `:8888` tự nhận diện), không lỗi RMI `127.0.0.1`.
- [ ] Chứng minh trực quan đủ 5 kịch bản: **Neon Cloud DB**, **RMI Callback từng test**, **ICPC Scoreboard thời gian thực**, **Stress Test 20 bài**, và **Auto-Failover khi sập Worker giữa chừng**.
