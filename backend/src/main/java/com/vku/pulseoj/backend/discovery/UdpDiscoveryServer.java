package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * [TV4] UDP LAN Auto-Discovery Responder hosted on Master Server.
 * Listens on UDP port 8888 for broadcast requests from Contestants and Workers.
 */
public class UdpDiscoveryServer implements Runnable {

    private static final Logger logger = LoggerFactory.getLogger(UdpDiscoveryServer.class);

    public static final int DISCOVERY_PORT = 8888;
    public static final String MAGIC_REQUEST = "PULSE_DISCOVERY_REQ";
    public static final String MAGIC_RESPONSE_PREFIX = "PULSE_DISCOVERY_RESP|";

    private final String masterLanIp;
    private final int masterRmiPort;
    private final int listenPort;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final NetworkPacketLogger packetLogger = new NetworkPacketLogger();

    private volatile DatagramSocket socket;
    private volatile Thread serverThread;

    public UdpDiscoveryServer(String masterLanIp, int masterRmiPort) {
        this(masterLanIp, masterRmiPort, DISCOVERY_PORT);
    }

    public UdpDiscoveryServer(String masterLanIp, int masterRmiPort, int listenPort) {
        this.masterLanIp = Objects.requireNonNull(masterLanIp, "masterLanIp must not be null");
        this.masterRmiPort = masterRmiPort;
        this.listenPort = listenPort;
    }

    public void setMonitorListener(ClusterMonitorListener listener) {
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
            try {
                boundSocket = new DatagramSocket(null);
                boundSocket.setReuseAddress(true);
                boundSocket.setBroadcast(true);
                boundSocket.bind(new InetSocketAddress(listenPort));
                this.socket = boundSocket;

                Thread t = new Thread(this, "UdpDiscoveryServer-Thread");
                t.setDaemon(true);
                this.serverThread = t;
                t.start();
                logger.info("UdpDiscoveryServer listening on UDP port {}", boundSocket.getLocalPort());
            } catch (Exception e) {
                logger.error("Failed to start UdpDiscoveryServer on port {}: {}", listenPort, e.getMessage());
                running.set(false);
                closeQuietly(boundSocket);
                this.socket = null;
                this.serverThread = null;
            }
        }
    }

    public synchronized void stop() {
        running.set(false);
        closeQuietly(this.socket);
        this.socket = null;

        Thread t = this.serverThread;
        this.serverThread = null;
        if (t != null) {
            t.interrupt();
            if (!Thread.currentThread().equals(t)) {
                try {
                    t.join(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Override
    public void run() {
        byte[] buffer = new byte[1024];
        while (running.get()) {
            DatagramSocket activeSocket = this.socket;
            if (activeSocket == null || activeSocket.isClosed()) {
                break;
            }
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                activeSocket.receive(packet);

                if (packet.getAddress() == null) {
                    continue;
                }

                String message = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8).trim();
                String senderHost = packet.getAddress().getHostAddress();
                int senderPort = packet.getPort();
                int localPort = activeSocket.getLocalPort();

                packetLogger.log(new NetworkPacketLogDTO(
                        "UDP-DISCOVERY",
                        senderHost + ":" + senderPort,
                        masterLanIp + ":" + localPort,
                        packet.getLength(),
                        "Discovery Probe Received",
                        message
                ));

                if (message.startsWith(MAGIC_REQUEST)) {
                    String responsePayload = MAGIC_RESPONSE_PREFIX + masterLanIp + "|" + masterRmiPort;
                    byte[] responseBytes = responsePayload.getBytes(StandardCharsets.UTF_8);

                    DatagramPacket responsePacket = new DatagramPacket(
                            responseBytes, responseBytes.length,
                            packet.getAddress(), senderPort
                    );
                    try {
                        activeSocket.send(responsePacket);
                        packetLogger.log(new NetworkPacketLogDTO(
                                "UDP-DISCOVERY",
                                masterLanIp + ":" + localPort,
                                senderHost + ":" + senderPort,
                                responseBytes.length,
                                "Discovery Response Sent",
                                responsePayload
                        ));
                    } catch (Exception sendEx) {
                        if (running.get()) {
                            logger.warn("Failed to send discovery response to {}:{}: {}",
                                    senderHost, senderPort, sendEx.getMessage());
                        }
                    }
                }
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                logger.debug("UdpDiscoveryServer receive error on port {}: {}", listenPort, e.getMessage());
            }
        }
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
