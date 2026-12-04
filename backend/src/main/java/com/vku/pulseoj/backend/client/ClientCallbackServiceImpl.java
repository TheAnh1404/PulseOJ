package com.vku.pulseoj.backend.client;

import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.rmi.IClientCallbackService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;

/**
 * [TV3] Implementation of IClientCallbackService.
 * Hosted on Contestant machine to receive real-time push events from Master.
 */
public class ClientCallbackServiceImpl extends UnicastRemoteObject implements IClientCallbackService {

    private static final Logger logger = LoggerFactory.getLogger(ClientCallbackServiceImpl.class);

    private volatile ClientUiListener uiListener;

    public ClientCallbackServiceImpl() throws RemoteException {
        super();
    }

    public void setUiListener(ClientUiListener listener) {
        this.uiListener = listener;
    }

    @Override
    public void onTestProgress(JudgeResultDTO result) throws RemoteException {
        if (result == null) {
            return;
        }
        logger.debug("Received test progress callback: sub #{} test {}/{} -> {}",
                result.getSubmissionId(), result.getCurrentTestIndex(), result.getTotalTests(), result.getVerdict());
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onTestProgress(result);
        }
    }

    @Override
    public void onSubmissionFinalVerdict(SubmissionDTO submission) throws RemoteException {
        if (submission == null) {
            return;
        }
        logger.info("Received final verdict callback for submission #{}: {}",
                submission.getId(), submission.getVerdict());
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onFinalVerdict(submission);
        }
    }

    @Override
    public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) throws RemoteException {
        List<ScoreboardRowDTO> safeBoard = scoreboard != null ? scoreboard : List.of();
        logger.info("Received live scoreboard broadcast ({} entries)", safeBoard.size());
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onScoreboardUpdated(safeBoard);
        }
    }

    @Override
    public void onProblemsUpdated(List<ProblemDTO> problems) throws RemoteException {
        List<ProblemDTO> safeProblems = problems != null ? problems : List.of();
        logger.info("Received live problem list update ({} problems)", safeProblems.size());
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onProblemsUpdated(safeProblems);
        }
    }

    @Override
    public void onContestStateUpdated(ContestStateDTO contestState) throws RemoteException {
        if (contestState == null) {
            return;
        }
        logger.info("Received live contest state update: status={}, locked={}",
                contestState.getStatus(), contestState.isSubmissionsLocked());
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onContestStateUpdated(contestState);
        }
    }

    @Override
    public void onSystemBroadcast(String message) throws RemoteException {
        if (message == null || message.isBlank()) {
            return;
        }
        logger.info("System broadcast received: {}", message);
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onBroadcastMessage(message);
        }
    }
}
