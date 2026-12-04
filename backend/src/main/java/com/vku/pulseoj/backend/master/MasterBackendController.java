package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.backend.discovery.UdpDiscoveryServer;
import com.vku.pulseoj.backend.discovery.UdpHeartbeatWatchdog;
import com.vku.pulseoj.backend.worker.CodeSandboxExecutor;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import com.vku.pulseoj.common.rmi.IMasterSubmissionService;
import com.vku.pulseoj.common.util.NetworkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * [TV1] Master Server Backend Controller.
 * Manages database pools, RMI Registry, Submission Dispatcher, and UDP services.
 * Pure backend class - ZERO javax.swing dependencies.
 */
public class MasterBackendController {

    private static final Logger logger = LoggerFactory.getLogger(MasterBackendController.class);

    private final ContestantAccountDAO contestantDAO;
    private final ProblemDAO problemDAO;
    private final SubmissionDAO submissionDAO;
    private final SubmissionDispatcher dispatcher;

    private volatile MasterSubmissionServiceImpl masterSubmissionService;
    private volatile MasterClusterServiceImpl masterClusterService;
    private volatile UdpDiscoveryServer discoveryServer;
    private volatile UdpHeartbeatWatchdog heartbeatWatchdog;
    private volatile MasterUiListener uiListener;
    private final AtomicReference<CodeSandboxExecutor> activeDryRunExecutor = new AtomicReference<>();

    private final Object contestConfigLock = new Object();
    private volatile String contestTitle = "Kỳ Thi Lập Trình PulseOJ";
    private volatile long contestStartTimeFallback = System.currentTimeMillis();
    private volatile Long scheduledStartTime = null;
    private volatile Long contestEndTime = null;
    private volatile boolean submissionsLocked = false;
    private volatile boolean contestWindowConfigured = false;

    private Registry rmiRegistry;
    private volatile String serverIp;
    private volatile int rmiPort = 1099;
    private volatile boolean isRunning = false;

    public MasterBackendController() {
        // Initialize Neon PostgreSQL Connection Pool
        NeonDataSourceConfig.init();

        this.contestantDAO = new ContestantAccountDAO();
        this.problemDAO = new ProblemDAO();
        this.submissionDAO = new SubmissionDAO();
        this.dispatcher = new SubmissionDispatcher(problemDAO, submissionDAO);
    }

    public synchronized void startServer(int port, MasterUiListener uiListener, ClusterMonitorListener monitorListener) throws Exception {
        if (isRunning) return;

        this.rmiPort = port;
        this.serverIp = NetworkUtils.configureRmiHostname();
        this.uiListener = uiListener;

        try {
            // 1. Start Dispatcher
            dispatcher.setUiListener(uiListener);
            dispatcher.setMonitorListener(monitorListener);
            dispatcher.start();

            // 2. Export RMI Services
            masterSubmissionService = new MasterSubmissionServiceImpl(contestantDAO, problemDAO, submissionDAO, dispatcher);
            masterSubmissionService.setMonitorListener(monitorListener);
            synchronized (contestConfigLock) {
                if (contestWindowConfigured) {
                    masterSubmissionService.setContestWindow(
                            contestTitle, scheduledStartTime, contestEndTime, submissionsLocked);
                }
            }
            masterClusterService = new MasterClusterServiceImpl(dispatcher, submissionDAO, masterSubmissionService);
            masterClusterService.setUiListener(uiListener);
            masterClusterService.setMonitorListener(monitorListener);

            try {
                rmiRegistry = LocateRegistry.createRegistry(rmiPort);
                logger.info("Created in-process RMI registry on port {}", rmiPort);
            } catch (Exception e) {
                rmiRegistry = LocateRegistry.getRegistry(rmiPort);
                logger.info("Using existing RMI registry on port {}", rmiPort);
            }

            rmiRegistry.rebind(IMasterSubmissionService.SERVICE_NAME, masterSubmissionService);
            rmiRegistry.rebind(IMasterClusterService.SERVICE_NAME, masterClusterService);
            logger.info("Bound RMI Services: {} and {}", IMasterSubmissionService.SERVICE_NAME, IMasterClusterService.SERVICE_NAME);

            // 3. Start UDP Discovery Server (8888)
            discoveryServer = new UdpDiscoveryServer(serverIp, rmiPort);
            discoveryServer.setMonitorListener(monitorListener);
            discoveryServer.start();

            // 4. Start UDP Heartbeat Watchdog (8889)
            heartbeatWatchdog = new UdpHeartbeatWatchdog(dispatcher);
            heartbeatWatchdog.setMonitorListener(monitorListener);
            heartbeatWatchdog.start();

            isRunning = true;
            if (uiListener != null) {
                uiListener.onServerLog("Master Server running on IP: " + serverIp + " (RMI: " + rmiPort + ")");
                uiListener.onContestStateChanged(getContestState());
            }
        } catch (Exception e) {
            logger.error("Master Server startup failed; rolling back partially started components: {}", e.getMessage(), e);
            cleanupStartedComponents();
            throw e;
        }
    }

    private void cleanupStartedComponents() {
        if (discoveryServer != null) {
            discoveryServer.stop();
            discoveryServer = null;
        }
        if (heartbeatWatchdog != null) {
            heartbeatWatchdog.stop();
            heartbeatWatchdog = null;
        }
        if (dispatcher != null) {
            dispatcher.stop();
        }
        try {
            if (rmiRegistry != null) {
                rmiRegistry.unbind(IMasterSubmissionService.SERVICE_NAME);
                rmiRegistry.unbind(IMasterClusterService.SERVICE_NAME);
            }
        } catch (Exception e) {
            logger.debug("Error unbinding RMI services during cleanup: {}", e.getMessage());
        }
        if (masterSubmissionService != null) {
            try {
                UnicastRemoteObject.unexportObject(masterSubmissionService, true);
            } catch (Exception e) {
                logger.debug("Error unexporting masterSubmissionService: {}", e.getMessage());
            }
            masterSubmissionService = null;
        }
        if (masterClusterService != null) {
            try {
                UnicastRemoteObject.unexportObject(masterClusterService, true);
            } catch (Exception e) {
                logger.debug("Error unexporting masterClusterService: {}", e.getMessage());
            }
            masterClusterService = null;
        }
        this.uiListener = null;
    }

    public synchronized void stopServer() {
        if (!isRunning) return;

        cleanupStartedComponents();
        NeonDataSourceConfig.close();
        isRunning = false;
        logger.info("Master Server stopped.");
    }

    // =========================================================================
    // Delegated Data Access Methods for UI (TV1)
    // =========================================================================

    public boolean isMockDbMode() {
        return NeonDataSourceConfig.isMockMode();
    }

    public boolean testDbConnection() {
        return NeonDataSourceConfig.testConnection();
    }

    public List<ContestantDTO> getAllContestants() {
        return contestantDAO.getAllContestants();
    }

    public ContestantDTO createContestant(String username, String password, String fullName) throws Exception {
        return contestantDAO.createContestant(username, password, fullName);
    }

    public boolean resetContestantPassword(int contestantId, String newRawPassword) {
        return contestantDAO.resetPassword(contestantId, newRawPassword);
    }

    public List<ContestantAccountDAO.BatchCreatedContestant> createContestantsBatch(List<String[]> usernameAndFullNames) throws Exception {
        return contestantDAO.createContestantsBatch(usernameAndFullNames);
    }

    public boolean setContestantLock(int contestantId, boolean locked) {
        return contestantDAO.setLockStatus(contestantId, locked);
    }

    public List<ProblemDTO> getAllProblems() {
        return problemDAO.getAllProblems();
    }

    public ProblemDTO getProblemById(int problemId, boolean includeHidden) {
        return problemDAO.getProblemById(problemId, includeHidden);
    }

    public ProblemDTO saveProblem(ProblemDTO problem) throws Exception {
        ProblemDTO saved = problemDAO.saveProblem(problem);
        broadcastProblemsAndContestState();
        return saved;
    }

    public ProblemDTO updateProblem(ProblemDTO problem) throws Exception {
        ProblemDTO updated = problemDAO.updateProblem(problem);
        broadcastProblemsAndContestState();
        return updated;
    }

    public boolean deleteProblem(int problemId) throws Exception {
        boolean deleted = problemDAO.deleteProblem(problemId);
        if (deleted) {
            broadcastProblemsAndContestState();
        }
        return deleted;
    }

    public TestCaseDTO addTestCase(TestCaseDTO testCase) throws Exception {
        TestCaseDTO added = problemDAO.addTestCase(testCase);
        broadcastProblemsAndContestState();
        return added;
    }

    public List<TestCaseDTO> addTestCasesBatch(int problemId, List<TestCaseDTO> testCases) throws Exception {
        List<TestCaseDTO> added = problemDAO.addTestCasesBatch(problemId, testCases);
        if (!added.isEmpty()) {
            broadcastProblemsAndContestState();
        }
        return added;
    }

    public Long getNextProblemScheduleBoundaryMs(long nowMs) {
        return problemDAO.getNextScheduleBoundaryMs(nowMs);
    }

    public TestCaseDTO updateTestCase(TestCaseDTO testCase) throws Exception {
        TestCaseDTO updated = problemDAO.updateTestCase(testCase);
        broadcastProblemsAndContestState();
        return updated;
    }

    public boolean deleteTestCase(int testCaseId) throws Exception {
        boolean deleted = problemDAO.deleteTestCase(testCaseId);
        if (deleted) {
            broadcastProblemsAndContestState();
        }
        return deleted;
    }

    public ContestStateDTO getContestState() {
        MasterSubmissionServiceImpl service = this.masterSubmissionService;
        if (service != null) {
            try {
                return service.getContestState();
            } catch (Exception e) {
                logger.error("Failed to fetch contest state: {}", e.getMessage());
            }
        }
        return buildFallbackContestState(System.currentTimeMillis());
    }

    public ContestStateDTO startContestForMinutes(int durationMinutes, String title) {
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("durationMinutes must be positive");
        }
        ContestStateDTO state;
        synchronized (contestConfigLock) {
            MasterSubmissionServiceImpl service = this.masterSubmissionService;
            if (service != null) {
                state = service.startContestForMinutes(durationMinutes, title);
                syncFallbackFromState(state, state.getContestStartTimeMs());
            } else {
                long now = System.currentTimeMillis();
                if (title != null && !title.isBlank()) {
                    this.contestTitle = title.trim();
                }
                this.contestStartTimeFallback = now;
                this.scheduledStartTime = now;
                this.contestEndTime = now + durationMinutes * 60_000L;
                this.submissionsLocked = false;
                this.contestWindowConfigured = true;
                state = buildFallbackContestState(now);
            }
        }
        notifyContestStateChanged(state);
        broadcastProblemsAndContestState();
        return state;
    }

    public ContestStateDTO setContestWindow(String title, Long startMs, Long endMs, boolean locked) {
        ContestStateDTO state;
        synchronized (contestConfigLock) {
            MasterSubmissionServiceImpl service = this.masterSubmissionService;
            if (service != null) {
                state = service.setContestWindow(title, startMs, endMs, locked);
                syncFallbackFromState(state, startMs);
            } else {
                long now = System.currentTimeMillis();
                if (title != null && !title.isBlank()) {
                    this.contestTitle = title.trim();
                }
                this.scheduledStartTime = startMs;
                if (startMs != null) {
                    this.contestStartTimeFallback = startMs;
                } else if (this.contestStartTimeFallback > now) {
                    this.contestStartTimeFallback = now;
                }
                this.contestEndTime = endMs;
                this.submissionsLocked = locked;
                this.contestWindowConfigured = true;
                state = buildFallbackContestState(now);
            }
        }
        notifyContestStateChanged(state);
        broadcastProblemsAndContestState();
        return state;
    }

    public ContestStateDTO extendContestMinutes(int extraMinutes) {
        if (extraMinutes <= 0) {
            throw new IllegalArgumentException("extraMinutes must be positive");
        }
        ContestStateDTO state;
        synchronized (contestConfigLock) {
            MasterSubmissionServiceImpl service = this.masterSubmissionService;
            if (service != null) {
                state = service.extendContestMinutes(extraMinutes);
                this.contestEndTime = state.getContestEndTimeMs();
                this.submissionsLocked = state.isSubmissionsLocked();
                this.contestWindowConfigured = true;
            } else {
                long now = System.currentTimeMillis();
                long base = (this.contestEndTime != null && this.contestEndTime > now)
                        ? this.contestEndTime
                        : now;
                this.contestEndTime = base + extraMinutes * 60_000L;
                this.submissionsLocked = false;
                this.contestWindowConfigured = true;
                state = buildFallbackContestState(now);
            }
        }
        notifyContestStateChanged(state);
        broadcastProblemsAndContestState();
        return state;
    }

    public ContestStateDTO endContestNow() {
        ContestStateDTO state;
        synchronized (contestConfigLock) {
            MasterSubmissionServiceImpl service = this.masterSubmissionService;
            if (service != null) {
                state = service.endContestNow();
                syncFallbackFromState(state, this.scheduledStartTime != null && this.scheduledStartTime > state.getServerTimeMs()
                        ? state.getServerTimeMs()
                        : this.scheduledStartTime);
            } else {
                long now = System.currentTimeMillis();
                if (this.scheduledStartTime != null && this.scheduledStartTime > now) {
                    this.scheduledStartTime = now;
                }
                this.contestEndTime = now;
                this.submissionsLocked = true;
                this.contestWindowConfigured = true;
                state = buildFallbackContestState(now);
            }
        }
        notifyContestStateChanged(state);
        broadcastProblemsAndContestState();
        return state;
    }

    public int broadcastProblemsAndContestState() {
        MasterSubmissionServiceImpl service = this.masterSubmissionService;
        if (service == null) {
            return 0;
        }
        return service.broadcastProblemsAndContestState();
    }

    private void syncFallbackFromState(ContestStateDTO state, Long configuredScheduledStart) {
        if (state == null) {
            return;
        }
        this.contestTitle = state.getContestTitle();
        if (state.getContestStartTimeMs() != null) {
            this.contestStartTimeFallback = state.getContestStartTimeMs();
        }
        this.scheduledStartTime = configuredScheduledStart;
        this.contestEndTime = state.getContestEndTimeMs();
        this.submissionsLocked = state.isSubmissionsLocked();
        this.contestWindowConfigured = true;
    }

    private ContestStateDTO buildFallbackContestState(long now) {
        synchronized (contestConfigLock) {
            String status;
            long remainingMs;
            if (scheduledStartTime != null && now < scheduledStartTime) {
                status = "NOT_STARTED";
                remainingMs = Math.max(0L, scheduledStartTime - now);
            } else if (submissionsLocked || (contestEndTime != null && now >= contestEndTime)) {
                status = "ENDED";
                remainingMs = 0L;
            } else {
                status = "RUNNING";
                remainingMs = contestEndTime != null ? Math.max(0L, contestEndTime - now) : -1L;
            }
            Long dtoStartTime = scheduledStartTime != null ? scheduledStartTime : contestStartTimeFallback;
            return new ContestStateDTO(
                    contestTitle,
                    now,
                    dtoStartTime,
                    contestEndTime,
                    submissionsLocked,
                    status,
                    remainingMs
            );
        }
    }

    private void notifyContestStateChanged(ContestStateDTO state) {
        MasterUiListener listener = this.uiListener;
        if (listener != null && state != null) {
            try {
                listener.onContestStateChanged(state);
            } catch (Exception e) {
                logger.debug("Error notifying MasterUiListener of contest state change: {}", e.getMessage());
            }
        }
    }

    public int broadcastSystemAnnouncement(String message) {
        if (masterSubmissionService == null) {
            return 0;
        }
        return masterSubmissionService.broadcastSystemAnnouncement(message);
    }

    public List<TestCaseDTO> getTestCases(int problemId, boolean includeHidden) {
        return problemDAO.getTestCasesForProblem(problemId, includeHidden);
    }

    public List<SubmissionDTO> getAllSubmissions() {
        return submissionDAO.getAllSubmissions();
    }

    public SubmissionDTO submitLocalSubmission(SubmissionDTO submission) throws Exception {
        SubmissionDTO saved = submissionDAO.saveSubmission(submission);
        dispatcher.enqueueSubmission(saved);
        return saved;
    }

    /**
     * Runs an author dry-run verification against the given test cases in an isolated sandbox
     * without persisting to SubmissionDAO or touching SubmissionDispatcher.
     */
    public SubmissionDTO verifyProblemWithSolution(ProblemDTO problem,
                                                   List<TestCaseDTO> testCases,
                                                   Language language,
                                                   String sourceCode,
                                                   Consumer<JudgeResultDTO> onTestProgress) {
        CodeSandboxExecutor executor = new CodeSandboxExecutor("Author-DryRun");
        CodeSandboxExecutor previous = activeDryRunExecutor.getAndSet(executor);
        if (previous != null) {
            previous.abort();
        }

        int problemId = (problem != null && problem.getId() != null) ? problem.getId() : 0;
        String problemCode = (problem != null && problem.getCode() != null) ? problem.getCode() : "DRY_RUN";
        SubmissionDTO dryRunSub = new SubmissionDTO(
                0,
                0,
                "author",
                problemId,
                problemCode,
                language,
                sourceCode
        );

        try {
            return executor.executeSubmission(dryRunSub, problem, testCases, onTestProgress);
        } finally {
            activeDryRunExecutor.compareAndSet(executor, null);
        }
    }

    /**
     * Aborts the active author dry-run verification process, if one is running.
     */
    public void abortAuthorVerification() {
        CodeSandboxExecutor active = activeDryRunExecutor.getAndSet(null);
        if (active != null) {
            active.abort();
        }
    }

    public SubmissionDTO getSubmissionById(int submissionId) {
        return submissionDAO.getById(submissionId);
    }

    public List<ScoreboardRowDTO> getScoreboard() {
        try {
            if (masterSubmissionService != null) {
                return masterSubmissionService.getScoreboard();
            }
        } catch (Exception e) {
            logger.error("Failed to get scoreboard: {}", e.getMessage());
        }
        return List.of();
    }

    public String getServerIp() {
        return serverIp;
    }

    public int getRmiPort() {
        return rmiPort;
    }

    public boolean isRunning() {
        return isRunning;
    }

    public SubmissionDispatcher getDispatcher() {
        return dispatcher;
    }

    public UdpHeartbeatWatchdog getHeartbeatWatchdog() {
        return heartbeatWatchdog;
    }
}
