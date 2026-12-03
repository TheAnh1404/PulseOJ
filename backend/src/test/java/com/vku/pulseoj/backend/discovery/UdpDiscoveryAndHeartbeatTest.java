package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.backend.db.ProblemDAO;
import com.vku.pulseoj.backend.db.SubmissionDAO;
import com.vku.pulseoj.backend.master.SubmissionDispatcher;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.dto.WorkerMetricsDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import com.vku.pulseoj.common.enums.WorkerStatus;
import com.vku.pulseoj.common.rmi.IJudgeWorkerService;
import com.vku.pulseoj.common.util.NetworkUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.rmi.RemoteException;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [TV4] Integration & unit tests for UDP LAN Auto-Discovery (:8888),
 * UDP Heartbeat Telemetry (:8889), Watchdog Timeout & Recovery, NetworkUtils filtering,
 * NetworkPacketLogger, and StressTestGenerator.
 */
public class UdpDiscoveryAndHeartbeatTest {

    @Test
    @DisplayName("1. UDP Discovery Client discovers Master IP & RMI Port via broadcast on port 8888")
    void testUdpDiscoveryBroadcastAndResponse() {
        List<NetworkPacketLogDTO> capturedPackets = new CopyOnWriteArrayList<>();
        UdpDiscoveryServer server = new UdpDiscoveryServer("192.168.1.99", 1099);
        server.setMonitorListener(new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}

            @Override
            public void onWorkerTimeout(String workerId) {}

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {
                capturedPackets.add(packetLog);
            }
        });

        try {
            server.start();
            UdpDiscoveryClient.DiscoveryResult result = UdpDiscoveryClient.discoverMaster(1500);

            assertTrue(result.found(), "Master Server must be discovered via UDP broadcast");
            assertEquals("192.168.1.99", result.masterHost());
            assertEquals(1099, result.masterRmiPort());
            assertFalse(capturedPackets.isEmpty(), "Inspector listener must capture UDP-DISCOVERY packets");
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("2. UDP Heartbeat Sender transmits WorkerMetricsDTO to Watchdog on port 8889")
    void testUdpHeartbeatTelemetryDelivery() throws Exception {
        SubmissionDispatcher dispatcher = new SubmissionDispatcher(new ProblemDAO(), new SubmissionDAO());
        UdpHeartbeatWatchdog watchdog = new UdpHeartbeatWatchdog(dispatcher);

        CountDownLatch metricsLatch = new CountDownLatch(1);
        watchdog.setMonitorListener(new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {
                if ("Worker-UDP-01".equals(metrics.getWorkerId())) {
                    metricsLatch.countDown();
                }
            }

            @Override
            public void onWorkerTimeout(String workerId) {}

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {}
        });

        UdpHeartbeatSender sender = new UdpHeartbeatSender("Worker-UDP-01", "127.0.0.1", 1100, "127.0.0.1");
        sender.setStatus(WorkerStatus.IDLE);

        try {
            watchdog.start();
            sender.start();

            boolean received = metricsLatch.await(3, TimeUnit.SECONDS);
            assertTrue(received, "Watchdog must receive UDP Heartbeat within 3 seconds");

            WorkerMetricsDTO stored = watchdog.getLatestMetrics().get("Worker-UDP-01");
            assertNotNull(stored);
            assertEquals(WorkerStatus.IDLE, stored.getStatus());
            assertTrue(stored.getTotalRamMb() > 0, "Total physical RAM must be reported (> 0 MB)");
            assertTrue(stored.getCpuLoadPercent() >= 0.0 && stored.getCpuLoadPercent() <= 100.0,
                    "CPU load percentage must be within [0, 100]");
        } finally {
            sender.stop();
            watchdog.stop();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("3. Watchdog marks silent worker OFFLINE (>6000ms) and triggers Dispatcher failover")
    void testWatchdogTimeoutTriggersOfflineAndFailover() throws Exception {
        SubmissionDispatcher dispatcher = new SubmissionDispatcher(new ProblemDAO(), new SubmissionDAO());
        UdpHeartbeatWatchdog watchdog = new UdpHeartbeatWatchdog(dispatcher);

        CountDownLatch timeoutLatch = new CountDownLatch(1);
        watchdog.setMonitorListener(new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}

            @Override
            public void onWorkerTimeout(String workerId) {
                if ("Worker-Dead-01".equals(workerId)) {
                    timeoutLatch.countDown();
                }
            }

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {}
        });

        // Register dummy worker and place an in-flight submission on it
        dispatcher.registerWorker("Worker-Dead-01", "127.0.0.1", 1105, new IJudgeWorkerService() {
            @Override
            public void submitJob(SubmissionDTO s, ProblemDTO p, List<TestCaseDTO> t) throws RemoteException {}
            @Override
            public WorkerStatus getStatus() throws RemoteException { return WorkerStatus.BUSY; }
            @Override
            public void abortJob(int submissionId) throws RemoteException {}
            @Override
            public boolean ping() throws RemoteException { return true; }
        });

        SubmissionDTO inFlightSub = new SubmissionDTO(5001, 1, "student01", 1, "TWO_SUM", Language.JAVA, "class Main {}");
        var inFlightField = SubmissionDispatcher.class.getDeclaredField("inFlightTasks");
        inFlightField.setAccessible(true);
        ((java.util.Map<Integer, SubmissionDTO>) inFlightField.get(dispatcher)).put(inFlightSub.getId(), inFlightSub);

        var taskWorkerField = SubmissionDispatcher.class.getDeclaredField("taskToWorkerMap");
        taskWorkerField.setAccessible(true);
        ((java.util.Map<Integer, String>) taskWorkerField.get(dispatcher)).put(inFlightSub.getId(), "Worker-Dead-01");

        // Pre-populate stale heartbeat metric (7 seconds ago -> exceeds 6000ms threshold)
        WorkerMetricsDTO staleMetrics = new WorkerMetricsDTO(
                "Worker-Dead-01", "127.0.0.1", 1105, WorkerStatus.BUSY, 25.0, 1024, 4096, 1, 0
        );
        staleMetrics.setLastHeartbeatTimestamp(System.currentTimeMillis() - 7000L);
        watchdog.getLatestMetrics().put("Worker-Dead-01", staleMetrics);

        try {
            watchdog.start();
            boolean timedOut = timeoutLatch.await(3, TimeUnit.SECONDS);
            assertTrue(timedOut, "Watchdog timer must detect stale worker and invoke onWorkerTimeout");

            assertEquals(WorkerStatus.OFFLINE, staleMetrics.getStatus(), "Worker status must transition to OFFLINE");
            assertEquals(1, dispatcher.getQueueSize(), "In-flight submission must be recovered back to pending queue");
            assertEquals(Verdict.PENDING, inFlightSub.getVerdict());
        } finally {
            watchdog.stop();
        }
    }

    @Test
    @DisplayName("4. UDP Discovery ignores irrelevant & malformed packets until valid Master response or timeout")
    void testUdpDiscoveryIgnoresJunkPacketsAndHandlesTimeout() throws Exception {
        // 4a. Timeout when no server is listening on an ephemeral port
        int unusedPort;
        try (DatagramSocket probe = new DatagramSocket(0)) {
            unusedPort = probe.getLocalPort();
        }
        UdpDiscoveryClient.DiscoveryResult timeoutResult = UdpDiscoveryClient.discoverMaster(250, unusedPort);
        assertFalse(timeoutResult.found(), "Discovery must return found=false on timeout");

        // 4b. Mock server replies first with noise + malformed responses, then a valid response
        try (DatagramSocket mockServer = new DatagramSocket(0)) {
            int mockPort = mockServer.getLocalPort();
            Thread responder = new Thread(() -> {
                try {
                    byte[] buf = new byte[512];
                    DatagramPacket req = new DatagramPacket(buf, buf.length);
                    mockServer.receive(req);

                    sendText(mockServer, req.getAddress(), req.getPort(), "RANDOM_NOISE_PACKET");
                    sendText(mockServer, req.getAddress(), req.getPort(), "PULSE_DISCOVERY_RESP|192.168.1.50|not_a_port");
                    sendText(mockServer, req.getAddress(), req.getPort(), "PULSE_DISCOVERY_RESP||1099");
                    sendText(mockServer, req.getAddress(), req.getPort(), "PULSE_DISCOVERY_RESP|192.168.1.50|99999");
                    sendText(mockServer, req.getAddress(), req.getPort(), "PULSE_DISCOVERY_RESP|192.168.1.50|1099");
                } catch (Exception ignored) {
                    // Mock responder exits on socket close
                }
            }, "MockJunkDiscoveryResponder");
            responder.setDaemon(true);
            responder.start();

            UdpDiscoveryClient.DiscoveryResult result = UdpDiscoveryClient.discoverMaster(1500, mockPort);
            assertTrue(result.found(), "Discovery client must ignore junk/malformed packets and accept valid response");
            assertEquals("192.168.1.50", result.masterHost());
            assertEquals(1099, result.masterRmiPort());
        }

        // 4c. Direct parser validation
        assertNull(UdpDiscoveryClient.parseDiscoveryResponse(null));
        assertNull(UdpDiscoveryClient.parseDiscoveryResponse("GARBAGE"));
        assertNull(UdpDiscoveryClient.parseDiscoveryResponse("PULSE_DISCOVERY_RESP|10.0.0.2"));
        assertNull(UdpDiscoveryClient.parseDiscoveryResponse("PULSE_DISCOVERY_RESP|10.0.0.2|0"));
        assertNull(UdpDiscoveryClient.parseDiscoveryResponse("PULSE_DISCOVERY_RESP|10.0.0.2|abc"));
    }

    @Test
    @DisplayName("5. NetworkUtils filters macOS/virtual adapters and includes subnet directed + limited broadcasts")
    void testNetworkUtilsFilteringAndBroadcasts() throws Exception {
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("utun3", "utun3"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("awdl0", "awdl0"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("llw0", "llw0"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("bridge0", "bridge0"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("tun0", "tun0"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("tap1", "tap1"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("veth9a2b", "veth9a2b"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("eth1", "Docker NAT Adapter"));
        assertTrue(NetworkUtils.isVirtualOrIgnoredInterface("en4", "VMware Virtual Ethernet"));

        assertFalse(NetworkUtils.isVirtualOrIgnoredInterface("en0", "Wi-Fi"));
        assertFalse(NetworkUtils.isVirtualOrIgnoredInterface("eth0", "Realtek PCIe GbE Family Controller"));
        assertFalse(NetworkUtils.isVirtualOrIgnoredInterface("wlan0", "Intel Wireless-AC"));

        String lanIp = NetworkUtils.getLocalLanIpv4();
        assertNotNull(lanIp);
        assertFalse(lanIp.isBlank());

        List<InetAddress> broadcasts = NetworkUtils.getBroadcastAddresses();
        assertFalse(broadcasts.isEmpty());
        assertTrue(broadcasts.contains(InetAddress.getByName("255.255.255.255")),
                "Broadcast list must include 255.255.255.255");
        assertEquals(broadcasts.size(), Set.copyOf(broadcasts).size(),
                "Broadcast list must not contain duplicates");
    }

    @Test
    @DisplayName("6. Watchdog ignores corrupt & disallowed serialized UDP packets and keeps running")
    void testWatchdogIgnoresMalformedAndDisallowedPackets() throws Exception {
        SubmissionDispatcher dispatcher = new SubmissionDispatcher(new ProblemDAO(), new SubmissionDAO());
        UdpHeartbeatWatchdog watchdog = new UdpHeartbeatWatchdog(dispatcher, 0, 5000L);
        CountDownLatch validLatch = new CountDownLatch(1);

        watchdog.setMonitorListener(new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {
                if ("Worker-Healthy".equals(metrics.getWorkerId())) {
                    validLatch.countDown();
                }
            }

            @Override
            public void onWorkerTimeout(String workerId) {}

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {}
        });

        try {
            watchdog.start();
            int port = watchdog.getBoundPort();
            assertTrue(port > 0);

            try (DatagramSocket senderSocket = new DatagramSocket()) {
                InetAddress localhost = InetAddress.getByName("127.0.0.1");

                // 1. Corrupt random bytes
                byte[] corrupt = "NOT_JAVA_SERIALIZED_DATA".getBytes(StandardCharsets.UTF_8);
                senderSocket.send(new DatagramPacket(corrupt, corrupt.length, localhost, port));

                // 2. Disallowed serialized object type (HashMap instead of WorkerMetricsDTO)
                ByteArrayOutputStream mapBytes = new ByteArrayOutputStream();
                try (ObjectOutputStream oos = new ObjectOutputStream(mapBytes)) {
                    oos.writeObject(new HashMap<>(java.util.Map.of("k", "v")));
                }
                byte[] rawMap = mapBytes.toByteArray();
                senderSocket.send(new DatagramPacket(rawMap, rawMap.length, localhost, port));
            }

            // 3. Valid heartbeat after malformed packets must still succeed
            UdpHeartbeatSender validSender = new UdpHeartbeatSender("Worker-Healthy", "127.0.0.1", 1110, "127.0.0.1", port);
            try {
                validSender.start();
                assertTrue(validLatch.await(3, TimeUnit.SECONDS),
                        "Watchdog receiver thread must survive malformed packets and process valid heartbeats");
                assertNotNull(watchdog.getLatestMetrics().get("Worker-Healthy"));
            } finally {
                validSender.stop();
            }
        } finally {
            watchdog.stop();
        }
    }

    @Test
    @DisplayName("7. Watchdog restores OFFLINE worker only on IDLE heartbeat with async off-receiver ping()")
    void testWatchdogWorkerRecoveryAfterTimeout() throws Exception {
        SubmissionDispatcher dispatcher = new SubmissionDispatcher(new ProblemDAO(), new SubmissionDAO());
        UdpHeartbeatWatchdog watchdog = new UdpHeartbeatWatchdog(dispatcher, 0, 250L);

        AtomicBoolean pingable = new AtomicBoolean(true);
        AtomicBoolean pingReturnValue = new AtomicBoolean(true);
        AtomicInteger pingCalls = new AtomicInteger(0);
        AtomicReference<String> pingThreadName = new AtomicReference<>();

        dispatcher.registerWorker("Worker-Recover", "127.0.0.1", 1120, new IJudgeWorkerService() {
            @Override
            public void submitJob(SubmissionDTO s, ProblemDTO p, List<TestCaseDTO> t) {}
            @Override
            public WorkerStatus getStatus() { return WorkerStatus.IDLE; }
            @Override
            public void abortJob(int submissionId) {}
            @Override
            public boolean ping() throws RemoteException {
                pingCalls.incrementAndGet();
                pingThreadName.set(Thread.currentThread().getName());
                if (!pingable.get()) {
                    throw new RemoteException("Simulated dead stub");
                }
                return pingReturnValue.get();
            }
        });

        CountDownLatch timeoutLatch = new CountDownLatch(1);
        CountDownLatch recoveredMetricsLatch = new CountDownLatch(1);
        AtomicBoolean timedOutFlag = new AtomicBoolean(false);

        watchdog.setMonitorListener(new ClusterMonitorListener() {
            @Override
            public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {
                if (timedOutFlag.get() && "Worker-Recover".equals(metrics.getWorkerId())) {
                    recoveredMetricsLatch.countDown();
                }
            }

            @Override
            public void onWorkerTimeout(String workerId) {
                if ("Worker-Recover".equals(workerId)) {
                    timedOutFlag.set(true);
                    timeoutLatch.countDown();
                }
            }

            @Override
            public void onPacketLogged(NetworkPacketLogDTO packetLog) {}
        });

        try {
            watchdog.start();
            int port = watchdog.getBoundPort();

            // 1. Simulate initial stale heartbeat so watchdog marks Worker-Recover OFFLINE
            WorkerMetricsDTO stale = new WorkerMetricsDTO(
                    "Worker-Recover", "127.0.0.1", 1120, WorkerStatus.IDLE, 12.0, 2048, 4096, 0, 1
            );
            stale.setLastHeartbeatTimestamp(System.currentTimeMillis() - 1000L);
            watchdog.getLatestMetrics().put("Worker-Recover", stale);

            assertTrue(timeoutLatch.await(2, TimeUnit.SECONDS), "Worker must time out first");
            assertEquals(WorkerStatus.OFFLINE, dispatcher.getActiveWorkers().get("Worker-Recover").status);

            // 2. BUSY heartbeat while OFFLINE MUST NOT recover worker or even invoke ping()
            sendHeartbeatOnce("127.0.0.1", port, new WorkerMetricsDTO(
                    "Worker-Recover", "127.0.0.1", 1120, WorkerStatus.BUSY, 55.0, 1800, 4096, 1, 1
            ));
            Thread.sleep(200);
            assertEquals(WorkerStatus.OFFLINE, dispatcher.getActiveWorkers().get("Worker-Recover").status,
                    "BUSY heartbeat must NEVER restore an OFFLINE worker");
            assertEquals(0, pingCalls.get(), "ping() must not be invoked on BUSY heartbeats");
            assertEquals(WorkerStatus.OFFLINE, watchdog.getLatestMetrics().get("Worker-Recover").getStatus(),
                    "Latest metrics must remain OFFLINE after BUSY heartbeat on OFFLINE worker");

            // 3. Resume heartbeat with IDLE and live RMI stub -> async ping() off receiver thread restores IDLE
            sendHeartbeatOnce("127.0.0.1", port, new WorkerMetricsDTO(
                    "Worker-Recover", "127.0.0.1", 1120, WorkerStatus.IDLE, 18.0, 2048, 4096, 0, 1
            ));
            assertTrue(recoveredMetricsLatch.await(2, TimeUnit.SECONDS),
                    "Recovered worker must emit metrics update once verified");

            long deadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadline
                    && dispatcher.getActiveWorkers().get("Worker-Recover").status != WorkerStatus.IDLE) {
                Thread.sleep(25);
            }
            assertEquals(WorkerStatus.IDLE, dispatcher.getActiveWorkers().get("Worker-Recover").status,
                    "Recovered worker with reachable RMI stub must be restored to IDLE");
            assertNotNull(pingThreadName.get());
            assertNotEquals("UdpHeartbeatReceiver-Thread", pingThreadName.get(),
                    "RMI ping() must execute asynchronously OFF the UDP receiver thread");

            // 4. Force OFFLINE, make ping() return false -> must remain OFFLINE
            dispatcher.updateWorkerStatus("Worker-Recover", WorkerStatus.OFFLINE);
            pingReturnValue.set(false);
            int callsBeforeFalse = pingCalls.get();
            sendHeartbeatOnce("127.0.0.1", port, new WorkerMetricsDTO(
                    "Worker-Recover", "127.0.0.1", 1120, WorkerStatus.IDLE, 18.0, 2048, 4096, 0, 1
            ));
            deadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadline && pingCalls.get() == callsBeforeFalse) {
                Thread.sleep(25);
            }
            Thread.sleep(100);
            assertTrue(pingCalls.get() > callsBeforeFalse, "ping() should be attempted for IDLE recovery");
            assertEquals(WorkerStatus.OFFLINE, dispatcher.getActiveWorkers().get("Worker-Recover").status,
                    "Worker whose ping() returns false must stay OFFLINE");

            // 5. Force ping() to throw RemoteException -> must remain OFFLINE
            pingReturnValue.set(true);
            pingable.set(false);
            int callsBeforeException = pingCalls.get();
            sendHeartbeatOnce("127.0.0.1", port, new WorkerMetricsDTO(
                    "Worker-Recover", "127.0.0.1", 1120, WorkerStatus.IDLE, 18.0, 2048, 4096, 0, 1
            ));
            deadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadline && pingCalls.get() == callsBeforeException) {
                Thread.sleep(25);
            }
            Thread.sleep(100);
            assertTrue(pingCalls.get() > callsBeforeException, "ping() should be attempted for IDLE recovery");
            assertEquals(WorkerStatus.OFFLINE, dispatcher.getActiveWorkers().get("Worker-Recover").status,
                    "Worker with unreachable RMI stub must stay OFFLINE until re-registered");
        } finally {
            watchdog.stop();
        }
    }

    @Test
    @DisplayName("7b. UdpDiscoveryServer and UdpHeartbeatWatchdog cleanly release sockets and restart")
    void testCleanSocketAndExecutorLifecycleShutdown() {
        UdpDiscoveryServer discoveryServer = new UdpDiscoveryServer("127.0.0.1", 1099, 0);
        discoveryServer.start();
        int discPort = discoveryServer.getBoundPort();
        assertTrue(discPort > 0);
        discoveryServer.stop();
        // Calling stop() twice must be idempotent
        discoveryServer.stop();

        // Port must be released immediately after stop()
        UdpDiscoveryServer restartedDiscovery = new UdpDiscoveryServer("127.0.0.1", 1099, discPort);
        try {
            restartedDiscovery.start();
            assertEquals(discPort, restartedDiscovery.getBoundPort());
        } finally {
            restartedDiscovery.stop();
        }

        SubmissionDispatcher dispatcher = new SubmissionDispatcher(new ProblemDAO(), new SubmissionDAO());
        UdpHeartbeatWatchdog watchdog = new UdpHeartbeatWatchdog(dispatcher, 0, 500L);
        watchdog.start();
        int hbPort = watchdog.getBoundPort();
        assertTrue(hbPort > 0);
        watchdog.stop();
        watchdog.stop();

        UdpHeartbeatWatchdog restartedWatchdog = new UdpHeartbeatWatchdog(dispatcher, hbPort, 500L);
        try {
            restartedWatchdog.start();
            assertEquals(hbPort, restartedWatchdog.getBoundPort());
        } finally {
            restartedWatchdog.stop();
        }
    }

    @Test
    @DisplayName("8. NetworkPacketLogger maintains bounded history, filters protocols, and forwards to listener")
    void testNetworkPacketLogger() {
        NetworkPacketLogger packetLogger = new NetworkPacketLogger(12);
        List<NetworkPacketLogDTO> forwarded = new CopyOnWriteArrayList<>();
        packetLogger.setMonitorListener(new ClusterMonitorListener() {
            @Override public void onWorkerMetricsReceived(WorkerMetricsDTO metrics) {}
            @Override public void onWorkerTimeout(String workerId) {}
            @Override public void onPacketLogged(NetworkPacketLogDTO packetLog) { forwarded.add(packetLog); }
        });

        for (int i = 0; i < 15; i++) {
            String proto = (i % 2 == 0) ? "UDP-DISCOVERY" : "UDP-HEARTBEAT";
            packetLogger.logPacket(proto, "127.0.0.1:" + (5000 + i), "Master:8888", 64, "Summary " + i, "Payload " + i);
        }

        assertEquals(15, packetLogger.getTotalLoggedCount());
        assertEquals(12, packetLogger.getRecentPackets().size(), "History must stay bounded to configured max");
        assertEquals(15, forwarded.size(), "Listener must receive every logged packet");
        assertEquals(6, packetLogger.getPacketsByProtocol("HEARTBEAT").size());

        packetLogger.clear();
        assertTrue(packetLogger.getRecentPackets().isEmpty());
    }

    @Test
    @DisplayName("9. StressTestGenerator dispatches 20 concurrent submissions and handles empty problem list")
    void testStressTestGeneratorConcurrency() {
        StressTestGenerator emptyGen = new StressTestGenerator(new StressTestGenerator.SubmissionTarget() {
            @Override public List<ProblemDTO> getProblems() { return List.of(); }
            @Override public List<ContestantDTO> getContestants() { return List.of(); }
            @Override public SubmissionDTO submit(SubmissionDTO s) { return s; }
        });
        StressTestGenerator.StressTestResult emptyRes = emptyGen.runStressTest(20);
        assertTrue(emptyRes.noProblems());
        assertEquals(0, emptyRes.submittedCount());

        AtomicInteger idSeq = new AtomicInteger(1);
        Set<String> submittingThreads = ConcurrentHashMap.newKeySet();
        List<SubmissionDTO> recorded = new CopyOnWriteArrayList<>();

        StressTestGenerator generator = new StressTestGenerator(new StressTestGenerator.SubmissionTarget() {
            @Override
            public List<ProblemDTO> getProblems() {
                return List.of(new ProblemDTO(1, "TWO_SUM", "Two Sum", "Add two numbers", 1000, 256));
            }

            @Override
            public List<ContestantDTO> getContestants() {
                ContestantDTO active = new ContestantDTO(10, "team_alpha", "Team Alpha", false, java.time.Instant.now());
                ContestantDTO locked = new ContestantDTO(11, "team_locked", "Locked Team", true, java.time.Instant.now());
                return List.of(active, locked);
            }

            @Override
            public SubmissionDTO submit(SubmissionDTO submission) {
                submittingThreads.add(Thread.currentThread().getName());
                submission.setId(idSeq.getAndIncrement());
                recorded.add(submission);
                return submission;
            }
        });

        StressTestGenerator.StressTestResult result = generator.runStressTest(20);
        assertFalse(result.noProblems());
        assertEquals(20, result.requestedCount());
        assertEquals(20, result.submittedCount());
        assertEquals(0, result.failedCount());
        assertEquals("TWO_SUM", result.problemCode());
        assertEquals(20, recorded.size());
        assertTrue(recorded.stream().allMatch(s -> "team_alpha".equals(s.getContestantUsername())),
                "Locked contestants must be excluded from stress test actors");
        assertTrue(submittingThreads.size() > 1, "Stress test should dispatch across multiple worker threads");
    }

    private static void sendText(DatagramSocket socket, InetAddress addr, int port, String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(bytes, bytes.length, addr, port));
    }

    private static void sendHeartbeatOnce(String host, int port, WorkerMetricsDTO metrics) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(metrics);
        }
        byte[] data = baos.toByteArray();
        try (DatagramSocket s = new DatagramSocket()) {
            s.send(new DatagramPacket(data, data.length, InetAddress.getByName(host), port));
        }
    }
}
