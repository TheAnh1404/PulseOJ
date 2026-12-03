package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.NeonDataSourceConfig;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.backend.discovery.UdpDiscoveryServer;
import com.vku.pulseoj.backend.discovery.UdpHeartbeatWatchdog;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import com.vku.pulseoj.common.rmi.IMasterSubmissionService;
import com.vku.pulseoj.common.util.NetworkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;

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

        try {
            // 1. Start Dispatcher
            dispatcher.setUiListener(uiListener);
            dispatcher.setMonitorListener(monitorListener);
            dispatcher.start();

            // 2. Export RMI Services
            masterSubmissionService = new MasterSubmissionServiceImpl(contestantDAO, problemDAO, submissionDAO, dispatcher);
            masterSubmissionService.setMonitorListener(monitorListener);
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
        return problemDAO.saveProblem(problem);
    }

    public ProblemDTO updateProblem(ProblemDTO problem) throws Exception {
        return problemDAO.updateProblem(problem);
    }

    public boolean deleteProblem(int problemId) throws Exception {
        return problemDAO.deleteProblem(problemId);
    }

    public TestCaseDTO addTestCase(TestCaseDTO testCase) throws Exception {
        return problemDAO.addTestCase(testCase);
    }

    public TestCaseDTO updateTestCase(TestCaseDTO testCase) throws Exception {
        return problemDAO.updateTestCase(testCase);
    }

    public boolean deleteTestCase(int testCaseId) throws Exception {
        return problemDAO.deleteTestCase(testCaseId);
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
