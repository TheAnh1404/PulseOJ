package com.vku.pulseoj.backend.db;

import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class ProblemAndSubmissionDAOTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static String previousMockDbProp;
    private final ProblemDAO problemDAO = new ProblemDAO();
    private final SubmissionDAO submissionDAO = new SubmissionDAO();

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

    private static String uniqueCode(String prefix) {
        return (prefix + "_" + SEQ.incrementAndGet() + "_" + (System.nanoTime() % 1_000_000L)).toUpperCase();
    }

    @Test
    void saveAndUpdateProblemLifecycleAndDuplicateCodeRejection() throws Exception {
        String code = uniqueCode("prob");
        ProblemDTO p = new ProblemDTO(null, "  " + code.toLowerCase() + "  ", "  Sample Title  ", "Desc", 1500, 512);
        ProblemDTO saved = problemDAO.saveProblem(p);

        assertNotNull(saved.getId());
        assertTrue(saved.getId() > 0);
        assertEquals(code, saved.getCode());
        assertEquals("Sample Title", saved.getTitle());

        ProblemDTO fetched = problemDAO.getProblemById(saved.getId(), true);
        assertNotNull(fetched);
        assertEquals(code, fetched.getCode());
        assertEquals(1500, fetched.getTimeLimitMs());

        // Duplicate code rejected
        ProblemDTO dup = new ProblemDTO(null, code, "Another Title", "Desc2", 1000, 256);
        assertThrows(IllegalStateException.class, () -> problemDAO.saveProblem(dup));

        // Update metadata
        String updatedCode = uniqueCode("upd");
        ProblemDTO toUpdate = new ProblemDTO(saved.getId(), updatedCode, "Updated Title", "Updated Desc", 2000, 128);
        ProblemDTO updated = problemDAO.updateProblem(toUpdate);
        assertEquals(updatedCode, updated.getCode());
        assertEquals("Updated Title", updated.getTitle());

        ProblemDTO fetchedUpdated = problemDAO.getProblemById(saved.getId(), true);
        assertNotNull(fetchedUpdated);
        assertEquals(updatedCode, fetchedUpdated.getCode());
        assertEquals("Updated Title", fetchedUpdated.getTitle());
        assertEquals("Updated Desc", fetchedUpdated.getDescription());
        assertEquals(2000, fetchedUpdated.getTimeLimitMs());
        assertEquals(128, fetchedUpdated.getMemoryLimitMb());

        // Updating nonexistent problem throws SQLException
        ProblemDTO missing = new ProblemDTO(99999999, uniqueCode("miss"), "Missing", "Desc", 1000, 256);
        assertThrows(SQLException.class, () -> problemDAO.updateProblem(missing));
    }

    @Test
    void deleteProblemSucceedsWhenUnusedAndRejectsWhenHasSubmissions() throws Exception {
        // Unused problem can be deleted along with its test cases
        ProblemDTO unused = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("unused"), "Unused", "Desc", 1000, 256));
        problemDAO.addTestCase(new TestCaseDTO(null, unused.getId(), 1, "1", "1", true));
        assertFalse(submissionDAO.hasSubmissionsForProblem(unused.getId()));
        assertTrue(problemDAO.deleteProblem(unused.getId()));
        assertNull(problemDAO.getProblemById(unused.getId(), true));
        assertTrue(problemDAO.getTestCasesForProblem(unused.getId(), true).isEmpty());
        assertFalse(problemDAO.deleteProblem(unused.getId()));

        // Problem with submissions must NOT be deleted
        ProblemDTO used = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("used"), "Used Problem", "Desc", 1000, 256));
        problemDAO.addTestCase(new TestCaseDTO(null, used.getId(), 1, "2", "4", true));

        SubmissionDTO sub = new SubmissionDTO(null, 5000 + SEQ.incrementAndGet(), "tester",
                used.getId(), used.getCode(), Language.JAVA, "public class Main {}");
        submissionDAO.saveSubmission(sub);

        assertTrue(submissionDAO.hasSubmissionsForProblem(used.getId()));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> problemDAO.deleteProblem(used.getId()));
        assertEquals("Không thể xóa đề bài đã có bài nộp của thí sinh để bảo toàn lịch sử chấm bài.", ex.getMessage());

        // Problem and its test cases must remain intact
        assertNotNull(problemDAO.getProblemById(used.getId(), true));
        assertEquals(1, problemDAO.getTestCasesForProblem(used.getId(), true).size());
    }

    @Test
    void hiddenTestIsolationBetweenSampleOnlyAndFullFetch() throws Exception {
        ProblemDTO prob = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("iso"), "Isolation", "Desc", 1000, 256));
        problemDAO.addTestCase(new TestCaseDTO(null, prob.getId(), 1, "1 2", "3", true));
        problemDAO.addTestCase(new TestCaseDTO(null, prob.getId(), 2, "10 20", "30", false));
        problemDAO.addTestCase(new TestCaseDTO(null, prob.getId(), 3, "-5 5", "0", false));

        ProblemDTO publicView = problemDAO.getProblemById(prob.getId(), false);
        assertNotNull(publicView);
        assertEquals(1, publicView.getTestCases().size());
        assertTrue(publicView.getTestCases().get(0).isSample());
        assertEquals(1, publicView.getTestCases().get(0).getTestOrder());

        ProblemDTO fullView = problemDAO.getProblemById(prob.getId(), true);
        assertNotNull(fullView);
        assertEquals(3, fullView.getTestCases().size());
        assertEquals(1, fullView.getTestCases().get(0).getTestOrder());
        assertEquals(2, fullView.getTestCases().get(1).getTestOrder());
        assertEquals(3, fullView.getTestCases().get(2).getTestOrder());

        // getAllProblems should also expose only sample test cases
        ProblemDTO inList = problemDAO.getAllProblems().stream()
                .filter(p -> prob.getId().equals(p.getId()))
                .findFirst()
                .orElseThrow();
        assertEquals(1, inList.getTestCases().size());
        assertTrue(inList.getTestCases().get(0).isSample());
    }

    @Test
    void testCaseCrudAndDuplicateTestOrderEnforcement() throws Exception {
        ProblemDTO prob1 = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("tc1"), "TC Problem 1", "Desc", 1000, 256));
        ProblemDTO prob2 = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("tc2"), "TC Problem 2", "Desc", 1000, 256));

        TestCaseDTO tc1 = problemDAO.addTestCase(new TestCaseDTO(null, prob1.getId(), 1, "in1", "out1", true));
        TestCaseDTO tc2 = problemDAO.addTestCase(new TestCaseDTO(null, prob1.getId(), 2, "in2", "out2", false));
        assertNotNull(tc1.getId());
        assertNotNull(tc2.getId());

        // Same testOrder on same problem rejected
        IllegalStateException addDupEx = assertThrows(IllegalStateException.class,
                () -> problemDAO.addTestCase(new TestCaseDTO(null, prob1.getId(), 1, "dupIn", "dupOut", false)));
        assertEquals("Test order already exists for problem " + prob1.getId() + ": 1", addDupEx.getMessage());

        // Same testOrder on a different problem is allowed
        TestCaseDTO otherProbTc = problemDAO.addTestCase(new TestCaseDTO(null, prob2.getId(), 1, "p2in", "p2out", true));
        assertNotNull(otherProbTc.getId());

        // Updating testCase to collide with another testOrder on same problem is rejected
        IllegalStateException updDupEx = assertThrows(IllegalStateException.class,
                () -> problemDAO.updateTestCase(new TestCaseDTO(tc2.getId(), prob1.getId(), 1, "in2_upd", "out2_upd", false)));
        assertEquals("Test order already exists for problem " + prob1.getId() + ": 1", updDupEx.getMessage());

        // Updating testCase with its own testOrder or a free order succeeds
        TestCaseDTO updatedTc2 = problemDAO.updateTestCase(
                new TestCaseDTO(tc2.getId(), prob1.getId(), 3, "in2_new", "out2_new", true));
        assertEquals(3, updatedTc2.getTestOrder());
        assertEquals(prob1.getId(), updatedTc2.getProblemId());

        List<TestCaseDTO> afterUpdate = problemDAO.getTestCasesForProblem(prob1.getId(), true);
        assertEquals(2, afterUpdate.size());
        assertEquals("in2_new", afterUpdate.get(1).getInputData());
        assertTrue(afterUpdate.get(1).isSample());

        // Delete testCase frees its order
        assertTrue(problemDAO.deleteTestCase(tc1.getId()));
        assertFalse(problemDAO.deleteTestCase(tc1.getId()));
        TestCaseDTO reAdded = problemDAO.addTestCase(new TestCaseDTO(null, prob1.getId(), 1, "reIn", "reOut", true));
        assertNotNull(reAdded.getId());
    }

    @Test
    void submissionDaoSaveUpdateVerdictAndDescendingOrderQueries() throws Exception {
        int contestantA = 800_000 + SEQ.incrementAndGet();
        int contestantB = 800_000 + SEQ.incrementAndGet();
        ProblemDTO prob = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("subp"), "Sub Prob", "Desc", 1000, 256));

        SubmissionDTO s1 = submissionDAO.saveSubmission(new SubmissionDTO(
                null, contestantA, "userA", prob.getId(), prob.getCode(), Language.CPP, "int main(){}"));
        SubmissionDTO s2 = submissionDAO.saveSubmission(new SubmissionDTO(
                null, contestantB, "userB", prob.getId(), prob.getCode(), Language.PYTHON, "print(1)"));
        SubmissionDTO s3 = submissionDAO.saveSubmission(new SubmissionDTO(
                null, contestantA, "userA", prob.getId(), prob.getCode(), Language.JAVA, "class Main{}"));

        assertNotNull(s1.getId());
        assertEquals(Verdict.PENDING, s1.getVerdict());
        assertTrue(s1.getSubmittedAt() > 0);
        assertTrue(s1.getId() < s2.getId() && s2.getId() < s3.getId());

        submissionDAO.updateVerdict(s1.getId(), Verdict.AC, 42L, 1024L, "OK", "worker-1");
        SubmissionDTO reloaded = submissionDAO.getById(s1.getId());
        assertNotNull(reloaded);
        assertEquals(Verdict.AC, reloaded.getVerdict());
        assertEquals(42L, reloaded.getExecutionTimeMs());
        assertEquals(1024L, reloaded.getMemoryUsedKb());
        assertEquals("OK", reloaded.getCompilerOutput());
        assertEquals("worker-1", reloaded.getWorkerId());
        assertTrue(reloaded.getJudgedAt() > 0);

        List<SubmissionDTO> byA = submissionDAO.getByContestant(contestantA);
        assertEquals(2, byA.size());
        assertEquals(s3.getId(), byA.get(0).getId());
        assertEquals(s1.getId(), byA.get(1).getId());

        List<SubmissionDTO> all = submissionDAO.getAllSubmissions();
        assertTrue(all.size() >= 3);
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i - 1).getId() > all.get(i).getId(),
                    "getAllSubmissions must return submissions in descending id order");
        }
    }

    @Test
    void saveSubmissionEnforcesAuthoritativeServerClock() throws Exception {
        int contestantId = 850_000 + SEQ.incrementAndGet();
        ProblemDTO prob = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("clk"), "Clock Prob", null, 1000, 256));
        assertEquals("", prob.getDescription(), "Null problem description must be normalized to empty string");

        SubmissionDTO skewed = new SubmissionDTO(
                null, contestantId, "skewUser", prob.getId(), prob.getCode(), Language.JAVA, "class Main {}");
        skewed.setSubmittedAt(1000L); // Severely skewed client timestamp

        long before = System.currentTimeMillis();
        SubmissionDTO saved = submissionDAO.saveSubmission(skewed);
        long after = System.currentTimeMillis();

        assertTrue(saved.getSubmittedAt() >= before && saved.getSubmittedAt() <= after,
                "saveSubmission must stamp authoritative Master Server time instead of trusting client clock");
    }

    @Test
    void mockSeedProblemsMatchSchemaTestCaseCounts() {
        List<TestCaseDTO> twoSumFull = problemDAO.getTestCasesForProblem(1, true);
        List<TestCaseDTO> twoSumSample = problemDAO.getTestCasesForProblem(1, false);
        assertEquals(8, twoSumFull.size(), "TWO_SUM mock seed must have 8 test cases");
        assertEquals(1, twoSumSample.size(), "TWO_SUM mock seed must have 1 sample test case");

        List<TestCaseDTO> factorialFull = problemDAO.getTestCasesForProblem(2, true);
        List<TestCaseDTO> factorialSample = problemDAO.getTestCasesForProblem(2, false);
        assertEquals(8, factorialFull.size(), "FACTORIAL mock seed must have 8 test cases");
        assertEquals(1, factorialSample.size(), "FACTORIAL mock seed must have 1 sample test case");
    }

    @Test
    void schedulePersistenceAndVisibilityFiltering() throws Exception {
        long now = System.currentTimeMillis();

        ProblemDTO upcoming = new ProblemDTO(null, uniqueCode("upc"), "Upcoming Problem", "Desc", 1000, 256,
                now + 60_000L, now + 120_000L);
        ProblemDTO open = new ProblemDTO(null, uniqueCode("opn"), "Open Problem", "Desc", 1000, 256,
                now - 60_000L, now + 60_000L);
        ProblemDTO closed = new ProblemDTO(null, uniqueCode("cls"), "Closed Problem", "Desc", 1000, 256,
                now - 120_000L, now - 1_000L);

        upcoming = problemDAO.saveProblem(upcoming);
        open = problemDAO.saveProblem(open);
        closed = problemDAO.saveProblem(closed);

        problemDAO.addTestCase(new TestCaseDTO(null, open.getId(), 1, "1", "1", true));
        problemDAO.addTestCase(new TestCaseDTO(null, open.getId(), 2, "2", "2", false));

        ProblemDTO fetchedOpen = problemDAO.getProblemById(open.getId(), false);
        assertNotNull(fetchedOpen);
        assertEquals(open.getAvailableFrom(), fetchedOpen.getAvailableFrom());
        assertEquals(open.getAvailableUntil(), fetchedOpen.getAvailableUntil());
        assertEquals(1, fetchedOpen.getTestCases().size(), "Only sample test case should be returned");

        // Update schedule on upcoming -> make it open, and clear schedule on closed -> make it open
        ProblemDTO updatedUpcoming = new ProblemDTO(upcoming.getId(), upcoming.getCode(), upcoming.getTitle(),
                upcoming.getDescription(), upcoming.getTimeLimitMs(), upcoming.getMemoryLimitMb(),
                now + 120_000L, now + 240_000L);
        problemDAO.updateProblem(updatedUpcoming);
        ProblemDTO reloadedUpcoming = problemDAO.getProblemById(upcoming.getId(), true);
        assertEquals(now + 120_000L, reloadedUpcoming.getAvailableFrom());
        assertEquals(now + 240_000L, reloadedUpcoming.getAvailableUntil());

        final int upcomingId = upcoming.getId();
        final int openId = open.getId();
        final int closedId = closed.getId();

        // getAllProblems returns all problems (Master admin view)
        List<ProblemDTO> all = problemDAO.getAllProblems();
        assertTrue(all.stream().anyMatch(p -> p.getId() == upcomingId));
        assertTrue(all.stream().anyMatch(p -> p.getId() == openId));
        assertTrue(all.stream().anyMatch(p -> p.getId() == closedId));

        // getVisibleProblems(now) hides UPCOMING, keeps OPEN and CLOSED
        List<ProblemDTO> visible = problemDAO.getVisibleProblems(now);
        assertFalse(visible.stream().anyMatch(p -> p.getId() == upcomingId));
        assertTrue(visible.stream().anyMatch(p -> p.getId() == openId));
        assertTrue(visible.stream().anyMatch(p -> p.getId() == closedId));
        ProblemDTO openFromVisible = visible.stream().filter(p -> p.getId() == openId).findFirst().orElseThrow();
        assertEquals(1, openFromVisible.getTestCases().size(), "getVisibleProblems must include sample test cases only");

        // getAvailableProblems(now) returns only OPEN problems
        List<ProblemDTO> available = problemDAO.getAvailableProblems(now);
        assertFalse(available.stream().anyMatch(p -> p.getId() == upcomingId));
        assertTrue(available.stream().anyMatch(p -> p.getId() == openId));
        assertFalse(available.stream().anyMatch(p -> p.getId() == closedId));
        ProblemDTO openFromAvailable = available.stream().filter(p -> p.getId() == openId).findFirst().orElseThrow();
        assertEquals(1, openFromAvailable.getTestCases().size(), "getAvailableProblems must include sample test cases only");
    }

    @Test
    void addTestCasesBatchInsertsSortedAndRejectsDuplicates() throws Exception {
        ProblemDTO prob = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("batch"), "Batch Prob", "Desc", 1000, 256));

        List<TestCaseDTO> batch = List.of(
                new TestCaseDTO(null, null, 3, "10 20", "30", false),
                new TestCaseDTO(null, null, 1, "1 2", "3", true),
                new TestCaseDTO(null, null, 2, null, null, false)
        );
        List<TestCaseDTO> persisted = problemDAO.addTestCasesBatch(prob.getId(), batch);
        assertEquals(3, persisted.size());
        for (TestCaseDTO tc : persisted) {
            assertNotNull(tc.getId());
            assertEquals(prob.getId(), tc.getProblemId());
        }

        List<TestCaseDTO> storedAll = problemDAO.getTestCasesForProblem(prob.getId(), true);
        assertEquals(3, storedAll.size());
        assertEquals(1, storedAll.get(0).getTestOrder());
        assertEquals(2, storedAll.get(1).getTestOrder());
        assertEquals("", storedAll.get(1).getInputData());
        assertEquals("", storedAll.get(1).getExpectedOutput());
        assertEquals(3, storedAll.get(2).getTestOrder());

        List<TestCaseDTO> storedSample = problemDAO.getTestCasesForProblem(prob.getId(), false);
        assertEquals(1, storedSample.size());
        assertEquals(1, storedSample.get(0).getTestOrder());

        // Duplicate against existing test_order rolls back / adds nothing
        List<TestCaseDTO> collidingBatch = List.of(
                new TestCaseDTO(null, prob.getId(), 4, "4", "4", false),
                new TestCaseDTO(null, prob.getId(), 2, "dup", "dup", false)
        );
        assertThrows(IllegalStateException.class, () -> problemDAO.addTestCasesBatch(prob.getId(), collidingBatch));
        assertEquals(3, problemDAO.getTestCasesForProblem(prob.getId(), true).size());

        // Duplicate within batch itself adds nothing
        List<TestCaseDTO> internalDupBatch = List.of(
                new TestCaseDTO(null, prob.getId(), 5, "5", "5", false),
                new TestCaseDTO(null, prob.getId(), 5, "5b", "5b", false)
        );
        assertThrows(IllegalStateException.class, () -> problemDAO.addTestCasesBatch(prob.getId(), internalDupBatch));
        assertEquals(3, problemDAO.getTestCasesForProblem(prob.getId(), true).size());

        // Invalid args rejected
        assertThrows(IllegalArgumentException.class, () -> problemDAO.addTestCasesBatch(0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> problemDAO.addTestCasesBatch(prob.getId(), null));
    }

    @Test
    void addTestCasesBatchEmptyListReturnsEmptyAndPreservesExisting() throws Exception {
        ProblemDTO prob = problemDAO.saveProblem(new ProblemDTO(null, uniqueCode("emptyb"), "Empty Batch", "Desc", 1000, 256));
        problemDAO.addTestCase(new TestCaseDTO(null, prob.getId(), 1, "1", "1", true));

        List<TestCaseDTO> result = problemDAO.addTestCasesBatch(prob.getId(), List.of());
        assertTrue(result.isEmpty());
        assertEquals(1, problemDAO.getTestCasesForProblem(prob.getId(), true).size());
    }

    @Test
    void getNextScheduleBoundaryMsReturnsEarliestStrictlyFutureTimestamp() throws Exception {
        long base = System.currentTimeMillis() + 10_000_000_000L;
        assertNull(problemDAO.getNextScheduleBoundaryMs(base));

        ProblemDTO p1 = problemDAO.saveProblem(new ProblemDTO(
                null, uniqueCode("bnd1"), "Boundary 1", "Desc", 1000, 256,
                base - 5_000L, base + 30_000L));
        ProblemDTO p2 = problemDAO.saveProblem(new ProblemDTO(
                null, uniqueCode("bnd2"), "Boundary 2", "Desc", 1000, 256,
                base + 10_000L, base + 50_000L));
        ProblemDTO p3 = problemDAO.saveProblem(new ProblemDTO(
                null, uniqueCode("bnd3"), "Boundary 3", "Desc", 1000, 256,
                base, null));

        try {
            assertEquals(base + 10_000L, problemDAO.getNextScheduleBoundaryMs(base));
            assertEquals(base + 30_000L, problemDAO.getNextScheduleBoundaryMs(base + 10_000L));
            assertEquals(base + 50_000L, problemDAO.getNextScheduleBoundaryMs(base + 30_000L));
            assertNull(problemDAO.getNextScheduleBoundaryMs(base + 50_000L));
        } finally {
            problemDAO.deleteProblem(p1.getId());
            problemDAO.deleteProblem(p2.getId());
            problemDAO.deleteProblem(p3.getId());
        }
    }
}
