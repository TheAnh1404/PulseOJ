package com.vku.pulseoj.backend.worker;

import com.vku.pulseoj.backend.discovery.UdpHeartbeatSender;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.ServerSocket;
import java.rmi.RemoteException;
import java.rmi.server.RMISocketFactory;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV2] Implementation of IJudgeWorkerService.
 * Executes judging jobs received from Master and streams back incremental results.
 */
public class JudgeWorkerServiceImpl extends UnicastRemoteObject implements IJudgeWorkerService {

    private static final long serialVersionUID = 1L;
    private static final Logger logger = LoggerFactory.getLogger(JudgeWorkerServiceImpl.class);

    private final String workerId;
    private final int exportedPort;
    private final transient CodeSandboxExecutor sandbox;
    private final transient ExecutorService threadPool;
    private final transient Object jobLock = new Object();

    private volatile WorkerStatus status = WorkerStatus.IDLE;
    private volatile boolean shutdownRequested = false;
    private volatile transient IMasterClusterService masterClusterService;
    private volatile transient UdpHeartbeatSender heartbeatSender;
    private volatile transient WorkerUiListener uiListener;

    private boolean jobRunning = false;
    private Integer activeSubmissionId;
    private transient Future<?> activeFuture;
    private AtomicBoolean activeJobAborted;
    private AtomicBoolean activeJobStarted;

    public JudgeWorkerServiceImpl(String workerId) throws RemoteException {
        this(workerId, 0);
    }

    public JudgeWorkerServiceImpl(String workerId, int rmiPort) throws RemoteException {
        this(workerId, rmiPort, new AtomicInteger());
    }

    private JudgeWorkerServiceImpl(String workerId, int rmiPort, AtomicInteger capturedPort) throws RemoteException {
        super(rmiPort, null, port -> {
            RMISocketFactory factory = RMISocketFactory.getSocketFactory();
            if (factory == null) {
                factory = RMISocketFactory.getDefaultSocketFactory();
            }
            ServerSocket ss = factory.createServerSocket(port);
            capturedPort.compareAndSet(0, ss.getLocalPort());
            return ss;
        });
        this.workerId = workerId;
        this.exportedPort = capturedPort.get();
        this.sandbox = new CodeSandboxExecutor(workerId);
        this.threadPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "JudgeWorker-Exec-" + workerId);
            t.setDaemon(true);
            return t;
        });
        this.sandbox.setConsoleLogger(line -> {
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                listener.onSandboxConsoleOutput(line);
            }
        });
        this.sandbox.setTestStartListener((currentTest, totalTests) -> {
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                listener.onTestExecuting(currentTest, totalTests);
            }
        });
    }

    public int getExportedPort() {
        return exportedPort;
    }

    public void setDemoSlowMode(boolean enabled) {
        this.sandbox.setDemoSlowMode(enabled);
    }

    public boolean isDemoSlowMode() {
        return this.sandbox.isDemoSlowMode();
    }

    public void setMasterClusterService(IMasterClusterService masterClusterService) {
        this.masterClusterService = masterClusterService;
    }

    public void setHeartbeatSender(UdpHeartbeatSender sender) {
        this.heartbeatSender = sender;
    }

    public void setUiListener(WorkerUiListener listener) {
        this.uiListener = listener;
    }

    @Override
    public void submitJob(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases) throws RemoteException {
        if (submission == null || submission.getId() == null) {
            throw new RemoteException("Invalid submission payload: submission or submission ID is null.");
        }

        final AtomicBoolean jobAborted = new AtomicBoolean(false);
        final AtomicBoolean jobStarted = new AtomicBoolean(false);
        synchronized (jobLock) {
            if (shutdownRequested) {
                throw new RemoteException("Worker [" + workerId + "] is shutting down and cannot accept jobs.");
            }
            if (status == WorkerStatus.BUSY || jobRunning) {
                throw new RemoteException("Worker [" + workerId + "] is already BUSY judging submission #" + activeSubmissionId);
            }

            jobRunning = true;
            activeSubmissionId = submission.getId();
            activeJobAborted = jobAborted;
            activeJobStarted = jobStarted;
            updateStatus(WorkerStatus.BUSY);

            logger.info("Received judging job: submission #{} ({})", submission.getId(), submission.getProblemCode());
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                try {
                    listener.onJobReceived(submission);
                } catch (Exception e) {
                    logger.warn("UI listener error in onJobReceived for submission #{}: {}", submission.getId(), e.getMessage());
                }
            }

            try {
                // Asynchronously process the submission to not block the Master dispatcher thread
                activeFuture = threadPool.submit(() -> executeJobAsync(submission, problem, testCases, jobAborted, jobStarted));
            } catch (RuntimeException ex) {
                clearActiveJobIfMatching(jobAborted, !shutdownRequested);
                throw new RemoteException("Worker [" + workerId + "] failed to schedule submission #" + submission.getId(), ex);
            }
        }
    }

    private void executeJobAsync(SubmissionDTO submission, ProblemDTO problem, List<TestCaseDTO> testCases,
                                 AtomicBoolean jobAborted, AtomicBoolean jobStarted) {
        if (!jobStarted.compareAndSet(false, true)) {
            return;
        }
        try {
            if (shutdownRequested || jobAborted.get() || Thread.currentThread().isInterrupted()) {
                logger.warn("Worker [{}] skipped starting submission #{} (aborted before execution).",
                        workerId, submission.getId());
                return;
            }

            SubmissionDTO completed = sandbox.executeSubmission(submission, problem, testCases, result -> {
                if (shutdownRequested || jobAborted.get() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                // 1. Report test progress to Master
                IMasterClusterService master = this.masterClusterService;
                if (master != null) {
                    try {
                        master.reportTestProgress(result);
                    } catch (Exception e) {
                        logger.error("Failed to report test progress to Master: {}", e.getMessage());
                    }
                }
                // 2. Report test progress to Worker UI
                WorkerUiListener listener = this.uiListener;
                if (listener != null) {
                    listener.onTestFinished(result);
                }
            });

            // Atomically check abort/shutdown and release the worker slot BEFORE calling reportFinalVerdict,
            // so if Master immediately dispatches the next submission on its dispatcher thread before
            // reportFinalVerdict returns, this worker accepts it cleanly without a spurious BUSY RemoteException.
            synchronized (jobLock) {
                if (shutdownRequested || jobAborted.get() || Thread.currentThread().isInterrupted()) {
                    logger.warn("Worker [{}] aborted reporting verdict for submission #{} ({}).",
                            workerId, submission.getId(),
                            shutdownRequested ? "worker shutdown/crash" : "job aborted");
                    return;
                }
                WorkerUiListener listener = this.uiListener;
                if (listener != null) {
                    try {
                        listener.onJobFinished(completed);
                    } catch (Exception e) {
                        logger.warn("UI listener error in onJobFinished for submission #{}: {}", submission.getId(), e.getMessage());
                    }
                }
                clearActiveJobIfMatching(jobAborted, true);
            }

            // Report final completed verdict to Master
            IMasterClusterService master = this.masterClusterService;
            if (master != null) {
                master.reportFinalVerdict(completed);
            }

            UdpHeartbeatSender hb = this.heartbeatSender;
            if (hb != null) {
                hb.incrementCompletedJobs();
            }

        } catch (Exception e) {
            if (shutdownRequested || jobAborted.get() || Thread.currentThread().isInterrupted()) {
                logger.warn("Job execution interrupted for submission #{} on worker [{}]",
                        submission.getId(), workerId);
            } else {
                logger.error("Job execution failure for submission #{}: {}", submission.getId(), e.getMessage(), e);
            }
        } finally {
            synchronized (jobLock) {
                clearActiveJobIfMatching(jobAborted, !shutdownRequested);
            }
        }
    }

    private void clearActiveJobIfMatching(AtomicBoolean jobToken, boolean restoreIdle) {
        if (activeJobAborted == jobToken) {
            jobRunning = false;
            activeSubmissionId = null;
            activeFuture = null;
            activeJobAborted = null;
            activeJobStarted = null;
            if (restoreIdle) {
                updateStatus(WorkerStatus.IDLE);
            }
        }
    }

    private void updateStatus(WorkerStatus newStatus) {
        this.status = newStatus;
        UdpHeartbeatSender hb = this.heartbeatSender;
        if (hb != null) {
            hb.setStatus(newStatus);
            hb.setActiveJobs(newStatus == WorkerStatus.BUSY ? 1 : 0);
        }
        WorkerUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onWorkerStatusChanged(newStatus);
        }
    }

    @Override
    public WorkerStatus getStatus() throws RemoteException {
        return shutdownRequested ? WorkerStatus.OFFLINE : status;
    }

    @Override
    public void abortJob(int submissionId) throws RemoteException {
        boolean abortedActive = false;
        synchronized (jobLock) {
            if (jobRunning && activeSubmissionId != null && activeSubmissionId == submissionId) {
                logger.warn("Aborting active submission #{} on worker [{}].", submissionId, workerId);
                AtomicBoolean token = activeJobAborted;
                if (token != null) {
                    token.set(true);
                }
                sandbox.abort();
                boolean cancelledBeforeStart = activeJobStarted != null && activeJobStarted.compareAndSet(false, true);
                if (activeFuture != null) {
                    activeFuture.cancel(!cancelledBeforeStart);
                }
                if (cancelledBeforeStart) {
                    clearActiveJobIfMatching(token, !shutdownRequested);
                }
                abortedActive = true;
            } else {
                logger.info("Abort job requested for submission #{}, but active job is #{}. Ignoring.",
                        submissionId, activeSubmissionId);
            }
        }
        if (abortedActive) {
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                listener.onSandboxConsoleOutput(">>> Đã hủy tác vụ chấm bài nộp #" + submissionId + " theo yêu cầu. <<<");
            }
        }
    }

    @Override
    public boolean ping() throws RemoteException {
        return !shutdownRequested;
    }

    public void shutdown() {
        synchronized (jobLock) {
            shutdownRequested = true;
            if (activeJobAborted != null) {
                activeJobAborted.set(true);
            }
            sandbox.abort();
            if (activeFuture != null) {
                activeFuture.cancel(true);
            }
            jobRunning = false;
            activeSubmissionId = null;
            activeFuture = null;
            activeJobAborted = null;
            activeJobStarted = null;
            threadPool.shutdownNow();
            status = WorkerStatus.OFFLINE;
        }
    }
}
