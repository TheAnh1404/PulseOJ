package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.client.IcpcScoreboardCalculator;
import com.vku.pulseoj.backend.db.ContestantAccountDAO;
import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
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
    private final long contestStartTime = System.currentTimeMillis();

    // Map submissionId -> Client callback stub
    private final Map<Integer, IClientCallbackService> submissionCallbacks = new ConcurrentHashMap<>();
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
    public List<ProblemDTO> getAllProblems() throws RemoteException {
        return problemDAO.getAllProblems();
    }

    @Override
    public ProblemDTO getProblemById(int problemId) throws RemoteException {
        return problemDAO.getProblemById(problemId, false);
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

        if (submission != null && submission.getContestantId() != null) {
            ContestantDTO contestant = contestantDAO.getById(submission.getContestantId());
            if (contestant == null || contestant.isLocked()) {
                throw new RemoteException("Tài khoản thí sinh đã bị khóa hoặc không tồn tại.");
            }
        }

        try {
            SubmissionDTO saved = submissionDAO.saveSubmission(submission);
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
        return IcpcScoreboardCalculator.calculate(contestants, submissions, contestStartTime);
    }

    @Override
    public boolean ping() throws RemoteException {
        return true;
    }

    public IClientCallbackService getCallbackForSubmission(int submissionId) {
        return submissionCallbacks.get(submissionId);
    }

    public Map<Integer, IClientCallbackService> getAllClientCallbacks() {
        return clientCallbacks;
    }

    public void removeSubmissionCallback(int submissionId) {
        submissionCallbacks.remove(submissionId);
    }

    public void removeClientCallback(int contestantId) {
        clientCallbacks.remove(contestantId);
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
}
