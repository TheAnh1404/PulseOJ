package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.common.util.NetworkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * [TV4] UDP LAN Auto-Discovery Client.
 * Broadcasts UDP probes across all active subnet directed broadcast addresses and 255.255.255.255
 * to dynamically discover the Master Server within the specified timeout.
 */
public class UdpDiscoveryClient {

    private static final Logger logger = LoggerFactory.getLogger(UdpDiscoveryClient.class);

    public record DiscoveryResult(boolean found, String masterHost, int masterRmiPort, String message) {}

    public static DiscoveryResult discoverMaster(int timeoutMs) {
        return discoverMaster(timeoutMs, UdpDiscoveryServer.DISCOVERY_PORT);
    }

    public static DiscoveryResult discoverMaster(int timeoutMs, int discoveryPort) {
        int effectiveTimeoutMs = Math.max(100, timeoutMs);
        List<InetAddress> targets = NetworkUtils.getBroadcastAddresses();

        logger.info("Broadcasting UDP discovery probe on port {} to {} target(s) (timeout {} ms)...",
                discoveryPort, targets.size(), effectiveTimeoutMs);

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);

            byte[] requestBytes = UdpDiscoveryServer.MAGIC_REQUEST.getBytes(StandardCharsets.UTF_8);
            int sentCount = 0;
            for (InetAddress broadcastAddr : targets) {
                try {
                    DatagramPacket requestPacket = new DatagramPacket(
                            requestBytes, requestBytes.length, broadcastAddr, discoveryPort
                    );
                    socket.send(requestPacket);
                    sentCount++;
                    logger.debug("Sent UDP discovery probe to {}:{}", broadcastAddr.getHostAddress(), discoveryPort);
                } catch (Exception sendEx) {
                    logger.debug("Could not send discovery probe to {}:{}: {}",
                            broadcastAddr.getHostAddress(), discoveryPort, sendEx.getMessage());
                }
            }

            if (sentCount == 0) {
                return new DiscoveryResult(false, null, 0,
                        "Discovery failed: unable to transmit UDP probe to any broadcast address.");
            }

            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveTimeoutMs);
            byte[] buffer = new byte[1024];

            while (true) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    logger.warn("Discovery timeout: No valid Master Server responded within {} ms.", effectiveTimeoutMs);
                    return new DiscoveryResult(false, null, 0, "No Master Server found on LAN.");
                }

                int remainingMs = (int) Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                socket.setSoTimeout(remainingMs);

                DatagramPacket responsePacket = new DatagramPacket(buffer, buffer.length);
                socket.receive(responsePacket);

                String response = new String(
                        responsePacket.getData(), responsePacket.getOffset(), responsePacket.getLength(), StandardCharsets.UTF_8
                ).trim();
                String sender = responsePacket.getAddress() != null
                        ? responsePacket.getAddress().getHostAddress() + ":" + responsePacket.getPort()
                        : "unknown";

                DiscoveryResult parsed = parseDiscoveryResponse(response);
                if (parsed != null) {
                    logger.info("Received valid UDP discovery response from {}: {}", sender, response);
                    return parsed;
                }

                // Ignore unrelated or malformed UDP packets until timeout expires
                logger.debug("Ignoring irrelevant/malformed UDP discovery packet from {}: {}", sender, response);
            }
        } catch (SocketTimeoutException te) {
            logger.warn("Discovery timeout: No Master Server responded within {} ms.", effectiveTimeoutMs);
            return new DiscoveryResult(false, null, 0, "No Master Server found on LAN.");
        } catch (Exception e) {
            logger.error("Discovery error on port {}: {}", discoveryPort, e.getMessage());
            return new DiscoveryResult(false, null, 0, "Discovery failed: " + e.getMessage());
        }
    }

    static DiscoveryResult parseDiscoveryResponse(String response) {
        if (response == null || !response.startsWith(UdpDiscoveryServer.MAGIC_RESPONSE_PREFIX)) {
            return null;
        }
        String[] parts = response.split("\\|");
        if (parts.length < 3) {
            return null;
        }
        String masterIp = parts[1].trim();
        if (masterIp.isEmpty()) {
            return null;
        }
        try {
            int rmiPort = Integer.parseInt(parts[2].trim());
            if (rmiPort < 1 || rmiPort > 65535) {
                return null;
            }
            return new DiscoveryResult(true, masterIp, rmiPort, "Discovered Master at " + masterIp + ":" + rmiPort);
        } catch (NumberFormatException nfe) {
            return null;
        }
    }
}
