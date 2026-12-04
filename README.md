# PulseOJ — Hệ Thống Chấm Bài Phân Tán Thời Gian Thực

> **PulseOJ** (*Real-time Callback & Heartbeat-Driven Distributed Online Judge*) là hệ thống chấm bài lập trình phân tán viết bằng **Java 17**, kết hợp **Java RMI 2 chiều (Server Push Callback)**, **UDP Broadcast Discovery**, **UDP Heartbeat Telemetry**, giao diện **Java Swing (FlatLaf + MigLayout + RSyntaxTextArea)** và cơ sở dữ liệu đám mây **Neon Serverless PostgreSQL**.

---

## 1. Tổng quan Kiến trúc (3 Modules & 4 Phân hệ)

### 1.1 Cấu trúc 3 Module Maven

| Module | Vai trò | Thành phần tiêu biểu |
| :--- | :--- | :--- |
| **`common`** | Giao ước dùng chung, không phụ thuộc UI hay DB | `Serializable` DTOs (`ProblemDTO`, `SubmissionDTO`, `JudgeResultDTO`, `ScoreboardRowDTO`, `ContestStateDTO`, ...), Enums (`Language`, `Verdict`, `WorkerStatus`), Interfaces RMI (`IMasterSubmissionService`, `IMasterClusterService`, `IJudgeWorkerService`, `IClientCallbackService`), `NetworkUtils`. |
| **`backend`** | Xử lý mạng, điều phối, sandbox, DAO (không `import javax.swing.*`) | `backend.db` (`NeonDataSourceConfig`, DAO), `backend.master` (`MasterSubmissionServiceImpl`, `SubmissionDispatcher`), `backend.worker` (`CodeSandboxExecutor`, `JudgeWorkerServiceImpl`), `backend.client` (`ClientBackendController`, `ClientCallbackServiceImpl`), `backend.discovery` (`UdpDiscovery*`, `UdpHeartbeat*`, `NetworkPacketLogger`, `StressTestGenerator`). |
| **`frontend`** | Giao diện Swing & các bộ khởi chạy ứng dụng | `MasterAppLauncher`, `WorkerAppLauncher`, `ClientAppLauncher`, cùng các panel `frontend.ui.master`, `frontend.ui.worker`, `frontend.ui.client`, `frontend.ui.monitor`. |

### 1.2 Bốn Phân hệ Chức năng

1. **Master Server & Neon PostgreSQL (`backend.db`, `backend.master`, `frontend.ui.master`):**
   - Cổng vào duy nhất tới Neon DB qua HikariCP (`sslmode=require`), băm mật khẩu thí sinh bằng **BCrypt**.
   - Điều phối bài nộp an toàn luồng với `LinkedBlockingQueue`, chọn Worker `IDLE` có `% CPU` thấp nhất, tự động thu hồi và chuyển tải (**Auto-Failover**) khi Worker mất kết nối hoặc ném `RemoteException`.
2. **Judge Worker & Isolated Sandbox (`backend.worker`, `frontend.ui.worker`):**
   - Dùng `ProcessBuilder` tạo thư mục tạm cô lập, biên dịch & chạy **Java 17**, **C++17 (`g++`)**, **Python 3**.
   - Hút `stdout`/`stderr` song song chống pipe deadlock, đóng `stdin` đúng chuẩn, cưỡng bức hủy cây tiến trình con khi **TLE** hoặc **Abort**, hỗ trợ **Chế độ Demo Chậm (400ms/test)** và nút **Giả lập sập máy chấm**.
3. **Contestant Client & Live ICPC Scoreboard (`backend.client`, `frontend.ui.client`):**
   - Đăng ký `IClientCallbackService` ngay khi đăng nhập để nhận **RMI Callback 2 chiều**: tiến độ từng test case, kết quả chấm, thông báo phòng thi và **Bảng xếp hạng ACM-ICPC** cập nhật đồng loạt theo thời gian thực.
4. **UDP Discovery, Heartbeat & Cluster Monitor (`backend.discovery`, `frontend.ui.monitor`):**
   - Tự động quét tìm Master trong mạng LAN qua **UDP Broadcast (`:8888`)** (bỏ qua card mạng ảo `utun`, `awdl`, `docker`, `vmnet`, ... qua `NetworkUtils`).
   - Giám sát nhịp tim `% CPU` / `RAM trống` qua **UDP (`:8889`)** mỗi 2 giây, đánh dấu `OFFLINE` sau 6 giây mất tín hiệu và xác minh `ping()` trước khi phục hồi `OFFLINE -> IDLE`.
   - Tích hợp **Network Packet Inspector** và **Stress Test (20 bài nộp đa luồng)**.

---

## 2. Yêu cầu Môi trường (Prerequisites)

- **Tất cả các máy (Master, Worker, Client):**
  - **JDK 17+** (các script trong `scripts/` tự động phát hiện `JAVA_HOME`, `javac` trên `PATH`, `/usr/libexec/java_home` trên macOS, hoặc JRE/JDK tích hợp trong IDE như Antigravity / VS Code RedHat Java).
  - **Maven 3.9+** là **tùy chọn**: nếu máy chưa cài `mvn`, các script `scripts/*.sh` tự động fallback sang `javac --release 17` kết hợp các thư viện đã lưu tại `~/.m2/repository`.
- **Chỉ riêng các máy chạy Judge Worker:**
  - **`g++`** hỗ trợ `-std=c++17` (để chấm C++).
  - **`python3`** (hoặc `python` trên Windows, để chấm Python 3).

Kiểm tra nhanh công cụ trên máy hiện tại:
```bash
./scripts/run-tests.sh
```

---

## 3. Cấu hình `.env` (Neon PostgreSQL & Chế độ Mock Offline)

> **Quy tắc bảo mật:** Chỉ **duy nhất máy Master Server** cần tệp `.env` và kết nối tới Neon PostgreSQL. Không sao chép `.env` sang máy Worker hay Client, và không commit `.env` lên Git.

### 3.1 Kết nối Neon Serverless PostgreSQL (Chế độ thật)

Sao chép `.env.example` thành `.env` ở thư mục gốc dự án:
```bash
cp .env.example .env
```

Điền thông tin từ Neon Console (bắt buộc giữ `sslmode=require`):
```env
NEON_DB_URL=jdbc:postgresql://ep-your-endpoint.ap-southeast-1.aws.neon.tech/pulseoj?sslmode=require
NEON_DB_USER=pulseoj_owner
NEON_DB_PASSWORD=your_neon_db_password_here

PULSE_RMI_PORT=1099
PULSE_UDP_DISCOVERY_PORT=8888
PULSE_UDP_HEARTBEAT_PORT=8889

PULSE_OFFLINE_MOCK_DB=false
```

Khi khởi chạy `MasterAppLauncher`, `NeonDataSourceConfig.init()` tự động đọc `.env` và khởi tạo bảng + dữ liệu mẫu từ `schema.sql`.

### 3.2 Chế độ Offline / In-Memory Mock DB

Nếu không có Internet hoặc đặt `PULSE_OFFLINE_MOCK_DB=true` (hoặc truyền cờ `--offline` cho script Master), Master tự động chuyển sang kho dữ liệu giả lập trong bộ nhớ với dữ liệu sẵn có:
- **Tài khoản mẫu:** `student01`, `student02`, `student03` — mật khẩu: `password123`
- **Đề bài mẫu:** `TWO_SUM` (`A + B`) và `FACTORIAL` (`N!`)

---

## 4. Cổng Mạng & Quy tắc Firewall

Đảm bảo các cổng sau không bị chặn giữa các máy trong cùng mạng LAN/Wi-Fi:

| Giao thức & Cổng | Hướng kết nối | Chức năng |
| :--- | :--- | :--- |
| **TCP `1099`** | Worker & Client -> Master | RMI Registry chính |
| **TCP động (Ephemeral)** | Master <-> Worker, Master <-> Client | Stub RMI từ xa (`IJudgeWorkerService`, `IClientCallbackService`) |
| **UDP `8888`** | Worker & Client -> Broadcast LAN `->` Master | Tự động quét tìm IP Master (`PULSE_OJ_DISCOVER_REQ` / `PULSE_OJ_MASTER_RES`) |
| **UDP `8889`** | Worker -> Master | Gửi nhịp tim phần cứng `% CPU / Free RAM` mỗi 2 giây |

**Gợi ý cấu hình Firewall khi Demo:**
- **macOS:** Vào *System Settings -> Network -> Firewall* — cho phép ứng dụng Java (`java`) nhận kết nối đến, hoặc tắt tạm Firewall khi chạy trong mạng LAN phòng lab.
- **Windows:** Cho phép `javaw.exe` / `java.exe` trên **Private Network** (hoặc mở inbound TCP `1099`, UDP `8888`, UDP `8889`, hoặc tạm tắt Windows Defender Firewall cho profile mạng phòng thi).
- **Lưu ý IP RMI:** Cả 3 launcher đều gọi `NetworkUtils.configureRmiHostname()` ngay đầu `main()` để tự chọn IP LAN thật và tránh lỗi `127.0.0.1` (`Connection refused`) khi gọi callback giữa các máy.

---

## 5. Hướng dẫn Khởi chạy & Demo

### 5.1 Chạy kiểm thử tự động

```bash
# Mặc định: biên dịch 3 module và chạy toàn bộ test offline (bỏ qua NeonConnectionTest)
./scripts/run-tests.sh

# Chạy toàn bộ test kể cả NeonConnectionTest (yêu cầu .env hợp lệ & Internet)
./scripts/run-tests.sh --online

# Chạy riêng một lớp test
./scripts/run-tests.sh --test CodeSandboxExecutorTest
```

Nếu máy đã cài Maven, bạn cũng có thể chạy trực tiếp:
```bash
mvn clean verify
```

### 5.2 Chạy Demo trên 1 máy (Single-Machine Local Demo)

Mở 3 cửa sổ terminal tại thư mục gốc dự án:

1. **Terminal 1 — Master Server:**
   ```bash
   ./scripts/run-master.sh           # Dùng Neon DB nếu có .env, hoặc thêm --offline
   ```
2. **Terminal 2 — Judge Worker:**
   ```bash
   ./scripts/run-worker.sh
   ```
   Trên UI Worker, bấm **Tự động quét LAN** (hoặc dùng `127.0.0.1:1099` nếu loopback) để đăng ký vào Master.
3. **Terminal 3 — Contestant Client:**
   ```bash
   ./scripts/run-client.sh
   ```
   Bấm **Tự động quét tìm Master trong LAN**, đăng nhập bằng `student01` / `password123` (hoặc tài khoản vừa tạo trên Master).

> Bạn có thể mở thêm một cửa sổ `./scripts/run-worker.sh` thứ hai trên cùng máy để thử nghiệm kịch bản chia tải và Auto-Failover cục bộ.

### 5.3 Chạy Demo 4 Laptop qua Mạng LAN Thật

1. Kết nối cả **4 laptop** vào cùng một mạng Wi-Fi/LAN (không bật AP/Client Isolation trên router).
2. **Laptop 1 (Giáo viên / Master):**
   - Đặt file `.env` kết nối Neon PostgreSQL tại thư mục gốc.
   - Chạy `./scripts/run-master.sh`.
   - Kiểm tra trên giao diện Master: RMI `:1099`, UDP Discovery `:8888`, UDP Heartbeat `:8889` đều sẵn sàng; kiểm tra IP LAN hiển thị đúng dải Wi-Fi/LAN.
3. **Laptop 2 & Laptop 3 (Judge Workers):**
   - Đảm bảo đã cài JDK 17+, `g++`, `python3`. Không cần `.env`.
   - Chạy `./scripts/run-worker.sh` trên mỗi máy -> Worker tự quét UDP `:8888`, tìm IP Laptop 1, đăng ký RMI và gửi nhịp tim CPU/RAM mỗi 2 giây.
4. **Laptop 4 (Thí sinh / Contestant Client):**
   - Không cần `.env`.
   - Chạy `./scripts/run-client.sh` -> bấm **Quét tìm Master trong LAN** -> đăng nhập bằng tài khoản tạo trên Laptop 1.

---

## 6. Checklist Kịch bản Bảo vệ Đồ án

Sử dụng bộ mã nguồn dựng sẵn tại [`demo-samples/`](demo-samples/README.md) trong buổi bảo vệ:

- [ ] **1. Neon Cloud DB & BCrypt:** Trên Laptop 1 (tab *Thí sinh*), tạo mới tài khoản thí sinh -> đăng nhập thành công từ Laptop 4; thử **Khóa tài khoản** -> Laptop 4 bị từ chối đăng nhập. Tắt và mở lại Master để chứng minh dữ liệu được lưu bền vững trên Neon DB.
- [ ] **2. Sandbox Đa ngôn ngữ & 4 Verdict (`CE`, `WA`, `TLE`, `AC`):** Nộp lần lượt các file mẫu trong `demo-samples/two-sum/` và `demo-samples/factorial/` bằng Java, C++17 và Python 3.
- [ ] **3. RMI Callback từng Test Case & ICPC Scoreboard:** Bật **Chế độ Demo Chậm (400ms/test)** trên Worker, nộp bài `AC` -> chỉ ra thanh tiến trình trên Client nhảy từng test `1/8 -> 8/8` theo thời gian thực và bảng xếp hạng ACM-ICPC tự động cập nhật.
- [ ] **4. Network Packet Inspector & Stress Test 20 bài:** Vào tab *Giám sát Cụm & UDP* trên Master, bật lọc `UDP Discovery` / `UDP Heartbeat` / `RMI Call` / `RMI Callback`, bấm **Bắn 20 bài nộp cùng lúc** -> quan sát hàng đợi `Live Queue` và 2 Worker chia tải song song.
- [ ] **5. Auto-Failover & Tự phục hồi Worker:** Bật **Demo Chậm** trên Worker 1, nộp bài `AC`; khi Worker 1 đang chấm đến test ~4–5, bấm **Giả lập sập máy chấm (Kill Node)** (hoặc tắt ứng dụng Worker 1). Quan sát Watchdog phát hiện mất nhịp tim (>6 giây) / `RemoteException`, đẩy bài về hàng đợi và Worker 2 chấm lại tới `AC`. Sau đó bật lại Worker 1 để chứng minh Master tự ping xác minh và nhận lại Worker (`OFFLINE -> IDLE`).
