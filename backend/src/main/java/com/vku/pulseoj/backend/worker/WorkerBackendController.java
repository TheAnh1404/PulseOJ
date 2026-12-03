package com.vku.pulseoj.backend.worker;

import com.vku.pulseoj.backend.discovery.UdpDiscoveryClient;
import com.vku.pulseoj.backend.discovery.UdpHeartbeatSender;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IMasterClusterService;
import com.vku.pulseoj.common.util.NetworkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.UUID;

/**
 * [TV2] Worker Node Backend Controller.
 * Manages discovery, RMI registration into the Master cluster, and telemetry heartbeat sender.
 */
public class WorkerBackendController {

    private static final Logger logger = LoggerFactory.getLogger(WorkerBackendController.class);

    public record MasterDiscoveryResult(boolean found, String masterHost, int masterRmiPort, String message) {}

    private final String workerId;
    private volatile String workerHost;
    private volatile int workerRmiPort = 0;

    private volatile JudgeWorkerServiceImpl workerService;
    private IMasterClusterService masterClusterService;
    private UdpHeartbeatSender heartbeatSender;

    private volatile boolean isConnected = false;
    private volatile boolean demoSlowMode = true;
    private volatile WorkerUiListener uiListener;

    public WorkerBackendController() {
        this.workerId = "Worker-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    public WorkerBackendController(String workerId) {
        this.workerId = workerId;
    }

    public void setDemoSlowMode(boolean enabled) {
        this.demoSlowMode = enabled;
        JudgeWorkerServiceImpl service = this.workerService;
        if (service != null) {
            service.setDemoSlowMode(enabled);
        }
    }

    public boolean isDemoSlowMode() {
        return demoSlowMode;
    }

    public void setUiListener(WorkerUiListener listener) {
        this.uiListener = listener;
        JudgeWorkerServiceImpl service = this.workerService;
        if (service != null) {
            service.setUiListener(listener);
        }
    }

    /**
     * Connects to Master using specified host and port (or discovered via UDP).
     */
    public synchronized boolean connectToMaster(String masterHost, int masterRmiPort) {
        if (masterHost == null || masterHost.isBlank() || masterRmiPort < 1 || masterRmiPort > 65535) {
            logger.warn("Invalid Master target {}:{}", masterHost, masterRmiPort);
            notifyConsole("Invalid Master host/port: " + masterHost + ":" + masterRmiPort);
            return false;
        }

        if (isConnected) {
            disconnect();
        } else {
            cleanupResources();
        }

        String trimmedHost = masterHost.trim();
        try {
            this.workerHost = NetworkUtils.configureRmiHostname();

            logger.info("Looking up Master Cluster Service at {}:{}...", trimmedHost, masterRmiPort);
            Registry masterRegistry = LocateRegistry.getRegistry(trimmedHost, masterRmiPort);
            masterClusterService = (IMasterClusterService) masterRegistry.lookup(IMasterClusterService.SERVICE_NAME);

            // Create and export worker RMI service, capturing the real bound TCP port
            workerService = new JudgeWorkerServiceImpl(workerId);
            workerService.setDemoSlowMode(demoSlowMode);
            workerService.setMasterClusterService(masterClusterService);
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                workerService.setUiListener(listener);
            }

            this.workerRmiPort = workerService.getExportedPort();

            // Prepare UDP Heartbeat telemetry with real exported RMI port (started only after registration succeeds)
            heartbeatSender = new UdpHeartbeatSender(workerId, workerHost, workerRmiPort, trimmedHost);
            workerService.setHeartbeatSender(heartbeatSender);

            // Register with Master
            boolean registered = masterClusterService.registerWorker(workerId, workerHost, workerRmiPort, workerService);
            if (registered) {
                heartbeatSender.start();
                isConnected = true;
                logger.info("Worker [{}] ({}:{}) successfully registered with Master!", workerId, workerHost, workerRmiPort);
                if (listener != null) {
                    listener.onSandboxConsoleOutput("Worker [" + workerId + "] (" + workerHost + ":" + workerRmiPort
                            + ") connected to Master (" + trimmedHost + ":" + masterRmiPort + ")");
                    listener.onWorkerStatusChanged(WorkerStatus.IDLE);
                }
                return true;
            }

            logger.warn("Master at {}:{} rejected registration for worker [{}].", trimmedHost, masterRmiPort, workerId);
            notifyConsole("Master rejected worker registration.");
            cleanupResources();
        } catch (Exception e) {
            logger.error("Failed to connect worker to Master ({}:{}): {}", trimmedHost, masterRmiPort, e.getMessage(), e);
            notifyConsole("Connection failed (" + trimmedHost + ":" + masterRmiPort + "): " + e.getMessage());
            cleanupResources();
        }
        return false;
    }

    /**
     * Attempts automatic discovery of Master Server on LAN via UDP broadcast.
     * Exposes a controller-level record so UI classes do not depend on backend.discovery directly.
     */
    public MasterDiscoveryResult discoverMaster(int timeoutMs) {
        UdpDiscoveryClient.DiscoveryResult result = UdpDiscoveryClient.discoverMaster(timeoutMs);
        return new MasterDiscoveryResult(result.found(), result.masterHost(), result.masterRmiPort(), result.message());
    }

    /**
     * @deprecated Prefer {@link #discoverMaster(int)} to avoid leaking discovery layer types to UI.
     */
    @Deprecated
    public UdpDiscoveryClient.DiscoveryResult autoDiscoverMaster(int timeoutMs) {
        return UdpDiscoveryClient.discoverMaster(timeoutMs);
    }

    /**
     * Graceful disconnect from Master.
     */
    public synchronized void disconnect() {
        boolean wasConnected = isConnected;
        if (wasConnected && masterClusterService != null) {
            try {
                masterClusterService.unregisterWorker(workerId);
            } catch (Exception e) {
                logger.debug("Best-effort unregisterWorker failed for [{}]: {}", workerId, e.getMessage());
            }
        }

        cleanupResources();
        if (wasConnected) {
            logger.info("Worker [{}] disconnected gracefully.", workerId);
            WorkerUiListener listener = this.uiListener;
            if (listener != null) {
                listener.onSandboxConsoleOutput("Worker [" + workerId + "] disconnected from Master.");
                listener.onWorkerStatusChanged(WorkerStatus.OFFLINE);
            }
        }
    }

    /**
     * Simulates an abrupt Worker crash (stops heartbeat and drops RMI immediately)
     * to demonstrate Master failover and task re-queueing.
     */
    public synchronized void simulateCrash() {
        logger.warn("SIMULATING WORKER CRASH for [{}]!", workerId);
        WorkerUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onSandboxConsoleOutput(">>> CRASH SIMULATION: Worker killed abruptly. Heartbeat stopped. <<<");
            listener.onWorkerStatusChanged(WorkerStatus.OFFLINE);
        }
        cleanupResources();
    }

    private void cleanupResources() {
        if (heartbeatSender != null) {
            heartbeatSender.stop();
            heartbeatSender = null;
        }
        masterClusterService = null;
        if (workerService != null) {
            workerService.setMasterClusterService(null);
            workerService.shutdown();
            try {
                UnicastRemoteObject.unexportObject(workerService, true);
            } catch (Exception e) {
                logger.trace("Worker service already unexported for [{}]: {}", workerId, e.getMessage());
            }
            workerService = null;
        }
        workerRmiPort = 0;
        isConnected = false;
    }

    private void notifyConsole(String msg) {
        WorkerUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onSandboxConsoleOutput(msg);
        }
    }

    public String getWorkerId() {
        return workerId;
    }

    public int getWorkerRmiPort() {
        return workerRmiPort;
    }

    public boolean isConnected() {
        return isConnected;
    }
}
