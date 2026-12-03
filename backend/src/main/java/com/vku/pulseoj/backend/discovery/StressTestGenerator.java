package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.enums.Language;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV4] Multi-threaded Distributed Stress Test Generator.
 * Dispatches concurrent sample submissions into the Master queue using an {@link ExecutorService}
 * to demonstrate horizontal scaling and load balancing across Judge Workers.
 */
public class StressTestGenerator {

    private static final Logger logger = LoggerFactory.getLogger(StressTestGenerator.class);

    public static final int DEFAULT_SUBMISSION_COUNT = 20;
    private static final int MAX_CONCURRENT_THREADS = 10;

    private static final String SAMPLE_JAVA_SOLUTION = """
            import java.util.Scanner;
            public class Main {
                public static void main(String[] args) {
                    Scanner sc = new Scanner(System.in);
                    if (sc.hasNextLong()) {
                        long a = sc.nextLong();
                        if (sc.hasNextLong()) {
                            long b = sc.nextLong();
                            System.out.println(a + b);
                        }
                    }
                }
            }
            """;

    /**
     * Backend abstraction allowing unit testing with or without a full MasterBackendController.
     */
    public interface SubmissionTarget {
        List<ProblemDTO> getProblems();

        List<ContestantDTO> getContestants();

        SubmissionDTO submit(SubmissionDTO submission) throws Exception;
    }

    /**
     * Outcome summary of a distributed stress test run.
     */
    public record StressTestResult(
            int requestedCount,
            int submittedCount,
            int failedCount,
            String problemCode,
            long elapsedMs,
            boolean noProblems,
            String errorMessage
    ) {}

    private final SubmissionTarget target;

    public StressTestGenerator(MasterBackendController controller) {
        this(new ControllerTarget(Objects.requireNonNull(controller, "controller must not be null")));
    }

    public StressTestGenerator(SubmissionTarget target) {
        this.target = Objects.requireNonNull(target, "target must not be null");
    }

    /**
     * Executes a concurrent stress test with the default 20 submissions.
     */
    public StressTestResult runStressTest() {
        return runStressTest(DEFAULT_SUBMISSION_COUNT);
    }

    /**
     * Fetches problems/contestants off the caller thread and dispatches {@code submissionCount}
     * concurrent submissions through a bounded thread pool.
     */
    public StressTestResult runStressTest(int submissionCount) {
        int effectiveCount = Math.max(1, submissionCount);
        long startTime = System.currentTimeMillis();

        List<ProblemDTO> problems;
        try {
            problems = target.getProblems();
        } catch (Exception e) {
            logger.error("StressTestGenerator failed to load problems: {}", e.getMessage(), e);
            return new StressTestResult(effectiveCount, 0, effectiveCount, null,
                    System.currentTimeMillis() - startTime, false, "Không thể tải danh sách đề bài: " + e.getMessage());
        }

        if (problems == null || problems.isEmpty()) {
            return new StressTestResult(effectiveCount, 0, 0, null,
                    System.currentTimeMillis() - startTime, true, "Chưa có đề bài nào trong CSDL.");
        }

        ProblemDTO targetProblem = problems.get(0);
        List<ContestantDTO> activeContestants = loadActiveContestants();

        int threadCount = Math.min(effectiveCount, MAX_CONCURRENT_THREADS);
        AtomicInteger threadSeq = new AtomicInteger(1);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount, r -> {
            Thread t = new Thread(r, "StressTest-Worker-" + threadSeq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });

        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger submittedCount = new AtomicInteger(0);
        AtomicInteger failedCount = new AtomicInteger(0);
        List<Future<Void>> futures = new ArrayList<>(effectiveCount);

        try {
            for (int i = 0; i < effectiveCount; i++) {
                final int index = i;
                Callable<Void> task = () -> {
                    startGate.await();
                    ContestantDTO actor = activeContestants.isEmpty()
                            ? null
                            : activeContestants.get(index % activeContestants.size());
                    int contestantId = (actor != null && actor.getId() != null) ? actor.getId() : 101;
                    String username = (actor != null && actor.getUsername() != null) ? actor.getUsername() : "student01";

                    SubmissionDTO sub = new SubmissionDTO(
                            null,
                            contestantId,
                            username,
                            targetProblem.getId(),
                            targetProblem.getCode(),
                            Language.JAVA,
                            SAMPLE_JAVA_SOLUTION
                    );
                    try {
                        target.submit(sub);
                        submittedCount.incrementAndGet();
                    } catch (Exception e) {
                        failedCount.incrementAndGet();
                        logger.warn("Stress test submission #{} failed: {}", index + 1, e.getMessage());
                    }
                    return null;
                };
                futures.add(pool.submit(task));
            }

            // Release all queued worker tasks simultaneously to create true concurrent load
            startGate.countDown();

            for (Future<Void> future : futures) {
                try {
                    future.get(30, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    failedCount.incrementAndGet();
                    logger.warn("Stress test task interrupted: {}", ie.getMessage());
                } catch (Exception e) {
                    failedCount.incrementAndGet();
                    logger.warn("Stress test task failed or timed out: {}", e.getMessage());
                }
            }
        } finally {
            pool.shutdownNow();
        }

        long elapsed = System.currentTimeMillis() - startTime;
        logger.info("Stress test completed for problem [{}]: {}/{} submitted ({} failed) in {} ms",
                targetProblem.getCode(), submittedCount.get(), effectiveCount, failedCount.get(), elapsed);

        String err = failedCount.get() > 0 ? failedCount.get() + " bài nộp gặp lỗi khi đẩy vào hàng đợi." : null;
        return new StressTestResult(effectiveCount, submittedCount.get(), failedCount.get(),
                targetProblem.getCode(), elapsed, false, err);
    }

    private List<ContestantDTO> loadActiveContestants() {
        try {
            List<ContestantDTO> all = target.getContestants();
            if (all == null) {
                return List.of();
            }
            return all.stream().filter(c -> c != null && !c.isLocked()).toList();
        } catch (Exception e) {
            logger.warn("Could not fetch active contestants for stress test, using fallback identity: {}", e.getMessage());
            return List.of();
        }
    }

    private static final class ControllerTarget implements SubmissionTarget {
        private final MasterBackendController controller;

        private ControllerTarget(MasterBackendController controller) {
            this.controller = controller;
        }

        @Override
        public List<ProblemDTO> getProblems() {
            return controller.getAllProblems();
        }

        @Override
        public List<ContestantDTO> getContestants() {
            return controller.getAllContestants();
        }

        @Override
        public SubmissionDTO submit(SubmissionDTO submission) throws Exception {
            return controller.submitLocalSubmission(submission);
        }
    }
}
