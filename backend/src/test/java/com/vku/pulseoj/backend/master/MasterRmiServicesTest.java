package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.LoginRequestDTO;
import com.vku.pulseoj.common.dto.LoginResponseDTO;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.dto.WorkerMetricsDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IClientCallbackService;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class MasterRmiServicesTest {

    private static String previousMockDbProp;

    private ContestantAccountDAO contestantDAO;
    private ProblemDAO problemDAO;
    private SubmissionDAO submissionDAO;
    private SubmissionDispatcher dispatcher;
    private MasterSubmissionServiceImpl submissionService;
    private MasterClusterServiceImpl clusterService;

    @BeforeAll
    static void enableMockDb() {
        previousMockDbProp = System.getProperty("PULSE_OFFLINE_MOCK_DB");
        System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
        if (!NeonDataSourceConfig.isMockMode()) {
            NeonDataSourceConfig.close();
            NeonDataSourceConfig.init();
        }
    }

    @AfterAll
    static void restoreMockDb() {
        if (previousMockDbProp == null) {
            System.clearProperty("PULSE_OFFLINE_MOCK_DB");
        } else {
            System.setProperty("PULSE_OFFLINE_MOCK_DB", previousMockDbProp);
        }
        NeonDataSourceConfig.close();
    }

    @BeforeEach
    void setUp() throws RemoteException {
        contestantDAO = new ContestantAccountDAO();
        problemDAO = new ProblemDAO();
        submissionDAO = new SubmissionDAO();
        dispatcher = new SubmissionDispatcher(problemDAO, submissionDAO);
        submissionService = new MasterSubmissionServiceImpl(contestantDAO, problemDAO, submissionDAO, dispatcher);
        clusterService = new MasterClusterServiceImpl(dispatcher, submissionDAO, submissionService);
    }

    @AfterEach
    void tearDown() {
        if (dispatcher != null) {
            dispatcher.stop();
        }
        unexportQuietly(clusterService);
        unexportQuietly(submissionService);
    }

    private static void unexportQuietly(UnicastRemoteObject obj) {
        if (obj != null) {
            try {
                UnicastRemoteObject.unexportObject(obj, true);
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    void testLockedContestantRejectedOnSubmitSolution() throws Exception {
        String username = "locked_user_" + System.nanoTime();
        ContestantDTO created = contestantDAO.createContestant(username, "pass1234", "Locked User");

        try {
            LoginResponseDTO loginOk = submissionService.login(new LoginRequestDTO(username, "pass1234", "127.0.0.1"));
            assertTrue(loginOk.isSuccess());

            assertTrue(contestantDAO.setLockStatus(created.getId(), true));

            SubmissionDTO sub = new SubmissionDTO(
                    null, created.getId(), username, 1, "TWO_SUM", Language.JAVA, "class Main {}"
            );
            RemoteException ex = assertThrows(RemoteException.class,
                    () -> submissionService.submitSolution(sub, new RecordingClientCallback()));
            assertTrue(ex.getMessage().contains("Tài khoản thí sinh đã bị khóa hoặc không tồn tại."));
            assertEquals(0, dispatcher.getQueueSize());

            // Non-existent contestant ID must also be rejected
            SubmissionDTO unknownSub = new SubmissionDTO(
                    null, 9999999, "ghost", 1, "TWO_SUM", Language.JAVA, "class Main {}"
            );
            RemoteException unknownEx = assertThrows(RemoteException.class,
                    () -> submissionService.submitSolution(unknownSub, new RecordingClientCallback()));
            assertTrue(unknownEx.getMessage().contains("Tài khoản thí sinh đã bị khóa hoặc không tồn tại."));
        } finally {
            contestantDAO.setLockStatus(created.getId(), false);
        }
    }

    @Test
    void testBroadcastSystemAnnouncementCleansUpDeadCallbackAndDeliversToHealthy() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO healthyUser = contestantDAO.createContestant("healthy_bcast_" + tag, "pass123", "Healthy");
        ContestantDTO deadUser = contestantDAO.createContestant("dead_bcast_" + tag, "pass123", "Dead");

        RecordingClientCallback healthyCallback = new RecordingClientCallback();
        DeadClientCallback deadCallback = new DeadClientCallback();

        submissionService.submitSolution(new SubmissionDTO(
                null, healthyUser.getId(), healthyUser.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), healthyCallback);
        submissionService.submitSolution(new SubmissionDTO(
                null, deadUser.getId(), deadUser.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), deadCallback);

        int notified = submissionService.broadcastSystemAnnouncement("Contest notice: 10 minutes remaining.");
        assertEquals(1, notified);
        assertEquals(List.of("Contest notice: 10 minutes remaining."), healthyCallback.broadcasts);
        assertNull(submissionService.getAllClientCallbacks().get(deadUser.getId()),
                "Dead callback must be removed after RemoteException");
        assertSame(healthyCallback, submissionService.getAllClientCallbacks().get(healthyUser.getId()),
                "Healthy callback must remain registered");
    }

    @Test
    void testReportFinalVerdictScoreboardBroadcastCleansUpDeadStub() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO healthyUser = contestantDAO.createContestant("healthy_sb_" + tag, "pass123", "Healthy SB");
        ContestantDTO deadUser = contestantDAO.createContestant("dead_sb_" + tag, "pass123", "Dead SB");

        RecordingClientCallback healthyCallback = new RecordingClientCallback();
        DeadClientCallback deadCallback = new DeadClientCallback();

        // Register dead user via registerCallback so only healthySub needs to be dispatched
        submissionService.registerCallback(deadUser.getId(), deadCallback);

        CountDownLatch dispatchedLatch = new CountDownLatch(1);
        DummyWorker worker = new DummyWorker() {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
                super.submitJob(submission, problem, testCases);
                dispatchedLatch.countDown();
            }
        };
        clusterService.registerWorker("worker-sb-1", "127.0.0.1", 1105, worker);
        dispatcher.start();

        SubmissionDTO healthySub = submissionService.submitSolution(new SubmissionDTO(
                null, healthyUser.getId(), healthyUser.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), healthyCallback);

        assertTrue(dispatchedLatch.await(3, TimeUnit.SECONDS), "Submission should be dispatched to worker-sb-1");

        healthySub.setVerdict(Verdict.AC);
        healthySub.setExecutionTimeMs(42);
        healthySub.setMemoryUsedKb(1024);
        healthySub.setWorkerId("worker-sb-1");

        clusterService.reportFinalVerdict(healthySub);

        assertEquals(1, healthyCallback.finalVerdicts.size());
        assertEquals(Verdict.AC, healthyCallback.finalVerdicts.get(0).getVerdict());
        assertEquals(1, healthyCallback.scoreboardUpdates.size());
        assertNull(submissionService.getAllClientCallbacks().get(deadUser.getId()),
                "Dead callback must be cleaned up during scoreboard broadcast");
        assertSame(healthyCallback, submissionService.getAllClientCallbacks().get(healthyUser.getId()),
                "Healthy callback must remain registered after scoreboard broadcast");
    }

    @Test
    void testMonitorListenerReceivesRmiCallAndRmiCallbackEvents() throws Exception {
        String username = "monitor_user_" + System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant(username, "pass123", "Monitor User");

        List<NetworkPacketLogDTO> loggedPackets = new CopyOnWriteArrayList<>();
        ClusterMonitorListener listener = new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}

            @Override
            public void onWorkerTimeout(String workerId) {}

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {
                loggedPackets.add(packetLog);
            }
        };
        submissionService.setMonitorListener(listener);
        clusterService.setMonitorListener(listener);
        dispatcher.setMonitorListener(listener);

        RecordingClientCallback callback = new RecordingClientCallback();

        LoginResponseDTO loginResp = submissionService.login(new LoginRequestDTO(username, "pass123", "192.168.1.50"));
        assertTrue(loginResp.isSuccess());
        submissionService.registerCallback(user.getId(), callback);

        CountDownLatch firstDispatched = new CountDownLatch(1);
        CountDownLatch secondDispatched = new CountDownLatch(2);
        DummyWorker worker = new DummyWorker() {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
                super.submitJob(submission, problem, testCases);
                firstDispatched.countDown();
                secondDispatched.countDown();
            }
        };
        assertTrue(clusterService.registerWorker("worker-mon-1", "192.168.1.20", 1101, worker));
        dispatcher.start();

        SubmissionDTO saved = submissionService.submitSolution(new SubmissionDTO(
                null, user.getId(), username, 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), callback);
        assertTrue(firstDispatched.await(3, TimeUnit.SECONDS), "First submission should be dispatched");
        assertEquals(1, submissionService.broadcastSystemAnnouncement("Ping all"));

        clusterService.reportTestProgress(new JudgeResultDTO(
                saved.getId(), Verdict.AC, 1, 3, 15, 512, "worker-mon-1", false
        ));

        saved.setVerdict(Verdict.AC);
        saved.setExecutionTimeMs(20);
        saved.setMemoryUsedKb(512);
        saved.setWorkerId("worker-mon-1");
        clusterService.reportFinalVerdict(saved);

        submissionService.unregisterCallback(user.getId(), callback);
        clusterService.unregisterWorker("worker-mon-1");

        List<String> rmiCallSummaries = loggedPackets.stream()
                .filter(p -> "RMI-CALL".equals(p.getProtocol()))
                .map(NetworkPacketLogDTO::getSummary)
                .toList();
        List<String> rmiCallbackSummaries = loggedPackets.stream()
                .filter(p -> "RMI-CALLBACK".equals(p.getProtocol()))
                .map(NetworkPacketLogDTO::getSummary)
                .toList();

        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("login(")), "Expected RMI-CALL for login");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("registerCallback(")), "Expected RMI-CALL for registerCallback");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("unregisterCallback(")), "Expected RMI-CALL for unregisterCallback");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("submitSolution(")), "Expected RMI-CALL for submitSolution");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("submitJob(")), "Expected RMI-CALL for submitJob dispatch");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("registerWorker(")), "Expected RMI-CALL for registerWorker");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("unregisterWorker(")), "Expected RMI-CALL for unregisterWorker");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("reportTestProgress(")), "Expected RMI-CALL for reportTestProgress");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("reportFinalVerdict(")), "Expected RMI-CALL for reportFinalVerdict");

        assertTrue(rmiCallbackSummaries.stream().anyMatch(s -> s.equals("onSystemBroadcast")), "Expected RMI-CALLBACK for onSystemBroadcast");
        assertTrue(rmiCallbackSummaries.stream().anyMatch(s -> s.startsWith("onTestProgress(")), "Expected RMI-CALLBACK for onTestProgress");
        assertTrue(rmiCallbackSummaries.stream().anyMatch(s -> s.startsWith("onSubmissionFinalVerdict(")), "Expected RMI-CALLBACK for onSubmissionFinalVerdict");
        assertTrue(rmiCallbackSummaries.stream().anyMatch(s -> s.equals("onScoreboardUpdated")), "Expected RMI-CALLBACK for onScoreboardUpdated");

        // Verify a throwing monitor listener never breaks RMI execution
        ClusterMonitorListener throwingListener = new ClusterMonitorListener() {
            @Override public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}
            @Override public void onWorkerTimeout(String workerId) {}
            @Override public void onPacketLogged(NetworkPacketLogDTO packetLog) {
                throw new RuntimeException("Simulated UI log failure");
            }
        };
        submissionService.setMonitorListener(throwingListener);
        clusterService.setMonitorListener(throwingListener);
        dispatcher.setMonitorListener(throwingListener);

        assertTrue(clusterService.registerWorker("worker-mon-1", "192.168.1.20", 1101, worker));
        assertDoesNotThrow(() -> submissionService.login(new LoginRequestDTO(username, "pass123", "127.0.0.1")));
        SubmissionDTO second = assertDoesNotThrow(() -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), username, 1, "TWO_SUM", Language.JAVA, "class Main {}"), callback));
        assertTrue(secondDispatched.await(3, TimeUnit.SECONDS), "Second submission should be dispatched");
        assertDoesNotThrow(() -> submissionService.broadcastSystemAnnouncement("Still works"));
        assertDoesNotThrow(() -> clusterService.reportTestProgress(
                new JudgeResultDTO(second.getId(), Verdict.AC, 1, 1, 5, 128, "worker-mon-1", false)));
        second.setVerdict(Verdict.AC);
        second.setWorkerId("worker-mon-1");
        assertDoesNotThrow(() -> clusterService.reportFinalVerdict(second));
    }

    @Test
    void testRegisterAndUnregisterCallbackLifecycleAndStaleGuard() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant("cb_user_" + tag, "pass123", "Callback User");
        ContestantDTO lockedUser = contestantDAO.createContestant("cb_locked_" + tag, "pass123", "Locked User");
        contestantDAO.setLockStatus(lockedUser.getId(), true);

        RecordingClientCallback session1 = new RecordingClientCallback();
        RecordingClientCallback session2 = new RecordingClientCallback();

        // Null callback is silently ignored
        assertDoesNotThrow(() -> submissionService.registerCallback(user.getId(), null));
        assertNull(submissionService.getClientCallback(user.getId()));

        // Invalid, missing, or locked contestant must be rejected
        assertThrows(RemoteException.class, () -> submissionService.registerCallback(0, session1));
        assertThrows(RemoteException.class, () -> submissionService.registerCallback(-5, session1));
        assertThrows(RemoteException.class, () -> submissionService.registerCallback(99999999, session1));
        assertThrows(RemoteException.class, () -> submissionService.registerCallback(lockedUser.getId(), session1));

        // Valid registerCallback receives broadcasts immediately before submitting any code
        submissionService.registerCallback(user.getId(), session1);
        assertEquals(1, submissionService.broadcastSystemAnnouncement("Welcome to the contest!"));
        assertEquals(List.of("Welcome to the contest!"), session1.broadcasts);

        // Newer session replaces older session; old session disconnecting must NOT evict newer session
        submissionService.registerCallback(user.getId(), session2);
        submissionService.unregisterCallback(user.getId(), session1);
        assertSame(session2, submissionService.getClientCallback(user.getId()),
                "Stale unregisterCallback must not remove a newer active session callback");

        // Matching unregisterCallback cleanly removes the active session
        submissionService.unregisterCallback(user.getId(), session2);
        assertNull(submissionService.getClientCallback(user.getId()));
    }

    @Test
    void testMidJudgeReconnectFallbackDeliversProgressAndFinalVerdictToNewSession() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant("reconnect_" + tag, "pass123", "Reconnect User");

        DeadClientCallback oldDeadCb = new DeadClientCallback();
        RecordingClientCallback newLiveCb = new RecordingClientCallback();

        CountDownLatch dispatchedLatch = new CountDownLatch(1);
        DummyWorker worker = new DummyWorker() {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
                super.submitJob(submission, problem, testCases);
                dispatchedLatch.countDown();
            }
        };
        clusterService.registerWorker("worker-rec-1", "127.0.0.1", 1110, worker);
        dispatcher.start();

        // 1. User submits with oldDeadCb, which fails on Test #1 BEFORE user reconnects
        SubmissionDTO sub = submissionService.submitSolution(new SubmissionDTO(
                null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), oldDeadCb);
        assertTrue(dispatchedLatch.await(3, TimeUnit.SECONDS));

        clusterService.reportTestProgress(new JudgeResultDTO(
                sub.getId(), Verdict.AC, 1, 3, 10, 256, "worker-rec-1", false
        ));
        assertNull(submissionService.getCallbackForSubmission(sub.getId()), "Dead primary submission callback should be cleared");

        // 2. User reconnects mid-judge and registers newLiveCb
        submissionService.registerCallback(user.getId(), newLiveCb);

        // 3. Test #2 progress and final verdict must fall back to clientCallbacks.get(contestantId)
        clusterService.reportTestProgress(new JudgeResultDTO(
                sub.getId(), Verdict.AC, 2, 3, 12, 256, "worker-rec-1", false
        ));
        assertEquals(1, newLiveCb.progressUpdates.size(), "Reconnected client must receive Test #2 progress via fallback");
        assertEquals(2, newLiveCb.progressUpdates.get(0).getCurrentTestIndex());

        sub.setVerdict(Verdict.AC);
        sub.setExecutionTimeMs(25);
        sub.setMemoryUsedKb(512);
        sub.setWorkerId("worker-rec-1");
        clusterService.reportFinalVerdict(sub);

        assertEquals(1, newLiveCb.finalVerdicts.size(), "Reconnected client must receive final verdict via fallback");
        assertEquals(Verdict.AC, newLiveCb.finalVerdicts.get(0).getVerdict());
    }

    @Test
    void testSplitBrainGuardBlocksStaleWorkerAfterFailover() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant("splitbrain_" + tag, "pass123", "Split Brain User");
        RecordingClientCallback callback = new RecordingClientCallback();

        CountDownLatch assignedToStaleLatch = new CountDownLatch(1);
        CountDownLatch assignedToBackupLatch = new CountDownLatch(1);

        DummyWorker staleWorker = new DummyWorker() {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
                super.submitJob(submission, problem, testCases);
                assignedToStaleLatch.countDown();
            }
        };
        DummyWorker backupWorker = new DummyWorker() {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
                super.submitJob(submission, problem, testCases);
                assignedToBackupLatch.countDown();
            }
        };

        clusterService.registerWorker("worker-stale", "127.0.0.1", 1120, staleWorker);
        dispatcher.start();

        SubmissionDTO sub = submissionService.submitSolution(new SubmissionDTO(
                null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), callback);
        assertTrue(assignedToStaleLatch.await(3, TimeUnit.SECONDS), "Initial dispatch to worker-stale");

        // Watchdog marks worker-stale OFFLINE -> task re-queued; backupWorker joins and takes over
        dispatcher.updateWorkerStatus("worker-stale", WorkerStatus.OFFLINE);
        clusterService.registerWorker("worker-backup", "127.0.0.1", 1121, backupWorker);
        assertTrue(assignedToBackupLatch.await(3, TimeUnit.SECONDS), "Failover dispatch to worker-backup");
        assertTrue(dispatcher.isTaskAssignedToWorker(sub.getId(), "worker-backup"));

        // Partitioned stale worker wakes up and attempts to report progress & final WA verdict -> MUST BE IGNORED
        clusterService.reportTestProgress(new JudgeResultDTO(
                sub.getId(), Verdict.WA, 2, 3, 99, 512, "worker-stale", false
        ));
        SubmissionDTO staleFinal = new SubmissionDTO(
                sub.getId(), user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}");
        staleFinal.setVerdict(Verdict.WA);
        staleFinal.setExecutionTimeMs(99);
        staleFinal.setWorkerId("worker-stale");
        clusterService.reportFinalVerdict(staleFinal);

        assertEquals(0, callback.progressUpdates.size(), "Stale worker progress must be rejected");
        assertEquals(0, callback.finalVerdicts.size(), "Stale worker final verdict must be rejected");
        assertTrue(dispatcher.isTaskAssignedToWorker(sub.getId(), "worker-backup"),
                "Backup worker must retain ownership of the submission");
        assertNotEquals(Verdict.WA, submissionDAO.getById(sub.getId()).getVerdict(),
                "Stale worker must not corrupt DB verdict");

        // Legitimate backup worker reports progress and final AC verdict -> ACCEPTED
        clusterService.reportTestProgress(new JudgeResultDTO(
                sub.getId(), Verdict.AC, 1, 3, 15, 256, "worker-backup", false
        ));
        SubmissionDTO backupFinal = new SubmissionDTO(
                sub.getId(), user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}");
        backupFinal.setVerdict(Verdict.AC);
        backupFinal.setExecutionTimeMs(18);
        backupFinal.setMemoryUsedKb(256);
        backupFinal.setWorkerId("worker-backup");
        clusterService.reportFinalVerdict(backupFinal);

        assertEquals(1, callback.progressUpdates.size());
        assertEquals("worker-backup", callback.progressUpdates.get(0).getWorkerId());
        assertEquals(1, callback.finalVerdicts.size());
        assertEquals(Verdict.AC, callback.finalVerdicts.get(0).getVerdict());
        assertEquals("worker-backup", submissionDAO.getById(sub.getId()).getWorkerId());

        // Late stale report after completion must also be ignored
        staleFinal.setVerdict(Verdict.CE);
        clusterService.reportFinalVerdict(staleFinal);
        assertEquals(Verdict.AC, submissionDAO.getById(sub.getId()).getVerdict(),
                "Late stale verdict after completion must not overwrite AC");
    }

    @Test
    void testContestWindowLifecycleAndSubmissionEnforcement() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant("win_user_" + tag, "pass123", "Window User");
        RecordingClientCallback callback = new RecordingClientCallback();

        // 1. Default state is RUNNING with unlimited remaining time (-1)
        ContestStateDTO initialState = submissionService.getContestState();
        assertEquals("RUNNING", initialState.getStatus());
        assertEquals(-1L, initialState.getRemainingMs());
        assertFalse(initialState.isSubmissionsLocked());
        assertTrue(initialState.isSubmissionAllowedAt(initialState.getServerTimeMs()));
        assertFalse(submissionService.getAllProblems().isEmpty());

        // 2. NOT_STARTED hides problems and rejects submissions
        long futureStart = System.currentTimeMillis() + 120_000L;
        ContestStateDTO notStarted = submissionService.setContestWindow("Kỳ Thi Tương Lai", futureStart, futureStart + 3_600_000L, false);
        assertEquals("NOT_STARTED", notStarted.getStatus());
        assertTrue(notStarted.getRemainingMs() > 0);
        assertFalse(notStarted.isSubmissionAllowedAt(notStarted.getServerTimeMs()));
        assertTrue(submissionService.getAllProblems().isEmpty(), "Problems must not leak before contest starts");
        assertNull(submissionService.getProblemById(1), "getProblemById must return null before contest starts");

        RemoteException notStartedEx = assertThrows(RemoteException.class, () -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"),
                callback));
        assertTrue(notStartedEx.getMessage().contains("Chưa đến giờ"));
        assertEquals(0, dispatcher.getQueueSize());

        // 3. startContestForMinutes starts immediately and allows submissions
        ContestStateDTO running = submissionService.startContestForMinutes(30, "Kỳ Thi Chính Thức");
        assertEquals("RUNNING", running.getStatus());
        assertEquals("Kỳ Thi Chính Thức", running.getContestTitle());
        assertFalse(running.isSubmissionsLocked());
        assertTrue(running.getRemainingMs() > 0 && running.getRemainingMs() <= 30 * 60_000L);
        assertFalse(submissionService.getAllProblems().isEmpty());
        assertNotNull(submissionService.getProblemById(1));

        SubmissionDTO accepted = submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"),
                callback);
        assertNotNull(accepted.getId());

        // 4. endContestNow locks and ends the contest, rejecting further submissions
        ContestStateDTO ended = submissionService.endContestNow();
        assertEquals("ENDED", ended.getStatus());
        assertTrue(ended.isSubmissionsLocked());
        assertEquals(0L, ended.getRemainingMs());
        assertFalse(ended.isSubmissionAllowedAt(System.currentTimeMillis()));

        RemoteException lockedEx = assertThrows(RemoteException.class, () -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"),
                callback));
        assertTrue(lockedEx.getMessage().contains("khóa nộp bài"));

        // 5. extendContestMinutes unlocks and extends end time from now
        ContestStateDTO extended = submissionService.extendContestMinutes(15);
        assertEquals("RUNNING", extended.getStatus());
        assertFalse(extended.isSubmissionsLocked());
        assertTrue(extended.getRemainingMs() > 14 * 60_000L);
        assertNotNull(submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"),
                callback).getId());

        // 6. Expired contestEndTime with locked=false also transitions to ENDED and blocks submissions
        long pastEnd = System.currentTimeMillis() - 1_000L;
        ContestStateDTO expired = submissionService.setContestWindow("Kỳ Thi Hết Giờ", null, pastEnd, false);
        assertEquals("ENDED", expired.getStatus());
        assertEquals(0L, expired.getRemainingMs());
        assertFalse(expired.isSubmissionAllowedAt(System.currentTimeMillis()));
        RemoteException expiredEx = assertThrows(RemoteException.class, () -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"),
                callback));
        assertTrue(expiredEx.getMessage().contains("hết thời gian"));
    }

    @Test
    void testPerProblemScheduleVisibilityAndSubmissionEnforcement() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO user = contestantDAO.createContestant("sched_user_" + tag, "pass123", "Schedule User");
        RecordingClientCallback callback = new RecordingClientCallback();
        long now = System.currentTimeMillis();

        ProblemDTO upcomingProb = problemDAO.saveProblem(new ProblemDTO(
                null, "SCHED_UPC_" + tag, "Upcoming Prob", "Desc", 1000, 256, now + 120_000L, now + 240_000L));
        ProblemDTO closedProb = problemDAO.saveProblem(new ProblemDTO(
                null, "SCHED_CLS_" + tag, "Closed Prob", "Desc", 1000, 256, now - 240_000L, now - 1_000L));
        ProblemDTO openProb = problemDAO.saveProblem(new ProblemDTO(
                null, "SCHED_OPN_" + tag, "Open Prob", "Desc", 1000, 256, now - 60_000L, now + 120_000L));

        // Upcoming problem is hidden from getAllProblems and getProblemById, and blocks submission
        List<ProblemDTO> visibleProblems = submissionService.getAllProblems();
        assertFalse(visibleProblems.stream().anyMatch(p -> upcomingProb.getId().equals(p.getId())));
        assertTrue(visibleProblems.stream().anyMatch(p -> closedProb.getId().equals(p.getId())),
                "Closed problem should stay visible in contestant list");
        assertTrue(visibleProblems.stream().anyMatch(p -> openProb.getId().equals(p.getId())));

        assertNull(submissionService.getProblemById(upcomingProb.getId()));
        assertNotNull(submissionService.getProblemById(closedProb.getId()));
        assertNotNull(submissionService.getProblemById(openProb.getId()));

        RemoteException upcEx = assertThrows(RemoteException.class, () -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), upcomingProb.getId(), upcomingProb.getCode(), Language.JAVA, "class Main {}"),
                callback));
        assertTrue(upcEx.getMessage().contains("Chưa đến giờ mở đề"));

        RemoteException clsEx = assertThrows(RemoteException.class, () -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), closedProb.getId(), closedProb.getCode(), Language.JAVA, "class Main {}"),
                callback));
        assertTrue(clsEx.getMessage().contains("Đã hết thời gian nộp bài cho đề"));

        SubmissionDTO okSub = submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), user.getUsername(), openProb.getId(), openProb.getCode(), Language.JAVA, "class Main {}"),
                callback);
        assertNotNull(okSub.getId());
    }

    @Test
    void testBroadcastProblemsAndContestStateDeliversAndCleansDeadStubs() throws Exception {
        long tag = System.nanoTime();
        ContestantDTO healthyUser = contestantDAO.createContestant("sync_ok_" + tag, "pass123", "Sync OK");
        ContestantDTO deadUser = contestantDAO.createContestant("sync_dead_" + tag, "pass123", "Sync Dead");

        RecordingClientCallback healthyCb = new RecordingClientCallback();
        DeadClientCallback deadCb = new DeadClientCallback();

        List<NetworkPacketLogDTO> packets = new CopyOnWriteArrayList<>();
        submissionService.setMonitorListener(new ClusterMonitorListener() {
            @Override public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}
            @Override public void onWorkerTimeout(String workerId) {}
            @Override public void onPacketLogged(NetworkPacketLogDTO packetLog) {
                packets.add(packetLog);
            }
        });

        submissionService.registerCallback(healthyUser.getId(), healthyCb);
        submissionService.registerCallback(deadUser.getId(), deadCb);

        submissionService.startContestForMinutes(45, "Sync Contest");
        int notified = submissionService.broadcastProblemsAndContestState();

        assertEquals(1, notified);
        assertEquals(1, healthyCb.contestStateUpdates.size());
        assertEquals("Sync Contest", healthyCb.contestStateUpdates.get(0).getContestTitle());
        assertEquals("RUNNING", healthyCb.contestStateUpdates.get(0).getStatus());
        assertEquals(1, healthyCb.problemListUpdates.size());
        assertFalse(healthyCb.problemListUpdates.get(0).isEmpty());

        assertNull(submissionService.getClientCallback(deadUser.getId()),
                "Dead stub must be evicted during broadcastProblemsAndContestState");
        assertSame(healthyCb, submissionService.getClientCallback(healthyUser.getId()));
        assertTrue(packets.stream().anyMatch(p -> "RMI-CALLBACK".equals(p.getProtocol())
                && p.getSummary().startsWith("onContestStateUpdated(")));
        assertTrue(packets.stream().anyMatch(p -> "RMI-CALLBACK".equals(p.getProtocol())
                && p.getSummary().startsWith("onProblemsUpdated(")));
    }

    @Test
    void testMasterBackendControllerContestControlAndAutoBroadcastOnMutations() throws Exception {
        int rmiPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            rmiPort = ss.getLocalPort();
        }
        MasterBackendController controller = new MasterBackendController();
        List<ContestStateDTO> uiContestStates = new CopyOnWriteArrayList<>();
        MasterUiListener uiListener = new MasterUiListener() {
            @Override public void onSubmissionQueued(SubmissionDTO submission) {}
            @Override public void onSubmissionDispatched(int submissionId, String workerId) {}
            @Override public void onTestProgressUpdate(JudgeResultDTO result) {}
            @Override public void onSubmissionCompleted(SubmissionDTO submission) {}
            @Override public void onContestantUpdated(ContestantDTO contestant) {}
            @Override public void onContestStateChanged(ContestStateDTO state) {
                uiContestStates.add(state);
            }
            @Override public void onServerLog(String message) {}
        };

        // Pre-start contest configuration must be preserved upon startServer
        controller.setContestWindow("Preconfigured Contest", null, System.currentTimeMillis() + 600_000L, false);
        assertEquals("Preconfigured Contest", controller.getContestState().getContestTitle());

        RecordingClientCallback clientCb = new RecordingClientCallback();
        IClientCallbackService exportedClientCb = (IClientCallbackService) UnicastRemoteObject.exportObject(clientCb, 0);

        try {
            controller.startServer(rmiPort, uiListener, null);
            assertEquals("Preconfigured Contest", controller.getContestState().getContestTitle());
            assertFalse(uiContestStates.isEmpty());

            Registry registry = LocateRegistry.getRegistry("127.0.0.1", rmiPort);
            com.vku.pulseoj.common.rmi.IMasterSubmissionService rmiStub =
                    (com.vku.pulseoj.common.rmi.IMasterSubmissionService) registry.lookup(
                            com.vku.pulseoj.common.rmi.IMasterSubmissionService.SERVICE_NAME);

            long tag = System.nanoTime();
            ContestantDTO user = controller.createContestant("ctrl_user_" + tag, "pass123", "Controller User");
            rmiStub.registerCallback(user.getId(), exportedClientCb);

            // Contest mutations broadcast immediately and notify MasterUiListener
            controller.startContestForMinutes(20, "Live Contest");
            controller.extendContestMinutes(10);
            assertEquals(2, clientCb.contestStateUpdates.size());
            assertEquals("Live Contest", clientCb.contestStateUpdates.get(0).getContestTitle());

            // Problem and test case mutations auto-broadcast updated problems/state
            ProblemDTO savedProb = controller.saveProblem(new ProblemDTO(
                    null, "CTRL_" + tag, "Controller Problem", "Desc", 1000, 256));
            savedProb.setTitle("Controller Problem Updated");
            controller.updateProblem(savedProb);
            TestCaseDTO tc = controller.addTestCase(new TestCaseDTO(null, savedProb.getId(), 1, "1", "1", true));
            tc.setExpectedOutput("2");
            controller.updateTestCase(tc);
            assertTrue(controller.deleteTestCase(tc.getId()));
            assertTrue(controller.deleteProblem(savedProb.getId()));

            // 2 contest mutations + 6 problem/test mutations = 8 broadcasts
            assertEquals(8, clientCb.problemListUpdates.size());
            assertEquals(8, clientCb.contestStateUpdates.size());

            ContestStateDTO ended = controller.endContestNow();
            assertEquals("ENDED", ended.getStatus());
            assertTrue(ended.isSubmissionsLocked());
            assertEquals(9, clientCb.contestStateUpdates.size());
        } finally {
            try {
                UnicastRemoteObject.unexportObject(clientCb, true);
            } catch (Exception ignored) {
            }
            controller.stopServer();
            System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
            NeonDataSourceConfig.init();
        }
    }

    @Test
    void testDispatcherMetricsAndMissingProblemGuard() throws Exception {
        DummyWorker workerLowRam = new DummyWorker();
        DummyWorker workerHighRam = new DummyWorker();
        dispatcher.registerWorker("w-low-ram", "127.0.0.1", 1101, workerLowRam);
        dispatcher.registerWorker("w-high-ram", "127.0.0.1", 1102, workerHighRam);
        dispatcher.updateWorkerMetrics("w-low-ram", 20.0, 1024L);
        dispatcher.updateWorkerMetrics("w-high-ram", 20.0, 4096L);

        SubmissionDispatcher.WorkerSession selected = dispatcher.selectBestWorker();
        assertNotNull(selected);
        assertEquals("w-high-ram", selected.workerId);
        assertEquals(0, dispatcher.getInFlightCount());
        assertEquals(0, dispatcher.getTotalActiveQueueLoad());

        // Enqueue a submission referencing a non-existent problem ID
        CountDownLatch uiCompletedLatch = new CountDownLatch(1);
        CountDownLatch abortedLatch = new CountDownLatch(1);
        AtomicReference<SubmissionDTO> completedRef = new AtomicReference<>();
        AtomicReference<SubmissionDTO> abortedRef = new AtomicReference<>();

        dispatcher.setUiListener(new MasterUiListener() {
            @Override public void onSubmissionQueued(SubmissionDTO submission) {}
            @Override public void onSubmissionDispatched(int submissionId, String workerId) {}
            @Override public void onTestProgressUpdate(JudgeResultDTO result) {}
            @Override public void onSubmissionCompleted(SubmissionDTO submission) {
                completedRef.set(submission);
                uiCompletedLatch.countDown();
            }
            @Override public void onContestantUpdated(ContestantDTO contestant) {}
            @Override public void onServerLog(String message) {}
        });
        dispatcher.setSubmissionAbortListener(aborted -> {
            abortedRef.set(aborted);
            abortedLatch.countDown();
        });

        SubmissionDTO missingProbSub = new SubmissionDTO(
                null, 101, "student01", -999, "MISSING_PROB", Language.JAVA, "class Main {}"
        );
        dispatcher.enqueueSubmission(missingProbSub);
        assertEquals(1, dispatcher.getTotalActiveQueueLoad());

        dispatcher.start();
        assertTrue(uiCompletedLatch.await(3, TimeUnit.SECONDS), "UI listener should receive completion for missing problem");
        assertTrue(abortedLatch.await(3, TimeUnit.SECONDS), "Abort listener should receive aborted submission for missing problem");

        assertEquals(Verdict.RE, completedRef.get().getVerdict());
        assertEquals("Problem not found (id=-999)", completedRef.get().getCompilerOutput());
        assertEquals(Verdict.RE, abortedRef.get().getVerdict());
        assertEquals(0, workerLowRam.jobsReceived.get());
        assertEquals(0, workerHighRam.jobsReceived.get());
        assertEquals(0, dispatcher.getInFlightCount());
        assertEquals(0, dispatcher.getTotalActiveQueueLoad());
        assertEquals(WorkerStatus.IDLE, dispatcher.getActiveWorkers().get("w-high-ram").status);
    }

    private static class RecordingClientCallback implements IClientCallbackService {
        final List<JudgeResultDTO> progressUpdates = new CopyOnWriteArrayList<>();
        final List<SubmissionDTO> finalVerdicts = new CopyOnWriteArrayList<>();
        final List<List<ScoreboardRowDTO>> scoreboardUpdates = new CopyOnWriteArrayList<>();
        final List<List<ProblemDTO>> problemListUpdates = new CopyOnWriteArrayList<>();
        final List<ContestStateDTO> contestStateUpdates = new CopyOnWriteArrayList<>();
        final List<String> broadcasts = new CopyOnWriteArrayList<>();

        @Override
        public void onTestProgress(JudgeResultDTO result) {
            progressUpdates.add(result);
        }

        @Override
        public void onSubmissionFinalVerdict(SubmissionDTO submission) {
            finalVerdicts.add(submission);
        }

        @Override
        public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {
            scoreboardUpdates.add(scoreboard);
        }

        @Override
        public void onProblemsUpdated(List<ProblemDTO> problems) {
            problemListUpdates.add(problems);
        }

        @Override
        public void onContestStateUpdated(ContestStateDTO contestState) {
            contestStateUpdates.add(contestState);
        }

        @Override
        public void onSystemBroadcast(String message) {
            broadcasts.add(message);
        }
    }

    private static class DeadClientCallback implements IClientCallbackService {
        @Override
        public void onTestProgress(JudgeResultDTO result) throws RemoteException {
            throw new RemoteException("Simulated dead callback onTestProgress");
        }

        @Override
        public void onSubmissionFinalVerdict(SubmissionDTO submission) throws RemoteException {
            throw new RemoteException("Simulated dead callback onSubmissionFinalVerdict");
        }

        @Override
        public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) throws RemoteException {
            throw new RemoteException("Simulated dead callback onScoreboardUpdated");
        }

        @Override
        public void onProblemsUpdated(List<ProblemDTO> problems) throws RemoteException {
            throw new RemoteException("Simulated dead callback onProblemsUpdated");
        }

        @Override
        public void onContestStateUpdated(ContestStateDTO contestState) throws RemoteException {
            throw new RemoteException("Simulated dead callback onContestStateUpdated");
        }

        @Override
        public void onSystemBroadcast(String message) throws RemoteException {
            throw new RemoteException("Simulated dead callback onSystemBroadcast");
        }
    }

    private static class DummyWorker implements IJudgeWorkerService {
        final AtomicInteger jobsReceived = new AtomicInteger(0);

        @Override
        public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) {
            jobsReceived.incrementAndGet();
        }

        @Override
        public WorkerStatus getStatus() {
            return WorkerStatus.IDLE;
        }

        @Override
        public void abortJob(int submissionId) {}

        @Override
        public boolean ping() {
            return true;
        }
    }
}
