package com.vku.pulseoj.backend.worker;

import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [TV2] Unit & Integration tests for CodeSandboxExecutor.
 * Verifies isolated compilation, execution, verdict classification (AC, WA, CE, RE, TLE),
 * pipe deadlock immunity, output capping, empty stdin EOF, memory limit enforcement,
 * C++17 / Python support, and abort/interrupt cleanup.
 */
public class CodeSandboxExecutorTest {

    private CodeSandboxExecutor executor;
    private ProblemDTO sampleProblem;
    private List<TestCaseDTO> twoSumTests;

    @BeforeEach
    void setUp() {
        executor = new CodeSandboxExecutor("Worker-Test-01");
        sampleProblem = new ProblemDTO(1, "TWO_SUM", "Two Sum", "Compute A + B", 2000, 256);
        twoSumTests = List.of(
                new TestCaseDTO(1, 1, 1, "3 5\n", "8\n", true),
                new TestCaseDTO(2, 1, 2, "100 250\n", "350\n", false)
        );
    }

    @Test
    @DisplayName("1. Valid Java solution passes all test cases with AC and emits incremental results")
    void testAcceptedVerdictAndIncrementalProgress() {
        String validJava = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        if (sc.hasNextLong()) {
                            long a = sc.nextLong();
                            long b = sc.nextLong();
                            System.out.println(a + b);
                        }
                    }
                }
                """;

        SubmissionDTO sub = new SubmissionDTO(101, 1, "student01", 1, "TWO_SUM", Language.JAVA, validJava);
        List<JudgeResultDTO> progressList = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, progressList::add);

        assertEquals(Verdict.AC, completed.getVerdict(), "Overall verdict must be AC");
        assertEquals(2, progressList.size(), "Must emit 2 incremental test progress events");
        assertEquals(Verdict.AC, progressList.get(0).getVerdict());
        assertFalse(progressList.get(0).isFinalVerdict());
        assertEquals(Verdict.AC, progressList.get(1).getVerdict());
        assertTrue(progressList.get(1).isFinalVerdict());
    }

    @Test
    @DisplayName("2. Wrong Answer (WA) triggers early break on first failing test case (ICPC rule)")
    void testWrongAnswerEarlyBreak() {
        String wrongJava = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        long a = sc.nextLong();
                        long b = sc.nextLong();
                        System.out.println(a - b);
                    }
                }
                """;

        SubmissionDTO sub = new SubmissionDTO(102, 1, "student01", 1, "TWO_SUM", Language.JAVA, wrongJava);
        List<JudgeResultDTO> progressList = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, progressList::add);

        assertEquals(Verdict.WA, completed.getVerdict(), "Overall verdict must be WA");
        assertEquals(1, progressList.size(), "Should stop immediately after failing Test #1");
        assertTrue(progressList.get(0).isFinalVerdict());
    }

    @Test
    @DisplayName("3. Syntax error yields Compilation Error (CE) with non-empty compiler output")
    void testCompilationErrorCapture() {
        String brokenJava = """
                public class Main {
                    public static void main(String[] args) {
                        System.out.println("Missing semicolon")
                    }
                }
                """;

        SubmissionDTO sub = new SubmissionDTO(103, 1, "student01", 1, "TWO_SUM", Language.JAVA, brokenJava);
        List<JudgeResultDTO> progressList = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, progressList::add);

        assertEquals(Verdict.CE, completed.getVerdict(), "Broken syntax must yield Verdict.CE");
        assertNotNull(completed.getCompilerOutput());
        assertFalse(completed.getCompilerOutput().isBlank(), "Compiler error details must be captured");
        assertEquals(1, progressList.size());
        assertEquals(Verdict.CE, progressList.get(0).getVerdict());
    }

    @Test
    @DisplayName("4. Uncaught runtime exception yields Runtime Error (RE)")
    void testRuntimeErrorDetection() {
        String crashingJava = """
                public class Main {
                    public static void main(String[] args) {
                        int x = 10 / 0;
                        System.out.println(x);
                    }
                }
                """;

        SubmissionDTO sub = new SubmissionDTO(104, 1, "student01", 1, "TWO_SUM", Language.JAVA, crashingJava);
        List<JudgeResultDTO> progressList = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, progressList::add);

        assertEquals(Verdict.RE, completed.getVerdict(), "Division by zero must yield Verdict.RE");
        assertEquals(1, progressList.size());
        assertEquals(Verdict.RE, progressList.get(0).getVerdict());
    }

    @Test
    @DisplayName("5. Infinite loop is forcibly killed and yields Time Limit Exceeded (TLE)")
    void testTimeLimitExceededForcibleKill() {
        String infiniteLoopJava = """
                public class Main {
                    public static void main(String[] args) {
                        while (true) {
                            // Busy loop
                        }
                    }
                }
                """;

        ProblemDTO fastProblem = new ProblemDTO(2, "FAST_TEST", "Fast Test", "Strict time limit", 300, 256);
        SubmissionDTO sub = new SubmissionDTO(105, 1, "student01", 2, "FAST_TEST", Language.JAVA, infiniteLoopJava);
        List<JudgeResultDTO> progressList = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, fastProblem, twoSumTests, progressList::add);

        assertEquals(Verdict.TLE, completed.getVerdict(), "Infinite loop exceeding 300ms must yield Verdict.TLE");
        assertEquals(1, progressList.size());
        assertEquals(Verdict.TLE, progressList.get(0).getVerdict());
    }

    @Test
    @DisplayName("6. Demo Slow Mode applies configurable delay per test case")
    void testDemoSlowModeDelay() {
        String validJava = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        System.out.println(sc.nextLong() + sc.nextLong());
                    }
                }
                """;

        executor.setDemoSlowMode(true);
        executor.setDemoDelayMs(150L);

        SubmissionDTO sub = new SubmissionDTO(106, 1, "student01", 1, "TWO_SUM", Language.JAVA, validJava);
        long start = System.currentTimeMillis();
        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, r -> {});
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(Verdict.AC, completed.getVerdict());
        assertTrue(elapsed >= 300L, "2 test cases with 150ms demo delay each must take at least 300ms");
    }

    @Test
    @DisplayName("7. Pipe-heavy stdout (>150KB) drains concurrently without OS pipe deadlock")
    void testPipeHeavyStdoutDoesNotDeadlock() {
        StringBuilder expectedBuilder = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            expectedBuilder.append("LINE_").append(i).append("_0123456789012345678901234567890123456789\n");
        }
        String heavyStdoutJava = """
                public class Main {
                    public static void main(String[] args) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < 3000; i++) {
                            sb.append("LINE_").append(i).append("_0123456789012345678901234567890123456789\\n");
                        }
                        System.out.print(sb.toString());
                    }
                }
                """;

        ProblemDTO problem = new ProblemDTO(3, "HEAVY_OUT", "Heavy Out", "Heavy stdout", 3000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 3, 1, "", expectedBuilder.toString(), true));
        SubmissionDTO sub = new SubmissionDTO(107, 1, "student01", 3, "HEAVY_OUT", Language.JAVA, heavyStdoutJava);

        SubmissionDTO completed = executor.executeSubmission(sub, problem, tests, r -> {});
        assertEquals(Verdict.AC, completed.getVerdict(), "Pipe-heavy stdout (>150KB) must drain cleanly without deadlock");
    }

    @Test
    @DisplayName("8. Pipe-heavy stderr (>120KB) drains concurrently and reports RE without deadlock")
    void testPipeHeavyStderrDoesNotDeadlock() {
        String heavyStderrJava = """
                public class Main {
                    public static void main(String[] args) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < 2500; i++) {
                            sb.append("ERR_").append(i).append("_0123456789012345678901234567890123456789\\n");
                        }
                        System.err.print(sb.toString());
                        System.exit(2);
                    }
                }
                """;

        ProblemDTO problem = new ProblemDTO(4, "HEAVY_ERR", "Heavy Err", "Heavy stderr", 3000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 4, 1, "", "ok", true));
        SubmissionDTO sub = new SubmissionDTO(108, 1, "student01", 4, "HEAVY_ERR", Language.JAVA, heavyStderrJava);

        SubmissionDTO completed = executor.executeSubmission(sub, problem, tests, r -> {});
        assertEquals(Verdict.RE, completed.getVerdict());
    }

    @Test
    @DisplayName("9. Excessive stdout (>MAX_STDOUT_BYTES) is capped safely without OOM")
    void testExcessiveStdoutIsCapped() {
        String floodJava = """
                public class Main {
                    public static void main(String[] args) {
                        String chunk = "A".repeat(8192);
                        for (int i = 0; i < 600; i++) { // ~4.9 MB > 4 MB cap
                            System.out.print(chunk);
                        }
                    }
                }
                """;

        ProblemDTO problem = new ProblemDTO(5, "FLOOD", "Flood", "Flood stdout", 3000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 5, 1, "", "A", true));
        SubmissionDTO sub = new SubmissionDTO(109, 1, "student01", 5, "FLOOD", Language.JAVA, floodJava);

        SubmissionDTO completed = executor.executeSubmission(sub, problem, tests, r -> {});
        assertEquals(Verdict.WA, completed.getVerdict(), "Capped excessive output must finish safely as WA");
    }

    @Test
    @DisplayName("10. Empty and null stdin immediately send EOF so EOF-reading programs do not hang")
    void testEmptyAndNullStdinClosesEof() {
        String eofJava = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        int lines = 0;
                        while (sc.hasNextLine()) {
                            sc.nextLine();
                            lines++;
                        }
                        System.out.println("LINES=" + lines);
                    }
                }
                """;

        ProblemDTO problem = new ProblemDTO(6, "EOF_TEST", "EOF", "EOF test", 2000, 256);
        List<TestCaseDTO> tests = List.of(
                new TestCaseDTO(1, 6, 1, "", "LINES=0\n", true),
                new TestCaseDTO(2, 6, 2, null, "LINES=0\n", false)
        );
        SubmissionDTO sub = new SubmissionDTO(110, 1, "student01", 6, "EOF_TEST", Language.JAVA, eofJava);

        SubmissionDTO completed = executor.executeSubmission(sub, problem, tests, r -> {});
        assertEquals(Verdict.AC, completed.getVerdict(), "Empty/null stdin must close immediately with EOF");
    }

    @Test
    @DisplayName("11. Problem memoryLimitMb is honored via -Xmx for Java")
    void testMemoryLimitMbHonoredForJava() {
        String oomJava = """
                public class Main {
                    public static void main(String[] args) {
                        byte[] hog = new byte[48 * 1024 * 1024];
                        System.out.println(hog.length);
                    }
                }
                """;

        ProblemDTO tightMemProblem = new ProblemDTO(7, "MEM_TEST", "Mem", "Tight heap", 3000, 16);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 7, 1, "", "50331648", true));
        SubmissionDTO sub = new SubmissionDTO(111, 1, "student01", 7, "MEM_TEST", Language.JAVA, oomJava);
        List<JudgeResultDTO> results = new ArrayList<>();

        SubmissionDTO completed = executor.executeSubmission(sub, tightMemProblem, tests, results::add);
        assertEquals(Verdict.RE, completed.getVerdict(), "Allocating 48MB under -Xmx16m must fail with RE");
        assertFalse(results.isEmpty());
        assertTrue(results.get(0).getErrorMessage().contains("OutOfMemoryError")
                || results.get(0).getErrorMessage().contains("Memory Limit"),
                "Error message should mention OutOfMemoryError / Memory Limit");
    }

    @Test
    @DisplayName("12. C++17 compilation and execution works when g++ is available")
    void testCpp17ExecutionIfCompilerAvailable() {
        Assumptions.assumeTrue(CodeSandboxExecutor.isCommandAvailable("g++", "--version"),
                "Skipping C++ test: g++ compiler is not installed on this machine");

        String cpp17 = """
                #include <iostream>
                #include <utility>
                int main() {
                    long long x, y;
                    if (std::cin >> x >> y) {
                        auto [a, b] = std::pair<long long, long long>{x, y};
                        std::cout << (a + b) << "\\n";
                    }
                    return 0;
                }
                """;

        SubmissionDTO sub = new SubmissionDTO(112, 1, "student01", 1, "TWO_SUM", Language.CPP, cpp17);
        SubmissionDTO completed = executor.executeSubmission(sub, sampleProblem, twoSumTests, r -> {});
        assertEquals(Verdict.AC, completed.getVerdict(), "C++17 solution must pass with AC");
    }

    @Test
    @DisplayName("13. Python dynamic resolution executes AC and detects CE when python3/python is available")
    void testPythonExecutionIfInterpreterAvailable() {
        Assumptions.assumeTrue(CodeSandboxExecutor.isPythonAvailable(),
                "Skipping Python test: python3/python is not installed on this machine");

        String pyAc = """
                import sys
                data = sys.stdin.read().split()
                if len(data) >= 2:
                    print(int(data[0]) + int(data[1]))
                """;
        SubmissionDTO subAc = new SubmissionDTO(113, 1, "student01", 1, "TWO_SUM", Language.PYTHON, pyAc);
        SubmissionDTO completedAc = executor.executeSubmission(subAc, sampleProblem, twoSumTests, r -> {});
        assertEquals(Verdict.AC, completedAc.getVerdict(), "Python A+B must pass with AC");

        String pyCe = "def broken(:\n    pass\n";
        SubmissionDTO subCe = new SubmissionDTO(114, 1, "student01", 1, "TWO_SUM", Language.PYTHON, pyCe);
        SubmissionDTO completedCe = executor.executeSubmission(subCe, sampleProblem, twoSumTests, r -> {});
        assertEquals(Verdict.CE, completedCe.getVerdict(), "Invalid Python syntax must yield CE");
    }

    @Test
    @DisplayName("14. Abort kills running child process immediately and cleans temporary sandbox directory")
    void testAbortKillsRunningProcessAndCleansSandbox() throws Exception {
        String infiniteJava = """
                public class Main {
                    public static void main(String[] args) {
                        while (true) {
                            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        }
                    }
                }
                """;

        ProblemDTO longProblem = new ProblemDTO(8, "LONG", "Long", "10s limit", 10_000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 8, 1, "", "ok", true));
        SubmissionDTO sub = new SubmissionDTO(999115, 1, "student01", 8, "LONG", Language.JAVA, infiniteJava);

        CountDownLatch testStarted = new CountDownLatch(1);
        executor.setTestStartListener((idx, total) -> testStarted.countDown());

        AtomicReference<SubmissionDTO> resultRef = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        long startMs = System.currentTimeMillis();

        Thread runner = new Thread(() -> {
            resultRef.set(executor.executeSubmission(sub, longProblem, tests, r -> {}));
            done.countDown();
        }, "test-abort-runner");
        runner.start();

        assertTrue(testStarted.await(5, TimeUnit.SECONDS), "Test execution should start promptly");
        Thread.sleep(150);
        executor.abort();

        assertTrue(done.await(3, TimeUnit.SECONDS), "Aborted execution must terminate promptly well before 10s TLE");
        long elapsed = System.currentTimeMillis() - startMs;
        assertTrue(elapsed < 5_000, "Abort should finish far sooner than 10s TLE (took " + elapsed + "ms)");
        assertNotNull(resultRef.get());
        assertEquals(Verdict.RE, resultRef.get().getVerdict());

        // Verify no sandbox temp directory remains for this submission
        Path tmpRoot = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> entries = Files.list(tmpRoot)) {
            boolean leftover = entries.anyMatch(p -> p.getFileName().toString().startsWith("pulseoj_sub_999115_"));
            assertFalse(leftover, "Sandbox temporary directory must be deleted after abort");
        }
    }

    @Test
    @DisplayName("15. Thread interrupt kills active child process and preserves interrupt flag")
    void testInterruptKillsChildAndPreservesInterruptFlag() throws Exception {
        String infiniteJava = """
                public class Main {
                    public static void main(String[] args) {
                        while (true) {}
                    }
                }
                """;

        ProblemDTO longProblem = new ProblemDTO(9, "INT_TEST", "Interrupt", "10s limit", 10_000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 9, 1, "", "ok", true));
        SubmissionDTO sub = new SubmissionDTO(999116, 1, "student01", 9, "INT_TEST", Language.JAVA, infiniteJava);

        CountDownLatch testStarted = new CountDownLatch(1);
        executor.setTestStartListener((idx, total) -> testStarted.countDown());

        AtomicBoolean interruptPreserved = new AtomicBoolean(false);
        CountDownLatch done = new CountDownLatch(1);

        Thread runner = new Thread(() -> {
            executor.executeSubmission(sub, longProblem, tests, r -> {});
            interruptPreserved.set(Thread.currentThread().isInterrupted());
            done.countDown();
        }, "test-interrupt-runner");
        runner.start();

        assertTrue(testStarted.await(5, TimeUnit.SECONDS));
        Thread.sleep(150);
        runner.interrupt();

        assertTrue(done.await(3, TimeUnit.SECONDS), "Interrupted sandbox execution must finish promptly");
        assertTrue(interruptPreserved.get(), "Interrupted status flag must be preserved after sandbox exits");
    }
}
