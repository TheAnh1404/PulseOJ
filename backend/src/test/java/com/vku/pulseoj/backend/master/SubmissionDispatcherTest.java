package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.rmi.RemoteException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class SubmissionDispatcherTest {

    private static String previousMockDbProp;

    private ProblemDAO problemDAO;
    private SubmissionDAO submissionDAO;
    private SubmissionDispatcher dispatcher;

    @BeforeAll
    static void enableMockDbMode() {
        previousMockDbProp = System.getProperty("PULSE_OFFLINE_MOCK_DB");
        System.setProperty("PULSE_OFFLINE_MOCK_DB", "true");
        if (!NeonDataSourceConfig.isMockMode()) {
            NeonDataSourceConfig.close();
            NeonDataSourceConfig.init();
        }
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

    @BeforeEach
    public void setUp() {
        problemDAO = new ProblemDAO();
        submissionDAO = new SubmissionDAO();
        dispatcher = new SubmissionDispatcher(problemDAO, submissionDAO);
    }

    @AfterEach
    public void tearDown() {
        if (dispatcher != null) {
            dispatcher.stop();
        }
    }

    @Test
    public void testWorkerSelectionByLowestCpuLoad() {
        MockWorker workerA = new MockWorker("worker-A");
        MockWorker workerB = new MockWorker("worker-B");

        dispatcher.registerWorker("worker-A", "192.168.1.10", 1099, workerA);
        dispatcher.registerWorker("worker-B", "192.168.1.11", 1099, workerB);

        // Simulate workerA having 75% CPU load, workerB having 15% CPU load
        dispatcher.updateWorkerMetrics("worker-A", 75.0);
        dispatcher.updateWorkerMetrics("worker-B", 15.0);

        SubmissionDispatcher.WorkerSession best = dispatcher.pickBestIdleWorker();
        assertNotNull(best);
        assertEquals("worker-B", best.workerId, "Should select worker with lowest CPU load");
    }

    @Test
    public void testDispatchToIdleWorker() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        MockWorker worker = new MockWorker("worker-01") {
            @Override
            public void submitJob(SubmissionDTO sub, ProblemDTO prob, List<TestCaseDTO> tests) throws RemoteException {
                super.submitJob(sub, prob, tests);
                latch.countDown();
            }
        };

        dispatcher.registerWorker("worker-01", "127.0.0.1", 1099, worker);
        dispatcher.start();

        SubmissionDTO sub = new SubmissionDTO(1001, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        dispatcher.enqueueSubmission(sub);

        boolean reached = latch.await(3, TimeUnit.SECONDS);
        assertTrue(reached, "Worker should receive job within 3 seconds");
        assertEquals(1, worker.jobsReceived.get());

        dispatcher.stop();
    }

    @Test
    public void testAutoFailoverWhenWorkerDown() throws Exception {
        MockWorker worker = new MockWorker("worker-crash");
        dispatcher.registerWorker("worker-crash", "127.0.0.1", 1099, worker);

        SubmissionDTO sub = new SubmissionDTO(2002, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");

        // Emulate task in flight on worker-crash
        var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
        inFlightField.setAccessible(true);
        ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(sub.getId(), sub);

        var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
        taskWorkerField.setAccessible(true);
        ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(sub.getId(), "worker-crash");

        // Worker goes down
        dispatcher.updateWorkerStatus("worker-crash", WorkerStatus.OFFLINE);

        // Task must be recovered into the queue as PENDING
        assertEquals(1, dispatcher.getQueueSize(), "Task should be re-enqueued after worker crash");
        assertEquals(Verdict.PENDING, sub.getVerdict());
    }

    @Test
    public void testPoisonPillMaxRetriesAbortion() {
        MockWorker worker = new MockWorker("worker-fragile");
        dispatcher.registerWorker("worker-fragile", "127.0.0.1", 1099, worker);

        SubmissionDTO poisonSub = new SubmissionDTO(3003, 1, "student01", 1, "TWO_SUM", Language.JAVA, "poison_code");

        // Simulate 4 successive crashes
        for (int i = 1; i <= 4; i++) {
            // Emulate task being dispatched to worker
            dispatcher.getActiveWorkers().get("worker-fragile").status = WorkerStatus.BUSY;
            // Place into inFlight
            try {
                var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
                inFlightField.setAccessible(true);
                ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(poisonSub.getId(), poisonSub);

                var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
                taskWorkerField.setAccessible(true);
                ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(poisonSub.getId(), "worker-fragile");
            } catch (Exception e) {
                fail(e.getMessage());
            }

            dispatcher.handleWorkerDown("worker-fragile");
        }

        // After 4th crash (> 3 retries), poisonSub must have Verdict.RE and not be in queue
        assertEquals(Verdict.RE, poisonSub.getVerdict(), "Should abort poison pill submission with Verdict.RE");
        assertTrue(poisonSub.getCompilerOutput().contains("repeatedly crashed worker nodes"));
    }

    @Test
    public void testWorkerSelectionTieBreakerByHighestFreeRam() {
        MockWorker workerLowRam = new MockWorker("worker-low-ram");
        MockWorker workerHighRam = new MockWorker("worker-high-ram");

        dispatcher.registerWorker("worker-low-ram", "192.168.1.10", 1099, workerLowRam);
        dispatcher.registerWorker("worker-high-ram", "192.168.1.11", 1099, workerHighRam);

        dispatcher.updateWorkerMetrics("worker-low-ram", 25.0, 2048L);
        dispatcher.updateWorkerMetrics("worker-high-ram", 25.0, 8192L);

        SubmissionDispatcher.WorkerSession best = dispatcher.pickBestIdleWorker();
        assertNotNull(best);
        assertEquals("worker-high-ram", best.workerId, "Should break equal CPU tie using highest free RAM");

        // Lower CPU load still takes precedence over higher free RAM
        MockWorker workerLowCpu = new MockWorker("worker-low-cpu");
        dispatcher.registerWorker("worker-low-cpu", "192.168.1.12", 1099, workerLowCpu);
        dispatcher.updateWorkerMetrics("worker-low-cpu", 10.0, 512L);

        best = dispatcher.pickBestIdleWorker();
        assertNotNull(best);
        assertEquals("worker-low-cpu", best.workerId, "Lower CPU should take precedence over higher free RAM");
    }

    @Test
    public void testAutoFailoverPrioritizesRecoveredSubmissionAtFrontOfQueue() throws Exception {
        MockWorker crashingWorker = new MockWorker("worker-crash");
        dispatcher.registerWorker("worker-crash", "127.0.0.1", 1099, crashingWorker);

        SubmissionDTO recoveredSub = new SubmissionDTO(2002, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        SubmissionDTO newerSub = new SubmissionDTO(2003, 1, "student02", 1, "TWO_SUM", Language.JAVA, "class Main {}");

        // Enqueue a newer submission first
        dispatcher.enqueueSubmission(newerSub);

        // Emulate recoveredSub currently in flight on worker-crash
        var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
        inFlightField.setAccessible(true);
        ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(recoveredSub.getId(), recoveredSub);

        var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
        taskWorkerField.setAccessible(true);
        ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(recoveredSub.getId(), "worker-crash");

        // Trigger worker crash -> recoveredSub should be re-enqueued at the FRONT via offerFirst
        dispatcher.updateWorkerStatus("worker-crash", WorkerStatus.OFFLINE);
        assertEquals(2, dispatcher.getQueueSize());

        List<Integer> dispatchedOrder = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);
        MockWorker backupWorker = new MockWorker("worker-backup") {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) throws RemoteException {
                super.submitJob(submission, problem, testCases);
                dispatchedOrder.add(submission.getId());
                dispatcher.onTaskCompleted(submission.getId(), workerId);
                latch.countDown();
            }
        };
        dispatcher.registerWorker("worker-backup", "127.0.0.1", 1100, backupWorker);
        dispatcher.start();

        assertTrue(latch.await(3, TimeUnit.SECONDS), "Backup worker should receive both queued jobs");
        dispatcher.stop();

        assertEquals(List.of(2002, 2003), dispatchedOrder,
                "Recovered submission should be dispatched ahead of newer queued submission");
    }

    @Test
    public void testSubmissionAbortListenerInvokedOnPoisonPill() throws Exception {
        MockWorker worker = new MockWorker("worker-fragile");
        dispatcher.registerWorker("worker-fragile", "127.0.0.1", 1099, worker);

        AtomicInteger abortCount = new AtomicInteger(0);
        AtomicReference<SubmissionDTO> abortedRef = new AtomicReference<>();
        dispatcher.setSubmissionAbortListener(aborted -> {
            abortCount.incrementAndGet();
            abortedRef.set(aborted);
        });

        SubmissionDTO poisonSub = new SubmissionDTO(3004, 1, "student01", 1, "TWO_SUM", Language.JAVA, "poison_code");
        var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
        inFlightField.setAccessible(true);
        var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
        taskWorkerField.setAccessible(true);

        for (int i = 1; i <= 4; i++) {
            dispatcher.getActiveWorkers().get("worker-fragile").status = WorkerStatus.BUSY;
            ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(poisonSub.getId(), poisonSub);
            ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(poisonSub.getId(), "worker-fragile");
            dispatcher.handleWorkerDown("worker-fragile");
            if (i <= 3) {
                assertEquals(0, abortCount.get(), "Abort listener must not fire before exceeding 3 retries");
            }
        }

        assertEquals(1, abortCount.get(), "Abort listener should be invoked once when retries exceed 3");
        assertNotNull(abortedRef.get());
        assertEquals(3004, abortedRef.get().getId());
        assertEquals(Verdict.RE, abortedRef.get().getVerdict());
    }

    @Test
    public void testFailoverNotifiesUiWhenSubmissionRequeued() throws Exception {
        MockWorker worker = new MockWorker("worker-ui-fail");
        dispatcher.registerWorker("worker-ui-fail", "127.0.0.1", 1099, worker);

        List<SubmissionDTO> requeuedSubs = new CopyOnWriteArrayList<>();
        List<String> logs = new CopyOnWriteArrayList<>();
        dispatcher.setUiListener(new MasterUiListener() {
            @Override public void onSubmissionQueued(SubmissionDTO submission) {
                requeuedSubs.add(submission);
            }
            @Override public void onSubmissionDispatched(int submissionId, String workerId) {}
            @Override public void onTestProgressUpdate(JudgeResultDTO result) {}
            @Override public void onSubmissionCompleted(SubmissionDTO submission) {}
            @Override public void onContestantUpdated(ContestantDTO contestant) {}
            @Override public void onServerLog(String message) {
                logs.add(message);
            }
        });

        SubmissionDTO sub = new SubmissionDTO(4001, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        sub.setVerdict(Verdict.RUNNING);
        sub.setWorkerId("worker-ui-fail");

        var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
        inFlightField.setAccessible(true);
        ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(sub.getId(), sub);
        var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
        taskWorkerField.setAccessible(true);
        ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(sub.getId(), "worker-ui-fail");

        dispatcher.updateWorkerStatus("worker-ui-fail", WorkerStatus.OFFLINE);

        assertEquals(1, requeuedSubs.size(), "UI listener must be notified when a task is re-queued on failover");
        assertEquals(Verdict.PENDING, requeuedSubs.get(0).getVerdict());
        assertNull(requeuedSubs.get(0).getWorkerId(), "Re-queued task must clear stale workerId for UI display");
        assertTrue(logs.stream().anyMatch(m -> m.contains("FAILOVER") && m.contains("#4001")));
    }

    @Test
    public void testOfflineWorkerRecoversOnlyOnIdleAndWakesDispatcher() throws Exception {
        CountDownLatch dispatchedLatch = new CountDownLatch(1);
        MockWorker recoveringWorker = new MockWorker("worker-recover") {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) throws RemoteException {
                super.submitJob(submission, problem, testCases);
                dispatchedLatch.countDown();
            }
        };

        List<String> logs = new CopyOnWriteArrayList<>();
        dispatcher.setUiListener(new MasterUiListener() {
            @Override public void onSubmissionQueued(SubmissionDTO submission) {}
            @Override public void onSubmissionDispatched(int submissionId, String workerId) {}
            @Override public void onTestProgressUpdate(JudgeResultDTO result) {}
            @Override public void onSubmissionCompleted(SubmissionDTO submission) {}
            @Override public void onContestantUpdated(ContestantDTO contestant) {}
            @Override public void onServerLog(String message) {
                logs.add(message);
            }
        });

        dispatcher.registerWorker("worker-recover", "127.0.0.1", 1105, recoveringWorker);
        SubmissionDispatcher.WorkerSession session = dispatcher.getActiveWorkers().get("worker-recover");
        session.currentSubmissionId = 9999;

        // Timeout marks worker OFFLINE
        dispatcher.updateWorkerStatus("worker-recover", WorkerStatus.OFFLINE);
        assertEquals(WorkerStatus.OFFLINE, session.status);
        assertNull(session.currentSubmissionId);

        // Incoming BUSY heartbeat must NOT recover an OFFLINE worker
        dispatcher.updateWorkerStatus("worker-recover", WorkerStatus.BUSY);
        assertEquals(WorkerStatus.OFFLINE, session.status, "OFFLINE worker must ignore BUSY status");

        // Enqueue a submission while worker is OFFLINE; start dispatcher
        dispatcher.start();
        SubmissionDTO pendingSub = new SubmissionDTO(5001, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        dispatcher.enqueueSubmission(pendingSub);
        Thread.sleep(150);
        assertEquals(0, recoveringWorker.jobsReceived.get(), "OFFLINE worker must not receive jobs");

        // Incoming IDLE heartbeat recovers worker OFFLINE -> IDLE and wakes dispatcher immediately
        dispatcher.updateWorkerStatus("worker-recover", WorkerStatus.IDLE);
        assertTrue(dispatchedLatch.await(2, TimeUnit.SECONDS),
                "Dispatcher must wake and dispatch pending job upon OFFLINE -> IDLE recovery");
        assertEquals(1, recoveringWorker.jobsReceived.get());
        assertTrue(logs.stream().anyMatch(m -> m.contains("recovered") && m.contains("worker-recover")));
    }

    @Test
    public void testClaimTaskCompletionGuardsOwnership() throws Exception {
        CountDownLatch dispatchedLatch = new CountDownLatch(1);
        MockWorker workerA = new MockWorker("worker-claim-a") {
            @Override
            public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) throws RemoteException {
                super.submitJob(submission, problem, testCases);
                dispatchedLatch.countDown();
            }
        };
        dispatcher.registerWorker("worker-claim-a", "127.0.0.1", 1106, workerA);
        dispatcher.start();

        SubmissionDTO sub = new SubmissionDTO(6001, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        dispatcher.enqueueSubmission(sub);
        assertTrue(dispatchedLatch.await(3, TimeUnit.SECONDS));

        assertFalse(dispatcher.claimTaskCompletion(6001, "worker-wrong"), "Wrong worker must not claim completion");
        assertTrue(dispatcher.isTaskAssignedToWorker(6001, "worker-claim-a"));
        assertTrue(dispatcher.claimTaskCompletion(6001, "worker-claim-a"), "Owning worker must claim completion");
        assertFalse(dispatcher.claimTaskCompletion(6001, "worker-claim-a"), "Duplicate completion must be rejected");
        assertEquals(WorkerStatus.IDLE, dispatcher.getActiveWorkers().get("worker-claim-a").status);
    }

    private static class MockWorker implements IJudgeWorkerService {
        final String workerId;
        final AtomicInteger jobsReceived = new AtomicInteger(0);

        MockWorker(String workerId) {
            this.workerId = workerId;
        }

        @Override
        public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) throws RemoteException {
            jobsReceived.incrementAndGet();
        }

        @Override
        public WorkerStatus getStatus() throws RemoteException {
            return WorkerStatus.IDLE;
        }

        @Override
        public void abortJob(int submissionId) throws RemoteException {
            // No-op for mock
        }

        @Override
        public boolean ping() throws RemoteException {
            return true;
        }
    }
}
