package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.common.dto.WorkerMetricsDTO;
import com.vku.pulseoj.common.enums.WorkerStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV4] UDP Heartbeat Telemetry Sender.
 * Gathers system CPU and RAM metrics via MXBean and periodically transmits telemetry
 * to Master on UDP port 8889 using a {@link ScheduledExecutorService}.
 */
public class UdpHeartbeatSender {

    private static final Logger logger = LoggerFactory.getLogger(UdpHeartbeatSender.class);

    public static final int HEARTBEAT_PORT = 8889;
    public static final int INTERVAL_MS = 2000;

    private final String workerId;
    private final String workerHost;
    private final int workerRmiPort;
    private final String masterHost;
    private final int heartbeatPort;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger completedJobs = new AtomicInteger(0);

    private volatile WorkerStatus currentStatus = WorkerStatus.IDLE;
    private volatile int activeJobs = 0;

    private volatile DatagramSocket socket;
    private volatile InetAddress targetAddress;
    private volatile ScheduledExecutorService scheduler;

    public UdpHeartbeatSender(String workerId, String workerHost, int workerRmiPort, String masterHost) {
        this(workerId, workerHost, workerRmiPort, masterHost, HEARTBEAT_PORT);
    }

    public UdpHeartbeatSender(String workerId, String workerHost, int workerRmiPort, String masterHost, int heartbeatPort) {
        this.workerId = Objects.requireNonNull(workerId, "workerId must not be null");
        this.workerHost = workerHost;
        this.workerRmiPort = workerRmiPort;
        this.masterHost = Objects.requireNonNull(masterHost, "masterHost must not be null");
        this.heartbeatPort = heartbeatPort;
    }

    public void setStatus(WorkerStatus status) {
        if (status != null) {
            this.currentStatus = status;
        }
    }

    public void incrementCompletedJobs() {
        this.completedJobs.incrementAndGet();
    }

    public void setActiveJobs(int count) {
        this.activeJobs = Math.max(0, count);
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            DatagramSocket newSocket = null;
            ScheduledExecutorService newScheduler = null;
            try {
                newSocket = new DatagramSocket();
                this.targetAddress = InetAddress.getByName(masterHost);
                this.socket = newSocket;

                newScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "UdpHeartbeatSender-" + workerId);
                    t.setDaemon(true);
                    return t;
                });
                this.scheduler = newScheduler;
                newScheduler.scheduleAtFixedRate(this::sendHeartbeatSafely, 0, INTERVAL_MS, TimeUnit.MILLISECONDS);
                logger.info("UdpHeartbeatSender started for worker [{}] -> {}:{}", workerId, masterHost, heartbeatPort);
            } catch (Exception e) {
                logger.error("Failed to start UdpHeartbeatSender for [{}] -> {}:{}: {}",
                        workerId, masterHost, heartbeatPort, e.getMessage());
                running.set(false);
                if (newScheduler != null) {
                    newScheduler.shutdownNow();
                }
                closeQuietly(newSocket);
                this.scheduler = null;
                this.socket = null;
            }
        }
    }

    public synchronized void stop() {
        running.set(false);
        ScheduledExecutorService activeScheduler = this.scheduler;
        this.scheduler = null;
        if (activeScheduler != null) {
            activeScheduler.shutdownNow();
            try {
                activeScheduler.awaitTermination(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        closeQuietly(this.socket);
        this.socket = null;
    }

    private void sendHeartbeatSafely() {
        if (!running.get()) {
            return;
        }
        DatagramSocket activeSocket = this.socket;
        if (activeSocket == null || activeSocket.isClosed()) {
            return;
        }
        try {
            WorkerMetricsDTO metrics = collectMetrics();

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
                oos.writeObject(metrics);
            }

            byte[] data = baos.toByteArray();
            InetAddress target = this.targetAddress != null ? this.targetAddress : InetAddress.getByName(masterHost);
            DatagramPacket packet = new DatagramPacket(data, data.length, target, heartbeatPort);
            activeSocket.send(packet);
        } catch (Exception e) {
            if (running.get()) {
                logger.debug("Heartbeat transmission error for [{}] -> {}:{}: {}",
                        workerId, masterHost, heartbeatPort, e.getMessage());
            }
        }
    }

    private WorkerMetricsDTO collectMetrics() {
        double cpuPercent = 0.0;
        long freeRamMb = 0;
        long totalRamMb = 0;

        try {
            OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
            cpuPercent = readCpuPercent(osBean);

            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOsBean) {
                long freeBytes = sunOsBean.getFreeMemorySize();
                long totalBytes = sunOsBean.getTotalMemorySize();
                if (totalBytes > 0) {
                    freeRamMb = Math.max(0L, freeBytes) / (1024L * 1024L);
                    totalRamMb = totalBytes / (1024L * 1024L);
                }
            }

            if (totalRamMb <= 0) {
                Runtime runtime = Runtime.getRuntime();
                freeRamMb = runtime.freeMemory() / (1024L * 1024L);
                totalRamMb = runtime.totalMemory() / (1024L * 1024L);
            }
        } catch (Exception e) {
            logger.debug("Metrics collection fallback for [{}]: {}", workerId, e.getMessage());
        }

        return new WorkerMetricsDTO(
                workerId,
                workerHost,
                workerRmiPort,
                currentStatus,
                Math.round(cpuPercent * 10.0) / 10.0,
                freeRamMb,
                totalRamMb,
                activeJobs,
                completedJobs.get()
        );
    }

    private static double readCpuPercent(OperatingSystemMXBean osBean) {
        double cpuPercent = -1.0;
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOsBean) {
            double load = sunOsBean.getCpuLoad();
            if (!Double.isNaN(load) && load >= 0.0) {
                cpuPercent = load * 100.0;
            }
        }
        if (cpuPercent < 0.0) {
            double loadAvg = osBean.getSystemLoadAverage();
            int cpus = Math.max(1, osBean.getAvailableProcessors());
            cpuPercent = loadAvg >= 0.0 ? (loadAvg / cpus) * 100.0 : 0.0;
        }
        if (Double.isNaN(cpuPercent) || cpuPercent < 0.0) {
            return 0.0;
        }
        return Math.min(100.0, cpuPercent);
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
