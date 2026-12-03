package com.vku.pulseoj.backend.master;

import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.discovery.ClusterMonitorListener;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.RemoteException;
import java.util.ArrayList;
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

    private final Object stateLock = new Object();
    private final BlockingDeque<SubmissionDTO> queue = new LinkedBlockingDeque<>();
    private final Map<String, WorkerSession> activeWorkers = new ConcurrentHashMap<>();
    private final Map<Integer, SubmissionDTO> inFlightTasks = new ConcurrentHashMap<>();
    private final Map<Integer, String> taskToWorkerMap = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> retryCounts = new ConcurrentHashMap<>();

    private final ProblemDAO problemDAO;
    private final SubmissionDAO submissionDAO;
    private volatile MasterUiListener uiListener;
    private volatile ClusterMonitorListener monitorListener;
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

    public void setMonitorListener(ClusterMonitorListener listener) {
        this.monitorListener = listener;
    }

    public void setSubmissionAbortListener(SubmissionAbortListener listener) {
        this.abortListener = listener;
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
            logger.debug("Failed to log dispatcher RMI packet event: {}", e.getMessage());
        }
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
        synchronized (stateLock) {
            stateLock.notifyAll();
        }
        if (dispatcherThread != null) {
            dispatcherThread.interrupt();
        }
    }

    /**
     * Enqueues a new submission for judging.
     */
    public void enqueueSubmission(SubmissionDTO submission) {
        if (submission == null) {
            return;
        }
        if (submission.getId() == null) {
            try {
                submission = submissionDAO.saveSubmission(submission);
            } catch (Exception e) {
                logger.error("Failed to assign ID to unpersisted submission: {}", e.getMessage(), e);
                return;
            }
        }
        submission.setVerdict(Verdict.PENDING);
        submission.setWorkerId(null);
        queue.offer(submission);
        logger.info("Enqueued submission #{} for problem [{}] from user [{}]",
                submission.getId(), submission.getProblemCode(), submission.getContestantUsername());

        MasterUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onSubmissionQueued(submission);
        }
    }

    /**
     * Registers an available worker into the cluster pool.
     */
    public void registerWorker(String workerId, String host, int port, IJudgeWorkerService stub) {
        if (workerId == null || workerId.isBlank() || stub == null) {
            logger.warn("Ignoring invalid worker registration: workerId={}, stubPresent={}", workerId, stub != null);
            return;
        }

        List<Runnable> postLockActions = new ArrayList<>();
        synchronized (stateLock) {
            if (activeWorkers.containsKey(workerId)) {
                // Recover any orphaned in-flight tasks if the same workerId re-registered after a quick restart
                handleWorkerDownLocked(workerId, postLockActions);
            }
            WorkerSession session = new WorkerSession(workerId, host, port, stub);
            activeWorkers.put(workerId, session);
            stateLock.notifyAll();
        }

        runPostLockActions(postLockActions);
        logger.info("Registered worker [{}] ({}:{}) in dispatcher pool.", workerId, host, port);
        MasterUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onServerLog("Worker [" + workerId + "] registered (" + host + ":" + port + ")");
        }
    }

    /**
     * Removes an offline or disconnected worker.
     */
    public void unregisterWorker(String workerId) {
        if (workerId == null) {
            return;
        }

        List<Runnable> postLockActions = new ArrayList<>();
        boolean wasPresent;
        synchronized (stateLock) {
            WorkerSession removed = activeWorkers.remove(workerId);
            wasPresent = removed != null;
            if (wasPresent) {
                removed.status = WorkerStatus.OFFLINE;
                removed.currentSubmissionId = null;
                handleWorkerDownLocked(workerId, postLockActions);
            }
        }

        if (wasPresent) {
            logger.warn("Worker [{}] unregistered.", workerId);
            runPostLockActions(postLockActions);
        }
    }

    /**
     * Updates worker status (e.g. from UDP Heartbeat watchdog).
     * Transitions an OFFLINE worker back to IDLE ONLY when incoming status == WorkerStatus.IDLE.
     */
    public void updateWorkerStatus(String workerId, WorkerStatus status) {
        if (workerId == null || status == null) {
            return;
        }

        List<Runnable> postLockActions = new ArrayList<>();
        synchronized (stateLock) {
            WorkerSession session = activeWorkers.get(workerId);
            if (session == null) {
                return;
            }

            if (status == WorkerStatus.OFFLINE) {
                session.status = WorkerStatus.OFFLINE;
                session.currentSubmissionId = null;
                handleWorkerDownLocked(workerId, postLockActions);
            } else if (session.status == WorkerStatus.OFFLINE) {
                if (status == WorkerStatus.IDLE) {
                    session.status = WorkerStatus.IDLE;
                    session.currentSubmissionId = null;
                    stateLock.notifyAll();
                    postLockActions.add(() -> {
                        logger.info("Worker [{}] recovered (OFFLINE -> IDLE) and returned to dispatcher pool.", workerId);
                        MasterUiListener listener = this.uiListener;
                        if (listener != null) {
                            listener.onServerLog("Worker [" + workerId + "] recovered (OFFLINE -> IDLE)");
                        }
                    });
                } else {
                    logger.debug("Keeping worker [{}] OFFLINE on incoming status {} until IDLE recovery.", workerId, status);
                }
            } else if (session.status != WorkerStatus.BUSY) {
                session.status = status;
                if (status == WorkerStatus.IDLE) {
                    stateLock.notifyAll();
                }
            }
        }

        runPostLockActions(postLockActions);
    }

    /**
     * Updates worker CPU load metrics from UDP telemetry.
     */
    public void updateWorkerMetrics(String workerId, double cpuLoad) {
        if (workerId == null) {
            return;
        }
        WorkerSession session = activeWorkers.get(workerId);
        if (session != null) {
            session.cpuLoad = cpuLoad;
        }
    }

    /**
     * Updates worker CPU load and free RAM metrics from UDP telemetry.
     */
    public void updateWorkerMetrics(String workerId, double cpuLoad, long freeRamMb) {
        if (workerId == null) {
            return;
        }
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
    public void handleWorkerDown(String workerId) {
        if (workerId == null) {
            return;
        }

        List<Runnable> postLockActions = new ArrayList<>();
        synchronized (stateLock) {
            WorkerSession session = activeWorkers.get(workerId);
            if (session != null) {
                session.currentSubmissionId = null;
            }
            handleWorkerDownLocked(workerId, postLockActions);
        }

        runPostLockActions(postLockActions);
    }

    private void handleWorkerDownLocked(String workerId, List<Runnable> postLockActions) {
        List<Integer> affectedSubmissions = new ArrayList<>();
        for (Map.Entry<Integer, String> entry : taskToWorkerMap.entrySet()) {
            if (workerId.equals(entry.getValue())) {
                affectedSubmissions.add(entry.getKey());
            }
        }

        if (affectedSubmissions.isEmpty()) {
            return;
        }

        logger.warn("Handling failover for failed worker [{}] ({} in-flight task(s))", workerId, affectedSubmissions.size());

        for (int submissionId : affectedSubmissions) {
            taskToWorkerMap.remove(submissionId);
            SubmissionDTO task = inFlightTasks.remove(submissionId);
            if (task == null) {
                continue;
            }

            int retries = retryCounts.merge(submissionId, 1, Integer::sum);
            if (retries > 3) {
                retryCounts.remove(submissionId);
                logger.error("Poison pill detected: submission #{} exceeded max retries ({}). Marking RE.",
                        submissionId, retries);
                task.setVerdict(Verdict.RE);
                task.setCompilerOutput("Execution aborted: Submission repeatedly crashed worker nodes (" + retries + " attempts).");
                postLockActions.add(() -> {
                    submissionDAO.updateVerdict(submissionId, Verdict.RE, 0, 0, task.getCompilerOutput(), workerId);
                    MasterUiListener listener = this.uiListener;
                    if (listener != null) {
                        listener.onSubmissionCompleted(task);
                        listener.onServerLog("FAILOVER: Submission #" + submissionId + " aborted (exceeded max retries)");
                    }
                    SubmissionAbortListener abortCb = this.abortListener;
                    if (abortCb != null) {
                        abortCb.onSubmissionAborted(task);
                    }
                });
            } else {
                logger.warn("FAILOVER TRIGGERED: Re-enqueuing in-flight submission #{} from crashed worker [{}] (attempt {})",
                        submissionId, workerId, retries);
                task.setVerdict(Verdict.PENDING);
                task.setWorkerId(null);
                queue.offerFirst(task);
                stateLock.notifyAll();
                final int retryAttempt = retries;
                postLockActions.add(() -> {
                    MasterUiListener listener = this.uiListener;
                    if (listener != null) {
                        listener.onSubmissionRequeued(task, workerId, retryAttempt);
                        listener.onServerLog("FAILOVER: Re-queued submission #" + submissionId
                                + " (Worker " + workerId + " died, retry " + retryAttempt + "/3)");
                    }
                });
            }
        }
    }

    private void runPostLockActions(List<Runnable> actions) {
        for (Runnable action : actions) {
            try {
                action.run();
            } catch (Exception e) {
                logger.error("Error executing post-failover action: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * Atomically verifies that {@code submissionId} is currently assigned to {@code workerId},
     * completes the in-flight tracking, and returns the worker to IDLE (unless already OFFLINE).
     *
     * @return true if this worker owned the submission and claimed completion; false if stale/split-brain
     */
    public boolean claimTaskCompletion(int submissionId, String workerId) {
        if (workerId == null) {
            return false;
        }
        synchronized (stateLock) {
            String assignedWorker = taskToWorkerMap.get(submissionId);
            if (!workerId.equals(assignedWorker)) {
                return false;
            }
            taskToWorkerMap.remove(submissionId);
            inFlightTasks.remove(submissionId);
            retryCounts.remove(submissionId);

            WorkerSession session = activeWorkers.get(workerId);
            if (session != null && session.status != WorkerStatus.OFFLINE) {
                session.status = WorkerStatus.IDLE;
                session.currentSubmissionId = null;
                stateLock.notifyAll();
            }
            return true;
        }
    }

    /**
     * Checks whether the given submission is still actively assigned to the specified worker.
     */
    public boolean isTaskAssignedToWorker(int submissionId, String workerId) {
        if (workerId == null) {
            return false;
        }
        synchronized (stateLock) {
            return workerId.equals(taskToWorkerMap.get(submissionId));
        }
    }

    /**
     * Returns the workerId currently owning the given in-flight submission, or null if none.
     */
    public String getAssignedWorker(int submissionId) {
        return taskToWorkerMap.get(submissionId);
    }

    /**
     * Returns the in-flight SubmissionDTO for the given submissionId, or null if not in-flight.
     */
    public SubmissionDTO getInFlightSubmission(int submissionId) {
        return inFlightTasks.get(submissionId);
    }

    /**
     * Called when a worker finishes judging a submission.
     */
    public void onTaskCompleted(int submissionId, String workerId) {
        synchronized (stateLock) {
            String assignedWorker = taskToWorkerMap.get(submissionId);
            if (assignedWorker == null || (workerId != null && workerId.equals(assignedWorker))) {
                taskToWorkerMap.remove(submissionId);
                inFlightTasks.remove(submissionId);
                retryCounts.remove(submissionId);
            }

            if (workerId != null) {
                WorkerSession session = activeWorkers.get(workerId);
                if (session != null && session.status != WorkerStatus.OFFLINE) {
                    if (session.currentSubmissionId == null || session.currentSubmissionId == submissionId) {
                        session.status = WorkerStatus.IDLE;
                        session.currentSubmissionId = null;
                        stateLock.notifyAll();
                    }
                }
            }
        }
    }

    /**
     * Selects an IDLE worker with the lowest CPU load, breaking ties by highest free RAM.
     */
    public WorkerSession pickBestIdleWorker() {
        synchronized (stateLock) {
            return pickBestIdleWorkerLocked();
        }
    }

    private WorkerSession pickBestIdleWorkerLocked() {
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
            SubmissionDTO submission = null;
            try {
                // Block until a submission is in the queue
                submission = queue.take();

                // Fetch hidden test cases from DB before reserving a worker
                ProblemDTO problem = problemDAO.getProblemById(submission.getProblemId(), true);
                if (problem == null) {
                    String errMsg = "Problem not found (id=" + submission.getProblemId() + ")";
                    logger.error("Cannot dispatch submission #{}: {}", submission.getId(), errMsg);
                    submission.setVerdict(Verdict.RE);
                    submission.setCompilerOutput(errMsg);
                    submissionDAO.updateVerdict(submission.getId(), Verdict.RE, 0, 0, errMsg, null);
                    MasterUiListener listener = this.uiListener;
                    if (listener != null) {
                        listener.onSubmissionCompleted(submission);
                    }
                    SubmissionAbortListener abortCb = this.abortListener;
                    if (abortCb != null) {
                        abortCb.onSubmissionAborted(submission);
                    }
                    continue;
                }
                List<TestCaseDTO> testCases = problem.getTestCases() != null ? problem.getTestCases() : List.of();

                // Atomically wait for and reserve the best IDLE worker
                WorkerSession targetWorker = null;
                synchronized (stateLock) {
                    while (running.get() && (targetWorker = pickBestIdleWorkerLocked()) == null) {
                        stateLock.wait(300);
                    }
                    if (!running.get() || targetWorker == null) {
                        queue.offerFirst(submission);
                        break;
                    }
                    targetWorker.status = WorkerStatus.BUSY;
                    targetWorker.currentSubmissionId = submission.getId();
                    submission.setVerdict(Verdict.RUNNING);
                    submission.setWorkerId(targetWorker.workerId);
                    inFlightTasks.put(submission.getId(), submission);
                    taskToWorkerMap.put(submission.getId(), targetWorker.workerId);
                }

                // Ownership transferred to inFlightTasks
                SubmissionDTO dispatched = submission;
                submission = null;

                logger.info("Dispatching submission #{} (problem {}) to worker [{}] (CPU: {}%)",
                        dispatched.getId(), dispatched.getProblemCode(), targetWorker.workerId, targetWorker.cpuLoad);

                MasterUiListener listener = this.uiListener;
                if (listener != null) {
                    listener.onSubmissionDispatched(dispatched.getId(), targetWorker.workerId);
                }

                int jobSizeBytes = (dispatched.getSourceCode() != null ? dispatched.getSourceCode().length() : 0)
                        + testCases.size() * 128 + 128;
                logPacket(
                        "RMI-CALL",
                        "Master:Dispatcher",
                        targetWorker.workerId + "(" + targetWorker.host + ":" + targetWorker.port + ")",
                        jobSizeBytes,
                        "submitJob(#" + dispatched.getId() + ")",
                        "worker=" + targetWorker.workerId + ", problem=" + problem.getCode() + ", tests=" + testCases.size()
                );

                try {
                    targetWorker.stub.submitJob(dispatched, problem, testCases);
                } catch (RemoteException re) {
                    logger.error("RMI dispatch error to worker [{}]: {}. Triggering failover...",
                            targetWorker.workerId, re.getMessage());
                    List<Runnable> failoverActions = new ArrayList<>();
                    synchronized (stateLock) {
                        if (activeWorkers.get(targetWorker.workerId) == targetWorker) {
                            targetWorker.status = WorkerStatus.OFFLINE;
                            targetWorker.currentSubmissionId = null;
                        }
                        handleWorkerDownLocked(targetWorker.workerId, failoverActions);
                    }
                    runPostLockActions(failoverActions);
                }

            } catch (InterruptedException ie) {
                if (submission != null) {
                    queue.offerFirst(submission);
                }
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                if (submission != null) {
                    queue.offerFirst(submission);
                }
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
