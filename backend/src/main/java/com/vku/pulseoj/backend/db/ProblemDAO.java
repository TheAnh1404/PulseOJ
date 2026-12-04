package com.vku.pulseoj.backend.db;

import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV1] Data Access Object for Contest Problems and Hidden Test Cases.
 * Interacts with Neon PostgreSQL with robust in-memory mock fallback.
 */
public class ProblemDAO {

    private static final Logger logger = LoggerFactory.getLogger(ProblemDAO.class);
    private static final String DELETE_BLOCKED_BY_SUBMISSIONS_MSG =
            "Không thể xóa đề bài đã có bài nộp của thí sinh để bảo toàn lịch sử chấm bài.";

    private static final Object MOCK_LOCK = new Object();
    private static final Map<Integer, ProblemDTO> MOCK_PROBLEMS = new ConcurrentHashMap<>();
    private static final Map<String, ProblemDTO> MOCK_PROBLEMS_BY_CODE = new ConcurrentHashMap<>();
    private static final Map<Integer, List<TestCaseDTO>> MOCK_TEST_CASES = new ConcurrentHashMap<>();
    private static final AtomicInteger PROBLEM_ID_GEN = new AtomicInteger(10);
    private static final AtomicInteger TEST_CASE_ID_GEN = new AtomicInteger(100);

    static {
        seedInitialMockData();
    }

    private static void seedInitialMockData() {
        // Problem 1: TWO_SUM
        int p1Id = 1;
        ProblemDTO p1 = new ProblemDTO(p1Id, "TWO_SUM", "Two Sum Problem",
                "Cho hai so nguyen A va B cach nhau boi dau cach tren mot dong. Hay in ra tong A + B tren mot dong duy nhat.\n\n" +
                "Input:\nDong duy nhat chua 2 so nguyen A, B (-10^9 <= A, B <= 10^9).\n\n" +
                "Output:\nIn ra mot so nguyen duy nhat la tong A + B.", 1000, 256);
        MOCK_PROBLEMS.put(p1Id, p1);
        MOCK_PROBLEMS_BY_CODE.put("TWO_SUM", p1);

        List<TestCaseDTO> p1Tests = new ArrayList<>();
        p1Tests.add(new TestCaseDTO(1, p1Id, 1, "2 3", "5", true));
        p1Tests.add(new TestCaseDTO(2, p1Id, 2, "-10 10", "0", false));
        p1Tests.add(new TestCaseDTO(3, p1Id, 3, "1000000 2000000", "3000000", false));
        p1Tests.add(new TestCaseDTO(4, p1Id, 4, "0 0", "0", false));
        p1Tests.add(new TestCaseDTO(5, p1Id, 5, "-1000000000 1000000000", "0", false));
        p1Tests.add(new TestCaseDTO(6, p1Id, 6, "-50 -75", "-125", false));
        p1Tests.add(new TestCaseDTO(7, p1Id, 7, "123456789 987654321", "1111111110", false));
        p1Tests.add(new TestCaseDTO(8, p1Id, 8, "1000000000 1000000000", "2000000000", false));
        MOCK_TEST_CASES.put(p1Id, p1Tests);
        p1.setTestCases(p1Tests);

        // Problem 2: FACTORIAL
        int p2Id = 2;
        ProblemDTO p2 = new ProblemDTO(p2Id, "FACTORIAL", "Tich Giai Thua N!",
                "Cho so nguyen N (0 <= N <= 12). Tinh N giai thua (N!).\n\n" +
                "Input:\nMot so nguyen N duy nhat.\n\n" +
                "Output:\nGia tri N!.", 1000, 256);
        MOCK_PROBLEMS.put(p2Id, p2);
        MOCK_PROBLEMS_BY_CODE.put("FACTORIAL", p2);

        List<TestCaseDTO> p2Tests = new ArrayList<>();
        p2Tests.add(new TestCaseDTO(9, p2Id, 1, "5", "120", true));
        p2Tests.add(new TestCaseDTO(10, p2Id, 2, "0", "1", false));
        p2Tests.add(new TestCaseDTO(11, p2Id, 3, "1", "1", false));
        p2Tests.add(new TestCaseDTO(12, p2Id, 4, "3", "6", false));
        p2Tests.add(new TestCaseDTO(13, p2Id, 5, "6", "720", false));
        p2Tests.add(new TestCaseDTO(14, p2Id, 6, "8", "40320", false));
        p2Tests.add(new TestCaseDTO(15, p2Id, 7, "10", "3628800", false));
        p2Tests.add(new TestCaseDTO(16, p2Id, 8, "12", "479001600", false));
        MOCK_TEST_CASES.put(p2Id, p2Tests);
        p2.setTestCases(p2Tests);
    }

    /**
     * Retrieves all problems with only their sample test cases populated.
     */
    public List<ProblemDTO> getAllProblems() {
        if (NeonDataSourceConfig.isMockMode()) {
            List<ProblemDTO> list = new ArrayList<>();
            for (ProblemDTO p : MOCK_PROBLEMS.values()) {
                ProblemDTO copy = shallowCopy(p);
                copy.setTestCases(getTestCasesForProblem(p.getId(), false));
                list.add(copy);
            }
            list.sort(java.util.Comparator.comparingInt(ProblemDTO::getId));
            return list;
        }

        List<ProblemDTO> list = new ArrayList<>();
        String sql = "SELECT id, code, title, description, time_limit_ms, memory_limit_mb, available_from, available_until " +
                     "FROM problems ORDER BY id ASC";
        try (Connection conn = NeonDataSourceConfig.getConnection()) {
            Map<Integer, List<TestCaseDTO>> sampleTestsByProblem = getAllSampleTestCasesGrouped(conn);
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ProblemDTO p = mapProblemRow(rs);
                    p.setTestCases(sampleTestsByProblem.getOrDefault(p.getId(), List.of()));
                    list.add(p);
                }
            }
        } catch (SQLException e) {
            logger.error("Error retrieving problems from DB: {}", e.getMessage());
        }
        return list;
    }

    /**
     * Returns the earliest schedule boundary timestamp strictly greater than {@code nowMs}
     * across {@code availableFrom} and {@code availableUntil} of all problems, or {@code null} if none exists.
     */
    public Long getNextScheduleBoundaryMs(long nowMs) {
        Long earliest = null;
        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                for (ProblemDTO p : MOCK_PROBLEMS.values()) {
                    earliest = minFutureTimestamp(earliest, p.getAvailableFrom(), nowMs);
                    earliest = minFutureTimestamp(earliest, p.getAvailableUntil(), nowMs);
                }
            }
            return earliest;
        }

        String sql = "SELECT available_from, available_until FROM problems " +
                     "WHERE available_from IS NOT NULL OR available_until IS NOT NULL";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Timestamp tsFrom = rs.getTimestamp("available_from");
                Timestamp tsUntil = rs.getTimestamp("available_until");
                earliest = minFutureTimestamp(earliest, tsFrom != null ? tsFrom.getTime() : null, nowMs);
                earliest = minFutureTimestamp(earliest, tsUntil != null ? tsUntil.getTime() : null, nowMs);
            }
        } catch (SQLException e) {
            logger.error("Error querying next schedule boundary: {}", e.getMessage());
        }
        return earliest;
    }

    private Long minFutureTimestamp(Long currentEarliest, Long candidateMs, long nowMs) {
        if (candidateMs == null || candidateMs <= nowMs) {
            return currentEarliest;
        }
        return (currentEarliest == null || candidateMs < currentEarliest) ? candidateMs : currentEarliest;
    }

    /**
     * Retrieves only problems currently open for submission at {@code nowMs}
     * (with sample test cases only).
     */
    public List<ProblemDTO> getAvailableProblems(long nowMs) {
        List<ProblemDTO> available = new ArrayList<>();
        for (ProblemDTO p : getAllProblems()) {
            if (p.isAvailableAt(nowMs)) {
                available.add(p);
            }
        }
        return available;
    }

    /**
     * Retrieves problems visible to contestants at {@code nowMs} (OPEN or CLOSED,
     * hiding UPCOMING problems whose {@code availableFrom} is still in the future),
     * with sample test cases only.
     */
    public List<ProblemDTO> getVisibleProblems(long nowMs) {
        List<ProblemDTO> visible = new ArrayList<>();
        for (ProblemDTO p : getAllProblems()) {
            if (p.getAvailableFrom() == null || nowMs >= p.getAvailableFrom()) {
                visible.add(p);
            }
        }
        return visible;
    }

    private Map<Integer, List<TestCaseDTO>> getAllSampleTestCasesGrouped(Connection conn) {
        Map<Integer, List<TestCaseDTO>> grouped = new java.util.HashMap<>();
        String sql = "SELECT id, problem_id, test_order, input_data, expected_output, is_sample " +
                     "FROM test_cases WHERE is_sample = TRUE ORDER BY problem_id ASC, test_order ASC";
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int problemId = rs.getInt("problem_id");
                grouped.computeIfAbsent(problemId, k -> new ArrayList<>()).add(new TestCaseDTO(
                        rs.getInt("id"),
                        problemId,
                        rs.getInt("test_order"),
                        rs.getString("input_data"),
                        rs.getString("expected_output"),
                        rs.getBoolean("is_sample")
                ));
            }
        } catch (SQLException e) {
            logger.error("Error batch-fetching sample test cases: {}", e.getMessage());
        }
        return grouped;
    }

    /**
     * Retrieves a single problem with sample tests or full hidden test cases.
     */
    public ProblemDTO getProblemById(int problemId, boolean includeHidden) {
        if (NeonDataSourceConfig.isMockMode()) {
            ProblemDTO p = MOCK_PROBLEMS.get(problemId);
            if (p != null) {
                ProblemDTO copy = shallowCopy(p);
                copy.setTestCases(getTestCasesForProblem(problemId, includeHidden));
                return copy;
            }
            return null;
        }

        String sql = "SELECT id, code, title, description, time_limit_ms, memory_limit_mb, available_from, available_until " +
                     "FROM problems WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, problemId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    ProblemDTO p = mapProblemRow(rs);
                    p.setTestCases(getTestCasesForProblem(conn, problemId, includeHidden));
                    return p;
                }
            }
        } catch (SQLException e) {
            logger.error("Error fetching problem {}: {}", problemId, e.getMessage());
        }
        return null;
    }

    public List<TestCaseDTO> getTestCasesForProblem(int problemId, boolean includeHidden) {
        if (NeonDataSourceConfig.isMockMode()) {
            List<TestCaseDTO> result = new ArrayList<>();
            synchronized (MOCK_LOCK) {
                List<TestCaseDTO> all = MOCK_TEST_CASES.get(problemId);
                if (all != null) {
                    for (TestCaseDTO tc : all) {
                        if (includeHidden || tc.isSample()) {
                            result.add(shallowCopyTestCase(tc));
                        }
                    }
                }
            }
            result.sort(java.util.Comparator.comparingInt(TestCaseDTO::getTestOrder));
            return result;
        }

        try (Connection conn = NeonDataSourceConfig.getConnection()) {
            return getTestCasesForProblem(conn, problemId, includeHidden);
        } catch (SQLException e) {
            logger.error("Error fetching test cases for problem {}: {}", problemId, e.getMessage());
            return new ArrayList<>();
        }
    }

    private List<TestCaseDTO> getTestCasesForProblem(Connection conn, int problemId, boolean includeHidden) {
        List<TestCaseDTO> list = new ArrayList<>();
        String sql = includeHidden
                ? "SELECT id, problem_id, test_order, input_data, expected_output, is_sample FROM test_cases WHERE problem_id = ? ORDER BY test_order ASC"
                : "SELECT id, problem_id, test_order, input_data, expected_output, is_sample FROM test_cases WHERE problem_id = ? AND is_sample = TRUE ORDER BY test_order ASC";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, problemId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new TestCaseDTO(
                            rs.getInt("id"),
                            rs.getInt("problem_id"),
                            rs.getInt("test_order"),
                            rs.getString("input_data"),
                            rs.getString("expected_output"),
                            rs.getBoolean("is_sample")
                    ));
                }
            }
        } catch (SQLException e) {
            logger.error("Error fetching test cases for problem {}: {}", problemId, e.getMessage());
        }
        return list;
    }

    public ProblemDTO saveProblem(ProblemDTO problem) throws Exception {
        if (problem == null || problem.getCode() == null || problem.getCode().isBlank()
                || problem.getTitle() == null || problem.getTitle().isBlank()) {
            throw new IllegalArgumentException("Problem code and title must not be empty");
        }
        if (problem.getTimeLimitMs() <= 0 || problem.getMemoryLimitMb() <= 0) {
            throw new IllegalArgumentException("Problem timeLimitMs and memoryLimitMb must be positive");
        }

        String normalizedCode = problem.getCode().trim().toUpperCase();
        String normalizedTitle = problem.getTitle().trim();
        String safeDescription = problem.getDescription() != null ? problem.getDescription() : "";

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                if (MOCK_PROBLEMS_BY_CODE.containsKey(normalizedCode)) {
                    throw new IllegalStateException("Problem code already exists: " + normalizedCode);
                }
                int id = PROBLEM_ID_GEN.incrementAndGet();
                problem.setId(id);
                problem.setCode(normalizedCode);
                problem.setTitle(normalizedTitle);
                problem.setDescription(safeDescription);
                MOCK_PROBLEMS.put(id, shallowCopy(problem));
                MOCK_PROBLEMS_BY_CODE.put(normalizedCode, MOCK_PROBLEMS.get(id));
                return problem;
            }
        }

        String sql = "INSERT INTO problems (code, title, description, time_limit_ms, memory_limit_mb, available_from, available_until) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalizedCode);
            ps.setString(2, normalizedTitle);
            ps.setString(3, safeDescription);
            ps.setInt(4, problem.getTimeLimitMs());
            ps.setInt(5, problem.getMemoryLimitMb());
            setNullableTimestamp(ps, 6, problem.getAvailableFrom());
            setNullableTimestamp(ps, 7, problem.getAvailableUntil());

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    problem.setId(rs.getInt("id"));
                    problem.setCode(normalizedCode);
                    problem.setTitle(normalizedTitle);
                    problem.setDescription(safeDescription);
                    return problem;
                }
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalStateException("Problem code already exists: " + normalizedCode, e);
            }
            throw e;
        }
        throw new SQLException("Failed to insert problem");
    }

    /**
     * Updates an existing problem's metadata in DB and Mock stores.
     */
    public ProblemDTO updateProblem(ProblemDTO problem) throws Exception {
        if (problem == null || problem.getId() == null || problem.getId() <= 0) {
            throw new IllegalArgumentException("Problem id must be valid");
        }
        if (problem.getCode() == null || problem.getCode().isBlank()
                || problem.getTitle() == null || problem.getTitle().isBlank()) {
            throw new IllegalArgumentException("Problem code and title must not be empty");
        }
        if (problem.getTimeLimitMs() <= 0 || problem.getMemoryLimitMb() <= 0) {
            throw new IllegalArgumentException("Problem timeLimitMs and memoryLimitMb must be positive");
        }

        String normalizedCode = problem.getCode().trim().toUpperCase();
        String normalizedTitle = problem.getTitle().trim();
        String safeDescription = problem.getDescription() != null ? problem.getDescription() : "";

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                ProblemDTO existing = MOCK_PROBLEMS.get(problem.getId());
                if (existing == null) {
                    throw new SQLException("Problem not found with id: " + problem.getId());
                }
                ProblemDTO conflicting = MOCK_PROBLEMS_BY_CODE.get(normalizedCode);
                if (conflicting != null && !conflicting.getId().equals(problem.getId())) {
                    throw new IllegalStateException("Problem code already exists: " + normalizedCode);
                }

                if (existing.getCode() != null && !existing.getCode().equals(normalizedCode)) {
                    MOCK_PROBLEMS_BY_CODE.remove(existing.getCode());
                }
                existing.setCode(normalizedCode);
                existing.setTitle(normalizedTitle);
                existing.setDescription(safeDescription);
                existing.setTimeLimitMs(problem.getTimeLimitMs());
                existing.setMemoryLimitMb(problem.getMemoryLimitMb());
                existing.setAvailableFrom(problem.getAvailableFrom());
                existing.setAvailableUntil(problem.getAvailableUntil());

                MOCK_PROBLEMS.put(existing.getId(), existing);
                MOCK_PROBLEMS_BY_CODE.put(normalizedCode, existing);

                problem.setCode(normalizedCode);
                problem.setTitle(normalizedTitle);
                problem.setDescription(safeDescription);
                return problem;
            }
        }

        String sql = "UPDATE problems SET code = ?, title = ?, description = ?, time_limit_ms = ?, memory_limit_mb = ?, " +
                     "available_from = ?, available_until = ? WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalizedCode);
            ps.setString(2, normalizedTitle);
            ps.setString(3, safeDescription);
            ps.setInt(4, problem.getTimeLimitMs());
            ps.setInt(5, problem.getMemoryLimitMb());
            setNullableTimestamp(ps, 6, problem.getAvailableFrom());
            setNullableTimestamp(ps, 7, problem.getAvailableUntil());
            ps.setInt(8, problem.getId());

            if (ps.executeUpdate() == 0) {
                throw new SQLException("Problem not found with id: " + problem.getId());
            }
            problem.setCode(normalizedCode);
            problem.setTitle(normalizedTitle);
            problem.setDescription(safeDescription);
            return problem;
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalStateException("Problem code already exists: " + normalizedCode, e);
            }
            throw e;
        }
    }

    /**
     * Deletes a problem and its associated test cases in DB and Mock stores.
     */
    public boolean deleteProblem(int problemId) throws Exception {
        if (problemId <= 0) {
            return false;
        }

        SubmissionDAO submissionDAO = new SubmissionDAO();
        if (submissionDAO.hasSubmissionsForProblem(problemId)) {
            throw new IllegalStateException(DELETE_BLOCKED_BY_SUBMISSIONS_MSG);
        }

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                if (submissionDAO.hasSubmissionsForProblem(problemId)) {
                    throw new IllegalStateException(DELETE_BLOCKED_BY_SUBMISSIONS_MSG);
                }
                ProblemDTO removed = MOCK_PROBLEMS.remove(problemId);
                if (removed == null) {
                    return false;
                }
                if (removed.getCode() != null) {
                    MOCK_PROBLEMS_BY_CODE.remove(removed.getCode());
                }
                MOCK_TEST_CASES.remove(problemId);
                return true;
            }
        }

        String deleteTestCasesSql = "DELETE FROM test_cases WHERE problem_id = ?";
        String deleteProblemSql = "DELETE FROM problems WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement psTests = conn.prepareStatement(deleteTestCasesSql);
                 PreparedStatement psProblem = conn.prepareStatement(deleteProblemSql)) {
                psTests.setInt(1, problemId);
                psTests.executeUpdate();

                psProblem.setInt(1, problemId);
                boolean deleted = psProblem.executeUpdate() > 0;
                conn.commit();
                return deleted;
            } catch (SQLException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback deleteProblem {}: {}", problemId, rollbackEx.getMessage());
                }
                if ("23503".equals(ex.getSQLState())) {
                    throw new IllegalStateException(DELETE_BLOCKED_BY_SUBMISSIONS_MSG, ex);
                }
                throw ex;
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback deleteProblem {}: {}", problemId, rollbackEx.getMessage());
                }
                throw ex;
            } finally {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException autoCommitEx) {
                    logger.debug("Could not restore autoCommit: {}", autoCommitEx.getMessage());
                }
            }
        }
    }

    public TestCaseDTO addTestCase(TestCaseDTO testCase) throws Exception {
        if (testCase == null || testCase.getProblemId() == null || testCase.getProblemId() <= 0) {
            throw new IllegalArgumentException("TestCase and problemId must be valid");
        }

        String safeInput = testCase.getInputData() != null ? testCase.getInputData() : "";
        String safeOutput = testCase.getExpectedOutput() != null ? testCase.getExpectedOutput() : "";

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                if (!MOCK_PROBLEMS.containsKey(testCase.getProblemId())) {
                    throw new IllegalStateException("Problem not found with id: " + testCase.getProblemId());
                }
                ensureUniqueMockTestOrder(testCase.getProblemId(), testCase.getTestOrder(), null);
                int id = TEST_CASE_ID_GEN.incrementAndGet();
                testCase.setId(id);
                testCase.setInputData(safeInput);
                testCase.setExpectedOutput(safeOutput);
                MOCK_TEST_CASES.computeIfAbsent(testCase.getProblemId(), k -> new ArrayList<>())
                        .add(shallowCopyTestCase(testCase));
                return testCase;
            }
        }

        String sql = "INSERT INTO test_cases (problem_id, test_order, input_data, expected_output, is_sample) " +
                     "VALUES (?, ?, ?, ?, ?) RETURNING id";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, testCase.getProblemId());
            ps.setInt(2, testCase.getTestOrder());
            ps.setString(3, safeInput);
            ps.setString(4, safeOutput);
            ps.setBoolean(5, testCase.isSample());

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    testCase.setId(rs.getInt("id"));
                    testCase.setInputData(safeInput);
                    testCase.setExpectedOutput(safeOutput);
                    return testCase;
                }
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalStateException(
                        "Test order already exists for problem " + testCase.getProblemId() + ": " + testCase.getTestOrder(), e);
            }
            if ("23503".equals(e.getSQLState())) {
                throw new IllegalStateException("Problem not found with id: " + testCase.getProblemId(), e);
            }
            throw e;
        }
        throw new SQLException("Failed to insert test case");
    }

    /**
     * Inserts a batch of test cases for a problem atomically in PostgreSQL or Mock stores.
     */
    public List<TestCaseDTO> addTestCasesBatch(int problemId, List<TestCaseDTO> testCases) throws Exception {
        if (problemId <= 0) {
            throw new IllegalArgumentException("problemId must be positive");
        }
        if (testCases == null) {
            throw new IllegalArgumentException("testCases must not be null");
        }
        if (testCases.isEmpty()) {
            return List.of();
        }
        for (TestCaseDTO tc : testCases) {
            if (tc == null) {
                throw new IllegalArgumentException("testCases must not contain null entries");
            }
        }

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                if (!MOCK_PROBLEMS.containsKey(problemId)) {
                    throw new IllegalStateException("Problem not found with id: " + problemId);
                }
                Set<Integer> batchOrders = new HashSet<>();
                for (TestCaseDTO tc : testCases) {
                    if (!batchOrders.add(tc.getTestOrder())) {
                        throw new IllegalStateException(
                                "Test order already exists for problem " + problemId + ": " + tc.getTestOrder());
                    }
                    ensureUniqueMockTestOrder(problemId, tc.getTestOrder(), null);
                }

                List<TestCaseDTO> storedList = MOCK_TEST_CASES.computeIfAbsent(problemId, k -> new ArrayList<>());
                List<TestCaseDTO> persisted = new ArrayList<>(testCases.size());
                for (TestCaseDTO tc : testCases) {
                    int id = TEST_CASE_ID_GEN.incrementAndGet();
                    String safeInput = tc.getInputData() != null ? tc.getInputData() : "";
                    String safeOutput = tc.getExpectedOutput() != null ? tc.getExpectedOutput() : "";
                    tc.setId(id);
                    tc.setProblemId(problemId);
                    tc.setInputData(safeInput);
                    tc.setExpectedOutput(safeOutput);
                    storedList.add(shallowCopyTestCase(tc));
                    persisted.add(shallowCopyTestCase(tc));
                }
                storedList.sort(Comparator.comparingInt(TestCaseDTO::getTestOrder));
                return persisted;
            }
        }

        String sql = "INSERT INTO test_cases (problem_id, test_order, input_data, expected_output, is_sample) " +
                     "VALUES (?, ?, ?, ?, ?) RETURNING id";
        try (Connection conn = NeonDataSourceConfig.getConnection()) {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            List<TestCaseDTO> persisted = new ArrayList<>(testCases.size());
            int currentTestOrder = 0;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (TestCaseDTO tc : testCases) {
                    currentTestOrder = tc.getTestOrder();
                    String safeInput = tc.getInputData() != null ? tc.getInputData() : "";
                    String safeOutput = tc.getExpectedOutput() != null ? tc.getExpectedOutput() : "";

                    ps.setInt(1, problemId);
                    ps.setInt(2, currentTestOrder);
                    ps.setString(3, safeInput);
                    ps.setString(4, safeOutput);
                    ps.setBoolean(5, tc.isSample());

                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new SQLException("Failed to insert test case in batch");
                        }
                        tc.setId(rs.getInt("id"));
                        tc.setProblemId(problemId);
                        tc.setInputData(safeInput);
                        tc.setExpectedOutput(safeOutput);
                        persisted.add(shallowCopyTestCase(tc));
                    }
                }
                conn.commit();
                return persisted;
            } catch (SQLException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback addTestCasesBatch for problem {}: {}", problemId, rollbackEx.getMessage());
                }
                if ("23505".equals(ex.getSQLState())) {
                    throw new IllegalStateException(
                            "Test order already exists for problem " + problemId + ": " + currentTestOrder, ex);
                }
                if ("23503".equals(ex.getSQLState())) {
                    throw new IllegalStateException("Problem not found with id: " + problemId, ex);
                }
                throw ex;
            } catch (Exception ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    logger.error("Failed to rollback addTestCasesBatch for problem {}: {}", problemId, rollbackEx.getMessage());
                }
                throw ex;
            } finally {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException autoCommitEx) {
                    logger.debug("Could not restore autoCommit: {}", autoCommitEx.getMessage());
                }
            }
        }
    }

    /**
     * Updates an existing test case in DB and Mock stores.
     */
    public TestCaseDTO updateTestCase(TestCaseDTO testCase) throws Exception {
        if (testCase == null || testCase.getId() == null || testCase.getId() <= 0) {
            throw new IllegalArgumentException("TestCase id must be valid");
        }

        String safeInput = testCase.getInputData() != null ? testCase.getInputData() : "";
        String safeOutput = testCase.getExpectedOutput() != null ? testCase.getExpectedOutput() : "";

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                TestCaseDTO existing = findMockTestCaseById(testCase.getId());
                if (existing == null) {
                    throw new SQLException("TestCase not found with id: " + testCase.getId());
                }
                ensureUniqueMockTestOrder(existing.getProblemId(), testCase.getTestOrder(), existing.getId());
                existing.setTestOrder(testCase.getTestOrder());
                existing.setInputData(safeInput);
                existing.setExpectedOutput(safeOutput);
                existing.setSample(testCase.isSample());
                testCase.setProblemId(existing.getProblemId());
                testCase.setInputData(safeInput);
                testCase.setExpectedOutput(safeOutput);
                return testCase;
            }
        }

        String sql = "UPDATE test_cases SET test_order = ?, input_data = ?, expected_output = ?, is_sample = ? " +
                     "WHERE id = ? RETURNING problem_id";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, testCase.getTestOrder());
            ps.setString(2, safeInput);
            ps.setString(3, safeOutput);
            ps.setBoolean(4, testCase.isSample());
            ps.setInt(5, testCase.getId());

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    testCase.setProblemId(rs.getInt("problem_id"));
                    testCase.setInputData(safeInput);
                    testCase.setExpectedOutput(safeOutput);
                    return testCase;
                }
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalStateException(
                        "Test order already exists for problem " + testCase.getProblemId() + ": " + testCase.getTestOrder(), e);
            }
            throw e;
        }
        throw new SQLException("TestCase not found with id: " + testCase.getId());
    }

    /**
     * Deletes a test case by id in DB and Mock stores.
     */
    public boolean deleteTestCase(int testCaseId) throws Exception {
        if (testCaseId <= 0) {
            return false;
        }

        if (NeonDataSourceConfig.isMockMode()) {
            synchronized (MOCK_LOCK) {
                for (List<TestCaseDTO> list : MOCK_TEST_CASES.values()) {
                    if (list.removeIf(tc -> tc.getId() != null && tc.getId() == testCaseId)) {
                        return true;
                    }
                }
                return false;
            }
        }

        String sql = "DELETE FROM test_cases WHERE id = ?";
        try (Connection conn = NeonDataSourceConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, testCaseId);
            return ps.executeUpdate() > 0;
        }
    }

    private void ensureUniqueMockTestOrder(int problemId, int testOrder, Integer excludeTestCaseId) {
        List<TestCaseDTO> existingTests = MOCK_TEST_CASES.get(problemId);
        if (existingTests == null) {
            return;
        }
        for (TestCaseDTO existing : existingTests) {
            boolean isSameRecord = excludeTestCaseId != null && excludeTestCaseId.equals(existing.getId());
            if (!isSameRecord && existing.getTestOrder() == testOrder) {
                throw new IllegalStateException(
                        "Test order already exists for problem " + problemId + ": " + testOrder);
            }
        }
    }

    private TestCaseDTO findMockTestCaseById(int testCaseId) {
        for (List<TestCaseDTO> list : MOCK_TEST_CASES.values()) {
            for (TestCaseDTO tc : list) {
                if (tc.getId() != null && tc.getId() == testCaseId) {
                    return tc;
                }
            }
        }
        return null;
    }

    private ProblemDTO mapProblemRow(ResultSet rs) throws SQLException {
        Timestamp tsFrom = rs.getTimestamp("available_from");
        Timestamp tsUntil = rs.getTimestamp("available_until");
        return new ProblemDTO(
                rs.getInt("id"),
                rs.getString("code"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getInt("time_limit_ms"),
                rs.getInt("memory_limit_mb"),
                tsFrom != null ? tsFrom.getTime() : null,
                tsUntil != null ? tsUntil.getTime() : null
        );
    }

    private void setNullableTimestamp(PreparedStatement ps, int index, Long epochMs) throws SQLException {
        if (epochMs != null) {
            ps.setTimestamp(index, new Timestamp(epochMs));
        } else {
            ps.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        }
    }

    private ProblemDTO shallowCopy(ProblemDTO orig) {
        return new ProblemDTO(orig.getId(), orig.getCode(), orig.getTitle(), orig.getDescription(),
                orig.getTimeLimitMs(), orig.getMemoryLimitMb(),
                orig.getAvailableFrom(), orig.getAvailableUntil());
    }

    private TestCaseDTO shallowCopyTestCase(TestCaseDTO orig) {
        return new TestCaseDTO(orig.getId(), orig.getProblemId(), orig.getTestOrder(),
                orig.getInputData(), orig.getExpectedOutput(), orig.isSample());
    }
}
