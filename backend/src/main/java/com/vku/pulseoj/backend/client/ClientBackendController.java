package com.vku.pulseoj.backend.client;

import com.vku.pulseoj.backend.discovery.UdpDiscoveryClient;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.LoginRequestDTO;
import com.vku.pulseoj.common.dto.LoginResponseDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.rmi.IMasterSubmissionService;
import com.vku.pulseoj.common.util.NetworkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * [TV3] Contestant Client Backend Controller.
 * Asynchronously interacts with Master Server via RMI and hosts the callback listener.
 * Wraps every network invocation in CompletableFuture to guarantee UI responsiveness.
 */
public class ClientBackendController {

    private static final Logger logger = LoggerFactory.getLogger(ClientBackendController.class);

    private volatile ExecutorService networkExecutor;

    private volatile IMasterSubmissionService masterService;
    private volatile ClientCallbackServiceImpl callbackService;
    private volatile ContestantDTO currentContestant;
    private volatile String clientHost;
    private volatile String lastMasterHost;
    private volatile int lastMasterPort;
    private volatile boolean isConnected = false;
    private volatile boolean callbackRegistered = false;

    private volatile ClientUiListener uiListener;

    public ClientBackendController() {
        this.networkExecutor = createNetworkExecutor();
    }

    private static ExecutorService createNetworkExecutor() {
        return Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "client-network-worker");
            t.setDaemon(true);
            return t;
        });
    }

    private synchronized ExecutorService getOrCreateExecutor() {
        if (networkExecutor == null || networkExecutor.isShutdown() || networkExecutor.isTerminated()) {
            networkExecutor = createNetworkExecutor();
        }
        return networkExecutor;
    }

    public void setUiListener(ClientUiListener listener) {
        this.uiListener = listener;
        ClientCallbackServiceImpl cb = this.callbackService;
        if (cb != null) {
            cb.setUiListener(listener);
        }
    }

    /**
     * Connects to Master Server RMI registry and prepares a fresh reverse RMI callback stub.
     */
    public CompletableFuture<Boolean> connectToMaster(String masterHost, int masterPort) {
        return CompletableFuture.supplyAsync(() -> connectToMasterInternal(masterHost, masterPort, false), getOrCreateExecutor());
    }

    private synchronized boolean connectToMasterInternal(String masterHost, int masterPort, boolean preserveContestant) {
        ClientCallbackServiceImpl oldCallback = this.callbackService;
        if (oldCallback != null) {
            if (this.callbackRegistered) {
                unregisterCallbackQuietly(this.masterService, this.currentContestant, oldCallback);
            }
            unexportQuietly(oldCallback);
            this.callbackService = null;
        }
        this.callbackRegistered = false;
        this.isConnected = false;
        this.masterService = null;
        if (!preserveContestant) {
            this.currentContestant = null;
        }

        if (masterHost == null || masterHost.isBlank() || masterPort <= 0 || masterPort > 65535) {
            notifyConnectionState(false, "Địa chỉ hoặc cổng Master không hợp lệ.");
            return false;
        }

        ClientCallbackServiceImpl newCallback = null;
        try {
            this.clientHost = NetworkUtils.configureRmiHostname();
            this.lastMasterHost = masterHost;
            this.lastMasterPort = masterPort;
            logger.info("Connecting to Master at {}:{}...", masterHost, masterPort);

            Registry registry = LocateRegistry.getRegistry(masterHost, masterPort);
            IMasterSubmissionService service = (IMasterSubmissionService) registry.lookup(IMasterSubmissionService.SERVICE_NAME);

            boolean alive = service.ping();
            if (!alive) {
                throw new RemoteException("Master did not respond to ping.");
            }

            newCallback = new ClientCallbackServiceImpl();
            ClientUiListener listener = this.uiListener;
            if (listener != null) {
                newCallback.setUiListener(listener);
            }

            this.masterService = service;
            this.callbackService = newCallback;
            this.isConnected = true;

            notifyConnectionState(true, "Đã kết nối Master (" + masterHost + ":" + masterPort + ")");
            return true;
        } catch (Exception e) {
            logger.error("Failed to connect to Master RMI at {}:{}: {}", masterHost, masterPort, e.getMessage());
            this.isConnected = false;
            this.callbackRegistered = false;
            this.masterService = null;
            unexportQuietly(newCallback != null ? newCallback : this.callbackService);
            this.callbackService = null;
            notifyConnectionState(false, "Lỗi kết nối: " + e.getMessage());
            return false;
        }
    }

    /**
     * Asynchronous login request. Upon success, immediately registers the reverse RMI
     * callback stub on Master so broadcasts and scoreboard updates arrive before submitting.
     */
    public CompletableFuture<LoginResponseDTO> loginAsync(String username, String password) {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            if (service == null) {
                return LoginResponseDTO.fail("Not connected to Master Server.");
            }
            try {
                LoginRequestDTO req = new LoginRequestDTO(username, password, clientHost);
                LoginResponseDTO resp = service.login(req);
                if (resp != null && resp.isSuccess() && resp.getContestant() != null) {
                    this.currentContestant = resp.getContestant();
                    registerCurrentCallback(service, resp.getContestant());
                }
                return resp != null ? resp : LoginResponseDTO.fail("Empty response from Master.");
            } catch (RemoteException re) {
                logger.error("Login RMI call failed ({}:{}): {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master khi đăng nhập: " + re.getMessage());
                return LoginResponseDTO.fail("Network error: " + re.getMessage());
            } catch (Exception e) {
                logger.error("Login call failed: {}", e.getMessage());
                return LoginResponseDTO.fail("Network error: " + e.getMessage());
            }
        }, getOrCreateExecutor());
    }

    /**
     * Reconnects to the last known Master Server and re-registers the contestant callback stub.
     */
    public CompletableFuture<Boolean> reconnectAsync() {
        return CompletableFuture.supplyAsync(() -> {
            String host = this.lastMasterHost;
            int port = this.lastMasterPort;
            ContestantDTO savedContestant = this.currentContestant;
            if (host == null || host.isBlank() || port <= 0) {
                notifyConnectionState(false, "Không có thông tin Master để kết nối lại.");
                return false;
            }
            boolean connected = connectToMasterInternal(host, port, true);
            if (!connected) {
                return false;
            }
            if (savedContestant != null) {
                registerCurrentCallback(this.masterService, savedContestant);
            }
            return this.isConnected && (savedContestant == null || this.callbackRegistered);
        }, getOrCreateExecutor());
    }

    private void registerCurrentCallback(IMasterSubmissionService service, ContestantDTO contestant) {
        ClientCallbackServiceImpl cb = this.callbackService;
        if (service == null || cb == null || contestant == null || contestant.getId() == null) {
            this.callbackRegistered = false;
            return;
        }
        try {
            service.registerCallback(contestant.getId(), cb);
            this.callbackRegistered = true;
            notifyConnectionState(true, "RMI Callback đã đăng ký (" + contestant.getUsername() + ")");
        } catch (RemoteException re) {
            this.callbackRegistered = false;
            logger.warn("Failed to register RMI callback for contestant #{} at {}:{}: {}",
                    contestant.getId(), lastMasterHost, lastMasterPort, re.getMessage());
            notifyConnectionState(false, "Không thể đăng ký RMI Callback: " + re.getMessage());
        }
    }

    /**
     * Asynchronously loads problem list from Master.
     */
    public CompletableFuture<List<ProblemDTO>> fetchProblemsAsync() {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            if (service == null) return List.of();
            try {
                List<ProblemDTO> problems = service.getAllProblems();
                return problems != null ? problems : List.of();
            } catch (RemoteException re) {
                logger.error("Failed to fetch problems from {}:{}: {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master: " + re.getMessage());
                return List.of();
            } catch (Exception e) {
                logger.error("Failed to fetch problems: {}", e.getMessage());
                return List.of();
            }
        }, getOrCreateExecutor());
    }

    /**
     * Asynchronously fetches the active contest window and submission lock state from Master.
     */
    public CompletableFuture<ContestStateDTO> fetchContestStateAsync() {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            if (service == null) {
                return null;
            }
            try {
                return service.getContestState();
            } catch (RemoteException re) {
                logger.error("Failed to fetch contest state from {}:{}: {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master: " + re.getMessage());
                return null;
            } catch (Exception e) {
                logger.error("Failed to fetch contest state: {}", e.getMessage());
                return null;
            }
        }, getOrCreateExecutor());
    }

    /**
     * Asynchronously submits code and passes the reverse RMI callback stub.
     */
    public CompletableFuture<SubmissionDTO> submitSolutionAsync(ProblemDTO problem, Language language, String sourceCode) {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            ContestantDTO contestant = this.currentContestant;
            ClientCallbackServiceImpl cb = this.callbackService;

            if (service == null) {
                throw new IllegalStateException("Not connected to Master Server.");
            }
            if (contestant == null) {
                throw new IllegalStateException("Not authenticated.");
            }

            try {
                SubmissionDTO sub = new SubmissionDTO(
                        null,
                        contestant.getId(),
                        contestant.getUsername(),
                        problem.getId(),
                        problem.getCode(),
                        language,
                        sourceCode
                );

                logger.info("Submitting code for [{}] ({}) to Master...", problem.getCode(), language);
                SubmissionDTO submitted = service.submitSolution(sub, cb);
                if (submitted == null) {
                    throw new IllegalStateException("Master returned null submission.");
                }
                if (cb != null) {
                    this.callbackRegistered = true;
                }
                return submitted;
            } catch (RemoteException re) {
                logger.error("Submission RMI failed ({}:{}): {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master khi nộp bài: " + re.getMessage());
                throw new RuntimeException("Submission failed: " + re.getMessage(), re);
            } catch (Exception e) {
                logger.error("Submission failed: {}", e.getMessage());
                throw new RuntimeException("Submission failed: " + e.getMessage(), e);
            }
        }, getOrCreateExecutor());
    }

    /**
     * Asynchronously queries current ICPC scoreboard.
     */
    public CompletableFuture<List<ScoreboardRowDTO>> fetchScoreboardAsync() {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            if (service == null) return List.of();
            try {
                List<ScoreboardRowDTO> board = service.getScoreboard();
                return board != null ? board : List.of();
            } catch (RemoteException re) {
                logger.error("Failed to fetch scoreboard from {}:{}: {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master: " + re.getMessage());
                return List.of();
            } catch (Exception e) {
                logger.error("Failed to fetch scoreboard: {}", e.getMessage());
                return List.of();
            }
        }, getOrCreateExecutor());
    }

    /**
     * Asynchronously queries submission history for current contestant.
     */
    public CompletableFuture<List<SubmissionDTO>> fetchSubmissionHistoryAsync() {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            ContestantDTO contestant = this.currentContestant;
            if (service == null || contestant == null || contestant.getId() == null) return List.of();
            try {
                List<SubmissionDTO> subs = service.getSubmissionsByContestant(contestant.getId());
                return subs != null ? subs : List.of();
            } catch (RemoteException re) {
                logger.error("Failed to fetch submission history from {}:{}: {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Mất kết nối Master: " + re.getMessage());
                return List.of();
            } catch (Exception e) {
                logger.error("Failed to fetch submission history: {}", e.getMessage());
                return List.of();
            }
        }, getOrCreateExecutor());
    }

    /**
     * Safety fallback used only when a judging callback watchdog expires with no progress.
     * Verifies Master reachability via ping() and fetches the submission's latest state.
     */
    public CompletableFuture<SubmissionDTO> recoverSubmissionStatusAsync(int submissionId) {
        return CompletableFuture.supplyAsync(() -> {
            IMasterSubmissionService service = this.masterService;
            if (service == null) {
                markDisconnected("Không có kết nối tới Master.");
                return null;
            }
            try {
                if (!service.ping()) {
                    markDisconnected("Master không phản hồi ping.");
                    return null;
                }
                return service.getSubmissionStatus(submissionId);
            } catch (RemoteException re) {
                logger.warn("Master unreachable during watchdog check ({}:{}): {}", lastMasterHost, lastMasterPort, re.getMessage());
                markDisconnected("Master ngừng phản hồi: " + re.getMessage());
                return null;
            } catch (Exception e) {
                logger.warn("Error recovering submission #{} status: {}", submissionId, e.getMessage());
                return null;
            }
        }, getOrCreateExecutor());
    }

    /**
     * UDP Auto-discovery of Master on LAN.
     */
    public CompletableFuture<UdpDiscoveryClient.DiscoveryResult> autoDiscoverMaster(int timeoutMs) {
        return CompletableFuture.supplyAsync(() -> UdpDiscoveryClient.discoverMaster(timeoutMs), getOrCreateExecutor());
    }

    public synchronized void disconnect() {
        IMasterSubmissionService service = this.masterService;
        ContestantDTO contestant = this.currentContestant;
        ClientCallbackServiceImpl cb = this.callbackService;

        if (cb != null && this.callbackRegistered) {
            unregisterCallbackQuietly(service, contestant, cb);
        }
        if (cb != null) {
            unexportQuietly(cb);
        }

        this.callbackService = null;
        this.callbackRegistered = false;
        this.isConnected = false;
        this.currentContestant = null;
        this.masterService = null;

        ExecutorService exec = this.networkExecutor;
        if (exec != null && !exec.isShutdown()) {
            exec.shutdownNow();
        }
    }

    /**
     * Runs disconnect() off the caller thread (safe to invoke from Swing EDT on window close).
     */
    public CompletableFuture<Void> disconnectAsync() {
        return CompletableFuture.runAsync(this::disconnect);
    }

    private void unregisterCallbackQuietly(IMasterSubmissionService service,
                                           ContestantDTO contestant,
                                           ClientCallbackServiceImpl cb) {
        if (service == null || contestant == null || contestant.getId() == null || cb == null) {
            return;
        }
        try {
            service.unregisterCallback(contestant.getId(), cb);
        } catch (Exception e) {
            logger.debug("Best-effort unregisterCallback failed for contestant #{}: {}", contestant.getId(), e.getMessage());
        }
    }

    private void unexportQuietly(ClientCallbackServiceImpl cb) {
        if (cb == null) {
            return;
        }
        try {
            UnicastRemoteObject.unexportObject(cb, true);
        } catch (Exception e) {
            logger.debug("Ignoring unexport error for callback stub: {}", e.getMessage());
        }
    }

    private void markDisconnected(String reason) {
        this.isConnected = false;
        this.callbackRegistered = false;
        notifyConnectionState(false, reason);
    }

    private void notifyConnectionState(boolean connected, String message) {
        ClientUiListener listener = this.uiListener;
        if (listener != null) {
            listener.onConnectionStateChanged(connected, message);
        }
    }

    public ContestantDTO getCurrentContestant() {
        return currentContestant;
    }

    public boolean isConnected() {
        return isConnected;
    }

    public boolean isCallbackRegistered() {
        return isConnected && callbackRegistered;
    }
}
