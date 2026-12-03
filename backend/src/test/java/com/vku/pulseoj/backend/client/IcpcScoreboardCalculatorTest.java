package com.vku.pulseoj.backend.client;

import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [TV3 Unit Test] Comprehensive Test Suite for IcpcScoreboardCalculator.
 * Validates international ACM-ICPC rules, 20-minute penalties, edge cases, and tie-breaking.
 */
public class IcpcScoreboardCalculatorTest {

    private long contestStartTime;
    private ContestantDTO alice;
    private ContestantDTO bob;
    private ContestantDTO charlie;

    @BeforeEach
    void setUp() {
        contestStartTime = 1000000000L; // Fixed epoch timestamp
        alice = new ContestantDTO(1, "alice", "Alice Nguyen", false, Instant.now());
        bob = new ContestantDTO(2, "bob", "Bob Tran", false, Instant.now());
        charlie = new ContestantDTO(3, "charlie", "Charlie Le", false, Instant.now());
    }

    private SubmissionDTO createSub(int subId, ContestantDTO contestant, String problemCode,
                                   Verdict verdict, long minutesFromStart) {
        SubmissionDTO sub = new SubmissionDTO(subId, contestant.getId(), contestant.getUsername(),
                100, problemCode, Language.JAVA, "public class Solution {}");
        sub.setVerdict(verdict);
        sub.setSubmittedAt(contestStartTime + (minutesFromStart * 60 * 1000L));
        return sub;
    }

    @Test
    @DisplayName("Edge Case 1: First Attempt AC incurs only solved time and 0 penalty")
    void testFirstAttemptAc_NoPenalty() {
        List<ContestantDTO> contestants = List.of(alice);
        List<SubmissionDTO> subs = List.of(
                createSub(101, alice, "TWO_SUM", Verdict.AC, 15)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(1, board.size());
        ScoreboardRowDTO row = board.get(0);
        assertEquals(1, row.getRank());
        assertEquals("alice", row.getUsername());
        assertEquals(1, row.getSolvedCount(), "Should have exactly 1 solved problem");
        assertEquals(15, row.getTotalPenaltyMinutes(), "Penalty should be exactly 15 minutes");

        ScoreboardRowDTO.ProblemScoreDetail detail = row.getProblemDetails().get("TWO_SUM");
        assertNotNull(detail);
        assertTrue(detail.isSolved());
        assertEquals(0, detail.getFailedAttemptsBeforeAc());
        assertEquals(15, detail.getSolvedTimeMinutes());
        assertEquals("+ (15m)", detail.getDisplayCell());
    }

    @Test
    @DisplayName("Edge Case 2: Multiple failed attempts before AC incur 20 minutes penalty each")
    void testMultipleFailedAttempts_ThenAc() {
        List<ContestantDTO> contestants = List.of(bob);
        List<SubmissionDTO> subs = List.of(
                createSub(201, bob, "FACTORIAL", Verdict.WA, 5),
                createSub(202, bob, "FACTORIAL", Verdict.TLE, 15),
                createSub(203, bob, "FACTORIAL", Verdict.RE, 25),
                createSub(204, bob, "FACTORIAL", Verdict.AC, 40)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(1, board.size());
        ScoreboardRowDTO row = board.get(0);
        assertEquals(1, row.getSolvedCount());
        // Penalty = 40 + (3 failed attempts * 20) = 40 + 60 = 100
        assertEquals(100, row.getTotalPenaltyMinutes(), "Expected 40m solved + 60m penalty = 100m");

        ScoreboardRowDTO.ProblemScoreDetail detail = row.getProblemDetails().get("FACTORIAL");
        assertNotNull(detail);
        assertTrue(detail.isSolved());
        assertEquals(3, detail.getFailedAttemptsBeforeAc());
        assertEquals("+3 (40m)", detail.getDisplayCell());
    }

    @Test
    @DisplayName("Edge Case 3: Failed attempts on an unsolved problem incur 0 penalty")
    void testMultipleFailedAttempts_NeverAc() {
        List<ContestantDTO> contestants = List.of(charlie);
        List<SubmissionDTO> subs = List.of(
                createSub(301, charlie, "GRAPH", Verdict.WA, 10),
                createSub(302, charlie, "GRAPH", Verdict.TLE, 20),
                createSub(303, charlie, "GRAPH", Verdict.RE, 30)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(1, board.size());
        ScoreboardRowDTO row = board.get(0);
        assertEquals(0, row.getSolvedCount(), "Should have 0 solved problems");
        assertEquals(0, row.getTotalPenaltyMinutes(), "Unsolved problem must NOT incur penalty");

        ScoreboardRowDTO.ProblemScoreDetail detail = row.getProblemDetails().get("GRAPH");
        assertNotNull(detail);
        assertFalse(detail.isSolved());
        assertEquals(3, detail.getFailedAttemptsBeforeAc());
        assertEquals("-3", detail.getDisplayCell());
    }

    @Test
    @DisplayName("Edge Case 4: Compilation Error (CE) does not incur 20-minute penalty in ICPC")
    void testCompilationError_NoPenaltyInIcpc() {
        List<ContestantDTO> contestants = List.of(alice);
        List<SubmissionDTO> subs = List.of(
                createSub(401, alice, "BINARY_SEARCH", Verdict.CE, 10), // CE should be ignored for penalty
                createSub(402, alice, "BINARY_SEARCH", Verdict.AC, 25)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(1, board.size());
        ScoreboardRowDTO row = board.get(0);
        assertEquals(1, row.getSolvedCount());
        // Penalty should only be 25 minutes (CE does not add 20 minutes)
        assertEquals(25, row.getTotalPenaltyMinutes(), "CE should not add 20-minute penalty");

        ScoreboardRowDTO.ProblemScoreDetail detail = row.getProblemDetails().get("BINARY_SEARCH");
        assertEquals(0, detail.getFailedAttemptsBeforeAc());
        assertEquals("+ (25m)", detail.getDisplayCell());
    }

    @Test
    @DisplayName("Edge Case 5: Submissions submitted after AC are completely ignored")
    void testSubmissionsAfterAc_Ignored() {
        List<ContestantDTO> contestants = List.of(alice);
        List<SubmissionDTO> subs = List.of(
                createSub(501, alice, "DP_KNAPSACK", Verdict.AC, 30),
                createSub(502, alice, "DP_KNAPSACK", Verdict.WA, 45), // Subsequent submission ignored
                createSub(503, alice, "DP_KNAPSACK", Verdict.AC, 55)  // Subsequent submission ignored
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(1, board.size());
        ScoreboardRowDTO row = board.get(0);
        assertEquals(1, row.getSolvedCount());
        assertEquals(30, row.getTotalPenaltyMinutes(), "Submissions after AC must not alter score or penalty");
    }

    @Test
    @DisplayName("Edge Case 6: Multiple problems and ranking with Tie-breaking")
    void testMultipleProblemsAndRanking_TieBreaking() {
        List<ContestantDTO> contestants = List.of(alice, bob, charlie);
        List<SubmissionDTO> subs = List.of(
                // Alice solves P1 (10m, AC) and P2 (1 fail, 30m, AC) -> 2 solved, penalty = 10 + (30 + 20) = 60m
                createSub(601, alice, "P1", Verdict.AC, 10),
                createSub(602, alice, "P2", Verdict.WA, 15),
                createSub(603, alice, "P2", Verdict.AC, 30),

                // Bob solves P1 (20m, AC) and P2 (0 fail, 50m, AC) -> 2 solved, penalty = 20 + 50 = 70m
                createSub(604, bob, "P1", Verdict.AC, 20),
                createSub(605, bob, "P2", Verdict.AC, 50),

                // Charlie solves P1 (5m, AC) -> 1 solved, penalty = 5m
                createSub(606, charlie, "P1", Verdict.AC, 5)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(3, board.size());

        // Rank 1: Alice (2 solved, 60m)
        ScoreboardRowDTO rank1 = board.get(0);
        assertEquals(1, rank1.getRank());
        assertEquals("alice", rank1.getUsername());
        assertEquals(2, rank1.getSolvedCount());
        assertEquals(60, rank1.getTotalPenaltyMinutes());

        // Rank 2: Bob (2 solved, 70m - higher penalty than Alice)
        ScoreboardRowDTO rank2 = board.get(1);
        assertEquals(2, rank2.getRank());
        assertEquals("bob", rank2.getUsername());
        assertEquals(2, rank2.getSolvedCount());
        assertEquals(70, rank2.getTotalPenaltyMinutes());

        // Rank 3: Charlie (1 solved, 5m - fewer solved problems)
        ScoreboardRowDTO rank3 = board.get(2);
        assertEquals(3, rank3.getRank());
        assertEquals("charlie", rank3.getUsername());
        assertEquals(1, rank3.getSolvedCount());
        assertEquals(5, rank3.getTotalPenaltyMinutes());
    }

    @Test
    @DisplayName("Edge Case 7: Identical solved count and penalty result in tied rank")
    void testTiedRankings() {
        List<ContestantDTO> contestants = List.of(alice, bob);
        List<SubmissionDTO> subs = List.of(
                createSub(701, alice, "P1", Verdict.AC, 25),
                createSub(702, bob, "P1", Verdict.AC, 25)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(contestants, subs, contestStartTime);

        assertEquals(2, board.size());
        assertEquals(1, board.get(0).getRank());
        assertEquals(1, board.get(1).getRank(), "Both contestants must share Rank 1 due to tie");
    }

    @Test
    @DisplayName("Edge Case 8: Deterministic tie-breaking regardless of input order and standard competition rank skip")
    void testDeterministicTieBreaking_OrderIndependent() {
        ContestantDTO dave = new ContestantDTO(4, "dave", "Dave Pham", false, Instant.now());
        List<SubmissionDTO> subs = List.of(
                createSub(801, charlie, "P1", Verdict.AC, 20),
                createSub(802, alice, "P1", Verdict.AC, 20),
                createSub(803, bob, "P1", Verdict.AC, 20),
                createSub(804, dave, "P1", Verdict.AC, 35)
        );

        List<ScoreboardRowDTO> boardOrder1 = IcpcScoreboardCalculator.calculate(
                List.of(charlie, bob, dave, alice), subs, contestStartTime);
        List<ScoreboardRowDTO> boardOrder2 = IcpcScoreboardCalculator.calculate(
                List.of(dave, alice, charlie, bob), subs, contestStartTime);

        List<String> expectedUsernames = List.of("alice", "bob", "charlie", "dave");
        assertEquals(expectedUsernames, boardOrder1.stream().map(ScoreboardRowDTO::getUsername).toList());
        assertEquals(expectedUsernames, boardOrder2.stream().map(ScoreboardRowDTO::getUsername).toList());

        assertEquals(1, boardOrder1.get(0).getRank());
        assertEquals(1, boardOrder1.get(1).getRank());
        assertEquals(1, boardOrder1.get(2).getRank());
        assertEquals(4, boardOrder1.get(3).getRank(), "Rank after a 3-way tie at #1 must be #4");
    }

    @Test
    @DisplayName("Edge Case 9: Zero-submission contest problems are included when problem list is provided")
    void testZeroSubmissionProblems_VisibleInAllRows() {
        List<ProblemDTO> problems = List.of(
                new ProblemDTO(1, "PROB_A", "Problem A", "Desc", 1000, 256),
                new ProblemDTO(2, "PROB_B", "Problem B", "Desc", 1000, 256),
                new ProblemDTO(3, "PROB_C", "Problem C", "Desc", 1000, 256)
        );
        List<SubmissionDTO> subs = List.of(
                createSub(901, alice, "PROB_A", Verdict.AC, 12)
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(
                List.of(alice, bob), subs, problems, contestStartTime);

        assertEquals(2, board.size());
        ScoreboardRowDTO aliceRow = board.get(0);
        assertEquals(List.of("PROB_A", "PROB_B", "PROB_C"), List.copyOf(aliceRow.getProblemDetails().keySet()));
        assertEquals("+ (12m)", aliceRow.getProblemDetails().get("PROB_A").getDisplayCell());
        assertEquals(".", aliceRow.getProblemDetails().get("PROB_B").getDisplayCell());
        assertEquals(".", aliceRow.getProblemDetails().get("PROB_C").getDisplayCell());

        ScoreboardRowDTO bobRow = board.get(1);
        assertEquals(List.of("PROB_A", "PROB_B", "PROB_C"), List.copyOf(bobRow.getProblemDetails().keySet()));
        assertEquals(".", bobRow.getProblemDetails().get("PROB_A").getDisplayCell());
        assertEquals(".", bobRow.getProblemDetails().get("PROB_B").getDisplayCell());
        assertEquals(".", bobRow.getProblemDetails().get("PROB_C").getDisplayCell());
    }

    @Test
    @DisplayName("Edge Case 10: Out-of-order submissions, PENDING/RUNNING states, and defensive null handling")
    void testOutOfOrderSubmissions_PendingStateAndNullSafety() {
        // Out-of-order submissions: AC at 20m appears BEFORE WA at 10m in input list
        List<SubmissionDTO> subs = Arrays.asList(
                null,
                createSub(1003, alice, "P1", Verdict.WA, 30),  // After AC -> ignored
                createSub(1002, alice, "P1", Verdict.AC, 20),  // AC after 1 WA -> 20 + 20 = 40m
                createSub(1001, alice, "P1", Verdict.WA, 10),  // Before AC -> +20m penalty
                createSub(1004, bob, "P1", Verdict.WA, 5),
                createSub(1005, bob, "P1", Verdict.PENDING, 15),
                createSub(1006, charlie, "P1", Verdict.AC, -5) // Before contest start -> clamped to 0m
        );

        List<ScoreboardRowDTO> board = IcpcScoreboardCalculator.calculate(
                Arrays.asList(alice, bob, charlie, null), subs, null, contestStartTime);

        assertEquals(3, board.size());

        // Charlie: 1 solved, 0m penalty (clamped) -> Rank 1
        assertEquals("charlie", board.get(0).getUsername());
        assertEquals(0, board.get(0).getTotalPenaltyMinutes());

        // Alice: 1 solved, 40m penalty (20m + 1*20m; post-AC WA ignored) -> Rank 2
        assertEquals("alice", board.get(1).getUsername());
        assertEquals(40, board.get(1).getTotalPenaltyMinutes());
        assertEquals(1, board.get(1).getProblemDetails().get("P1").getFailedAttemptsBeforeAc());

        // Bob: 0 solved, 1 WA + 1 PENDING -> "? (1)", 0 penalty -> Rank 3
        assertEquals("bob", board.get(2).getUsername());
        assertEquals(0, board.get(2).getSolvedCount());
        assertEquals(0, board.get(2).getTotalPenaltyMinutes());
        assertTrue(board.get(2).getProblemDetails().get("P1").isHasPending());
        assertEquals("? (1)", board.get(2).getProblemDetails().get("P1").getDisplayCell());
    }
}

