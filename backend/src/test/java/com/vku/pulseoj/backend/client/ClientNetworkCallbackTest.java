package com.vku.pulseoj.backend.client;

import com.vku.pulseoj.common.dto.*;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.rmi.IClientCallbackService;
import com.vku.pulseoj.common.rmi.IMasterSubmissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.rmi.NoSuchObjectException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [TV3 Integration Test - Chặng 2]
 * Verifies RMI Network Contract, Bi-directional Callback (Server Push),
 * Asynchronous CompletableFuture invocations, and thread safety.
 */
public class ClientNetworkCallbackTest {

    private int mockPort;
    private Registry registry;
    private MockMasterService mockMaster;
    private ClientBackendController controller;

    @BeforeEach
    void setUp() throws Exception {
        // Allocate an ephemeral port to avoid conflicts
        try (ServerSocket s = new ServerSocket(0)) {
            mockPort = s.getLocalPort();
        }

        registry = LocateRegistry.createRegistry(mockPort);
        mockMaster = new MockMasterService();
        registry.rebind(IMasterSubmissionService.SERVICE_NAME, mockMaster);

        controller = new ClientBackendController();
    }

    @AfterEach
    void tearDown() {
        if (controller != null) {
            controller.disconnect();
        }
        if (mockMaster != null) {
            try {
                UnicastRemoteObject.unexportObject(mockMaster, true);
            } catch (Exception ignored) {}
        }
        if (registry != null) {
            try {
                UnicastRemoteObject.unexportObject(registry, true);
            } catch (Exception ignored) {}
        }
    }

    @Test
    @DisplayName("Stage 2 - Step 1: Connect to Master and verify RMI remote ping")
    void testConnectToMaster_Success() throws Exception {
        Boolean connected = controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);

        assertTrue(connected, "Controller should successfully connect to Master RMI");
        assertTrue(controller.isConnected(), "isConnected() flag should be true");
    }

    @Test
    @DisplayName("Stage 2 - Step 2: Asynchronous login registers reverse RMI callback immediately before submitting")
    void testAsyncLogin_RegistersCallbackBeforeSubmitting() throws Exception {
        CountDownLatch broadcastLatch = new CountDownLatch(1);
        CountDownLatch scoreboardLatch = new CountDownLatch(1);
        AtomicReference<String> capturedBroadcast = new AtomicReference<>();
        AtomicReference<List<ScoreboardRowDTO>> capturedBoard = new AtomicReference<>();

        controller.setUiListener(new ClientUiListener() {
            @Override public void onTestProgress(JudgeResultDTO result) {}
            @Override public void onFinalVerdict(SubmissionDTO submission) {}
            @Override public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {
                capturedBoard.set(scoreboard);
                scoreboardLatch.countDown();
            }
            @Override public void onBroadcastMessage(String message) {
                capturedBroadcast.set(message);
                broadcastLatch.countDown();
            }
            @Override public void onConnectionStateChanged(boolean connected, String message) {}
        });

        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);

        LoginResponseDTO loginResp = controller.loginAsync("student01", "password123").get(5, TimeUnit.SECONDS);

        assertNotNull(loginResp);
        assertTrue(loginResp.isSuccess());
        assertNotNull(controller.getCurrentContestant());
        assertEquals("student01", controller.getCurrentContestant().getUsername());
        assertEquals("Nguyen Van A", controller.getCurrentContestant().getFullName());
        assertTrue(controller.isCallbackRegistered(), "Callback must be registered immediately on login");
        assertEquals(1, mockMaster.registerCount.get(), "Master.registerCallback must be invoked once on login");

        IClientCallbackService registeredStub = mockMaster.registeredCallbacks.get(1);
        assertNotNull(registeredStub, "Master must hold contestant's callback stub immediately after login");

        // Verify broadcasts and scoreboard updates work BEFORE any submission is sent
        registeredStub.onSystemBroadcast("Ky thi bat dau!");
        registeredStub.onScoreboardUpdated(List.of(new ScoreboardRowDTO(1, 1, "student01", "Nguyen Van A", 0, 0)));

        assertTrue(broadcastLatch.await(3, TimeUnit.SECONDS), "Client must receive broadcasts immediately after login");
        assertEquals("Ky thi bat dau!", capturedBroadcast.get());
        assertTrue(scoreboardLatch.await(3, TimeUnit.SECONDS), "Client must receive scoreboard updates immediately after login");
        assertEquals(1, capturedBoard.get().size());
    }

    @Test
    @DisplayName("Stage 2 - Step 2b: Failed login does not register callback")
    void testAsyncLogin_FailedDoesNotRegisterCallback() throws Exception {
        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);

        LoginResponseDTO loginResp = controller.loginAsync("unknown_user", "wrong").get(5, TimeUnit.SECONDS);

        assertNotNull(loginResp);
        assertFalse(loginResp.isSuccess());
        assertNull(controller.getCurrentContestant());
        assertFalse(controller.isCallbackRegistered());
        assertEquals(0, mockMaster.registerCount.get());
    }

    @Test
    @DisplayName("Stage 2 - Step 3: End-to-end RMI Callback (Server Push) for test progress, verdict, and scoreboard")
    void testBiDirectionalRmiCallback_FullLifecycle() throws Exception {
        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS);

        // Setup UI Listener with Countdown Latches to verify real-time Server Push events
        CountDownLatch progressLatch = new CountDownLatch(1);
        CountDownLatch verdictLatch = new CountDownLatch(1);
        CountDownLatch scoreboardLatch = new CountDownLatch(1);
        CountDownLatch broadcastLatch = new CountDownLatch(1);

        AtomicReference<JudgeResultDTO> capturedProgress = new AtomicReference<>();
        AtomicReference<SubmissionDTO> capturedVerdict = new AtomicReference<>();
        AtomicReference<List<ScoreboardRowDTO>> capturedScoreboard = new AtomicReference<>();
        AtomicReference<String> capturedBroadcast = new AtomicReference<>();

        controller.setUiListener(new ClientUiListener() {
            @Override
            public void onTestProgress(JudgeResultDTO result) {
                capturedProgress.set(result);
                progressLatch.countDown();
            }

            @Override
            public void onFinalVerdict(SubmissionDTO submission) {
                capturedVerdict.set(submission);
                verdictLatch.countDown();
            }

            @Override
            public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {
                capturedScoreboard.set(scoreboard);
                scoreboardLatch.countDown();
            }

            @Override
            public void onBroadcastMessage(String message) {
                capturedBroadcast.set(message);
                broadcastLatch.countDown();
            }

            @Override
            public void onConnectionStateChanged(boolean connected, String message) {}
        });

        // 1. Client submits solution -> Master receives submission AND callbackStub
        ProblemDTO problem = new ProblemDTO(101, "TWO_SUM", "Two Sum", "Find two indices", 1000, 256);
        SubmissionDTO submitted = controller.submitSolutionAsync(problem, Language.JAVA, "public class Solution {}")
                .get(5, TimeUnit.SECONDS);

        assertNotNull(submitted);
        assertEquals(999, submitted.getId());
        assertNotNull(mockMaster.lastCallbackStub, "Master must receive the exported IClientCallbackService stub!");

        // 2. Simulate Master pushing test case progress (Server Push)
        JudgeResultDTO progressResult = new JudgeResultDTO(999, Verdict.AC, 3, 10, 15, 4096, "worker-01", false);
        mockMaster.lastCallbackStub.onTestProgress(progressResult);

        assertTrue(progressLatch.await(3, TimeUnit.SECONDS), "Client must receive test progress callback");
        assertEquals(3, capturedProgress.get().getCurrentTestIndex());
        assertEquals(Verdict.AC, capturedProgress.get().getVerdict());

        // 3. Simulate Master pushing final verdict (Server Push)
        SubmissionDTO finalSub = new SubmissionDTO(999, 1, "student01", 101, "TWO_SUM", Language.JAVA, "code");
        finalSub.setVerdict(Verdict.AC);
        finalSub.setExecutionTimeMs(45);
        mockMaster.lastCallbackStub.onSubmissionFinalVerdict(finalSub);

        assertTrue(verdictLatch.await(3, TimeUnit.SECONDS), "Client must receive final verdict callback");
        assertEquals(Verdict.AC, capturedVerdict.get().getVerdict());
        assertEquals(45, capturedVerdict.get().getExecutionTimeMs());

        // 4. Simulate Master broadcasting updated scoreboard
        ScoreboardRowDTO row = new ScoreboardRowDTO(1, 1, "student01", "Nguyen Van A", 1, 45);
        mockMaster.lastCallbackStub.onScoreboardUpdated(List.of(row));

        assertTrue(scoreboardLatch.await(3, TimeUnit.SECONDS), "Client must receive scoreboard broadcast");
        assertEquals(1, capturedScoreboard.get().size());
        assertEquals("student01", capturedScoreboard.get().get(0).getUsername());

        // 5. Simulate Teacher broadcasting an urgent announcement
        mockMaster.lastCallbackStub.onSystemBroadcast("Con 15 phut nua het gio!");

        assertTrue(broadcastLatch.await(3, TimeUnit.SECONDS), "Client must receive system broadcast announcement");
        assertEquals("Con 15 phut nua het gio!", capturedBroadcast.get());
    }

    @Test
    @DisplayName("Stage 2 - Step 4: Disconnect unregisters callback BEFORE unexporting and clears state")
    void testDisconnect_UnregistersBeforeUnexportAndCleansUp() throws Exception {
        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS);

        IClientCallbackService registeredStub = mockMaster.registeredCallbacks.get(1);
        assertNotNull(registeredStub);
        assertTrue(controller.isConnected());
        assertTrue(controller.isCallbackRegistered());
        assertNotNull(controller.getCurrentContestant());

        controller.disconnect();

        assertFalse(controller.isConnected());
        assertFalse(controller.isCallbackRegistered());
        assertNull(controller.getCurrentContestant());
        assertEquals(1, mockMaster.unregisterCount.get(), "disconnect() must call unregisterCallback");
        assertTrue(mockMaster.lastUnregisterRemovedMatchingStub.get(),
                "unregisterCallback must match the exact stub registered on login");
        assertTrue(mockMaster.callbackWasReachableDuringUnregister.get(),
                "unregisterCallback must be called BEFORE unexportObject so the stub is still valid during RPC");
        assertNull(mockMaster.registeredCallbacks.get(1), "Master callback map must no longer contain contestant #1");

        // Stub must now be unexported
        assertThrows(NoSuchObjectException.class, () -> registeredStub.onSystemBroadcast("stale"));
    }

    @Test
    @DisplayName("Stage 2 - Step 5: Repeated connectToMaster cleans up prior callback stub before exporting new one")
    void testConnectToMaster_CleansUpPriorCallbackStub() throws Exception {
        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS);
        IClientCallbackService firstStub = mockMaster.registeredCallbacks.get(1);
        assertNotNull(firstStub);

        // Reconnect fresh
        assertTrue(controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS));

        assertEquals(1, mockMaster.unregisterCount.get(), "Prior callback must be unregistered on reconnect");
        assertThrows(NoSuchObjectException.class, () -> firstStub.onSystemBroadcast("old stub"),
                "Prior callback stub must be unexported before exporting a new one");
    }

    @Test
    @DisplayName("Stage 2 - Step 6: reconnectAsync preserves contestant and re-registers a fresh callback stub")
    void testReconnectAsync_PreservesContestantAndReregistersCallback() throws Exception {
        CountDownLatch broadcastLatch = new CountDownLatch(1);
        AtomicReference<String> msgRef = new AtomicReference<>();
        controller.setUiListener(new ClientUiListener() {
            @Override public void onTestProgress(JudgeResultDTO result) {}
            @Override public void onFinalVerdict(SubmissionDTO submission) {}
            @Override public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {}
            @Override public void onBroadcastMessage(String message) {
                msgRef.set(message);
                broadcastLatch.countDown();
            }
            @Override public void onConnectionStateChanged(boolean connected, String message) {}
        });

        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS);
        IClientCallbackService firstStub = mockMaster.registeredCallbacks.get(1);

        Boolean reconnected = controller.reconnectAsync().get(5, TimeUnit.SECONDS);
        assertTrue(reconnected);
        assertTrue(controller.isConnected());
        assertTrue(controller.isCallbackRegistered());
        assertNotNull(controller.getCurrentContestant());
        assertEquals("student01", controller.getCurrentContestant().getUsername());

        IClientCallbackService secondStub = mockMaster.registeredCallbacks.get(1);
        assertNotNull(secondStub);
        assertNotEquals(firstStub, secondStub, "Reconnect must register a newly exported callback stub");
        assertThrows(NoSuchObjectException.class, () -> firstStub.onSystemBroadcast("stale"));

        secondStub.onSystemBroadcast("Reconnected OK");
        assertTrue(broadcastLatch.await(3, TimeUnit.SECONDS));
        assertEquals("Reconnected OK", msgRef.get());
    }

    @Test
    @DisplayName("Stage 2 - Step 7: Submit preserves leading indentation and recoverSubmissionStatusAsync works")
    void testSubmitPreservesIndentationAndRecoverStatus() throws Exception {
        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS);

        String pythonWithLeadingSpaces = "    def solve():\n        print(42)\n";
        ProblemDTO problem = new ProblemDTO(101, "TWO_SUM", "Two Sum", "Find sum", 1000, 256);
        SubmissionDTO submitted = controller.submitSolutionAsync(problem, Language.PYTHON, pythonWithLeadingSpaces)
                .get(5, TimeUnit.SECONDS);

        assertEquals(pythonWithLeadingSpaces, mockMaster.lastSubmission.getSourceCode(),
                "Leading indentation must not be stripped from submitted source code");

        mockMaster.lastSubmission.setVerdict(Verdict.AC);
        SubmissionDTO recovered = controller.recoverSubmissionStatusAsync(submitted.getId()).get(5, TimeUnit.SECONDS);
        assertNotNull(recovered);
        assertEquals(Verdict.AC, recovered.getVerdict());
    }

    @Test
    @DisplayName("Stage 2 - Step 8: ClientCallbackServiceImpl ignores null/blank events safely")
    void testCallbackServiceImpl_NullSafety() throws Exception {
        ClientCallbackServiceImpl cb = new ClientCallbackServiceImpl();
        try {
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<List<ScoreboardRowDTO>> boardRef = new AtomicReference<>();
            AtomicReference<List<ProblemDTO>> problemsRef = new AtomicReference<>();
            cb.setUiListener(new ClientUiListener() {
                @Override public void onTestProgress(JudgeResultDTO result) { calls.incrementAndGet(); }
                @Override public void onFinalVerdict(SubmissionDTO submission) { calls.incrementAndGet(); }
                @Override public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) { boardRef.set(scoreboard); }
                @Override public void onProblemsUpdated(List<ProblemDTO> problems) { problemsRef.set(problems); }
                @Override public void onContestStateUpdated(ContestStateDTO contestState) { calls.incrementAndGet(); }
                @Override public void onBroadcastMessage(String message) { calls.incrementAndGet(); }
                @Override public void onConnectionStateChanged(boolean connected, String message) {}
            });

            cb.onTestProgress(null);
            cb.onSubmissionFinalVerdict(null);
            cb.onSystemBroadcast(null);
            cb.onSystemBroadcast("   ");
            cb.onContestStateUpdated(null);
            cb.onScoreboardUpdated(null);
            cb.onProblemsUpdated(null);

            assertEquals(0, calls.get(), "Null/blank callbacks must not dispatch to UI listener");
            assertNotNull(boardRef.get(), "Null scoreboard broadcast should normalize to empty list");
            assertTrue(boardRef.get().isEmpty());
            assertNotNull(problemsRef.get(), "Null problems broadcast should normalize to empty list");
            assertTrue(problemsRef.get().isEmpty());
        } finally {
            UnicastRemoteObject.unexportObject(cb, true);
        }
    }

    @Test
    @DisplayName("Stage 2 - Step 9: fetchContestStateAsync returns contest state and disconnects on RemoteException")
    void testFetchContestStateAsync_SuccessAndDisconnectOnRemoteException() throws Exception {
        assertNull(controller.fetchContestStateAsync().get(5, TimeUnit.SECONDS),
                "fetchContestStateAsync should return null when not connected");

        CountDownLatch disconnectLatch = new CountDownLatch(1);
        AtomicReference<String> disconnectMsg = new AtomicReference<>();
        controller.setUiListener(new ClientUiListener() {
            @Override public void onTestProgress(JudgeResultDTO result) {}
            @Override public void onFinalVerdict(SubmissionDTO submission) {}
            @Override public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {}
            @Override public void onBroadcastMessage(String message) {}
            @Override public void onConnectionStateChanged(boolean connected, String message) {
                if (!connected) {
                    disconnectMsg.set(message);
                    disconnectLatch.countDown();
                }
            }
        });

        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);

        ContestStateDTO state = controller.fetchContestStateAsync().get(5, TimeUnit.SECONDS);
        assertNotNull(state, "fetchContestStateAsync should return valid ContestStateDTO");
        assertEquals("PulseOJ Mock Contest", state.getContestTitle());
        assertEquals("RUNNING", state.getStatus());
        assertFalse(state.isSubmissionsLocked());
        assertTrue(state.isSubmissionAllowedAt(state.getServerTimeMs()));

        mockMaster.contestStateError = new RemoteException("Simulated Master failure");
        ContestStateDTO failedState = controller.fetchContestStateAsync().get(5, TimeUnit.SECONDS);
        assertNull(failedState, "fetchContestStateAsync should return null on RemoteException");
        assertFalse(controller.isConnected(), "RemoteException must mark controller disconnected");
        assertTrue(disconnectLatch.await(3, TimeUnit.SECONDS), "UI listener must receive disconnect notification");
        assertNotNull(disconnectMsg.get());
    }

    @Test
    @DisplayName("Stage 2 - Step 10: Reverse RMI callbacks deliver onProblemsUpdated and onContestStateUpdated")
    void testBiDirectionalRmiCallback_ProblemsAndContestStateUpdates() throws Exception {
        CountDownLatch problemsLatch = new CountDownLatch(1);
        CountDownLatch stateLatch = new CountDownLatch(1);
        AtomicReference<List<ProblemDTO>> capturedProblems = new AtomicReference<>();
        AtomicReference<ContestStateDTO> capturedState = new AtomicReference<>();

        controller.setUiListener(new ClientUiListener() {
            @Override public void onTestProgress(JudgeResultDTO result) {}
            @Override public void onFinalVerdict(SubmissionDTO submission) {}
            @Override public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {}
            @Override public void onProblemsUpdated(List<ProblemDTO> problems) {
                capturedProblems.set(problems);
                problemsLatch.countDown();
            }
            @Override public void onContestStateUpdated(ContestStateDTO contestState) {
                capturedState.set(contestState);
                stateLatch.countDown();
            }
            @Override public void onBroadcastMessage(String message) {}
            @Override public void onConnectionStateChanged(boolean connected, String message) {}
        });

        controller.connectToMaster("127.0.0.1", mockPort).get(5, TimeUnit.SECONDS);
        assertTrue(controller.loginAsync("student01", "pass").get(5, TimeUnit.SECONDS).isSuccess());

        IClientCallbackService registeredStub = mockMaster.registeredCallbacks.get(1);
        assertNotNull(registeredStub);

        long now = System.currentTimeMillis();
        ProblemDTO scheduledProb = new ProblemDTO(202, "FAST_ADD", "Fast Add", "Add two numbers",
                1000, 256, now - 60_000L, now + 600_000L);
        registeredStub.onProblemsUpdated(List.of(scheduledProb));

        ContestStateDTO updatedState = new ContestStateDTO(
                "Updated Contest", now, now - 60_000L, now + 600_000L, true, "LOCKED", 600_000L);
        registeredStub.onContestStateUpdated(updatedState);

        assertTrue(problemsLatch.await(3, TimeUnit.SECONDS), "Client must receive onProblemsUpdated callback");
        assertEquals(1, capturedProblems.get().size());
        assertEquals("FAST_ADD", capturedProblems.get().get(0).getCode());
        assertEquals(now + 600_000L, capturedProblems.get().get(0).getAvailableUntil());

        assertTrue(stateLatch.await(3, TimeUnit.SECONDS), "Client must receive onContestStateUpdated callback");
        assertEquals("Updated Contest", capturedState.get().getContestTitle());
        assertTrue(capturedState.get().isSubmissionsLocked());
        assertEquals("LOCKED", capturedState.get().getStatus());
    }

    // =========================================================================
    // Mock In-Memory Master RMI Service Implementation
    // =========================================================================
    public static class MockMasterService extends UnicastRemoteObject implements IMasterSubmissionService {
        public final Map<Integer, IClientCallbackService> registeredCallbacks = new ConcurrentHashMap<>();
        public final AtomicInteger registerCount = new AtomicInteger();
        public final AtomicInteger unregisterCount = new AtomicInteger();
        public final AtomicBoolean lastUnregisterRemovedMatchingStub = new AtomicBoolean(false);
        public final AtomicBoolean callbackWasReachableDuringUnregister = new AtomicBoolean(false);

        public IClientCallbackService lastCallbackStub;
        public SubmissionDTO lastSubmission;
        public volatile ContestStateDTO contestState = new ContestStateDTO(
                "PulseOJ Mock Contest",
                System.currentTimeMillis(),
                null,
                null,
                false,
                "RUNNING",
                3600_000L
        );
        public volatile RemoteException contestStateError;

        public MockMasterService() throws RemoteException {
            super();
        }

        @Override
        public LoginResponseDTO login(LoginRequestDTO request) throws RemoteException {
            if ("student01".equals(request.getUsername())) {
                ContestantDTO contestant = new ContestantDTO(1, "student01", "Nguyen Van A", false, Instant.now());
                return LoginResponseDTO.ok("Welcome", contestant);
            }
            return LoginResponseDTO.fail("Invalid credentials");
        }

        @Override
        public void registerCallback(int contestantId, IClientCallbackService callback) throws RemoteException {
            if (callback == null) {
                return;
            }
            if (contestantId <= 0) {
                throw new RemoteException("Invalid contestantId: " + contestantId);
            }
            registeredCallbacks.put(contestantId, callback);
            this.lastCallbackStub = callback;
            registerCount.incrementAndGet();
        }

        @Override
        public void unregisterCallback(int contestantId, IClientCallbackService callback) throws RemoteException {
            unregisterCount.incrementAndGet();
            if (callback != null) {
                try {
                    // Verify stub is still exported when unregisterCallback is invoked
                    callback.onSystemBroadcast("");
                    callbackWasReachableDuringUnregister.set(true);
                } catch (RemoteException e) {
                    callbackWasReachableDuringUnregister.set(false);
                }
            }
            boolean removed = callback != null && registeredCallbacks.remove(contestantId, callback);
            lastUnregisterRemovedMatchingStub.set(removed);
        }

        @Override
        public List<ProblemDTO> getAllProblems() throws RemoteException {
            return List.of(new ProblemDTO(101, "TWO_SUM", "Two Sum", "Find sum", 1000, 256));
        }

        @Override
        public ProblemDTO getProblemById(int problemId) throws RemoteException {
            return new ProblemDTO(101, "TWO_SUM", "Two Sum", "Find sum", 1000, 256);
        }

        @Override
        public SubmissionDTO submitSolution(SubmissionDTO submission, IClientCallbackService callback) throws RemoteException {
            this.lastSubmission = submission;
            this.lastCallbackStub = callback;
            submission.setId(999);
            submission.setVerdict(Verdict.PENDING);
            return submission;
        }

        @Override
        public SubmissionDTO getSubmissionStatus(int submissionId) throws RemoteException {
            return lastSubmission;
        }

        @Override
        public List<SubmissionDTO> getSubmissionsByContestant(int contestantId) throws RemoteException {
            return (lastSubmission != null) ? List.of(lastSubmission) : List.of();
        }

        @Override
        public List<ScoreboardRowDTO> getScoreboard() throws RemoteException {
            return List.of();
        }

        @Override
        public ContestStateDTO getContestState() throws RemoteException {
            if (contestStateError != null) {
                throw contestStateError;
            }
            return contestState;
        }

        @Override
        public boolean ping() throws RemoteException {
            return true;
        }
    }
}

