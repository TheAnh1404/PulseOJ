package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.rmi.IClientCallbackService;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;

/**
 * [TV4 & TV1] Implementation of IMasterClusterService.
 * Coordinates judge worker registrations and streams test execution progress.
 */
public class MasterClusterServiceImpl extends UnicastRemoteObject implements IMasterClusterService {

    private static final Logger logger = LoggerFactory.getLogger(MasterClusterServiceImpl.class);

    private final SubmissionDispatcher dispatcher;
    private final SubmissionDAO submissionDAO;
    private final MasterSubmissionServiceImpl masterSubmissionService;
    private volatile MasterUiListener uiListener;
    private volatile ClusterMonitorListener monitorListener;

    public MasterClusterServiceImpl(SubmissionDispatcher dispatcher,
                                   SubmissionDAO submissionDAO,
                                   MasterSubmissionServiceImpl masterSubmissionService) throws RemoteException {
        super();
        this.dispatcher = dispatcher;
        this.submissionDAO = submissionDAO;
        this.masterSubmissionService = masterSubmissionService;
        this.dispatcher.setSubmissionAbortListener(this::handleAbortedSubmission);
    }

    private void handleAbortedSubmission(SubmissionDTO aborted) {
        if (aborted == null || aborted.getId() == null) {
            return;
        }
        deliverFinalVerdictWithFallback(aborted);
    }

    public void setUiListener(MasterUiListener listener) {
        this.uiListener = listener;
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
    public boolean registerWorker(String workerId, String workerHost, int workerRmiPort, IJudgeWorkerService workerStub) throws RemoteException {
        logPacket(
                "RMI-CALL",
                (workerHost != null ? workerHost : "Worker") + ":" + workerRmiPort,
                "Master:RMI/" + SERVICE_NAME,
                128,
                "registerWorker(" + workerId + ")",
                "workerId=" + workerId + ", host=" + workerHost + ":" + workerRmiPort
        );
        logger.info("Worker [{}] registered from {}:{}", workerId, workerHost, workerRmiPort);
        dispatcher.registerWorker(workerId, workerHost, workerRmiPort, workerStub);
        return true;
    }

    @Override
    public void unregisterWorker(String workerId) throws RemoteException {
        logPacket(
                "RMI-CALL",
                workerId != null ? workerId : "Worker",
                "Master:RMI/" + SERVICE_NAME,
                64,
                "unregisterWorker(" + workerId + ")",
                "workerId=" + workerId
        );
        logger.info("Worker [{}] unregistered gracefully.", workerId);
        dispatcher.unregisterWorker(workerId);
    }

    @Override
    public void reportTestProgress(JudgeResultDTO result) throws RemoteException {
        if (result == null || result.getSubmissionId() == null) {
            logger.warn("Ignoring malformed reportTestProgress with null payload or submissionId.");
            return;
        }

        int submissionId = result.getSubmissionId();
        String workerId = result.getWorkerId();

        logPacket(
                "RMI-CALL",
                workerId != null ? workerId : "Worker",
                "Master:RMI/" + SERVICE_NAME,
                192,
                "reportTestProgress(#" + submissionId + ")",
                "test " + result.getCurrentTestIndex() + "/" + result.getTotalTests() + " -> " + result.getVerdict()
        );

        // Split-brain guard: ensure this worker still owns the in-flight submission
        if (!dispatcher.isTaskAssignedToWorker(submissionId, workerId)) {
            logger.warn("Ignoring stale/split-brain reportTestProgress for submission #{} from worker [{}] (current owner: {}).",
                    submissionId, workerId, dispatcher.getAssignedWorker(submissionId));
            return;
        }

        logger.debug("Progress update: sub #{} test {}/{} -> {}",
                submissionId, result.getCurrentTestIndex(), result.getTotalTests(), result.getVerdict());

        // Notify UI
        MasterUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onTestProgressUpdate(result);
        }

        // Forward to client callback with reconnect fallback
        deliverTestProgressWithFallback(submissionId, result);
    }

    @Override
    public void reportFinalVerdict(SubmissionDTO completedSubmission) throws RemoteException {
        if (completedSubmission == null || completedSubmission.getId() == null) {
            logger.warn("Ignoring malformed reportFinalVerdict with null payload or submissionId.");
            return;
        }

        int submissionId = completedSubmission.getId();
        String workerId = completedSubmission.getWorkerId();

        logPacket(
                "RMI-CALL",
                workerId != null ? workerId : "Worker",
                "Master:RMI/" + SERVICE_NAME,
                256,
                "reportFinalVerdict(#" + submissionId + ")",
                "verdict=" + completedSubmission.getVerdict() + ", time=" + completedSubmission.getExecutionTimeMs() + "ms"
        );

        // Split-brain guard: atomically verify ownership and mark worker available again
        if (!dispatcher.claimTaskCompletion(submissionId, workerId)) {
            logger.warn("Ignoring stale/split-brain reportFinalVerdict for submission #{} from worker [{}] (current owner: {}).",
                    submissionId, workerId, dispatcher.getAssignedWorker(submissionId));
            return;
        }

        logger.info("Final verdict for submission #{}: {} ({} ms, {} KB) judged by [{}]",
                submissionId, completedSubmission.getVerdict(),
                completedSubmission.getExecutionTimeMs(), completedSubmission.getMemoryUsedKb(),
                workerId);

        // 1. Update Neon PostgreSQL
        submissionDAO.updateVerdict(
                submissionId,
                completedSubmission.getVerdict(),
                completedSubmission.getExecutionTimeMs(),
                completedSubmission.getMemoryUsedKb(),
                completedSubmission.getCompilerOutput(),
                workerId
        );

        // 2. Notify Master UI
        MasterUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onSubmissionCompleted(completedSubmission);
        }

        // 3. Push final verdict to client callback (with reconnect fallback)
        deliverFinalVerdictWithFallback(completedSubmission);

        // 4. Broadcast updated scoreboard to all connected clients
        broadcastScoreboard();
    }

    private Integer resolveContestantId(int submissionId, Integer directContestantId) {
        if (directContestantId != null && directContestantId > 0) {
            return directContestantId;
        }
        Integer tracked = masterSubmissionService.getContestantIdForSubmission(submissionId);
        if (tracked != null && tracked > 0) {
            return tracked;
        }
        SubmissionDTO inFlight = dispatcher.getInFlightSubmission(submissionId);
        if (inFlight != null && inFlight.getContestantId() != null && inFlight.getContestantId() > 0) {
            return inFlight.getContestantId();
        }
        return null;
    }

    private void deliverTestProgressWithFallback(int submissionId, JudgeResultDTO result) {
        Integer contestantId = resolveContestantId(submissionId, null);
        IClientCallbackService primary = masterSubmissionService.getCallbackForSubmission(submissionId);
        IClientCallbackService tried = null;

        if (primary != null) {
            tried = primary;
            try {
                primary.onTestProgress(result);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client(sub#" + submissionId + ")",
                        192,
                        "onTestProgress(#" + submissionId + ")",
                        "test " + result.getCurrentTestIndex() + "/" + result.getTotalTests() + " -> " + result.getVerdict()
                );
                return;
            } catch (RemoteException re) {
                logger.warn("Primary submission callback unreachable for sub #{} (test {}/{}): {}. Cleaning dead stub and checking contestant fallback.",
                        submissionId, result.getCurrentTestIndex(), result.getTotalTests(), re.getMessage());
                masterSubmissionService.removeSubmissionCallback(submissionId, primary);
                if (contestantId != null) {
                    masterSubmissionService.removeClientCallback(contestantId, primary);
                }
            } catch (Exception e) {
                logger.warn("Failed to push test progress for submission #{} to client: {}",
                        submissionId, e.getMessage());
                return;
            }
        }

        if (contestantId == null) {
            return;
        }

        IClientCallbackService fallback = masterSubmissionService.getClientCallback(contestantId);
        if (fallback == null || (tried != null && fallback.equals(tried))) {
            return;
        }

        try {
            fallback.onTestProgress(result);
            masterSubmissionService.updateSubmissionCallback(submissionId, fallback);
            logPacket(
                    "RMI-CALLBACK",
                    "Master:RMI/" + SERVICE_NAME,
                    "Client#" + contestantId + "(sub#" + submissionId + ")",
                    192,
                    "onTestProgress(#" + submissionId + ")",
                    "test " + result.getCurrentTestIndex() + "/" + result.getTotalTests() + " -> " + result.getVerdict()
            );
        } catch (RemoteException re) {
            logger.warn("Fallback client callback for contestant #{} unreachable on test progress for sub #{}: {}. Removing dead stub.",
                    contestantId, submissionId, re.getMessage());
            masterSubmissionService.removeClientCallback(contestantId, fallback);
        } catch (Exception e) {
            logger.warn("Failed to push test progress via fallback callback for sub #{}: {}",
                    submissionId, e.getMessage());
        }
    }

    private void deliverFinalVerdictWithFallback(SubmissionDTO completedSubmission) {
        int submissionId = completedSubmission.getId();
        Integer contestantId = resolveContestantId(submissionId, completedSubmission.getContestantId());
        IClientCallbackService primary = masterSubmissionService.getCallbackForSubmission(submissionId);
        IClientCallbackService tried = null;

        try {
            if (primary != null) {
                tried = primary;
                try {
                    primary.onSubmissionFinalVerdict(completedSubmission);
                    logPacket(
                            "RMI-CALLBACK",
                            "Master:RMI/" + SERVICE_NAME,
                            "Client(sub#" + submissionId + ")",
                            256,
                            "onSubmissionFinalVerdict(#" + submissionId + ")",
                            "verdict=" + completedSubmission.getVerdict()
                    );
                    return;
                } catch (RemoteException re) {
                    logger.warn("Primary submission callback unreachable for final verdict of sub #{}: {}. Checking contestant fallback.",
                            submissionId, re.getMessage());
                    if (contestantId != null) {
                        masterSubmissionService.removeClientCallback(contestantId, primary);
                    }
                } catch (Exception e) {
                    logger.warn("Failed to push final verdict to client for sub #{}: {}", submissionId, e.getMessage());
                    return;
                }
            }

            if (contestantId == null) {
                return;
            }

            IClientCallbackService fallback = masterSubmissionService.getClientCallback(contestantId);
            if (fallback == null || (tried != null && fallback.equals(tried))) {
                return;
            }

            try {
                fallback.onSubmissionFinalVerdict(completedSubmission);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client#" + contestantId + "(sub#" + submissionId + ")",
                        256,
                        "onSubmissionFinalVerdict(#" + submissionId + ")",
                        "verdict=" + completedSubmission.getVerdict()
                );
            } catch (RemoteException re) {
                logger.warn("Fallback client callback for contestant #{} unreachable on final verdict for sub #{}: {}. Removing dead stub.",
                        contestantId, submissionId, re.getMessage());
                masterSubmissionService.removeClientCallback(contestantId, fallback);
            } catch (Exception e) {
                logger.warn("Failed to push final verdict via fallback callback for sub #{}: {}",
                        submissionId, e.getMessage());
            }
        } finally {
            masterSubmissionService.removeSubmissionCallback(submissionId);
        }
    }

    private void broadcastScoreboard() {
        try {
            List<ScoreboardRowDTO> scoreboard = masterSubmissionService.getScoreboard();
            for (java.util.Map.Entry<Integer, IClientCallbackService> entry : masterSubmissionService.getAllClientCallbacks().entrySet()) {
                Integer contestantId = entry.getKey();
                IClientCallbackService callback = entry.getValue();
                try {
                    callback.onScoreboardUpdated(scoreboard);
                    logPacket(
                            "RMI-CALLBACK",
                            "Master:RMI/" + SERVICE_NAME,
                            "Client#" + contestantId,
                            scoreboard != null ? scoreboard.size() * 64 + 64 : 64,
                            "onScoreboardUpdated",
                            "rows=" + (scoreboard != null ? scoreboard.size() : 0)
                    );
                } catch (RemoteException re) {
                    logger.info("Client stub for contestant #{} is disconnected. Removing dead callback.", contestantId);
                    masterSubmissionService.removeClientCallback(contestantId, callback);
                } catch (Exception e) {
                    logger.debug("Non-critical error broadcasting scoreboard to client #{}: {}", contestantId, e.getMessage());
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to broadcast updated scoreboard: {}", e.getMessage());
        }
    }
}
