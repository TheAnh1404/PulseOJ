package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.client.IcpcScoreboardCalculator;
import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.LoginRequestDTO;
import com.vku.pulseoj.common.dto.LoginResponseDTO;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.rmi.IClientCallbackService;
import com.vku.pulseoj.common.rmi.IMasterSubmissionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * [TV1] Implementation of IMasterSubmissionService.
 * RMI Entry point for Contestant Clients.
 */
public class MasterSubmissionServiceImpl extends UnicastRemoteObject implements IMasterSubmissionService {

    private static final Logger logger = LoggerFactory.getLogger(MasterSubmissionServiceImpl.class);

    private final ContestantAccountDAO contestantDAO;
    private final ProblemDAO problemDAO;
    private final SubmissionDAO submissionDAO;
    private final SubmissionDispatcher dispatcher;
    private final Object contestStateLock = new Object();
    private volatile String contestTitle = "Kỳ Thi Lập Trình PulseOJ";
    private volatile long contestStartTime = System.currentTimeMillis();
    private volatile boolean explicitContestStartTime = false;
    private volatile Long scheduledStartTime = null;
    private volatile Long contestEndTime = null;
    private volatile boolean submissionsLocked = false;

    // Map submissionId -> Client callback stub
    private final Map<Integer, IClientCallbackService> submissionCallbacks = new ConcurrentHashMap<>();
    // Map submissionId -> contestantId (retained until final verdict/abort so reconnect fallback works)
    private final Map<Integer, Integer> submissionContestants = new ConcurrentHashMap<>();
    // Map contestantId -> Client callback stub
    private final Map<Integer, IClientCallbackService> clientCallbacks = new ConcurrentHashMap<>();
    private volatile ClusterMonitorListener monitorListener;

    public MasterSubmissionServiceImpl(ContestantAccountDAO contestantDAO,
                                      ProblemDAO problemDAO,
                                      SubmissionDAO submissionDAO,
                                      SubmissionDispatcher dispatcher) throws RemoteException {
        super();
        this.contestantDAO = contestantDAO;
        this.problemDAO = problemDAO;
        this.submissionDAO = submissionDAO;
        this.dispatcher = dispatcher;
    }

    public long getContestStartTime() {
        return contestStartTime;
    }

    public void setContestStartTime(long contestStartTime) {
        if (contestStartTime <= 0) {
            throw new IllegalArgumentException("contestStartTime must be positive");
        }
        synchronized (contestStateLock) {
            this.contestStartTime = contestStartTime;
            this.explicitContestStartTime = true;
        }
    }

    public ContestStateDTO setContestWindow(String title, Long startTimeMs, Long endTimeMs, boolean locked) {
        long now = System.currentTimeMillis();
        synchronized (contestStateLock) {
            if (title != null && !title.isBlank()) {
                this.contestTitle = title.trim();
            }
            this.scheduledStartTime = startTimeMs;
            if (startTimeMs != null) {
                this.contestStartTime = startTimeMs;
                this.explicitContestStartTime = true;
            } else if (this.contestStartTime > now) {
                this.contestStartTime = now;
                this.explicitContestStartTime = false;
            }
            this.contestEndTime = endTimeMs;
            this.submissionsLocked = locked;
            return buildContestStateSnapshot(now);
        }
    }

    public ContestStateDTO startContestForMinutes(int durationMinutes, String title) {
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("durationMinutes must be positive");
        }
        long now = System.currentTimeMillis();
        synchronized (contestStateLock) {
            if (title != null && !title.isBlank()) {
                this.contestTitle = title.trim();
            }
            this.contestStartTime = now;
            this.explicitContestStartTime = true;
            this.scheduledStartTime = now;
            this.contestEndTime = now + durationMinutes * 60_000L;
            this.submissionsLocked = false;
            return buildContestStateSnapshot(now);
        }
    }

    public ContestStateDTO extendContestMinutes(int extraMinutes) {
        if (extraMinutes <= 0) {
            throw new IllegalArgumentException("extraMinutes must be positive");
        }
        long now = System.currentTimeMillis();
        synchronized (contestStateLock) {
            if (this.contestEndTime != null) {
                this.contestEndTime = Math.max(this.contestEndTime, now) + extraMinutes * 60_000L;
            } else if (this.scheduledStartTime == null || now >= this.scheduledStartTime) {
                this.contestEndTime = now + extraMinutes * 60_000L;
            }
            this.submissionsLocked = false;
            return buildContestStateSnapshot(now);
        }
    }

    public ContestStateDTO endContestNow() {
        long now = System.currentTimeMillis();
        synchronized (contestStateLock) {
            if (this.scheduledStartTime != null && this.scheduledStartTime > now) {
                this.scheduledStartTime = now;
            }
            this.contestEndTime = now;
            this.submissionsLocked = true;
            return buildContestStateSnapshot(now);
        }
    }

    @Override
    public ContestStateDTO getContestState() throws RemoteException {
        return buildContestStateSnapshot(System.currentTimeMillis());
    }

    private ContestStateDTO buildContestStateSnapshot(long now) {
        synchronized (contestStateLock) {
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
            Long dtoStartTime = scheduledStartTime != null ? scheduledStartTime : contestStartTime;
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

    public void setMonitorListener(ClusterMonitorListener listener) {
        this.monitorListener = listener;
    }

    private void logPacket(String protocol, String source, String destination,
                           int sizeBytes, String summary, String payloadSnippet) {
        ClusterMonitorListener listener = this.monitorListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onPacketLogged(new NetworkPacketLogDTO(
                    protocol, source, destination, sizeBytes, summary, payloadSnippet
            ));
        } catch (Exception e) {
            logger.debug("Failed to log RMI packet event: {}", e.getMessage());
        }
    }

    @Override
    public LoginResponseDTO login(LoginRequestDTO request) throws RemoteException {
        String username = request != null ? request.getUsername() : null;
        String clientHost = (request != null && request.getClientHost() != null && !request.getClientHost().isBlank())
                ? request.getClientHost() : "ContestantClient";
        logPacket(
                "RMI-CALL",
                clientHost,
                "Master:RMI/" + SERVICE_NAME,
                (username != null ? username.length() : 0) + 64,
                "login(" + username + ")",
                "username=" + username
        );
        logger.info("Login request received for user [{}] from {}", username, clientHost);
        ContestantDTO contestant = request != null
                ? contestantDAO.authenticate(request.getUsername(), request.getPassword())
                : null;
        if (contestant != null) {
            logger.info("Contestant [{}] authenticated successfully.", contestant.getUsername());
            return LoginResponseDTO.ok("Welcome " + contestant.getFullName() + "!", contestant);
        } else {
            logger.warn("Authentication failed for user [{}]", username);
            return LoginResponseDTO.fail("Invalid credentials or account locked.");
        }
    }

    @Override
    public void registerCallback(int contestantId, IClientCallbackService callback) throws RemoteException {
        logPacket(
                "RMI-CALL",
                "Client#" + contestantId,
                "Master:RMI/" + SERVICE_NAME,
                96,
                "registerCallback(#" + contestantId + ")",
                "contestantId=" + contestantId + ", callbackPresent=" + (callback != null)
        );
        if (callback == null) {
            logger.debug("Ignoring registerCallback with null stub for contestant #{}", contestantId);
            return;
        }
        if (contestantId <= 0) {
            throw new RemoteException("Invalid contestant ID: " + contestantId);
        }
        ContestantDTO contestant = contestantDAO.getById(contestantId);
        if (contestant == null || contestant.isLocked()) {
            throw new RemoteException("Tài khoản thí sinh đã bị khóa hoặc không tồn tại.");
        }
        clientCallbacks.put(contestantId, callback);
        logger.info("Registered reverse RMI callback for contestant #{} ({}).", contestantId, contestant.getUsername());
    }

    @Override
    public void unregisterCallback(int contestantId, IClientCallbackService callback) throws RemoteException {
        logPacket(
                "RMI-CALL",
                "Client#" + contestantId,
                "Master:RMI/" + SERVICE_NAME,
                64,
                "unregisterCallback(#" + contestantId + ")",
                "contestantId=" + contestantId
        );
        if (contestantId <= 0 || callback == null) {
            return;
        }
        boolean removed = clientCallbacks.remove(contestantId, callback);
        if (removed) {
            logger.info("Unregistered reverse RMI callback for contestant #{}.", contestantId);
        } else {
            logger.debug("Ignored stale unregisterCallback for contestant #{} (newer callback active).", contestantId);
        }
    }

    @Override
    public List<ProblemDTO> getAllProblems() throws RemoteException {
        long now = System.currentTimeMillis();
        ContestStateDTO state = buildContestStateSnapshot(now);
        if ("NOT_STARTED".equals(state.getStatus())) {
            return List.of();
        }
        return problemDAO.getVisibleProblems(now);
    }

    @Override
    public ProblemDTO getProblemById(int problemId) throws RemoteException {
        long now = System.currentTimeMillis();
        ContestStateDTO state = buildContestStateSnapshot(now);
        if ("NOT_STARTED".equals(state.getStatus())) {
            return null;
        }
        ProblemDTO problem = problemDAO.getProblemById(problemId, false);
        if (problem == null) {
            return null;
        }
        if (problem.getAvailableFrom() != null && now < problem.getAvailableFrom()) {
            return null;
        }
        return problem;
    }

    @Override
    public SubmissionDTO submitSolution(SubmissionDTO submission, IClientCallbackService callback) throws RemoteException {
        String source = (submission != null && submission.getContestantUsername() != null)
                ? submission.getContestantUsername()
                : "Contestant#" + (submission != null ? submission.getContestantId() : "null");
        int payloadSize = (submission != null && submission.getSourceCode() != null)
                ? submission.getSourceCode().length() + 128
                : 128;
        logPacket(
                "RMI-CALL",
                source,
                "Master:RMI/" + SERVICE_NAME,
                payloadSize,
                "submitSolution(" + (submission != null ? submission.getProblemCode() : "null") + ")",
                "contestantId=" + (submission != null ? submission.getContestantId() : null)
                        + ", problemId=" + (submission != null ? submission.getProblemId() : null)
                        + ", lang=" + (submission != null ? submission.getLanguage() : null)
        );

        if (submission == null || submission.getContestantId() == null) {
            throw new RemoteException("Submission payload and contestantId must not be null.");
        }

        ContestantDTO contestant = contestantDAO.getById(submission.getContestantId());
        if (contestant == null || contestant.isLocked()) {
            throw new RemoteException("Tài khoản thí sinh đã bị khóa hoặc không tồn tại.");
        }
        if (submission.getContestantUsername() == null || submission.getContestantUsername().isBlank()) {
            submission.setContestantUsername(contestant.getUsername());
        }

        long now = System.currentTimeMillis();
        ContestStateDTO contestState = buildContestStateSnapshot(now);
        if (!contestState.isSubmissionAllowedAt(now)) {
            if ("NOT_STARTED".equals(contestState.getStatus())) {
                throw new RemoteException("Chưa đến giờ mở đề kỳ thi. Vui lòng chờ đến thời gian bắt đầu.");
            }
            if (contestState.isSubmissionsLocked()) {
                throw new RemoteException("Hệ thống đã khóa nộp bài. Đã hết thời gian nộp bài.");
            }
            throw new RemoteException("Đã hết thời gian nộp bài của kỳ thi.");
        }

        if (submission.getProblemId() == null) {
            throw new RemoteException("Đề bài không hợp lệ.");
        }
        ProblemDTO problem = problemDAO.getProblemById(submission.getProblemId(), false);
        if (problem == null) {
            throw new RemoteException("Không tìm thấy đề bài (id=" + submission.getProblemId() + ").");
        }
        if (!problem.isAvailableAt(now)) {
            if ("UPCOMING".equals(problem.getScheduleStatus(now))) {
                throw new RemoteException("Chưa đến giờ mở đề [" + problem.getCode() + "].");
            }
            throw new RemoteException("Đã hết thời gian nộp bài cho đề [" + problem.getCode() + "].");
        }

        try {
            SubmissionDTO saved = submissionDAO.saveSubmission(submission);
            if (saved.getContestantId() != null) {
                submissionContestants.put(saved.getId(), saved.getContestantId());
            }
            if (callback != null) {
                submissionCallbacks.put(saved.getId(), callback);
                if (saved.getContestantId() != null) {
                    clientCallbacks.put(saved.getContestantId(), callback);
                }
            }
            dispatcher.enqueueSubmission(saved);
            return saved;
        } catch (RemoteException re) {
            throw re;
        } catch (Exception e) {
            logger.error("Failed to process submission: {}", e.getMessage(), e);
            throw new RemoteException("Submission failed: " + e.getMessage());
        }
    }

    @Override
    public SubmissionDTO getSubmissionStatus(int submissionId) throws RemoteException {
        return submissionDAO.getById(submissionId);
    }

    @Override
    public List<SubmissionDTO> getSubmissionsByContestant(int contestantId) throws RemoteException {
        return submissionDAO.getByContestant(contestantId);
    }

    @Override
    public List<ScoreboardRowDTO> getScoreboard() throws RemoteException {
        List<ContestantDTO> contestants = contestantDAO.getAllContestants();
        List<SubmissionDTO> submissions = submissionDAO.getAllSubmissions();
        long effectiveStartTime = contestStartTime;
        if (!explicitContestStartTime) {
            for (SubmissionDTO sub : submissions) {
                if (sub != null && sub.getSubmittedAt() > 0 && sub.getSubmittedAt() < effectiveStartTime) {
                    effectiveStartTime = sub.getSubmittedAt();
                }
            }
        }
        return IcpcScoreboardCalculator.calculate(contestants, submissions, effectiveStartTime);
    }

    @Override
    public boolean ping() throws RemoteException {
        return true;
    }

    public IClientCallbackService getCallbackForSubmission(int submissionId) {
        return submissionCallbacks.get(submissionId);
    }

    public void updateSubmissionCallback(int submissionId, IClientCallbackService callback) {
        if (callback != null) {
            submissionCallbacks.put(submissionId, callback);
        }
    }

    public Integer getContestantIdForSubmission(int submissionId) {
        return submissionContestants.get(submissionId);
    }

    public IClientCallbackService getClientCallback(int contestantId) {
        return clientCallbacks.get(contestantId);
    }

    public Map<Integer, IClientCallbackService> getAllClientCallbacks() {
        return clientCallbacks;
    }

    public void removeSubmissionCallback(int submissionId) {
        submissionCallbacks.remove(submissionId);
        submissionContestants.remove(submissionId);
    }

    public boolean removeSubmissionCallback(int submissionId, IClientCallbackService expectedCallback) {
        if (expectedCallback == null) {
            return false;
        }
        return submissionCallbacks.remove(submissionId, expectedCallback);
    }

    public void removeClientCallback(int contestantId) {
        clientCallbacks.remove(contestantId);
    }

    public boolean removeClientCallback(int contestantId, IClientCallbackService expectedCallback) {
        if (expectedCallback == null) {
            return false;
        }
        return clientCallbacks.remove(contestantId, expectedCallback);
    }

    /**
     * Broadcasts a system announcement to all connected contestant callbacks,
     * cleaning up unreachable client stubs on RemoteException.
     */
    public int broadcastSystemAnnouncement(String message) {
        if (message == null || message.isBlank()) {
            return 0;
        }
        int notifiedCount = 0;
        for (Map.Entry<Integer, IClientCallbackService> entry : clientCallbacks.entrySet()) {
            Integer contestantId = entry.getKey();
            IClientCallbackService callback = entry.getValue();
            try {
                callback.onSystemBroadcast(message);
                notifiedCount++;
                String snippet = message.length() > 120 ? message.substring(0, 120) + "..." : message;
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client#" + contestantId,
                        message.getBytes(StandardCharsets.UTF_8).length,
                        "onSystemBroadcast",
                        snippet
                );
            } catch (RemoteException re) {
                logger.info("Client stub for contestant #{} is unreachable during announcement broadcast. Removing dead callback: {}",
                        contestantId, re.getMessage());
                clientCallbacks.remove(contestantId, callback);
            } catch (Exception e) {
                logger.warn("Error broadcasting system announcement to contestant #{}: {}",
                        contestantId, e.getMessage());
            }
        }
        logger.info("Broadcasted system announcement to {} connected client(s).", notifiedCount);
        return notifiedCount;
    }

    /**
     * Broadcasts the latest contest window state and visible problem list to all
     * connected contestant callbacks, removing unreachable dead stubs.
     */
    public int broadcastProblemsAndContestState() {
        long now = System.currentTimeMillis();
        ContestStateDTO state = buildContestStateSnapshot(now);
        List<ProblemDTO> problems = "NOT_STARTED".equals(state.getStatus())
                ? List.of()
                : problemDAO.getVisibleProblems(now);

        int notifiedCount = 0;
        for (Map.Entry<Integer, IClientCallbackService> entry : clientCallbacks.entrySet()) {
            Integer contestantId = entry.getKey();
            IClientCallbackService callback = entry.getValue();
            try {
                callback.onContestStateUpdated(state);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client#" + contestantId,
                        128,
                        "onContestStateUpdated(" + state.getStatus() + ")",
                        "status=" + state.getStatus()
                                + ", locked=" + state.isSubmissionsLocked()
                                + ", remainingMs=" + state.getRemainingMs()
                );

                callback.onProblemsUpdated(problems);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client#" + contestantId,
                        (problems != null ? problems.size() * 128 : 0) + 64,
                        "onProblemsUpdated(" + (problems != null ? problems.size() : 0) + ")",
                        "problems=" + (problems != null ? problems.size() : 0)
                );

                notifiedCount++;
            } catch (RemoteException re) {
                logger.info("Client stub for contestant #{} is unreachable during contest/problem broadcast. Removing dead callback: {}",
                        contestantId, re.getMessage());
                clientCallbacks.remove(contestantId, callback);
            } catch (Exception e) {
                logger.warn("Error broadcasting contest state/problems to contestant #{}: {}",
                        contestantId, e.getMessage());
            }
        }
        logger.info("Broadcasted contest state ({}) and {} visible problem(s) to {} connected client(s).",
                state.getStatus(), problems.size(), notifiedCount);
        return notifiedCount;
    }
}
