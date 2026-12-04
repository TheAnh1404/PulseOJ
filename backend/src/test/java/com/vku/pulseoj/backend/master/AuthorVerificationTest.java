package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class AuthorVerificationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static String previousMockDbProp;

    private final MasterBackendController controller = new MasterBackendController();
    private final SubmissionDAO submissionDAO = new SubmissionDAO();
    private final ProblemDAO problemDAO = new ProblemDAO();

    @BeforeAll
    static void enableMockDbMode() {
        previousMockDbProp = System.getProperty("PULSE_OFFLINE_MOCK_DB");
        System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
        if (!NeonDataSourceConfig.isMockMode()) {
            NeonDataSourceConfig.close();
            NeonDataSourceConfig.init();
        }
        assertTrue(NeonDataSourceConfig.isMockMode(), "Tests must run in Mock DB mode");
    }

    @AfterAll
    static void restoreMockDbMode() {
        if (previousMockDbProp == null) {
            System.clearProperty("PULSE_OFFLINE_MOCK_DB");
        } else {
            System.setProperty("PULSE_OFFLINE_MOCK_DB", previousMockDbProp);
        }
        NeonDataSourceConfig.close();
    }

    private static ProblemDTO createDryRunProblem() {
        return new ProblemDTO(null, "DRY_" + SEQ.incrementAndGet(), "Dry Run Sum", "A + B", 2000, 256);
    }

    private static List<TestCaseDTO> twoSumTestCases() {
        return List.of(
                new TestCaseDTO(1, 0, 1, "2 3\n", "5\n", true),
                new TestCaseDTO(2, 0, 2, "100 250\n", "350\n", false)
        );
    }

    private List<Integer> snapshotSubmissionIds() {
        return submissionDAO.getAllSubmissions().stream()
                .map(SubmissionDTO::getId)
                .collect(Collectors.toList());
    }

    @Test
    void verifyProblemWithSolutionAcceptedDoesNotPersistOrEnqueue() {
        List<Integer> beforeIds = snapshotSubmissionIds();
        List<JudgeResultDTO> progress = new CopyOnWriteArrayList<>();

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

        SubmissionDTO result = controller.verifyProblemWithSolution(
                createDryRunProblem(), twoSumTestCases(), Language.JAVA, validJava, progress::add);

        assertNotNull(result);
        assertEquals(Verdict.AC, result.getVerdict());
        assertEquals("Author-DryRun", result.getWorkerId());
        assertEquals(2, progress.size());
        assertEquals(Verdict.AC, progress.get(0).getVerdict());
        assertFalse(progress.get(0).isFinalVerdict());
        assertEquals(Verdict.AC, progress.get(1).getVerdict());
        assertTrue(progress.get(1).isFinalVerdict());

        assertEquals(beforeIds, snapshotSubmissionIds(), "Dry-run AC must NOT persist to SubmissionDAO");
        assertEquals(0, controller.getDispatcher().getTotalActiveQueueLoad(), "Dry-run must NOT touch SubmissionDispatcher");
    }

    @Test
    void verifyProblemWithSolutionWrongAnswerDoesNotPersist() {
        List<Integer> beforeIds = snapshotSubmissionIds();
        List<JudgeResultDTO> progress = new CopyOnWriteArrayList<>();

        String wrongJava = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        if (sc.hasNextLong()) {
                            long a = sc.nextLong();
                            long b = sc.nextLong();
                            System.out.println(a - b);
                        }
                    }
                }
                """;

        SubmissionDTO result = controller.verifyProblemWithSolution(
                createDryRunProblem(), twoSumTestCases(), Language.JAVA, wrongJava, progress::add);

        assertNotNull(result);
        assertEquals(Verdict.WA, result.getVerdict());
        assertEquals(1, progress.size(), "WA should stop at first failing test case");
        assertEquals(Verdict.WA, progress.get(0).getVerdict());
        assertTrue(progress.get(0).isFinalVerdict());

        assertEquals(beforeIds, snapshotSubmissionIds(), "Dry-run WA must NOT persist to SubmissionDAO");
    }

    @Test
    void verifyProblemWithSolutionCompileErrorDoesNotPersist() {
        List<Integer> beforeIds = snapshotSubmissionIds();
        List<JudgeResultDTO> progress = new CopyOnWriteArrayList<>();

        String brokenJava = """
                public class Main {
                    public static void main(String[] args) {
                        undeclaredMethod();
                    }
                }
                """;

        SubmissionDTO result = controller.verifyProblemWithSolution(
                createDryRunProblem(), twoSumTestCases(), Language.JAVA, brokenJava, progress::add);

        assertNotNull(result);
        assertEquals(Verdict.CE, result.getVerdict());
        assertNotNull(result.getCompilerOutput());
        assertFalse(result.getCompilerOutput().isBlank());
        assertEquals(1, progress.size());
        assertEquals(Verdict.CE, progress.get(0).getVerdict());
        assertTrue(progress.get(0).isFinalVerdict());

        assertEquals(beforeIds, snapshotSubmissionIds(), "Dry-run CE must NOT persist to SubmissionDAO");
    }

    @Test
    void abortAuthorVerificationStopsLongRunningDryRunWithoutPersisting() throws Exception {
        List<Integer> beforeIds = snapshotSubmissionIds();
        ProblemDTO slowProblem = new ProblemDTO(null, "SLOW_" + SEQ.incrementAndGet(), "Slow", "Sleep", 15000, 256);
        List<TestCaseDTO> singleTest = List.of(new TestCaseDTO(1, 0, 1, "", "done\n", true));
        String slowJava = """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        Thread.sleep(10000);
                        System.out.println("done");
                    }
                }
                """;

        CompletableFuture<SubmissionDTO> future = CompletableFuture.supplyAsync(() ->
                controller.verifyProblemWithSolution(slowProblem, singleTest, Language.JAVA, slowJava, null));

        long deadline = System.currentTimeMillis() + 5_000L;
        while (!future.isDone() && System.currentTimeMillis() < deadline) {
            Thread.sleep(200L);
            controller.abortAuthorVerification();
        }

        SubmissionDTO result = future.get(3, TimeUnit.SECONDS);
        assertNotNull(result);
        assertNotEquals(Verdict.AC, result.getVerdict(), "Aborted dry-run must not report AC");
        assertEquals(beforeIds, snapshotSubmissionIds(), "Aborted dry-run must NOT persist to SubmissionDAO");
    }

    @Test
    void controllerDelegatesBatchInsertAndScheduleBoundary() throws Exception {
        long base = System.currentTimeMillis() + 20_000_000_000L;
        ProblemDTO prob = controller.saveProblem(new ProblemDTO(
                null, "CTRL_B_" + SEQ.incrementAndGet(), "Controller Batch", "Desc", 1000, 256,
                base + 15_000L, base + 45_000L));
        try {
            List<TestCaseDTO> added = controller.addTestCasesBatch(prob.getId(), List.of(
                    new TestCaseDTO(null, null, 2, "2", "4", false),
                    new TestCaseDTO(null, null, 1, "1", "2", true)
            ));
            assertEquals(2, added.size());
            assertEquals(2, controller.getTestCases(prob.getId(), true).size());
            assertEquals(1, controller.getTestCases(prob.getId(), false).size());

            assertEquals(base + 15_000L, controller.getNextProblemScheduleBoundaryMs(base));
            assertEquals(base + 45_000L, controller.getNextProblemScheduleBoundaryMs(base + 15_000L));
            assertNull(controller.getNextProblemScheduleBoundaryMs(base + 45_000L));
        } finally {
            problemDAO.deleteProblem(prob.getId());
        }
    }
}
