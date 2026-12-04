# PulseOJ Demo Samples

Bộ mã nguồn mẫu sẵn sàng copy-paste vào **Contestant Client** để trình diễn đầy đủ 4 trạng thái chấm bài (`AC`, `WA`, `CE`, `TLE`) trên cả 3 ngôn ngữ (**Java 17+**, **C++17**, **Python 3**) cho hai bài thi mặc định trong `schema.sql`.

> **Lưu ý Sandbox:** Với ngôn ngữ **Java**, Worker luôn lưu tệp thành `Main.java` và thực thi lớp `Main` — giữ nguyên tên lớp `public class Main` khi copy vào trình soạn thảo.

## 1. Danh sách tệp mẫu

| Bài thi | Verdict | Java (`Main.java`) | C++17 (`solution.cpp`) | Python 3 (`solution.py`) |
| :--- | :--- | :--- | :--- | :--- |
| **TWO_SUM** (`A + B`) | `AC` | [two-sum/Main_AC.java](two-sum/Main_AC.java) | [two-sum/solution_AC.cpp](two-sum/solution_AC.cpp) | [two-sum/solution_AC.py](two-sum/solution_AC.py) |
| **TWO_SUM** (`A - B`) | `WA` | [two-sum/Main_WA.java](two-sum/Main_WA.java) | [two-sum/solution_WA.cpp](two-sum/solution_WA.cpp) | [two-sum/solution_WA.py](two-sum/solution_WA.py) |
| **TWO_SUM** (lỗi cú pháp) | `CE` | [two-sum/Main_CE.java](two-sum/Main_CE.java) | [two-sum/solution_CE.cpp](two-sum/solution_CE.cpp) | [two-sum/solution_CE.py](two-sum/solution_CE.py) |
| **TWO_SUM** (vòng lặp vô hạn) | `TLE` | [two-sum/Main_TLE.java](two-sum/Main_TLE.java) | [two-sum/solution_TLE.cpp](two-sum/solution_TLE.cpp) | [two-sum/solution_TLE.py](two-sum/solution_TLE.py) |
| **FACTORIAL** (`N!`) | `AC` | [factorial/Main_AC.java](factorial/Main_AC.java) | [factorial/solution_AC.cpp](factorial/solution_AC.cpp) | [factorial/solution_AC.py](factorial/solution_AC.py) |
| **FACTORIAL** (thiếu bước `N`) | `WA` | [factorial/Main_WA.java](factorial/Main_WA.java) | [factorial/solution_WA.cpp](factorial/solution_WA.cpp) | [factorial/solution_WA.py](factorial/solution_WA.py) |
| **FACTORIAL** (lỗi cú pháp) | `CE` | [factorial/Main_CE.java](factorial/Main_CE.java) | [factorial/solution_CE.cpp](factorial/solution_CE.cpp) | [factorial/solution_CE.py](factorial/solution_CE.py) |
| **FACTORIAL** (vòng lặp vô hạn) | `TLE` | [factorial/Main_TLE.java](factorial/Main_TLE.java) | [factorial/solution_TLE.cpp](factorial/solution_TLE.cpp) | [factorial/solution_TLE.py](factorial/solution_TLE.py) |

## 2. Gợi ý trình tự demo nhanh

1. **Test `CE` (`Main_CE.java` / `solution_CE.cpp` / `solution_CE.py`):** Quan sát thông báo lỗi biên dịch trả về tức thì qua RMI Callback (không tăng penalty ICPC theo luật).
2. **Test `WA` (`Main_WA.java` / ...):** Quan sát Worker dừng ngay tại Test #1 (ICPC early-break) và cộng +1 lần thử sai trên Scoreboard.
3. **Test `TLE` (`Main_TLE.java` / ...):** Quan sát Worker cưỡng bức hủy tiến trình con đúng ngưỡng `time_limit_ms` (mặc định 1000 ms).
4. **Test `AC` + Auto-Failover:** Bật **Chế độ Demo Chậm (400ms/test)** trên Worker 1, nộp `Main_AC.java` (hoặc `solution_AC.cpp` / `solution_AC.py`), bấm **Giả lập sập máy chấm (Kill Node)** khi đang chạy khoảng Test 4–5 để quan sát Master tự thu hồi bài và chuyển sang Worker 2 chấm hoàn tất `AC`.
