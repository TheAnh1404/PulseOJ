package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Built-in Vietnamese ICPC-style problem templates for Problem Author Studio.
 * Each template provides a complete problem statement, 6 verified test cases
 * (2 sample + 4 hidden), and reference solutions in Java 17, C++17, and Python 3.
 */
public final class ProblemTemplates {

    public record ProblemTemplate(
            String key,
            String code,
            String title,
            String description,
            int timeLimitMs,
            int memoryLimitMb,
            List<TestCaseDTO> testCases,
            Map<Language, String> sampleSolutions
    ) {
        public ProblemTemplate {
            Objects.requireNonNull(key, "key must not be null");
            Objects.requireNonNull(code, "code must not be null");
            Objects.requireNonNull(title, "title must not be null");
            Objects.requireNonNull(description, "description must not be null");
            testCases = (testCases != null) ? List.copyOf(testCases) : List.of();
            if (sampleSolutions != null && !sampleSolutions.isEmpty()) {
                EnumMap<Language, String> copy = new EnumMap<>(Language.class);
                copy.putAll(sampleSolutions);
                sampleSolutions = Collections.unmodifiableMap(copy);
            } else {
                sampleSolutions = Collections.emptyMap();
            }
        }

        /**
         * Returns fresh TestCaseDTO copies (with null id/problemId) ready to persist for a new problem.
         */
        public List<TestCaseDTO> copyTestCases() {
            List<TestCaseDTO> copies = new ArrayList<>(testCases.size());
            for (TestCaseDTO tc : testCases) {
                copies.add(new TestCaseDTO(
                        null,
                        null,
                        tc.getTestOrder(),
                        tc.getInputData(),
                        tc.getExpectedOutput(),
                        tc.isSample()
                ));
            }
            return copies;
        }
    }

    private static final List<ProblemTemplate> TEMPLATES = List.of(
            buildPalindromeTemplate(),
            buildFibonacciModTemplate(),
            buildPrimeCheckTemplate(),
            buildMaxSubarrayTemplate()
    );

    private ProblemTemplates() {
    }

    public static List<ProblemTemplate> getAllTemplates() {
        return TEMPLATES;
    }

    public static ProblemTemplate findByCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim();
        for (ProblemTemplate template : TEMPLATES) {
            if (template.code().equalsIgnoreCase(normalized) || template.key().equalsIgnoreCase(normalized)) {
                return template;
            }
        }
        return null;
    }

    private static TestCaseDTO tc(int order, String input, String output, boolean sample) {
        return new TestCaseDTO(null, null, order, input, output, sample);
    }

    private static Map<Language, String> solutions(String javaCode, String cppCode, String pythonCode) {
        EnumMap<Language, String> map = new EnumMap<>(Language.class);
        map.put(Language.JAVA, javaCode);
        map.put(Language.CPP, cppCode);
        map.put(Language.PYTHON, pythonCode);
        return map;
    }

    private static ProblemTemplate buildPalindromeTemplate() {
        String description = """
                Cho một chuỗi ký tự S chỉ gồm các chữ cái tiếng Anh viết thường ('a'-'z') và chữ số ('0'-'9'), không chứa khoảng trắng.
                Hãy kiểm tra xem S có phải là chuỗi đối xứng (Palindrome) hay không, tức là đọc từ trái sang phải và từ phải sang trái đều giống nhau.

                Input:
                - Một dòng duy nhất chứa chuỗi S.

                Output:
                - In ra "YES" nếu S là chuỗi đối xứng, ngược lại in ra "NO".

                Ràng buộc:
                - 1 <= |S| <= 10^5

                Ví dụ:
                [Ví dụ 1]
                Input:
                racecar
                Output:
                YES

                [Ví dụ 2]
                Input:
                pulseoj
                Output:
                NO""";

        List<TestCaseDTO> tests = List.of(
                tc(1, "racecar", "YES", true),
                tc(2, "pulseoj", "NO", true),
                tc(3, "a", "YES", false),
                tc(4, "abba", "YES", false),
                tc(5, "abca", "NO", false),
                tc(6, "1234567890987654321", "YES", false)
        );

        String javaSol = """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                        String line = br.readLine();
                        String s = (line != null) ? line.trim() : "";
                        int l = 0;
                        int r = s.length() - 1;
                        boolean ok = true;
                        while (l < r) {
                            if (s.charAt(l) != s.charAt(r)) {
                                ok = false;
                                break;
                            }
                            l++;
                            r--;
                        }
                        System.out.println(ok ? "YES" : "NO");
                    }
                }
                """;

        String cppSol = """
                #include <iostream>
                #include <string>
                using namespace std;

                int main() {
                    ios::sync_with_stdio(false);
                    cin.tie(nullptr);
                    string s;
                    if (!(cin >> s)) {
                        return 0;
                    }
                    int l = 0;
                    int r = static_cast<int>(s.size()) - 1;
                    bool ok = true;
                    while (l < r) {
                        if (s[l] != s[r]) {
                            ok = false;
                            break;
                        }
                        ++l;
                        --r;
                    }
                    cout << (ok ? "YES" : "NO") << '\\n';
                    return 0;
                }
                """;

        String pythonSol = """
                import sys

                def main():
                    s = sys.stdin.read().strip()
                    print("YES" if s == s[::-1] else "NO")

                if __name__ == "__main__":
                    main()
                """;

        return new ProblemTemplate(
                "PALINDROME",
                "PALINDROME",
                "Kiểm Tra Chuỗi Đối Xứng",
                description,
                1000,
                256,
                tests,
                solutions(javaSol, cppSol, pythonSol)
        );
    }

    private static ProblemTemplate buildFibonacciModTemplate() {
        String description = """
                Dãy số Fibonacci được định nghĩa như sau:
                - F(0) = 0
                - F(1) = 1
                - F(n) = F(n - 1) + F(n - 2) với mọi n >= 2

                Cho số nguyên không âm N. Hãy tính giá trị F(N) mod (10^9 + 7).

                Input:
                - Một dòng duy nhất chứa số nguyên không âm N.

                Output:
                - In ra một số nguyên duy nhất là phần dư của F(N) khi chia cho 1000000007.

                Ràng buộc:
                - 0 <= N <= 10^5

                Ví dụ:
                [Ví dụ 1]
                Input:
                10
                Output:
                55

                [Ví dụ 2]
                Input:
                0
                Output:
                0""";

        List<TestCaseDTO> tests = List.of(
                tc(1, "10", "55", true),
                tc(2, "0", "0", true),
                tc(3, "1", "1", false),
                tc(4, "2", "1", false),
                tc(5, "50", "586268941", false),
                tc(6, "100000", "911435502", false)
        );

        String javaSol = """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;

                public class Main {
                    private static final long MOD = 1_000_000_007L;

                    public static void main(String[] args) throws Exception {
                        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                        long n = Long.parseLong(br.readLine().trim());
                        long a = 0;
                        long b = 1;
                        for (long i = 0; i < n; i++) {
                            long next = (a + b) % MOD;
                            a = b;
                            b = next;
                        }
                        System.out.println(a);
                    }
                }
                """;

        String cppSol = """
                #include <iostream>
                using namespace std;

                int main() {
                    ios::sync_with_stdio(false);
                    cin.tie(nullptr);
                    long long n;
                    if (!(cin >> n)) {
                        return 0;
                    }
                    const long long MOD = 1000000007LL;
                    long long a = 0, b = 1;
                    for (long long i = 0; i < n; ++i) {
                        long long next = (a + b) % MOD;
                        a = b;
                        b = next;
                    }
                    cout << a << '\\n';
                    return 0;
                }
                """;

        String pythonSol = """
                import sys

                MOD = 1000000007

                def main():
                    data = sys.stdin.read().strip()
                    if not data:
                        return
                    n = int(data)
                    a, b = 0, 1
                    for _ in range(n):
                        a, b = b, (a + b) % MOD
                    print(a)

                if __name__ == "__main__":
                    main()
                """;

        return new ProblemTemplate(
                "FIBONACCI_MOD",
                "FIBONACCI_MOD",
                "Số Fibonacci Thứ N (Mod 10^9+7)",
                description,
                1000,
                256,
                tests,
                solutions(javaSol, cppSol, pythonSol)
        );
    }

    private static ProblemTemplate buildPrimeCheckTemplate() {
        String description = """
                Cho một số nguyên dương N. Hãy kiểm tra xem N có phải là số nguyên tố hay không.
                (Số nguyên tố là số nguyên lớn hơn 1 và chỉ chia hết cho 1 và chính nó).

                Input:
                - Một dòng duy nhất chứa số nguyên dương N.

                Output:
                - In ra "YES" nếu N là số nguyên tố, ngược lại in ra "NO".

                Ràng buộc:
                - 1 <= N <= 10^12

                Ví dụ:
                [Ví dụ 1]
                Input:
                17
                Output:
                YES

                [Ví dụ 2]
                Input:
                1
                Output:
                NO""";

        List<TestCaseDTO> tests = List.of(
                tc(1, "17", "YES", true),
                tc(2, "1", "NO", true),
                tc(3, "2", "YES", false),
                tc(4, "4", "NO", false),
                tc(5, "999999999989", "YES", false),
                tc(6, "999999999999", "NO", false)
        );

        String javaSol = """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;

                public class Main {
                    private static boolean isPrime(long n) {
                        if (n < 2) return false;
                        if (n < 4) return true;
                        if (n % 2 == 0 || n % 3 == 0) return false;
                        for (long i = 5; i * i <= n; i += 6) {
                            if (n % i == 0 || n % (i + 2) == 0) {
                                return false;
                            }
                        }
                        return true;
                    }

                    public static void main(String[] args) throws Exception {
                        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                        long n = Long.parseLong(br.readLine().trim());
                        System.out.println(isPrime(n) ? "YES" : "NO");
                    }
                }
                """;

        String cppSol = """
                #include <iostream>
                using namespace std;

                bool isPrime(long long n) {
                    if (n < 2) return false;
                    if (n < 4) return true;
                    if (n % 2 == 0 || n % 3 == 0) return false;
                    for (long long i = 5; i * i <= n; i += 6) {
                        if (n % i == 0 || n % (i + 2) == 0) {
                            return false;
                        }
                    }
                    return true;
                }

                int main() {
                    ios::sync_with_stdio(false);
                    cin.tie(nullptr);
                    long long n;
                    if (!(cin >> n)) {
                        return 0;
                    }
                    cout << (isPrime(n) ? "YES" : "NO") << '\\n';
                    return 0;
                }
                """;

        String pythonSol = """
                import sys

                def is_prime(n: int) -> bool:
                    if n < 2:
                        return False
                    if n < 4:
                        return True
                    if n % 2 == 0 or n % 3 == 0:
                        return False
                    i = 5
                    while i * i <= n:
                        if n % i == 0 or n % (i + 2) == 0:
                            return False
                        i += 6
                    return True

                def main():
                    data = sys.stdin.read().strip()
                    if not data:
                        return
                    print("YES" if is_prime(int(data)) else "NO")

                if __name__ == "__main__":
                    main()
                """;

        return new ProblemTemplate(
                "PRIME_CHECK",
                "PRIME_CHECK",
                "Kiểm Tra Số Nguyên Tố",
                description,
                1000,
                256,
                tests,
                solutions(javaSol, cppSol, pythonSol)
        );
    }

    private static ProblemTemplate buildMaxSubarrayTemplate() {
        String description = """
                Cho một mảng số nguyên A gồm N phần tử A_1, A_2, ..., A_N.
                Hãy tìm tổng lớn nhất của một đoạn con liên tiếp khác rỗng gồm ít nhất 1 phần tử trong mảng A.

                Input:
                - Dòng đầu tiên chứa số nguyên dương N.
                - Dòng thứ hai chứa N số nguyên A_1, A_2, ..., A_N cách nhau bởi khoảng trắng.

                Output:
                - In ra một số nguyên duy nhất là tổng lớn nhất tìm được (lưu ý dùng kiểu số nguyên 64-bit).

                Ràng buộc:
                - 1 <= N <= 10^5
                - -10^9 <= A_i <= 10^9

                Ví dụ:
                [Ví dụ 1]
                Input:
                9
                -2 1 -3 4 -1 2 1 -5 4
                Output:
                6

                [Ví dụ 2]
                Input:
                4
                -5 -2 -9 -4
                Output:
                -2""";

        List<TestCaseDTO> tests = List.of(
                tc(1, "9\n-2 1 -3 4 -1 2 1 -5 4", "6", true),
                tc(2, "4\n-5 -2 -9 -4", "-2", true),
                tc(3, "1\n42", "42", false),
                tc(4, "5\n1 2 3 4 5", "15", false),
                tc(5, "6\n1000000000 1000000000 -500000000 1000000000 1000000000 -1", "3500000000", false),
                tc(6, "7\n-10 5 -2 8 -20 7 6", "13", false)
        );

        String javaSol = """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;
                import java.util.StringTokenizer;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                        StringTokenizer st = null;
                        int n = 0;
                        while (st == null || !st.hasMoreTokens()) {
                            String line = br.readLine();
                            if (line == null) return;
                            st = new StringTokenizer(line);
                        }
                        n = Integer.parseInt(st.nextToken());
                        long best = Long.MIN_VALUE;
                        long cur = 0;
                        int read = 0;
                        while (read < n) {
                            while (!st.hasMoreTokens()) {
                                String line = br.readLine();
                                if (line == null) break;
                                st = new StringTokenizer(line);
                            }
                            if (!st.hasMoreTokens()) break;
                            long val = Long.parseLong(st.nextToken());
                            cur = (read == 0) ? val : Math.max(val, cur + val);
                            best = Math.max(best, cur);
                            read++;
                        }
                        System.out.println(best);
                    }
                }
                """;

        String cppSol = """
                #include <algorithm>
                #include <iostream>
                using namespace std;

                int main() {
                    ios::sync_with_stdio(false);
                    cin.tie(nullptr);
                    int n;
                    if (!(cin >> n)) {
                        return 0;
                    }
                    long long best = 0;
                    long long cur = 0;
                    for (int i = 0; i < n; ++i) {
                        long long x;
                        cin >> x;
                        if (i == 0) {
                            cur = x;
                            best = x;
                        } else {
                            cur = max(x, cur + x);
                            best = max(best, cur);
                        }
                    }
                    cout << best << '\\n';
                    return 0;
                }
                """;

        String pythonSol = """
                import sys

                def main():
                    tokens = sys.stdin.read().split()
                    if not tokens:
                        return
                    n = int(tokens[0])
                    arr = [int(tokens[i + 1]) for i in range(n)]
                    cur = best = arr[0]
                    for x in arr[1:]:
                        cur = max(x, cur + x)
                        if cur > best:
                            best = cur
                    print(best)

                if __name__ == "__main__":
                    main()
                """;

        return new ProblemTemplate(
                "MAX_SUBARRAY",
                "MAX_SUBARRAY",
                "Tổng Đoạn Con Liên Tiếp Lớn Nhất",
                description,
                1000,
                256,
                tests,
                solutions(javaSol, cppSol, pythonSol)
        );
    }
}
