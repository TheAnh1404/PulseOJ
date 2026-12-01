package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class MasterRmiServicesTest {

    private ContestantAccountDAO contestantDAO;
    private ProblemDAO problemDAO;
    private SubmissionDAO submissionDAO;
    private SubmissionDispatcher dispatcher;
    private MasterSubmissionServiceImpl submissionService;
    private MasterClusterServiceImpl clusterService;

    @BeforeAll
    static void enableMockDb() {
        System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
        NeonDataSourceConfig.init();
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

        SubmissionDTO healthySub = submissionService.submitSolution(new SubmissionDTO(
                null, healthyUser.getId(), healthyUser.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), healthyCallback);
        submissionService.submitSolution(new SubmissionDTO(
                null, deadUser.getId(), deadUser.getUsername(), 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), deadCallback);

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

        RecordingClientCallback callback = new RecordingClientCallback();

        LoginResponseDTO loginResp = submissionService.login(new LoginRequestDTO(username, "pass123", "192.168.1.50"));
        assertTrue(loginResp.isSuccess());

        SubmissionDTO saved = submissionService.submitSolution(new SubmissionDTO(
                null, user.getId(), username, 1, "TWO_SUM", Language.JAVA, "class Main {}"
        ), callback);
        assertEquals(1, submissionService.broadcastSystemAnnouncement("Ping all"));

        assertTrue(clusterService.registerWorker("worker-mon-1", "192.168.1.20", 1101, new DummyWorker()));
        clusterService.reportTestProgress(new JudgeResultDTO(
                saved.getId(), Verdict.AC, 1, 3, 15, 512, "worker-mon-1", false
        ));

        saved.setVerdict(Verdict.AC);
        saved.setExecutionTimeMs(20);
        saved.setMemoryUsedKb(512);
        saved.setWorkerId("worker-mon-1");
        clusterService.reportFinalVerdict(saved);

        List<String> rmiCallSummaries = loggedPackets.stream()
                .filter(p -> "RMI-CALL".equals(p.getProtocol()))
                .map(NetworkPacketLogDTO::getSummary)
                .toList();
        List<String> rmiCallbackSummaries = loggedPackets.stream()
                .filter(p -> "RMI-CALLBACK".equals(p.getProtocol()))
                .map(NetworkPacketLogDTO::getSummary)
                .toList();

        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("login(")), "Expected RMI-CALL for login");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("submitSolution(")), "Expected RMI-CALL for submitSolution");
        assertTrue(rmiCallSummaries.stream().anyMatch(s -> s.startsWith("registerWorker(")), "Expected RMI-CALL for registerWorker");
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

        assertDoesNotThrow(() -> submissionService.login(new LoginRequestDTO(username, "pass123", "127.0.0.1")));
        SubmissionDTO second = assertDoesNotThrow(() -> submissionService.submitSolution(
                new SubmissionDTO(null, user.getId(), username, 1, "TWO_SUM", Language.JAVA, "class Main {}"), callback));
        assertDoesNotThrow(() -> submissionService.broadcastSystemAnnouncement("Still works"));
        assertDoesNotThrow(() -> clusterService.reportTestProgress(
                new JudgeResultDTO(second.getId(), Verdict.AC, 1, 1, 5, 128, "worker-mon-1", false)));
        second.setVerdict(Verdict.AC);
        second.setWorkerId("worker-mon-1");
        assertDoesNotThrow(() -> clusterService.reportFinalVerdict(second));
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
