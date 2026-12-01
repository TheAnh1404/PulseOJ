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
    private MasterUiListener uiListener;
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
        IClientCallbackService callback = masterSubmissionService.getCallbackForSubmission(aborted.getId());
        if (callback != null) {
            try {
                callback.onSubmissionFinalVerdict(aborted);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client(sub#" + aborted.getId() + ")",
                        256,
                        "onSubmissionFinalVerdict(#" + aborted.getId() + ")",
                        "verdict=" + aborted.getVerdict()
                );
            } catch (RemoteException re) {
                logger.warn("Failed to notify client of aborted submission #{}: {}", aborted.getId(), re.getMessage());
            } catch (Exception e) {
                logger.warn("Unexpected error notifying client of aborted submission #{}: {}", aborted.getId(), e.getMessage());
            } finally {
                masterSubmissionService.removeSubmissionCallback(aborted.getId());
            }
        }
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
        logger.info("Worker [{}] unregistered gracefully.", workerId);
        dispatcher.unregisterWorker(workerId);
    }

    @Override
    public void reportTestProgress(JudgeResultDTO result) throws RemoteException {
        logPacket(
                "RMI-CALL",
                result.getWorkerId() != null ? result.getWorkerId() : "Worker",
                "Master:RMI/" + SERVICE_NAME,
                192,
                "reportTestProgress(#" + result.getSubmissionId() + ")",
                "test " + result.getCurrentTestIndex() + "/" + result.getTotalTests() + " -> " + result.getVerdict()
        );
        logger.debug("Progress update: sub #{} test {}/{} -> {}",
                result.getSubmissionId(), result.getCurrentTestIndex(), result.getTotalTests(), result.getVerdict());

        // Notify UI
        if (uiListener != null) {
            uiListener.onTestProgressUpdate(result);
        }

        // Forward to client callback
        IClientCallbackService callback = masterSubmissionService.getCallbackForSubmission(result.getSubmissionId());
        if (callback != null) {
            try {
                callback.onTestProgress(result);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client(sub#" + result.getSubmissionId() + ")",
                        192,
                        "onTestProgress(#" + result.getSubmissionId() + ")",
                        "test " + result.getCurrentTestIndex() + "/" + result.getTotalTests() + " -> " + result.getVerdict()
                );
            } catch (RemoteException re) {
                logger.warn("Client callback unreachable while reporting test progress for submission #{} (test {}/{}): {}. Removing dead submission callback.",
                        result.getSubmissionId(), result.getCurrentTestIndex(), result.getTotalTests(), re.getMessage());
                masterSubmissionService.removeSubmissionCallback(result.getSubmissionId());
            } catch (Exception e) {
                logger.warn("Failed to push test progress for submission #{} to client: {}",
                        result.getSubmissionId(), e.getMessage());
            }
        }
    }

    @Override
    public void reportFinalVerdict(SubmissionDTO completedSubmission) throws RemoteException {
        logPacket(
                "RMI-CALL",
                completedSubmission.getWorkerId() != null ? completedSubmission.getWorkerId() : "Worker",
                "Master:RMI/" + SERVICE_NAME,
                256,
                "reportFinalVerdict(#" + completedSubmission.getId() + ")",
                "verdict=" + completedSubmission.getVerdict() + ", time=" + completedSubmission.getExecutionTimeMs() + "ms"
        );
        logger.info("Final verdict for submission #{}: {} ({} ms, {} KB) judged by [{}]",
                completedSubmission.getId(), completedSubmission.getVerdict(),
                completedSubmission.getExecutionTimeMs(), completedSubmission.getMemoryUsedKb(),
                completedSubmission.getWorkerId());

        // 1. Update Neon PostgreSQL
        submissionDAO.updateVerdict(
                completedSubmission.getId(),
                completedSubmission.getVerdict(),
                completedSubmission.getExecutionTimeMs(),
                completedSubmission.getMemoryUsedKb(),
                completedSubmission.getCompilerOutput(),
                completedSubmission.getWorkerId()
        );

        // 2. Mark worker available again
        dispatcher.onTaskCompleted(completedSubmission.getId(), completedSubmission.getWorkerId());

        // 3. Notify Master UI
        if (uiListener != null) {
            uiListener.onSubmissionCompleted(completedSubmission);
        }

        // 4. Push final verdict to client callback
        IClientCallbackService callback = masterSubmissionService.getCallbackForSubmission(completedSubmission.getId());
        if (callback != null) {
            try {
                callback.onSubmissionFinalVerdict(completedSubmission);
                logPacket(
                        "RMI-CALLBACK",
                        "Master:RMI/" + SERVICE_NAME,
                        "Client(sub#" + completedSubmission.getId() + ")",
                        256,
                        "onSubmissionFinalVerdict(#" + completedSubmission.getId() + ")",
                        "verdict=" + completedSubmission.getVerdict()
                );
            } catch (Exception e) {
                logger.warn("Failed to push final verdict to client: {}", e.getMessage());
            }
            masterSubmissionService.removeSubmissionCallback(completedSubmission.getId());
        }

        // 5. Broadcast updated scoreboard to all connected clients
        broadcastScoreboard();
    }

    private void broadcastScoreboard() {
        try {
            List<ScoreboardRowDTO> scoreboard = masterSubmissionService.getScoreboard();
            for (java.util.Map.Entry<Integer, IClientCallbackService> entry : masterSubmissionService.getAllClientCallbacks().entrySet()) {
                try {
                    entry.getValue().onScoreboardUpdated(scoreboard);
                    logPacket(
                            "RMI-CALLBACK",
                            "Master:RMI/" + SERVICE_NAME,
                            "Client#" + entry.getKey(),
                            scoreboard != null ? scoreboard.size() * 64 + 64 : 64,
                            "onScoreboardUpdated",
                            "rows=" + (scoreboard != null ? scoreboard.size() : 0)
                    );
                } catch (RemoteException re) {
                    logger.info("Client stub for contestant #{} is disconnected. Removing dead callback.", entry.getKey());
                    masterSubmissionService.removeClientCallback(entry.getKey());
                } catch (Exception e) {
                    logger.debug("Non-critical error broadcasting scoreboard to client #{}: {}", entry.getKey(), e.getMessage());
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to broadcast updated scoreboard: {}", e.getMessage());
        }
    }
}
