package com.vku.pulseoj.backend.client;

import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO.ProblemScoreDetail;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.enums.Verdict;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [TV3] ACM-ICPC Scoreboard Calculator.
 * Calculates solved problems, 20-minute penalty per rejected submission, and deterministic rankings.
 */
public class IcpcScoreboardCalculator {

    public static final int PENALTY_MINUTES_PER_REJECTED = 20;

    private static final Comparator<ScoreboardRowDTO> SCOREBOARD_ROW_ORDER = Comparator
            .comparingInt(ScoreboardRowDTO::getSolvedCount).reversed()
            .thenComparingLong(ScoreboardRowDTO::getTotalPenaltyMinutes)
            .thenComparing(row -> row.getUsername() != null ? row.getUsername().toLowerCase(Locale.ROOT) : "")
            .thenComparing(ScoreboardRowDTO::getContestantId, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * Computes the complete scoreboard given all contestants and submissions.
     *
     * @param contestants List of active contestants
     * @param submissions All submissions sorted chronologically (or will be sorted)
     * @param contestStartTimestamp Epoch milliseconds of contest start
     * @return Sorted list of ScoreboardRowDTO with assigned ranks
     */
    public static List<ScoreboardRowDTO> calculate(List<ContestantDTO> contestants,
                                                   List<SubmissionDTO> submissions,
                                                   long contestStartTimestamp) {
        return calculate(contestants, submissions, Collections.emptyList(), contestStartTimestamp);
    }

    /**
     * Computes the complete scoreboard given contestants, submissions, and optional contest problems
     * so problems with zero submissions are also represented in each row's problem details.
     */
    public static List<ScoreboardRowDTO> calculate(List<ContestantDTO> contestants,
                                                   List<SubmissionDTO> submissions,
                                                   List<ProblemDTO> problems,
                                                   long contestStartTimestamp) {
        List<ContestantDTO> safeContestants = contestants != null ? contestants : Collections.emptyList();
        List<SubmissionDTO> safeSubmissions = submissions != null ? submissions : Collections.emptyList();
        List<ProblemDTO> safeProblems = problems != null ? problems : Collections.emptyList();

        Map<Integer, ScoreboardRowDTO> rowMap = new LinkedHashMap<>();
        for (ContestantDTO c : safeContestants) {
            if (c == null || c.getId() == null) {
                continue;
            }
            ScoreboardRowDTO row = new ScoreboardRowDTO(0, c.getId(), c.getUsername(), c.getFullName(), 0, 0);
            rowMap.put(c.getId(), row);
        }

        List<SubmissionDTO> sortedSubmissions = new ArrayList<>();
        for (SubmissionDTO s : safeSubmissions) {
            if (s != null) {
                sortedSubmissions.add(s);
            }
        }
        sortedSubmissions.sort(
                Comparator.comparingLong(SubmissionDTO::getSubmittedAt)
                        .thenComparing(SubmissionDTO::getId, Comparator.nullsLast(Comparator.naturalOrder()))
        );

        // Key: contestantId -> (problemCode -> detail)
        Map<Integer, Map<String, ProblemScoreDetail>> tracker = new HashMap<>();

        for (SubmissionDTO sub : sortedSubmissions) {
            Integer cid = sub.getContestantId();
            if (cid == null || !rowMap.containsKey(cid)) continue;

            String pcode = sub.getProblemCode();
            if (pcode == null || pcode.isBlank()) continue;

            Map<String, ProblemScoreDetail> userProblems = tracker.computeIfAbsent(cid, k -> new LinkedHashMap<>());
            ProblemScoreDetail detail = userProblems.computeIfAbsent(pcode, k -> new ProblemScoreDetail(pcode, false, 0, 0, false));

            if (detail.isSolved()) {
                // Once AC, ignore any subsequent submissions on this problem
                continue;
            }

            if (sub.getVerdict() == Verdict.AC) {
                detail.setSolved(true);
                detail.setHasPending(false);
                long elapsedMillis = Math.max(0, sub.getSubmittedAt() - contestStartTimestamp);
                long elapsedMinutes = elapsedMillis / (1000 * 60);
                detail.setSolvedTimeMinutes(elapsedMinutes);
            } else if (sub.getVerdict() == Verdict.PENDING || sub.getVerdict() == Verdict.RUNNING) {
                detail.setHasPending(true);
            } else if (sub.getVerdict() == Verdict.WA || sub.getVerdict() == Verdict.TLE || sub.getVerdict() == Verdict.RE) {
                // Reject incurs 20 min penalty only IF problem is solved later
                detail.setFailedAttemptsBeforeAc(detail.getFailedAttemptsBeforeAc() + 1);
            }
            // Compilation Error (CE) does not add penalty in ICPC
        }

        // Aggregate totals for each contestant
        List<ScoreboardRowDTO> results = new ArrayList<>();
        for (ScoreboardRowDTO row : rowMap.values()) {
            Map<String, ProblemScoreDetail> tracked = tracker.getOrDefault(row.getContestantId(), Collections.emptyMap());
            Map<String, ProblemScoreDetail> userProblems = new LinkedHashMap<>();

            // Seed known contest problems first so 0-submission problems remain visible
            for (ProblemDTO problem : safeProblems) {
                if (problem != null && problem.getCode() != null && !problem.getCode().isBlank()) {
                    String pcode = problem.getCode();
                    ProblemScoreDetail existing = tracked.get(pcode);
                    userProblems.put(pcode, existing != null ? existing : new ProblemScoreDetail(pcode, false, 0, 0, false));
                }
            }
            for (Map.Entry<String, ProblemScoreDetail> entry : tracked.entrySet()) {
                userProblems.putIfAbsent(entry.getKey(), entry.getValue());
            }

            row.setProblemDetails(userProblems);

            int solved = 0;
            long penalty = 0;

            for (ProblemScoreDetail detail : userProblems.values()) {
                if (detail.isSolved()) {
                    solved++;
                    penalty += detail.getSolvedTimeMinutes() + ((long) detail.getFailedAttemptsBeforeAc() * PENALTY_MINUTES_PER_REJECTED);
                }
            }

            row.setSolvedCount(solved);
            row.setTotalPenaltyMinutes(penalty);
            results.add(row);
        }

        // Sort rows deterministically by ICPC rules: most solved, least penalty, then username/id
        results.sort(SCOREBOARD_ROW_ORDER);

        // Assign ranks (handles ties)
        for (int i = 0; i < results.size(); i++) {
            if (i > 0) {
                ScoreboardRowDTO prev = results.get(i - 1);
                ScoreboardRowDTO curr = results.get(i);
                if (curr.getSolvedCount() == prev.getSolvedCount() &&
                        curr.getTotalPenaltyMinutes() == prev.getTotalPenaltyMinutes()) {
                    curr.setRank(prev.getRank());
                } else {
                    curr.setRank(i + 1);
                }
            } else {
                results.get(0).setRank(1);
            }
        }

        return results;
    }
}
