package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.backend.master.SubmissionDispatcher;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.WorkerMetricsDTO;
import com.vku.pulseoj.common.enums.WorkerStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.rmi.RemoteException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV4] UDP Heartbeat Watchdog & Failure Detector on Master Server.
 * Listens on UDP port 8889 for worker telemetry.
 * If a worker ceases heartbeats for >6 seconds, marks it OFFLINE and initiates failover.
 * When heartbeats resume for a previously timed-out worker, verifies its RMI stub and restores status cleanly.
 */
public class UdpHeartbeatWatchdog implements Runnable {

    private static final Logger logger = LoggerFactory.getLogger(UdpHeartbeatWatchdog.class);

    public static final int HEARTBEAT_PORT = 8889;
    public static final long TIMEOUT_THRESHOLD_MS = 6000; // 6 seconds threshold

    private static final ObjectInputFilter METRICS_DESERIALIZATION_FILTER = info -> {
        Class<?> clazz = info.serialClass();
        if (clazz == null) {
            return ObjectInputFilter.Status.UNDECIDED;
        }
        if (clazz == WorkerMetricsDTO.class
                || clazz == WorkerStatus.class
                || Enum.class.isAssignableFrom(clazz)
                || Number.class.isAssignableFrom(clazz)
                || clazz == String.class) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.REJECTED;
    };

    private final SubmissionDispatcher dispatcher;
    private final int listenPort;
    private final long timeoutThresholdMs;
    private final Map<String, WorkerMetricsDTO> latestMetrics = new ConcurrentHashMap<>();
    private final Set<String> timedOutWorkers = ConcurrentHashMap.newKeySet();
    private final Set<String> recoveryInProgress = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final NetworkPacketLogger packetLogger = new NetworkPacketLogger();

    private volatile DatagramSocket socket;
    private volatile Thread receiverThread;
    private volatile ScheduledExecutorService watchdogScheduler;
    private volatile ExecutorService recoveryExecutor;
    private volatile ClusterMonitorListener monitorListener;

    public UdpHeartbeatWatchdog(SubmissionDispatcher dispatcher) {
        this(dispatcher, HEARTBEAT_PORT, TIMEOUT_THRESHOLD_MS);
    }

    public UdpHeartbeatWatchdog(SubmissionDispatcher dispatcher, int listenPort) {
        this(dispatcher, listenPort, TIMEOUT_THRESHOLD_MS);
    }

    public UdpHeartbeatWatchdog(SubmissionDispatcher dispatcher, int listenPort, long timeoutThresholdMs) {
        this.dispatcher = dispatcher;
        this.listenPort = listenPort;
        this.timeoutThresholdMs = Math.max(100L, timeoutThresholdMs);
    }

    public void setMonitorListener(ClusterMonitorListener listener) {
        this.monitorListener = listener;
        this.packetLogger.setMonitorListener(listener);
    }

    public NetworkPacketLogger getPacketLogger() {
        return packetLogger;
    }

    public int getBoundPort() {
        DatagramSocket current = this.socket;
        if (current != null && !current.isClosed()) {
            return current.getLocalPort();
        }
        return listenPort;
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            DatagramSocket boundSocket = null;
            ScheduledExecutorService newWatchdogScheduler = null;
            ExecutorService newRecoveryExecutor = null;
            try {
                boundSocket = new DatagramSocket(null);
                boundSocket.setReuseAddress(true);
                boundSocket.bind(new InetSocketAddress(listenPort));
                this.socket = boundSocket;

                AtomicInteger recoveryThreadSeq = new AtomicInteger(1);
                ThreadPoolExecutor pool = new ThreadPoolExecutor(
                        4, 4, 30L, TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "UdpHeartbeatRecovery-" + recoveryThreadSeq.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        }
                );
                pool.allowCoreThreadTimeOut(true);
                newRecoveryExecutor = pool;
                this.recoveryExecutor = newRecoveryExecutor;

                long checkIntervalMs = Math.min(1000L, Math.max(50L, timeoutThresholdMs / 3));
                newWatchdogScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "UdpHeartbeatWatchdog-Timer");
                    t.setDaemon(true);
                    return t;
                });
                this.watchdogScheduler = newWatchdogScheduler;

                Thread rxThread = new Thread(this, "UdpHeartbeatReceiver-Thread");
                rxThread.setDaemon(true);
                this.receiverThread = rxThread;
                rxThread.start();

                newWatchdogScheduler.scheduleAtFixedRate(this::checkWorkerTimeouts, checkIntervalMs, checkIntervalMs, TimeUnit.MILLISECONDS);

                logger.info("UdpHeartbeatWatchdog active on port {} (timeout={} ms)",
                        boundSocket.getLocalPort(), timeoutThresholdMs);
            } catch (Exception e) {
                logger.error("Failed to start UdpHeartbeatWatchdog on port {}: {}", listenPort, e.getMessage());
                running.set(false);
                if (newWatchdogScheduler != null) {
                    newWatchdogScheduler.shutdownNow();
                }
                if (newRecoveryExecutor != null) {
                    newRecoveryExecutor.shutdownNow();
                }
                closeQuietly(boundSocket);
                this.socket = null;
                this.watchdogScheduler = null;
                this.recoveryExecutor = null;
                this.receiverThread = null;
            }
        }
    }

    public synchronized void stop() {
        running.set(false);
        closeQuietly(this.socket);
        this.socket = null;

        ScheduledExecutorService activeScheduler = this.watchdogScheduler;
        this.watchdogScheduler = null;
        if (activeScheduler != null) {
            activeScheduler.shutdownNow();
            try {
                activeScheduler.awaitTermination(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        ExecutorService activeRecovery = this.recoveryExecutor;
        this.recoveryExecutor = null;
        if (activeRecovery != null) {
            activeRecovery.shutdownNow();
            try {
                activeRecovery.awaitTermination(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        Thread rxThread = this.receiverThread;
        this.receiverThread = null;
        if (rxThread != null) {
            rxThread.interrupt();
            if (!Thread.currentThread().equals(rxThread)) {
                try {
                    rxThread.join(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        recoveryInProgress.clear();
    }

    @Override
    public void run() {
        byte[] buffer = new byte[4096];
        while (running.get()) {
            DatagramSocket activeSocket = this.socket;
            if (activeSocket == null || activeSocket.isClosed()) {
                break;
            }
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                activeSocket.receive(packet);
                processHeartbeatPacket(packet, activeSocket.getLocalPort());
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                logger.debug("Heartbeat socket read error on port {}: {}", listenPort, e.getMessage());
            }
        }
    }

    private void processHeartbeatPacket(DatagramPacket packet, int localPort) {
        String senderAddr = packet.getAddress() != null
                ? packet.getAddress().getHostAddress() + ":" + packet.getPort()
                : "unknown";

        try (ByteArrayInputStream bais = new ByteArrayInputStream(packet.getData(), packet.getOffset(), packet.getLength());
             ObjectInputStream ois = new ObjectInputStream(bais)) {
            ois.setObjectInputFilter(METRICS_DESERIALIZATION_FILTER);
            Object obj = ois.readObject();
            if (!(obj instanceof WorkerMetricsDTO metrics)) {
                logger.debug("Ignoring unexpected object type on heartbeat port {} from {}", localPort, senderAddr);
                return;
            }
            if (metrics.getWorkerId() == null || metrics.getWorkerId().isBlank()) {
                logger.debug("Ignoring heartbeat with missing workerId from {}", senderAddr);
                return;
            }
            if (metrics.getStatus() == null) {
                metrics.setStatus(WorkerStatus.IDLE);
            }

            String workerId = metrics.getWorkerId();
            metrics.setLastHeartbeatTimestamp(System.currentTimeMillis());

            packetLogger.log(new NetworkPacketLogDTO(
                    "UDP-HEARTBEAT",
                    senderAddr,
                    "Master:" + localPort,
                    packet.getLength(),
                    "Heartbeat from [" + workerId + "]",
                    String.format("Status: %s | CPU: %.1f%% | RAM Free: %dMB",
                            metrics.getStatus(), metrics.getCpuLoadPercent(), metrics.getFreeRamMb())
            ));

            SubmissionDispatcher.WorkerSession session = null;
            if (dispatcher != null) {
                dispatcher.updateWorkerMetrics(workerId, metrics.getCpuLoadPercent(), metrics.getFreeRamMb());
                session = dispatcher.getActiveWorkers().get(workerId);
            }

            if (session != null && session.status == WorkerStatus.OFFLINE) {
                handleOfflineWorkerHeartbeat(workerId, metrics);
                return;
            }

            latestMetrics.put(workerId, metrics);
            timedOutWorkers.remove(workerId);
            notifyMetricsReceived(workerId, metrics);
        } catch (Exception e) {
            logger.debug("Malformed or rejected heartbeat packet on port {} from {}: {}",
                    localPort, senderAddr, e.getMessage());
        }
    }

    private void handleOfflineWorkerHeartbeat(String workerId, WorkerMetricsDTO metrics) {
        // Only recover an OFFLINE worker when it explicitly reports IDLE (never BUSY)
        if (metrics.getStatus() != WorkerStatus.IDLE) {
            markMetricsOfflineIfNeeded(workerId);
            logger.debug("Ignoring non-IDLE ({}) heartbeat for OFFLINE worker [{}]; keeping OFFLINE.",
                    metrics.getStatus(), workerId);
            return;
        }

        // Verify the registered RMI stub asynchronously OFF the UDP receiver thread
        ExecutorService exec = this.recoveryExecutor;
        if (exec == null || exec.isShutdown()) {
            return;
        }
        if (!recoveryInProgress.add(workerId)) {
            return;
        }

        exec.submit(() -> {
            try {
                if (!running.get()) {
                    return;
                }
                SubmissionDispatcher.WorkerSession currentSession = dispatcher.getActiveWorkers().get(workerId);
                if (currentSession == null || currentSession.status != WorkerStatus.OFFLINE) {
                    return;
                }
                if (currentSession.stub != null && currentSession.stub.ping()) {
                    if (!running.get()) {
                        return;
                    }
                    dispatcher.updateWorkerStatus(workerId, WorkerStatus.IDLE);
                    metrics.setLastHeartbeatTimestamp(System.currentTimeMillis());
                    latestMetrics.put(workerId, metrics);
                    timedOutWorkers.remove(workerId);
                    notifyMetricsReceived(workerId, metrics);
                    logger.info("Worker [{}] heartbeat resumed after timeout; RMI ping succeeded, status restored to IDLE.",
                            workerId);
                } else {
                    logger.warn("Worker [{}] heartbeat resumed, but RMI ping returned false; keeping OFFLINE until re-registration.",
                            workerId);
                    markMetricsOfflineIfNeeded(workerId);
                }
            } catch (RemoteException re) {
                logger.warn("Worker [{}] heartbeat resumed after timeout, but RMI stub unreachable ({}); worker must re-register via RMI.",
                        workerId, re.getMessage());
                markMetricsOfflineIfNeeded(workerId);
            } catch (Exception e) {
                logger.warn("Unexpected error verifying recovered worker [{}]: {}", workerId, e.getMessage());
                markMetricsOfflineIfNeeded(workerId);
            } finally {
                recoveryInProgress.remove(workerId);
            }
        });
    }

    private void notifyMetricsReceived(String workerId, WorkerMetricsDTO metrics) {
        ClusterMonitorListener listener = this.monitorListener;
        if (listener != null) {
            try {
                listener.onWorkerMetricsReceived(metrics);
            } catch (Exception listenerEx) {
                logger.debug("Monitor listener error on metrics update for [{}]: {}",
                        workerId, listenerEx.getMessage());
            }
        }
    }

    private void markMetricsOfflineIfNeeded(String workerId) {
        AtomicBoolean transitioned = new AtomicBoolean(false);
        latestMetrics.computeIfPresent(workerId, (id, current) -> {
            if (current.getStatus() != WorkerStatus.OFFLINE) {
                current.setStatus(WorkerStatus.OFFLINE);
                transitioned.set(true);
            }
            timedOutWorkers.add(id);
            return current;
        });
        if (transitioned.get()) {
            ClusterMonitorListener listener = this.monitorListener;
            if (listener != null) {
                try {
                    listener.onWorkerTimeout(workerId);
                } catch (Exception ignored) {
                    // Keep watchdog resilient to listener errors
                }
            }
        }
    }

    private void checkWorkerTimeouts() {
        if (!running.get()) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            for (String workerId : latestMetrics.keySet()) {
                AtomicBoolean transitionedToOffline = new AtomicBoolean(false);
                long[] elapsedHolder = new long[1];
                latestMetrics.computeIfPresent(workerId, (id, current) -> {
                    if (current.getStatus() != WorkerStatus.OFFLINE) {
                        long elapsed = now - current.getLastHeartbeatTimestamp();
                        if (elapsed > timeoutThresholdMs) {
                            current.setStatus(WorkerStatus.OFFLINE);
                            timedOutWorkers.add(id);
                            elapsedHolder[0] = elapsed;
                            transitionedToOffline.set(true);
                        }
                    }
                    return current;
                });

                if (transitionedToOffline.get()) {
                    logger.warn("WATCHDOG ALERT: Worker [{}] missed heartbeat for {} ms (> {} ms). Marking OFFLINE.",
                            workerId, elapsedHolder[0], timeoutThresholdMs);

                    if (dispatcher != null) {
                        dispatcher.updateWorkerStatus(workerId, WorkerStatus.OFFLINE);
                    }

                    ClusterMonitorListener listener = this.monitorListener;
                    if (listener != null) {
                        try {
                            listener.onWorkerTimeout(workerId);
                        } catch (Exception listenerEx) {
                            logger.debug("Monitor listener error on timeout for [{}]: {}",
                                    workerId, listenerEx.getMessage());
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Watchdog timeout check error: {}", e.getMessage());
        }
    }

    public Map<String, WorkerMetricsDTO> getLatestMetrics() {
        return latestMetrics;
    }

    private static void closeQuietly(DatagramSocket s) {
        if (s != null && !s.isClosed()) {
            try {
                s.close();
            } catch (Exception ignored) {
                // Best-effort socket cleanup
            }
        }
    }
}
