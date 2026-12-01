package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.RemoteException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * [TV1] Core Submission Dispatcher & Fault-Tolerant Queue Manager.
 * Distributes judging tasks to idle workers and performs automatic failover if a worker crashes.
 */
public class SubmissionDispatcher implements Runnable {

    private static final Logger logger = LoggerFactory.getLogger(SubmissionDispatcher.class);

    public interface SubmissionAbortListener {
        void onSubmissionAborted(SubmissionDTO abortedSubmission);
    }

    private final BlockingDeque<SubmissionDTO> queue = new LinkedBlockingDeque<>();
    private final Map<String, WorkerSession> activeWorkers = new ConcurrentHashMap<>();
    private final Map<Integer, SubmissionDTO> inFlightTasks = new ConcurrentHashMap<>();
    private final Map<Integer, String> taskToWorkerMap = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> retryCounts = new ConcurrentHashMap<>();

    private final ProblemDAO problemDAO;
    private final SubmissionDAO submissionDAO;
    private MasterUiListener uiListener;
    private volatile SubmissionAbortListener abortListener;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread dispatcherThread;

    public SubmissionDispatcher(ProblemDAO problemDAO, SubmissionDAO submissionDAO) {
        this.problemDAO = problemDAO;
        this.submissionDAO = submissionDAO;
    }

    public void setUiListener(MasterUiListener listener) {
        this.uiListener = listener;
    }

    public void setSubmissionAbortListener(SubmissionAbortListener listener) {
        this.abortListener = listener;
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            dispatcherThread = new Thread(this, "SubmissionDispatcher-Thread");
            dispatcherThread.setDaemon(true);
            dispatcherThread.start();
            logger.info("SubmissionDispatcher started.");
        }
    }

    public synchronized void stop() {
        running.set(false);
        if (dispatcherThread != null) {
            dispatcherThread.interrupt();
        }
    }

    /**
     * Enqueues a new submission for judging.
     */
    public void enqueueSubmission(SubmissionDTO submission) {
        if (submission.getId() == null) {
            try {
                submission = submissionDAO.saveSubmission(submission);
            } catch (Exception e) {
                logger.error("Failed to assign ID to unpersisted submission: {}", e.getMessage(), e);
                return;
            }
        }
        submission.setVerdict(Verdict.PENDING);
        queue.offer(submission);
        logger.info("Enqueued submission #{} for problem [{}] from user [{}]",
                submission.getId(), submission.getProblemCode(), submission.getContestantUsername());

        if (uiListener != null) {
            uiListener.onSubmissionQueued(submission);
        }
    }

    /**
     * Registers an available worker into the cluster pool.
     */
    public void registerWorker(String workerId, String host, int port, IJudgeWorkerService stub) {
        WorkerSession session = new WorkerSession(workerId, host, port, stub);
        activeWorkers.put(workerId, session);
        logger.info("Registered worker [{}] ({}:{}) in dispatcher pool.", workerId, host, port);
        if (uiListener != null) {
            uiListener.onServerLog("Worker [" + workerId + "] registered (" + host + ":" + port + ")");
        }
    }

    /**
     * Removes an offline or disconnected worker.
     */
    public void unregisterWorker(String workerId) {
        WorkerSession removed = activeWorkers.remove(workerId);
        if (removed != null) {
            logger.warn("Worker [{}] unregistered.", workerId);
            handleWorkerDown(workerId);
        }
    }

    /**
     * Updates worker status (e.g. from UDP Heartbeat watchdog).
     */
    public void updateWorkerStatus(String workerId, WorkerStatus status) {
        WorkerSession session = activeWorkers.get(workerId);
        if (session != null) {
            if (session.status != WorkerStatus.BUSY || status == WorkerStatus.OFFLINE) {
                session.status = status;
            }
            if (status == WorkerStatus.OFFLINE) {
                handleWorkerDown(workerId);
            }
        }
    }

    /**
     * Updates worker CPU load metrics from UDP telemetry.
     */
    public void updateWorkerMetrics(String workerId, double cpuLoad) {
        WorkerSession session = activeWorkers.get(workerId);
        if (session != null) {
            session.cpuLoad = cpuLoad;
        }
    }

    /**
     * Updates worker CPU load and free RAM metrics from UDP telemetry.
     */
    public void updateWorkerMetrics(String workerId, double cpuLoad, long freeRamMb) {
        WorkerSession session = activeWorkers.get(workerId);
        if (session != null) {
            session.cpuLoad = cpuLoad;
            session.freeRamMb = freeRamMb;
        }
    }

    /**
     * Fault-tolerance: Recovers tasks currently handled by a crashed/dead worker.
     * Prevents poison pill tasks by limiting retries to 3 attempts.
     */
    public synchronized void handleWorkerDown(String workerId) {
        logger.warn("Handling failover for failed worker [{}]", workerId);

        // Find any task being judged by this worker
        for (Map.Entry<Integer, String> entry : taskToWorkerMap.entrySet()) {
            if (workerId.equals(entry.getValue())) {
                int submissionId = entry.getKey();
                taskToWorkerMap.remove(submissionId);
                SubmissionDTO task = inFlightTasks.remove(submissionId);
                if (task != null) {
                    int retries = retryCounts.merge(submissionId, 1, Integer::sum);
                    if (retries > 3) {
                        logger.error("Poison pill detected: submission #{} exceeded max retries ({}). Marking RE.",
                                submissionId, retries);
                        task.setVerdict(Verdict.RE);
                        task.setCompilerOutput("Execution aborted: Submission repeatedly crashed worker nodes (" + retries + " attempts).");
                        submissionDAO.updateVerdict(submissionId, Verdict.RE, 0, 0, task.getCompilerOutput(), workerId);
                        if (uiListener != null) {
                            uiListener.onSubmissionCompleted(task);
                            uiListener.onServerLog("FAILOVER: Submission #" + submissionId + " aborted (exceeded max retries)");
                        }
                        if (abortListener != null) {
                            abortListener.onSubmissionAborted(task);
                        }
                    } else {
                        logger.warn("FAILOVER TRIGGERED: Re-enqueuing in-flight submission #{} from crashed worker [{}] (attempt {})",
                                submissionId, workerId, retries);
                        task.setVerdict(Verdict.PENDING);
                        task.setWorkerId(null);
                        queue.offerFirst(task);
                        if (uiListener != null) {
                            uiListener.onServerLog("FAILOVER: Re-queued submission #" + submissionId + " (Worker " + workerId + " died, retry " + retries + "/3)");
                        }
                    }
                }
            }
        }
    }

    /**
     * Called when a worker finishes judging a submission.
     */
    public void onTaskCompleted(int submissionId, String workerId) {
        inFlightTasks.remove(submissionId);
        taskToWorkerMap.remove(submissionId);
        retryCounts.remove(submissionId);

        WorkerSession session = activeWorkers.get(workerId);
        if (session != null) {
            session.status = WorkerStatus.IDLE;
            session.currentSubmissionId = null;
        }
    }

    /**
     * Selects an IDLE worker with the lowest CPU load, breaking ties by highest free RAM.
     */
    public WorkerSession pickBestIdleWorker() {
        WorkerSession best = null;
        for (WorkerSession worker : activeWorkers.values()) {
            if (worker.status == WorkerStatus.IDLE) {
                if (best == null
                        || Double.compare(worker.cpuLoad, best.cpuLoad) < 0
                        || (Double.compare(worker.cpuLoad, best.cpuLoad) == 0 && worker.freeRamMb > best.freeRamMb)) {
                    best = worker;
                }
            }
        }
        return best;
    }

    /**
     * Alias for {@link #pickBestIdleWorker()} matching TV1 design specification.
     */
    public WorkerSession selectBestWorker() {
        return pickBestIdleWorker();
    }

    @Override
    public void run() {
        while (running.get()) {
            try {
                // Block until a submission is in the queue
                SubmissionDTO submission = queue.take();

                // Find an idle worker with lowest CPU
                WorkerSession targetWorker = null;
                while (running.get() && targetWorker == null) {
                    targetWorker = pickBestIdleWorker();
                    if (targetWorker == null) {
                        Thread.sleep(300);
                    }
                }

                if (!running.get()) break;

                // Mark worker as busy and dispatch
                targetWorker.status = WorkerStatus.BUSY;
                targetWorker.currentSubmissionId = submission.getId();
                submission.setVerdict(Verdict.RUNNING);
                submission.setWorkerId(targetWorker.workerId);

                inFlightTasks.put(submission.getId(), submission);
                taskToWorkerMap.put(submission.getId(), targetWorker.workerId);

                // Fetch hidden test cases from DB
                ProblemDTO problem = problemDAO.getProblemById(submission.getProblemId(), true);
                if (problem == null) {
                    String errMsg = "Problem not found (id=" + submission.getProblemId() + ")";
                    logger.error("Cannot dispatch submission #{}: {}", submission.getId(), errMsg);
                    submission.setVerdict(Verdict.RE);
                    submission.setCompilerOutput(errMsg);
                    submissionDAO.updateVerdict(submission.getId(), Verdict.RE, 0, 0, errMsg, targetWorker.workerId);
                    onTaskCompleted(submission.getId(), targetWorker.workerId);
                    if (uiListener != null) {
                        uiListener.onSubmissionCompleted(submission);
                    }
                    if (abortListener != null) {
                        abortListener.onSubmissionAborted(submission);
                    }
                    continue;
                }
                List<TestCaseDTO> testCases = problem.getTestCases() != null ? problem.getTestCases() : List.of();

                logger.info("Dispatching submission #{} (problem {}) to worker [{}] (CPU: {}%)",
                        submission.getId(), submission.getProblemCode(), targetWorker.workerId, targetWorker.cpuLoad);

                if (uiListener != null) {
                    uiListener.onSubmissionDispatched(submission.getId(), targetWorker.workerId);
                }

                try {
                    targetWorker.stub.submitJob(submission, problem, testCases);
                } catch (RemoteException re) {
                    logger.error("RMI dispatch error to worker [{}]: {}. Triggering failover...",
                            targetWorker.workerId, re.getMessage());
                    targetWorker.status = WorkerStatus.OFFLINE;
                    handleWorkerDown(targetWorker.workerId);
                }

            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                logger.error("Error in dispatch loop: {}", e.getMessage(), e);
            }
        }
    }

    public int getQueueSize() {
        return queue.size();
    }

    public int getInFlightCount() {
        return inFlightTasks.size();
    }

    public int getTotalActiveQueueLoad() {
        return queue.size() + inFlightTasks.size();
    }

    public Map<String, WorkerSession> getActiveWorkers() {
        return activeWorkers;
    }

    public static class WorkerSession {
        public final String workerId;
        public final String host;
        public final int port;
        public final IJudgeWorkerService stub;
        public volatile WorkerStatus status = WorkerStatus.IDLE;
        public volatile Integer currentSubmissionId = null;
        public volatile double cpuLoad = 0.0;
        public volatile long freeRamMb = 0L;

        public WorkerSession(String workerId, String host, int port, IJudgeWorkerService stub) {
            this.workerId = workerId;
            this.host = host;
            this.port = port;
            this.stub = stub;
        }
    }
}
