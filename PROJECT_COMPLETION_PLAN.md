# Kế Hoạch Hoàn Thiện Toàn Bộ Dự Án PulseOJ

> **Phạm vi:** Lộ trình từ trạng thái hiện tại trên nhánh `main` (commit `074ee2d`, bao gồm **Quản lý thời gian đề thi & đồng bộ đề thời gian thực**, kịch bản E2E mới trong `FullSystemInteractiveE2ETest` từ commit `f5adf0a`, `scripts/`, `demo-samples/`, `README.md`) đến mức chạy thực tế 4 laptop qua mạng LAN, kết nối Neon PostgreSQL thật và bảo vệ đồ án cuối kỳ.

---

## 1. Hiện trạng đã đạt được (Baseline)

Toàn bộ kiến trúc 3 module (`common`, `backend`, `frontend`), tính năng **Quản lý thời gian đề thi & đồng bộ đề thời gian thực**, kịch bản kiểm thử E2E **Timed Contest & Real-Time Problem Push** (`FullSystemInteractiveE2ETest` 4/4), bộ script chạy nhanh (`scripts/`), bộ mã nguồn mẫu (`demo-samples/`), và tài liệu (`README.md`) đã được tích hợp trên `main`:

- **Module `common` & `schema.sql`**: Các DTO tuần tự hóa (`Serializable` + `serialVersionUID = 1L`), enums (`Language`, `Verdict`, `WorkerStatus`), interface RMI (`IMasterSubmissionService`, `IMasterClusterService`, `IJudgeWorkerService`, `IClientCallbackService`), `NetworkUtils` hỗ trợ lọc card mạng ảo (`utun`, `awdl`, `llw`, `bridge`, `tun`, `tap`, `veth`) và lấy địa chỉ broadcast từng subnet. Đã bổ sung `ContestStateDTO`, các trường lịch mở/đóng `availableFrom`/`availableUntil` + `isAvailableAt`/`getScheduleStatus` trong `ProblemDTO`, `getContestState()` trên `IMasterSubmissionService`, `onProblemsUpdated` / `onContestStateUpdated` trên `IClientCallbackService`, cùng cột `available_from`/`available_until` và 8 test case mỗi bài (`TWO_SUM`, `FACTORIAL`) trong `schema.sql`.
- **TV1 — Master Server & Neon DB (`backend.db`, `backend.master`, `frontend.ui.master`)**:
  - `NeonDataSourceConfig` (HikariCP + fallback Mock DB + tự nâng cấp cột `available_from`/`available_until`), `ContestantAccountDAO` (BCrypt), `ProblemDAO` (persist lịch mở/đóng, 8 seed tests cho `TWO_SUM`/`FACTORIAL`, `getAvailableProblems(long)` & `getVisibleProblems(long)`), `SubmissionDAO`.
  - `MasterSubmissionServiceImpl` & `MasterClusterServiceImpl` (đăng ký/hủy callback sớm khi login/disconnect, fallback reconnect giữa chừng, split-brain guard khi worker cũ báo trễ, quản lý khung giờ kỳ thi `startContestForMinutes`/`setContestWindow`/`extendContestMinutes`/`endContestNow`/`getContestState`, cưỡng bức hạn nộp bài theo đồng hồ server, ẩn đề trước giờ thi và đẩy cập nhật thời gian thực `broadcastProblemsAndContestState()`).
  - `MasterBackendController` tự động đồng bộ xuống Client khi CRUD đề bài/test case; `SubmissionDispatcher` (hàng đợi `LinkedBlockingQueue`, chọn Worker `IDLE` theo CPU thấp nhất, auto-failover khi rớt worker, khôi phục worker `OFFLINE -> IDLE`).
  - `MasterMainFrame` (4 tab quản trị, phát thông báo phòng thi, thanh điều khiển giờ thi trực tiếp với chip đếm ngược, `⏱ Cài Đặt Giờ Thi`, `+15 Phút`, `■ Kết Thúc Ngay`, `↻ Đồng Bộ Đề Xuống Client`) và `ProblemManagementPanel` (cột `Lịch Mở / Đóng`, preset `Mở ngay +60 phút`, `Mở sau 1 phút (Demo)`, `Xóa giới hạn`).
- **TV2 — Judge Worker & Sandbox (`backend.worker`, `frontend.ui.worker`)**:
  - `CodeSandboxExecutor` hút `stdout`/`stderr` song song chống pipe deadlock, giới hạn dung lượng output, đóng `stdin` khi rỗng, hỗ trợ Java / C++ (`-std=c++17`) / Python (`python3`/`python`), áp giới hạn RAM/Timeout và hủy toàn bộ cây tiến trình con khi TLE/abort/crash.
  - `JudgeWorkerServiceImpl` hỗ trợ `abortJob`, chống race condition khi Master giao bài liên tiếp, `WorkerMainFrame` có chế độ Demo Chậm (400ms/test) và nút giả lập sập máy chấm.
- **TV3 — Contestant Client & Bảng xếp hạng ICPC (`backend.client`, `frontend.ui.client`)**:
  - `ClientBackendController` (`fetchContestStateAsync()` và RMI off-EDT) & `ClientCallbackServiceImpl` thiết lập RMI Callback 2 chiều ngay khi đăng nhập (`onProblemsUpdated`, `onContestStateUpdated`, tiến độ test, kết quả, broadcast, scoreboard) và hủy đăng ký an toàn khi thoát.
  - `LanDiscoveryLoginDialog`, `ClientMainFrame` (đồng hồ đếm ngược đồng bộ theo server `serverClockOffsetMs`, tự nạp đề khi mở kỳ thi, tự khóa nút nộp bài khi hết giờ hoặc quá hạn từng đề mà không mất bản nháp `codeDraftCache`, banner thông báo không chặn màn hình, thanh tiến độ từng test), `ScoreboardPanel` & `IcpcScoreboardCalculator` (chuẩn ACM-ICPC).
- **TV4 — UDP Discovery, Heartbeat & Monitor (`backend.discovery`, `frontend.ui.monitor`)**:
  - `UdpDiscoveryServer` / `UdpDiscoveryClient` (UDP `:8888`), `UdpHeartbeatSender` / `UdpHeartbeatWatchdog` (UDP `:8889`, ngưỡng timeout 6 giây, xác minh `ping()` bất đồng bộ ngoài luồng nhận UDP trước khi khôi phục `OFFLINE -> IDLE`).
  - `NetworkPacketLogger`, `StressTestGenerator` (20 bài nộp đa luồng), `ClusterMonitorPanel`, `NetworkInspectorPanel`, `WorkerCardPanel`.
- **Công cụ chạy nhanh, Mẫu Demo & Tài liệu (`scripts/`, `demo-samples/`, `README.md`)**:
  - `scripts/run-tests.sh`, `scripts/run-master.sh`, `scripts/run-worker.sh`, `scripts/run-client.sh` tự phát hiện JDK 17+ và hỗ trợ cả `mvn` lẫn fallback `javac --release 17` + `~/.m2/repository`.
  - `demo-samples/` gồm 24 tệp mã nguồn mẫu cho `TWO_SUM` và `FACTORIAL` (`AC`, `WA`, `CE`, `TLE` bằng Java, C++17, Python 3) cùng `demo-samples/README.md`.
  - `README.md` tài liệu đầy đủ bằng tiếng Việt (kiến trúc, `.env`, firewall/ports, quản lý giờ thi thời gian thực, demo 1 máy & 4 laptop LAN, checklist bảo vệ).
- **Kiểm định hiện có:** Chạy `./scripts/run-tests.sh --offline` biên dịch sạch cả 3 module (`common`, `backend`, `frontend`) bằng `javac --release 17` và đạt **92/92** test offline pass (`0` failed, `0` skipped/assumed; `NeonConnectionTest` bỏ qua ở chế độ offline), trong đó:
  - `FullSystemInteractiveE2ETest` (**4/4**): bao gồm kiểm thử E2E mới cho **Timed Contest & Real-Time Problem Push** (`NOT_STARTED` trả 0 đề và từ chối nộp bài; `startContestForMinutes` + `saveProblem` + `addTestCase` đẩy `onContestStateUpdated(RUNNING)` và `onProblemsUpdated` qua Reverse RMI, chấm Worker live tới `AC`; `endContestNow()` đẩy `ENDED` và khóa nộp bài).
  - `MasterRmiServicesTest` (**12/12**), `ClientNetworkCallbackTest` (**11/11**), và `CodeSandboxExecutorTest` (**15/15** với Java, C++17 `g++` và Python 3 `python3` thật).

---

## 2. Trạng thái kiểm chứng & những phần còn lại

- [ ] **Chưa chạy với Neon PostgreSQL thật:** Chưa có tệp `.env` (`NEON_DB_URL`) của người dùng tại môi trường phát triển hiện tại nên `NeonConnectionTest` và các luồng SQL thật trên Cloud DB chưa được xác minh end-to-end.
- [ ] **Chưa chạy qua Maven (`mvn`) CLI chuẩn:** Máy hiện tại chưa cài binary `mvn` nên chưa chạy `mvn clean verify` / `mvn install` (đã có `scripts/run-tests.sh` fallback `javac --release 17` pass **92/92** test offline).
- [x] **Đã test thực thi Java, C++17 và Python 3 thật trên Sandbox:** Máy hiện tại có đầy đủ JDK 17 (`javac --release 17`), `g++` (C++17) và `python3`; `CodeSandboxExecutorTest` và toàn bộ 24 tệp `demo-samples/` đều biên dịch/chạy thành công.
- [ ] **Chưa kiểm thử thủ công UI Swing & mạng LAN 4 laptop thật:** Cần mở trực tiếp các cửa sổ (`run-master.sh`, `run-worker.sh`, `run-client.sh`) trên 4 laptop qua Wi-Fi/LAN phòng lab (firewall, DHCP, ephemeral RMI callback port).
- [x] **Đã dọn dẹp worktree/nhánh WIP cũ và hoàn thiện script, bộ đề mẫu, `README.md`:** Đã prune/xóa 4 nhánh WIP (`swarm-*-1b9ef149`, `4f443310`, `e193fe81`, `668c9553`), tạo `scripts/`, `demo-samples/`, mở rộng 8 test cho `TWO_SUM` & `FACTORIAL` trong `schema.sql`, và cập nhật `README.md`.

---

## 3. Lộ trình hoàn thiện theo từng giai đoạn

### Giai đoạn 1 — Chuẩn bị môi trường & công cụ (Toolchain + `.env`)
- [ ] Cài đặt đồng bộ **JDK 17+** (và **Maven 3.9+** nếu muốn chạy `mvn` trực tiếp; nếu không có `mvn` vẫn dùng được `scripts/*.sh`) trên toàn bộ 4 laptop tham gia demo.
- [x] Xác minh **`g++` (C++17)** và **`python3`** trên môi trường kiểm thử cục bộ (đã pass `CodeSandboxExecutorTest`; lưu ý kiểm tra tương tự trên các laptop đóng vai trò **Judge Worker** trong phòng lab).
- [ ] Trên máy **Master Server** (duy nhất máy Master), tạo tệp `.env` từ `.env.example`:
  - Điền `NEON_DB_URL`, `NEON_DB_USER`, `NEON_DB_PASSWORD` (bắt buộc `sslmode=require`).
  - Đặt `PULSE_OFFLINE_MOCK_DB=false`.
  - Đảm bảo `.env` không bị commit lên Git (đã có trong `.gitignore`).

### Giai đoạn 2 — Xác minh Neon PostgreSQL thật & Maven Build
- [ ] Chạy kiểm tra kết nối và khởi tạo bảng từ `schema.sql` qua `NeonDataSourceConfig.init()` (hoặc chạy `./scripts/run-tests.sh --online` / `NeonConnectionTest` khi đã có `.env`).
- [ ] Kiểm tra tài khoản mẫu trong `schema.sql` (`student01`, `student02`) hoặc tạo tài khoản mới trực tiếp trên tab **Thí sinh (Neon DB)** của `MasterMainFrame` để chắc chắn đăng nhập BCrypt hoạt động chuẩn với PostgreSQL thật.
- [ ] Chạy full build & test bằng Maven tại thư mục gốc (khi có `mvn`):
  ```bash
  mvn clean verify
  mvn install
  ```
- [ ] Kiểm thử tính bền vững dữ liệu (Persistence): tạo thí sinh, tạo đề bài + test case ẩn + lịch mở/đóng (`available_from`/`available_until`), nộp bài, tắt `MasterAppLauncher` rồi mở lại để xác nhận toàn bộ dữ liệu và bảng xếp hạng vẫn khôi phục đầy đủ từ Neon DB.

### Giai đoạn 3 — Kiểm thử đa ngôn ngữ & Giao diện Swing (UI/UX QA)
- [x] Chạy biên dịch 3 module và toàn bộ suite kiểm thử offline (`./scripts/run-tests.sh --offline`) trên máy có đủ `javac`, `g++`, `python3` — đạt **92/92** pass (bao gồm `FullSystemInteractiveE2ETest` **4/4** với kịch bản E2E Timed Contest & Real-Time Problem Push, `MasterRmiServicesTest` **12/12**, `ClientNetworkCallbackTest` **11/11**, `CodeSandboxExecutorTest` **15/15** cho Java/C++17/Python 3, cùng `ProblemAndSubmissionDAOTest` và các suite khác).
- [ ] Khởi chạy lần lượt bằng `./scripts/run-master.sh`, `./scripts/run-worker.sh`, `./scripts/run-client.sh` để nghiệm thu trực quan toàn bộ UI Swing:
  - `MasterMainFrame`: tạo đơn lẻ & tạo hàng loạt thí sinh, cấp lại mật khẩu, khóa/mở khóa tài khoản, CRUD đề bài & test case, cấu hình **Cài Đặt Giờ Thi** / **+15 Phút** / **Kết Thúc Ngay** / **Đồng Bộ Đề Xuống Client**, gửi **Thông báo phòng thi**, kiểm tra bảng **Live Queue** và **Failover Log**.
  - `WorkerMainFrame`: bật/tắt **Chế độ Demo Chậm (400ms/test)**, quan sát `ProcessBuilder Console` và tiến độ từng test, bấm **Giả lập sập máy chấm (Kill Node)** và đóng cửa sổ gọn gàng.
  - `ClientMainFrame`: kiểm tra `LanDiscoveryLoginDialog`, đồng hồ đếm ngược đồng bộ server, tự động nhận đề mới qua callback, tự khóa nộp bài khi hết giờ nhưng vẫn giữ bản nháp code, không cắt thụt lề Python, banner thông báo không làm gián đoạn gõ code, xem lịch sử nộp bài và `ScoreboardPanel`.

### Giai đoạn 4 — Kiểm thử mạng LAN nhiều máy thật (4 Laptop)
- [ ] Chạy trên cùng mạng Wi-Fi/LAN thật (IP động DHCP):
  - **Laptop 1:** `./scripts/run-master.sh` (giữ `.env` Neon DB).
  - **Laptop 2 & 3:** `./scripts/run-worker.sh`.
  - **Laptop 4:** `./scripts/run-client.sh`.
- [ ] Mở/cho phép Firewall trên các máy cho:
  - TCP `1099` (RMI Registry) và các cổng RMI động (hoặc tắt firewall tạm thời trong mạng phòng lab khi demo).
  - UDP `8888` (Discovery Broadcast) và UDP `8889` (Heartbeat Telemetry).
- [ ] Xác minh `NetworkUtils.configureRmiHostname()` lấy đúng IP LAN (không dính `127.0.0.1` hoặc card ảo Docker/VPN).
- [ ] Test kịch bản **mất mạng / rút Wi-Fi Worker giữa chừng**:
  - Bật Demo Chậm trên Worker 1, nộp bài Java/C++ có 8 test (`TWO_SUM` / `FACTORIAL`).
  - Ngắt Worker 1 ở test ~4-5 (bằng nút Kill Node hoặc tắt app/ngắt mạng).
  - Xác nhận Master phát hiện mất nhịp tim (>6s) hoặc bắt `RemoteException`, đẩy lại bài về hàng đợi và Worker 2 chấm lại hoàn chỉnh tới `AC`, Client cập nhật đúng kết quả và Bảng xếp hạng.
- [ ] Test **khôi phục Worker**: bật lại Worker 1 -> gửi heartbeat `IDLE` -> Master ping xác minh và tự nhận lại vào cụm.
- [ ] Test **Stress Test 20 bài nộp cùng lúc** từ tab **Giám sát Cụm & UDP** -> quan sát `NetworkInspectorPanel` lọc gói `UDP Discovery`, `UDP Heartbeat`, `RMI Call`, `RMI Callback` và 2 Worker chia tải song song.

### Giai đoạn 5 — Đóng gói, Dọn dẹp Repo & Chuẩn bị Bảo vệ
- [x] Dọn các worktree và nhánh WIP cũ còn sót trên máy local (`swarm-*-1b9ef149`, `4f443310`, `e193fe81`, `668c9553`).
- [x] Tạo bộ script khởi chạy/kiểm thử nhanh (`scripts/run-tests.sh`, `scripts/run-master.sh`, `scripts/run-worker.sh`, `scripts/run-client.sh`) và hoàn thiện `README.md` hướng dẫn cài đặt, quản lý giờ thi thời gian thực & demo.
- [x] Chuẩn bị bộ đề mẫu & code test sẵn cho buổi bảo vệ: mở rộng `TWO_SUM` và `FACTORIAL` lên 8 test trong `schema.sql`/Mock DB và tạo 24 tệp mã nguồn mẫu tại `demo-samples/` (`AC`, `WA`, `CE`, `TLE` cho Java, C++17, Python 3).
- [ ] Diễn tập trọn vẹn kịch bản demo 4 laptop theo checklist trong `README.md` và `RULES_AND_TASKS.md` (Phần IV).

---

## 4. Tiêu chí nghiệm thu hoàn chỉnh (Definition of Done)

- [ ] `mvn clean verify` chạy thành công toàn bộ module (`common`, `backend`, `frontend`) với **100% test pass** (bao gồm `NeonConnectionTest` với `.env` thật và test C++/Python).
- [ ] Demo liên thông **4 máy qua LAN thật** không cần nhập tay IP (UDP `:8888` tự nhận diện), không lỗi RMI `127.0.0.1`.
- [ ] Chứng minh trực quan đủ 5 kịch bản: **Neon Cloud DB**, **RMI Callback từng test**, **ICPC Scoreboard thời gian thực**, **Stress Test 20 bài**, và **Auto-Failover khi sập Worker giữa chừng**.
