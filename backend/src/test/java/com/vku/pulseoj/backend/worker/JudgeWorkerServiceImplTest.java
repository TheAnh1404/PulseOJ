package com.vku.pulseoj.backend.worker;

import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [TV2] Unit & Integration tests for JudgeWorkerServiceImpl and WorkerBackendController.
 */
public class JudgeWorkerServiceImplTest {

    private JudgeWorkerServiceImpl workerService;

    @AfterEach
    void tearDown() {
        if (workerService != null) {
            workerService.shutdown();
            try {
                UnicastRemoteObject.unexportObject(workerService, true);
            } catch (Exception e) {
                assertNotNull(e);
            }
            workerService = null;
        }
    }

    private static final String VALID_JAVA = """
            import java.util.Scanner;
            public class Main {
                public static void main(String[] args) {
                    Scanner sc = new Scanner(System.in);
                    if (sc.hasNextLong()) {
                        System.out.println(sc.nextLong() + sc.nextLong());
                    }
                }
            }
            """;

    @Test
    @DisplayName("1. Exported RMI service captures real non-zero TCP port")
    void testGetExportedPortReturnsPositivePort() throws Exception {
        workerService = new JudgeWorkerServiceImpl("Worker-Test-Port");
        assertTrue(workerService.getExportedPort() > 0, "Dynamic RMI export must report real bound TCP port > 0");
        assertTrue(workerService.ping());
        assertEquals(WorkerStatus.IDLE, workerService.getStatus());
    }

    @Test
    @DisplayName("2. Concurrent submitJob while BUSY throws RemoteException without corrupting state")
    void testRejectsConcurrentSubmitJobWhileBusy() throws Exception {
        workerService = new JudgeWorkerServiceImpl("Worker-Test-Busy");
        workerService.setDemoSlowMode(true);

        CountDownLatch firstFinished = new CountDownLatch(1);
        List<SubmissionDTO> verdicts = new CopyOnWriteArrayList<>();

        workerService.setMasterClusterService(new IMasterClusterService() {
            @Override public boolean registerWorker(String id, String h, int p, IJudgeWorkerService s) { return true; }
            @Override public void unregisterWorker(String id) {}
            @Override public void reportTestProgress(JudgeResultDTO result) {}
            @Override public void reportFinalVerdict(SubmissionDTO completed) {
                verdicts.add(completed);
                firstFinished.countDown();
            }
        });

        ProblemDTO prob = new ProblemDTO(1, "TWO_SUM", "Two Sum", "A+B", 2000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 1, 1, "2 3\n", "5\n", true));
        SubmissionDTO sub1 = new SubmissionDTO(201, 1, "u1", 1, "TWO_SUM", Language.JAVA, VALID_JAVA);
        SubmissionDTO sub2 = new SubmissionDTO(202, 1, "u2", 1, "TWO_SUM", Language.JAVA, VALID_JAVA);

        workerService.submitJob(sub1, prob, tests);
        assertEquals(WorkerStatus.BUSY, workerService.getStatus());

        assertThrows(RemoteException.class, () -> workerService.submitJob(sub2, prob, tests),
                "Worker must reject concurrent submitJob while BUSY");

        assertTrue(firstFinished.await(10, TimeUnit.SECONDS), "First job must still finish cleanly");
        Thread.sleep(50);
        assertEquals(1, verdicts.size());
        assertEquals(Verdict.AC, verdicts.get(0).getVerdict());
        assertEquals(WorkerStatus.IDLE, workerService.getStatus(), "Worker must return to IDLE after first job");
    }

    @Test
    @DisplayName("3. abortJob stops running submission, restores IDLE, and skips final verdict reporting")
    void testAbortJobCancelsActiveSubmissionAndRestoresIdle() throws Exception {
        workerService = new JudgeWorkerServiceImpl("Worker-Test-Abort");
        workerService.setDemoSlowMode(false);

        CountDownLatch jobRunning = new CountDownLatch(1);
        List<SubmissionDTO> reportedVerdicts = new CopyOnWriteArrayList<>();

        workerService.setUiListener(new WorkerUiListener() {
            @Override public void onWorkerStatusChanged(WorkerStatus status) {}
            @Override public void onJobReceived(SubmissionDTO submission) {}
            @Override public void onTestExecuting(int currentTest, int totalTests) {
                jobRunning.countDown();
            }
            @Override public void onTestFinished(JudgeResultDTO result) {}
            @Override public void onJobFinished(SubmissionDTO submission) {}
            @Override public void onSandboxConsoleOutput(String line) {}
        });

        workerService.setMasterClusterService(new IMasterClusterService() {
            @Override public boolean registerWorker(String id, String h, int p, IJudgeWorkerService s) { return true; }
            @Override public void unregisterWorker(String id) {}
            @Override public void reportTestProgress(JudgeResultDTO result) {}
            @Override public void reportFinalVerdict(SubmissionDTO completed) {
                reportedVerdicts.add(completed);
            }
        });

        String infiniteJava = "public class Main { public static void main(String[] a) { while (true) {} } }";
        ProblemDTO prob = new ProblemDTO(2, "INF", "Infinite", "Loop", 10_000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 2, 1, "", "ok", true));
        SubmissionDTO subAbort = new SubmissionDTO(301, 1, "u1", 2, "INF", Language.JAVA, infiniteJava);

        workerService.submitJob(subAbort, prob, tests);
        assertTrue(jobRunning.await(5, TimeUnit.SECONDS), "Job should start executing test");

        // Mismatched ID must be ignored
        workerService.abortJob(999999);
        assertEquals(WorkerStatus.BUSY, workerService.getStatus());

        // Matching ID must abort immediately
        workerService.abortJob(301);

        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline && workerService.getStatus() != WorkerStatus.IDLE) {
            Thread.sleep(25);
        }
        assertEquals(WorkerStatus.IDLE, workerService.getStatus(), "Worker must return to IDLE after abortJob");
        assertTrue(reportedVerdicts.isEmpty(), "Aborted job must NOT report a final verdict");

        // Worker should still accept and pass a subsequent healthy submission
        CountDownLatch nextDone = new CountDownLatch(1);
        workerService.setMasterClusterService(new IMasterClusterService() {
            @Override public boolean registerWorker(String id, String h, int p, IJudgeWorkerService s) { return true; }
            @Override public void unregisterWorker(String id) {}
            @Override public void reportTestProgress(JudgeResultDTO result) {}
            @Override public void reportFinalVerdict(SubmissionDTO completed) {
                reportedVerdicts.add(completed);
                nextDone.countDown();
            }
        });

        SubmissionDTO subOk = new SubmissionDTO(302, 1, "u1", 1, "TWO_SUM", Language.JAVA, VALID_JAVA);
        workerService.submitJob(subOk,
                new ProblemDTO(1, "TWO_SUM", "Two Sum", "A+B", 2000, 256),
                List.of(new TestCaseDTO(1, 1, 1, "4 6\n", "10\n", true)));

        assertTrue(nextDone.await(10, TimeUnit.SECONDS), "Subsequent job must succeed after abort");
        assertEquals(1, reportedVerdicts.size());
        assertEquals(Verdict.AC, reportedVerdicts.get(0).getVerdict());
    }

    @Test
    @DisplayName("4. WorkerBackendController cleans up resources cleanly when connection fails")
    void testControllerCleanupOnFailedConnection() throws Exception {
        int unusedPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            unusedPort = ss.getLocalPort();
        }

        WorkerBackendController controller = new WorkerBackendController("Worker-Fail-Conn");
        boolean ok = controller.connectToMaster("127.0.0.1", unusedPort);

        assertFalse(ok, "Connecting to an unused RMI port must return false");
        assertFalse(controller.isConnected());
        assertEquals(0, controller.getWorkerRmiPort(), "Failed connection must reset exported port to 0");
    }

    @Test
    @DisplayName("5. Immediate re-dispatch from Master inside reportFinalVerdict succeeds without spurious BUSY error")
    void testImmediateRedispatchDuringReportFinalVerdict() throws Exception {
        workerService = new JudgeWorkerServiceImpl("Worker-Test-Redispatch");
        workerService.setDemoSlowMode(false);

        ProblemDTO prob = new ProblemDTO(1, "TWO_SUM", "Two Sum", "A+B", 2000, 256);
        List<TestCaseDTO> tests = List.of(new TestCaseDTO(1, 1, 1, "7 8\n", "15\n", true));
        SubmissionDTO sub1 = new SubmissionDTO(401, 1, "u1", 1, "TWO_SUM", Language.JAVA, VALID_JAVA);
        SubmissionDTO sub2 = new SubmissionDTO(402, 1, "u2", 1, "TWO_SUM", Language.JAVA, VALID_JAVA);

        List<SubmissionDTO> verdicts = new CopyOnWriteArrayList<>();
        CountDownLatch bothFinished = new CountDownLatch(2);
        AtomicReference<Throwable> redispatchError = new AtomicReference<>();

        workerService.setMasterClusterService(new IMasterClusterService() {
            @Override public boolean registerWorker(String id, String h, int p, IJudgeWorkerService s) { return true; }
            @Override public void unregisterWorker(String id) {}
            @Override public void reportTestProgress(JudgeResultDTO result) {}
            @Override public void reportFinalVerdict(SubmissionDTO completed) {
                verdicts.add(completed);
                if (completed.getId() == 401) {
                    try {
                        // Simulate Master SubmissionDispatcher immediately dispatching job #2
                        // before reportFinalVerdict for job #1 returns
                        workerService.submitJob(sub2, prob, tests);
                    } catch (Throwable t) {
                        redispatchError.set(t);
                    }
                }
                bothFinished.countDown();
            }
        });

        workerService.submitJob(sub1, prob, tests);

        assertTrue(bothFinished.await(15, TimeUnit.SECONDS), "Both back-to-back submissions must finish");
        assertNull(redispatchError.get(), "Immediate re-dispatch during reportFinalVerdict must not throw BUSY RemoteException");
        assertEquals(2, verdicts.size());
        assertEquals(Verdict.AC, verdicts.get(0).getVerdict());
        assertEquals(Verdict.AC, verdicts.get(1).getVerdict());
        assertEquals(WorkerStatus.IDLE, workerService.getStatus());
    }

    @Test
    @DisplayName("6. WorkerBackendController cleans up resources when Master rejects registration")
    void testControllerCleanupWhenMasterRejectsRegistration() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        Registry registry = LocateRegistry.createRegistry(port);
        RejectingMasterClusterService rejectingMaster = new RejectingMasterClusterService();
        try {
            registry.rebind(IMasterClusterService.SERVICE_NAME, rejectingMaster);

            WorkerBackendController controller = new WorkerBackendController("Worker-Reject-Test");
            boolean ok = controller.connectToMaster("127.0.0.1", port);

            assertFalse(ok, "Rejected registration must return false");
            assertFalse(controller.isConnected(), "Rejected worker must not be marked connected");
            assertEquals(0, controller.getWorkerRmiPort(), "Rejected worker must reset exported port to 0");
            assertTrue(rejectingMaster.lastReportedPort > 0, "Worker should have reported real positive RMI port on register");
        } finally {
            try {
                registry.unbind(IMasterClusterService.SERVICE_NAME);
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
            try {
                UnicastRemoteObject.unexportObject(rejectingMaster, true);
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
            try {
                UnicastRemoteObject.unexportObject(registry, true);
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
        }
    }

    private static final class RejectingMasterClusterService extends UnicastRemoteObject implements IMasterClusterService {
        private static final long serialVersionUID = 1L;
        volatile int lastReportedPort = 0;

        RejectingMasterClusterService() throws RemoteException {
            super();
        }

        @Override
        public boolean registerWorker(String workerId, String workerHost, int workerRmiPort, IJudgeWorkerService workerStub) {
            this.lastReportedPort = workerRmiPort;
            return false;
        }

        @Override public void unregisterWorker(String workerId) {}
        @Override public void reportTestProgress(JudgeResultDTO result) {}
        @Override public void reportFinalVerdict(SubmissionDTO completedSubmission) {}
    }
}
