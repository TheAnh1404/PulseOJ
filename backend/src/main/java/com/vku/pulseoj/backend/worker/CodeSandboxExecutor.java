package com.vku.pulseoj.backend.worker;

import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * [TV2] ProcessBuilder Sandbox Execution Engine.
 * Compiles and isolates execution of Java, C++, and Python code with strict time/memory enforcement,
 * deadlock-free concurrent I/O stream draining, and forcible child-process cleanup on abort/timeout.
 */
public class CodeSandboxExecutor {

    private static final Logger logger = LoggerFactory.getLogger(CodeSandboxExecutor.class);

    static final int MAX_STDOUT_BYTES = 4 * 1024 * 1024;   // 4 MB cap against OOM
    static final int MAX_STDERR_BYTES = 1024 * 1024;       // 1 MB cap against OOM
    private static final long COMPILE_TIMEOUT_MS = 15_000L;
    private static final long STREAM_JOIN_TIMEOUT_MS = 1_000L;
    private static final long LINUX_MEMORY_POLL_INTERVAL_MS = 25L;
    private static final long DEFAULT_ESTIMATED_MEMORY_KB = 1024L;
    private static final int DEFAULT_TIME_LIMIT_MS = 1000;
    private static final int DEFAULT_MEMORY_LIMIT_MB = 256;
    private static final int MIN_JAVA_HEAP_MB = 16;

    private static volatile String cachedPythonCommand;

    private final String workerId;
    private final AtomicReference<Process> activeProcess = new AtomicReference<>();

    private volatile Consumer<String> consoleLogger;
    private volatile BiConsumer<Integer, Integer> testStartListener;
    private volatile boolean demoSlowMode = false;
    private volatile long demoDelayMs = 400L;
    private volatile boolean aborted = false;

    public CodeSandboxExecutor(String workerId) {
        this.workerId = workerId;
    }

    public void setConsoleLogger(Consumer<String> consoleLogger) {
        this.consoleLogger = consoleLogger;
    }

    public void setTestStartListener(BiConsumer<Integer, Integer> testStartListener) {
        this.testStartListener = testStartListener;
    }

    public void setDemoSlowMode(boolean demoSlowMode) {
        this.demoSlowMode = demoSlowMode;
        log("Chế độ Demo Chậm (400ms/test): " + (demoSlowMode ? "BẬT" : "TẮT"));
    }

    public boolean isDemoSlowMode() {
        return demoSlowMode;
    }

    public void setDemoDelayMs(long demoDelayMs) {
        this.demoDelayMs = Math.max(0L, demoDelayMs);
    }

    /**
     * Aborts the currently running compilation or test process immediately,
     * destroying the active child process tree to prevent orphaned OS processes.
     */
    public void abort() {
        aborted = true;
        Process proc = activeProcess.getAndSet(null);
        if (proc != null) {
            destroyProcessTree(proc);
        }
    }

    private void log(String msg) {
        Consumer<String> listener = this.consoleLogger;
        if (listener != null) {
            listener.accept(msg);
        }
        logger.info("[Sandbox-{}] {}", workerId, msg);
    }

    /**
     * Executes the submission through all test cases, emitting incremental results.
     */
    public SubmissionDTO executeSubmission(SubmissionDTO submission, ProblemDTO problem,
                                           List<TestCaseDTO> testCases,
                                           Consumer<JudgeResultDTO> onProgress) {
        if (submission == null) {
            throw new IllegalArgumentException("Submission must not be null");
        }

        if (Thread.currentThread().isInterrupted()) {
            return markAborted(submission);
        }

        aborted = false;
        activeProcess.set(null);

        List<TestCaseDTO> cases = (testCases != null) ? testCases : List.of();
        Consumer<JudgeResultDTO> progressCallback = (onProgress != null) ? onProgress : r -> {};
        submission.setWorkerId(workerId);

        Path sandboxDir = null;
        try {
            Language lang = submission.getLanguage();
            if (lang == null) {
                return failCompile(submission, cases.size(), progressCallback, "Unsupported language: null");
            }

            String subTag = (submission.getId() != null) ? String.valueOf(submission.getId()) : "tmp";
            sandboxDir = Files.createTempDirectory("pulseoj_sub_" + subTag + "_");
            log("Created sandbox directory: " + sandboxDir.toAbsolutePath());

            // 1. Write source file
            String fileName = lang.getFullSourceFileName();
            Path sourceFile = sandboxDir.resolve(fileName);
            String sourceCode = (submission.getSourceCode() != null) ? submission.getSourceCode() : "";
            Files.writeString(sourceFile, sourceCode, StandardCharsets.UTF_8);
            log("Wrote source code to: " + fileName);

            // 2. Compilation step
            String compileError = compileCode(lang, sandboxDir, fileName);
            if (aborted || Thread.currentThread().isInterrupted()) {
                return markAborted(submission);
            }
            if (compileError != null) {
                return failCompile(submission, cases.size(), progressCallback, compileError);
            }

            log("Compilation successful. Starting test case evaluation...");

            long maxExecTime = 0;
            long maxMemoryKb = 0;
            Verdict overallVerdict = Verdict.AC;
            String runtimeErrorDetail = null;
            int timeLimitMs = (problem != null && problem.getTimeLimitMs() > 0)
                    ? problem.getTimeLimitMs() : DEFAULT_TIME_LIMIT_MS;
            int memoryLimitMb = (problem != null && problem.getMemoryLimitMb() > 0)
                    ? problem.getMemoryLimitMb() : DEFAULT_MEMORY_LIMIT_MB;

            // 3. Run test cases
            for (int i = 0; i < cases.size(); i++) {
                if (aborted || Thread.currentThread().isInterrupted()) {
                    return markAborted(submission);
                }

                TestCaseDTO tc = cases.get(i);
                int testIndex = i + 1;
                log(String.format("Running Test #%d/%d...", testIndex, cases.size()));

                BiConsumer<Integer, Integer> startListener = this.testStartListener;
                if (startListener != null) {
                    startListener.accept(testIndex, cases.size());
                }

                if (demoSlowMode && demoDelayMs > 0) {
                    try {
                        Thread.sleep(demoDelayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return markAborted(submission);
                    }
                }

                TestRunResult runResult = runSingleTest(lang, sandboxDir, tc.getInputData(), timeLimitMs, memoryLimitMb);
                if (runResult.aborted || aborted || Thread.currentThread().isInterrupted()) {
                    return markAborted(submission);
                }

                maxExecTime = Math.max(maxExecTime, runResult.executionTimeMs);
                maxMemoryKb = Math.max(maxMemoryKb, runResult.memoryUsedKb);

                Verdict testVerdict;
                if (runResult.timedOut) {
                    testVerdict = Verdict.TLE;
                    log(String.format("Test #%d: TLE (exceeded %d ms)", testIndex, timeLimitMs));
                } else if (runResult.exitCode != 0) {
                    testVerdict = Verdict.RE;
                    runtimeErrorDetail = String.format("Test #%d Runtime Error (exit code %d)%s",
                            testIndex, runResult.exitCode,
                            runResult.stderr.isBlank() ? "" : ": " + truncate(runResult.stderr, 500));
                    log(String.format("Test #%d: RE (exit code %d: %s)", testIndex, runResult.exitCode, runResult.stderr));
                } else {
                    boolean matched = !runResult.outputTruncated
                            && compareOutputs(runResult.stdout, tc.getExpectedOutput());
                    testVerdict = matched ? Verdict.AC : Verdict.WA;
                    log(String.format("Test #%d: %s (time: %d ms)", testIndex, testVerdict, runResult.executionTimeMs));
                }

                boolean isLast = (i == cases.size() - 1) || (testVerdict != Verdict.AC);

                JudgeResultDTO progress = new JudgeResultDTO(
                        submission.getId(), testVerdict, testIndex, cases.size(),
                        runResult.executionTimeMs, runResult.memoryUsedKb, workerId, isLast
                );
                progress.setTestInputSnippet(truncate(tc.getInputData(), 80));
                progress.setExpectedSnippet(truncate(tc.getExpectedOutput(), 80));
                progress.setActualOutputSnippet(truncate(runResult.stdout, 80));
                progress.setErrorMessage(runResult.stderr);

                progressCallback.accept(progress);

                if (testVerdict != Verdict.AC) {
                    overallVerdict = testVerdict;
                    break; // Early break on first failing test (ICPC rule)
                }
            }

            submission.setVerdict(overallVerdict);
            submission.setExecutionTimeMs(maxExecTime);
            submission.setMemoryUsedKb(maxMemoryKb);
            if (overallVerdict == Verdict.RE && runtimeErrorDetail != null) {
                submission.setCompilerOutput(runtimeErrorDetail);
            }

        } catch (Exception e) {
            if (aborted || Thread.currentThread().isInterrupted()) {
                return markAborted(submission);
            }
            log("Execution failed with internal exception: " + e.getMessage());
            submission.setVerdict(Verdict.RE);
            submission.setCompilerOutput("Internal Sandbox Error: " + e.getMessage());
        } finally {
            Process leftover = activeProcess.getAndSet(null);
            if (leftover != null && leftover.isAlive()) {
                destroyProcessTree(leftover);
            }
            cleanupDirectory(sandboxDir);
        }

        return submission;
    }

    private SubmissionDTO failCompile(SubmissionDTO submission, int totalTests,
                                      Consumer<JudgeResultDTO> progressCallback, String compileError) {
        log("Compilation Error (CE):\n" + compileError);
        submission.setVerdict(Verdict.CE);
        submission.setCompilerOutput(compileError);
        submission.setExecutionTimeMs(0);
        submission.setMemoryUsedKb(0);

        JudgeResultDTO ceResult = new JudgeResultDTO(
                submission.getId(), Verdict.CE, 0, totalTests, 0, 0, workerId, true
        );
        ceResult.setErrorMessage(compileError);
        progressCallback.accept(ceResult);
        return submission;
    }

    private SubmissionDTO markAborted(SubmissionDTO submission) {
        log("Sandbox execution aborted for submission #" + submission.getId());
        submission.setVerdict(Verdict.RE);
        submission.setCompilerOutput("Execution aborted");
        return submission;
    }

    private String compileCode(Language lang, Path dir, String fileName) {
        try {
            ProcessBuilder pb;
            switch (lang) {
                case JAVA:
                    pb = new ProcessBuilder(resolveJavaTool("javac"), "-encoding", "UTF-8", fileName);
                    break;
                case CPP:
                    String exeName = isWindows() ? "solution.exe" : "solution";
                    pb = new ProcessBuilder("g++", "-std=c++17", "-O2", fileName, "-o", exeName);
                    break;
                case PYTHON:
                    pb = new ProcessBuilder(resolvePythonCommand(), "-m", "py_compile", fileName);
                    pb.environment().put("PYTHONIOENCODING", "utf-8");
                    break;
                default:
                    return "Unsupported language";
            }

            pb.directory(dir.toFile());
            ProcessRunOutcome outcome = runProcessWithBoundedStreams(pb, null, COMPILE_TIMEOUT_MS, 0, false);

            if (outcome.aborted) {
                return "Compilation aborted";
            }
            if (outcome.timedOut) {
                return "Compilation Timed Out (exceeded 15s)";
            }
            if (outcome.exitCode != 0) {
                String errorMsg = !outcome.stderr.isBlank() ? outcome.stderr.trim() : outcome.stdout.trim();
                return errorMsg.isEmpty() ? "Compiler exited with code " + outcome.exitCode : errorMsg;
            }
            return null; // OK
        } catch (Exception e) {
            return "Compiler invocation error: " + e.getMessage();
        }
    }

    private TestRunResult runSingleTest(Language lang, Path dir, String inputData, int timeLimitMs, int memoryLimitMb) {
        ProcessBuilder pb;
        switch (lang) {
            case JAVA:
                int heapMb = Math.max(MIN_JAVA_HEAP_MB, memoryLimitMb);
                pb = new ProcessBuilder(resolveJavaTool("java"), "-Dfile.encoding=UTF-8", "-Xmx" + heapMb + "m", "Main");
                break;
            case CPP:
                String exeName = isWindows() ? "solution.exe" : "solution";
                pb = new ProcessBuilder(dir.resolve(exeName).toAbsolutePath().toString());
                break;
            case PYTHON:
                pb = new ProcessBuilder(resolvePythonCommand(), lang.getFullSourceFileName());
                pb.environment().put("PYTHONIOENCODING", "utf-8");
                break;
            default:
                return new TestRunResult(false, false, false, -1, "", "Unsupported language", 0, 0);
        }

        pb.directory(dir.toFile());

        try {
            ProcessRunOutcome outcome = runProcessWithBoundedStreams(pb, inputData, timeLimitMs, memoryLimitMb, true);
            if (outcome.aborted) {
                return new TestRunResult(false, true, false, -1, "", "Execution aborted", outcome.elapsedMs, 0);
            }
            if (outcome.timedOut) {
                return new TestRunResult(true, false, false, -1, "", "Time Limit Exceeded", outcome.elapsedMs, 0);
            }
            if (outcome.memoryExceeded) {
                return new TestRunResult(false, false, false, -1, outcome.stdout,
                        "Memory Limit Exceeded (exceeded " + memoryLimitMb + " MB)",
                        outcome.elapsedMs, outcome.peakMemoryKb);
            }
            long reportedMemoryKb = outcome.peakMemoryKb > 0 ? outcome.peakMemoryKb : DEFAULT_ESTIMATED_MEMORY_KB;
            String stderr = outcome.stderr;
            if (outcome.exitCode != 0 && lang == Language.JAVA && stderr.contains("OutOfMemoryError")) {
                stderr = "Memory Limit Exceeded (Java heap limit " + Math.max(MIN_JAVA_HEAP_MB, memoryLimitMb) + " MB)\n" + stderr;
            }
            return new TestRunResult(false, false, outcome.stdoutTruncated, outcome.exitCode,
                    outcome.stdout, stderr, outcome.elapsedMs, reportedMemoryKb);
        } catch (Exception e) {
            if (aborted || Thread.currentThread().isInterrupted()) {
                return new TestRunResult(false, true, false, -1, "", "Execution aborted", 0, 0);
            }
            return new TestRunResult(false, false, false, -1, "", e.getMessage() != null ? e.getMessage() : "Execution error", 0, 0);
        }
    }

    /**
     * Starts a process, drains stdout and stderr concurrently with bounded buffers (avoiding OS pipe deadlocks
     * and OOM), feeds stdin asynchronously (always closing stdin so EOF-reading programs never hang),
     * and enforces the wall-clock timeout and optional Linux RSS memory check.
     */
    private ProcessRunOutcome runProcessWithBoundedStreams(ProcessBuilder pb, String inputData,
                                                            long timeoutMs, int memoryLimitMb,
                                                            boolean monitorMemory) throws IOException {
        if (aborted || Thread.currentThread().isInterrupted()) {
            return ProcessRunOutcome.aborted(0);
        }

        long startNanos = System.nanoTime();
        Process process = pb.start();
        activeProcess.set(process);

        if (aborted || Thread.currentThread().isInterrupted()) {
            destroyProcessTree(process);
            activeProcess.compareAndSet(process, null);
            return ProcessRunOutcome.aborted(0);
        }

        StreamCollector stdoutCollector = new StreamCollector(process.getInputStream(), MAX_STDOUT_BYTES);
        StreamCollector stderrCollector = new StreamCollector(process.getErrorStream(), MAX_STDERR_BYTES);

        Thread stdoutThread = new Thread(stdoutCollector, "sandbox-stdout-" + process.pid());
        Thread stderrThread = new Thread(stderrCollector, "sandbox-stderr-" + process.pid());
        stdoutThread.setDaemon(true);
        stderrThread.setDaemon(true);
        stdoutThread.start();
        stderrThread.start();

        Thread stdinThread = startStdinFeeder(process, inputData);

        long peakMemoryKb = 0;
        boolean finished = false;
        boolean memoryExceeded = false;

        try {
            boolean canPollLinuxProc = monitorMemory && memoryLimitMb > 0
                    && Files.isReadable(Path.of("/proc/" + process.pid() + "/status"));
            long memoryLimitKb = memoryLimitMb * 1024L;
            long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));

            if (canPollLinuxProc) {
                while (true) {
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                    if (remainingMs <= 0) {
                        finished = !process.isAlive();
                        break;
                    }
                    long sliceMs = Math.min(remainingMs, LINUX_MEMORY_POLL_INTERVAL_MS);
                    if (process.waitFor(sliceMs, TimeUnit.MILLISECONDS)) {
                        finished = true;
                        break;
                    }
                    long sampleKb = readLinuxProcessMemoryKb(process.pid());
                    if (sampleKb > peakMemoryKb) {
                        peakMemoryKb = sampleKb;
                    }
                    if (peakMemoryKb > memoryLimitKb) {
                        memoryExceeded = true;
                        destroyProcessTree(process);
                        break;
                    }
                    if (aborted) {
                        destroyProcessTree(process);
                        break;
                    }
                }
            } else {
                finished = process.waitFor(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            joinQuietly(stdoutThread, 250);
            joinQuietly(stderrThread, 250);
            if (stdinThread != null) {
                stdinThread.interrupt();
            }
            return ProcessRunOutcome.aborted(elapsedMsSince(startNanos));
        } finally {
            activeProcess.compareAndSet(process, null);
        }

        long elapsedMs = elapsedMsSince(startNanos);

        if (aborted || Thread.currentThread().isInterrupted()) {
            destroyProcessTree(process);
            joinQuietly(stdoutThread, 250);
            joinQuietly(stderrThread, 250);
            if (stdinThread != null) {
                stdinThread.interrupt();
            }
            return ProcessRunOutcome.aborted(elapsedMs);
        }

        if (memoryExceeded) {
            try {
                process.waitFor(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            joinQuietly(stdoutThread, STREAM_JOIN_TIMEOUT_MS);
            joinQuietly(stderrThread, STREAM_JOIN_TIMEOUT_MS);
            if (stdinThread != null) {
                stdinThread.interrupt();
            }
            return new ProcessRunOutcome(false, false, true, -1,
                    stdoutCollector.getContent(), stderrCollector.getContent(),
                    stdoutCollector.isTruncated(), elapsedMs, peakMemoryKb);
        }

        if (!finished) {
            destroyProcessTree(process);
            try {
                process.waitFor(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            joinQuietly(stdoutThread, STREAM_JOIN_TIMEOUT_MS);
            joinQuietly(stderrThread, STREAM_JOIN_TIMEOUT_MS);
            if (stdinThread != null) {
                stdinThread.interrupt();
            }
            return ProcessRunOutcome.timedOut(elapsedMs);
        }

        joinQuietly(stdoutThread, STREAM_JOIN_TIMEOUT_MS);
        joinQuietly(stderrThread, STREAM_JOIN_TIMEOUT_MS);
        if (stdinThread != null) {
            joinQuietly(stdinThread, 250);
        }

        int exitCode = process.exitValue();
        return new ProcessRunOutcome(false, false, false, exitCode,
                stdoutCollector.getContent(), stderrCollector.getContent(),
                stdoutCollector.isTruncated(), elapsedMs, peakMemoryKb);
    }

    private Thread startStdinFeeder(Process process, String inputData) {
        if (inputData == null || inputData.isEmpty()) {
            // Close stdin immediately so programs reading until EOF do not hang
            try {
                process.getOutputStream().close();
            } catch (IOException e) {
                logger.trace("Stdin already closed for child process: {}", e.getMessage());
            }
            return null;
        }

        byte[] inputBytes = inputData.getBytes(StandardCharsets.UTF_8);
        Thread feeder = new Thread(() -> {
            try (OutputStream os = process.getOutputStream()) {
                os.write(inputBytes);
                os.flush();
            } catch (IOException e) {
                logger.trace("Stdin pipe closed early by child process: {}", e.getMessage());
            }
        }, "sandbox-stdin-" + process.pid());
        feeder.setDaemon(true);
        feeder.start();
        return feeder;
    }

    private static long elapsedMsSince(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    private static void joinQuietly(Thread t, long millis) {
        if (t == null) return;
        try {
            t.join(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static void destroyProcessTree(Process process) {
        if (process == null) return;
        try {
            process.descendants().forEach(ph -> {
                try {
                    ph.destroyForcibly();
                } catch (Exception e) {
                    logger.trace("Failed to destroy descendant process {}: {}", ph.pid(), e.getMessage());
                }
            });
        } catch (Exception e) {
            logger.trace("Failed to enumerate descendant processes: {}", e.getMessage());
        }
        try {
            process.destroyForcibly();
        } catch (Exception e) {
            logger.trace("Failed to destroy process: {}", e.getMessage());
        }
    }

    private static long readLinuxProcessMemoryKb(long pid) {
        Path statusPath = Path.of("/proc", String.valueOf(pid), "status");
        if (!Files.isReadable(statusPath)) {
            return 0L;
        }
        try {
            long vmRss = 0L;
            long vmHwm = 0L;
            for (String line : Files.readAllLines(statusPath, StandardCharsets.UTF_8)) {
                if (line.startsWith("VmHWM:")) {
                    vmHwm = parseProcKb(line);
                } else if (line.startsWith("VmRSS:")) {
                    vmRss = parseProcKb(line);
                }
            }
            return Math.max(vmHwm, vmRss);
        } catch (Exception e) {
            logger.trace("Unable to read Linux /proc memory for pid {}: {}", pid, e.getMessage());
            return 0L;
        }
    }

    private static long parseProcKb(String line) {
        String digits = line.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0L : Long.parseLong(digits);
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static String resolveJavaTool(String toolName) {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            String execName = isWindows() ? toolName + ".exe" : toolName;
            Path candidate = Path.of(javaHome, "bin", execName);
            if (Files.isExecutable(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }
        return toolName;
    }

    static String resolvePythonCommand() {
        String cached = cachedPythonCommand;
        if (cached != null) {
            return cached;
        }
        String[] candidates = isWindows() ? new String[]{"python", "python3"} : new String[]{"python3", "python"};
        for (String candidate : candidates) {
            if (isPythonExecutableWorking(candidate)) {
                cachedPythonCommand = candidate;
                return candidate;
            }
        }
        return candidates[0];
    }

    static boolean isPythonAvailable() {
        return isPythonExecutableWorking(resolvePythonCommand());
    }

    static boolean isCommandAvailable(String... command) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            p = pb.start();
            byte[] output;
            try (InputStream is = p.getInputStream()) {
                output = is.readNBytes(4096);
            }
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                destroyProcessTree(p);
                return false;
            }
            String text = new String(output, StandardCharsets.UTF_8);
            // Guard against macOS xcode-select stub
            return p.exitValue() == 0 && !text.contains("xcode-select");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            destroyProcessTree(p);
            return false;
        } catch (Exception e) {
            logger.trace("Command probe failed: {}", e.getMessage());
            return false;
        }
    }

    private static boolean isPythonExecutableWorking(String candidate) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(candidate, "--version");
            pb.redirectErrorStream(true);
            p = pb.start();
            byte[] output;
            try (InputStream is = p.getInputStream()) {
                output = is.readNBytes(1024);
            }
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                destroyProcessTree(p);
                return false;
            }
            String text = new String(output, StandardCharsets.UTF_8);
            return p.exitValue() == 0 && text.contains("Python");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            destroyProcessTree(p);
            return false;
        } catch (Exception e) {
            logger.trace("Python probe failed for '{}': {}", candidate, e.getMessage());
            return false;
        }
    }

    private boolean compareOutputs(String actual, String expected) {
        if (actual == null) actual = "";
        if (expected == null) expected = "";

        // Normalize line endings and trailing whitespace per line and at EOF
        String act = actual.replace("\r\n", "\n").replace("\r", "\n")
                .replaceAll("(?m)[ \\t]+$", "")
                .replaceAll("\\s+$", "");
        String exp = expected.replace("\r\n", "\n").replace("\r", "\n")
                .replaceAll("(?m)[ \\t]+$", "")
                .replaceAll("\\s+$", "");
        return act.equals(exp);
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        String s = text.trim();
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    private void cleanupDirectory(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
        } catch (Exception e) {
            logger.debug("Failed to clean sandbox directory {}: {}", dir, e.getMessage());
        }
    }

    /**
     * Drains an InputStream up to maxBytes in memory while continuing to consume any remaining bytes
     * until EOF so the child process never blocks on a full OS pipe buffer.
     */
    private static final class StreamCollector implements Runnable {
        private final InputStream inputStream;
        private final int maxBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private volatile boolean truncated = false;

        private StreamCollector(InputStream inputStream, int maxBytes) {
            this.inputStream = inputStream;
            this.maxBytes = maxBytes;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[8192];
            try (InputStream is = inputStream) {
                int read;
                while ((read = is.read(chunk)) != -1) {
                    int remaining = maxBytes - buffer.size();
                    if (remaining > 0) {
                        int toWrite = Math.min(read, remaining);
                        buffer.write(chunk, 0, toWrite);
                        if (read > remaining) {
                            truncated = true;
                        }
                    } else {
                        truncated = true;
                    }
                }
            } catch (IOException e) {
                logger.trace("Sandbox stream collector closed: {}", e.getMessage());
            }
        }

        private String getContent() {
            return buffer.toString(StandardCharsets.UTF_8);
        }

        private boolean isTruncated() {
            return truncated;
        }
    }

    private record ProcessRunOutcome(boolean timedOut, boolean aborted, boolean memoryExceeded,
                                    int exitCode, String stdout, String stderr,
                                    boolean stdoutTruncated, long elapsedMs, long peakMemoryKb) {
        private static ProcessRunOutcome aborted(long elapsedMs) {
            return new ProcessRunOutcome(false, true, false, -1, "", "Execution aborted", false, elapsedMs, 0);
        }

        private static ProcessRunOutcome timedOut(long elapsedMs) {
            return new ProcessRunOutcome(true, false, false, -1, "", "Time Limit Exceeded", false, elapsedMs, 0);
        }
    }

    private record TestRunResult(boolean timedOut, boolean aborted, boolean outputTruncated,
                                 int exitCode, String stdout, String stderr,
                                 long executionTimeMs, long memoryUsedKb) {}
}
