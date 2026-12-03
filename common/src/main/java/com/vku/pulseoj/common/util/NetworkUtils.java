package com.vku.pulseoj.common.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Common network utilities for IP discovery, RMI host configuration, and socket checks.
 */
public final class NetworkUtils {

    private static final Logger logger = LoggerFactory.getLogger(NetworkUtils.class);

    private static final List<String> IGNORED_NAME_PREFIXES = List.of(
            "utun", "awdl", "llw", "bridge", "tun", "tap", "veth",
            "docker", "virbr", "vmnet", "vbox", "anpi", "gif", "stf", "wg", "zt"
    );

    private static final List<String> IGNORED_DISPLAY_TOKENS = List.of(
            "utun", "awdl", "llw", "bridge", "veth", "virtual", "vmware",
            "vbox", "docker", "wsl", "hyper-v", "tailscale", "wireguard", "zerotier", "wintun"
    );

    private record InterfaceCandidate(InetAddress address, int score) {}

    private NetworkUtils() {}

    /**
     * Resolves the primary LAN IPv4 address (excluding loopback 127.0.0.1 and virtual adapters)
     * and sets System property "java.rmi.server.hostname" to ensure cross-machine RMI callbacks work.
     *
     * @return Discovered IPv4 LAN address as string, or "127.0.0.1" fallback.
     */
    public static String configureRmiHostname() {
        String lanIp = getLocalLanIpv4();
        System.setProperty("java.rmi.server.hostname", lanIp);
        logger.info("Configured RMI server hostname to: {}", lanIp);
        return lanIp;
    }

    /**
     * Detects the most suitable active non-loopback IPv4 address on the machine,
     * filtering out macOS virtual/tunnel/P2P interfaces (utun, awdl, llw, bridge, etc.)
     * and common container/VM adapters while preferring physical LAN interfaces.
     */
    public static String getLocalLanIpv4() {
        try {
            List<InterfaceCandidate> siteLocalCandidates = new ArrayList<>();
            List<InterfaceCandidate> otherRoutableCandidates = new ArrayList<>();
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return "127.0.0.1";
            }

            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!isUsablePhysicalInterface(nif)) {
                    continue;
                }

                int baseScore = scorePhysicalInterface(nif);
                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                for (InetAddress addr : Collections.list(addresses)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        if (addr.isSiteLocalAddress()) {
                            siteLocalCandidates.add(new InterfaceCandidate(addr, baseScore));
                        } else {
                            otherRoutableCandidates.add(new InterfaceCandidate(addr, baseScore));
                        }
                    }
                }
            }

            if (!siteLocalCandidates.isEmpty()) {
                siteLocalCandidates.sort(Comparator.comparingInt(InterfaceCandidate::score).reversed());
                return siteLocalCandidates.get(0).address().getHostAddress();
            }

            if (!otherRoutableCandidates.isEmpty()) {
                otherRoutableCandidates.sort(Comparator.comparingInt(InterfaceCandidate::score).reversed());
                return otherRoutableCandidates.get(0).address().getHostAddress();
            }

            // Fallback: standard local host lookup
            InetAddress localHost = InetAddress.getLocalHost();
            if (localHost instanceof Inet4Address && !localHost.isLoopbackAddress()) {
                return localHost.getHostAddress();
            }
        } catch (Exception e) {
            logger.warn("Could not determine local LAN IP, defaulting to 127.0.0.1: {}", e.getMessage());
        }

        return "127.0.0.1";
    }

    /**
     * Collects all active IPv4 directed subnet broadcast addresses (e.g. 192.168.1.255)
     * across usable physical interfaces, always including the limited broadcast 255.255.255.255.
     */
    public static List<InetAddress> getBroadcastAddresses() {
        Set<InetAddress> broadcasts = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                for (NetworkInterface nif : Collections.list(interfaces)) {
                    try {
                        if (!isUsablePhysicalInterface(nif)) {
                            continue;
                        }
                        for (InterfaceAddress ifAddr : nif.getInterfaceAddresses()) {
                            InetAddress addr = ifAddr.getAddress();
                            InetAddress broadcast = ifAddr.getBroadcast();
                            if (addr instanceof Inet4Address
                                    && !addr.isLoopbackAddress()
                                    && !addr.isLinkLocalAddress()
                                    && broadcast instanceof Inet4Address) {
                                broadcasts.add(broadcast);
                            }
                        }
                    } catch (Exception nifEx) {
                        logger.debug("Skipping interface [{}] during broadcast discovery: {}",
                                nif.getName(), nifEx.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Could not enumerate network interfaces for directed broadcast: {}", e.getMessage());
        }

        try {
            broadcasts.add(InetAddress.getByName("255.255.255.255"));
        } catch (Exception e) {
            logger.warn("Could not resolve limited broadcast 255.255.255.255: {}", e.getMessage());
        }

        return List.copyOf(broadcasts);
    }

    /**
     * Checks whether an interface name or display name identifies a virtual, tunnel,
     * P2P, or bridge adapter that should be excluded from LAN IP/broadcast selection.
     */
    public static boolean isVirtualOrIgnoredInterface(String name, String displayName) {
        String normName = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String normDisplay = displayName == null ? "" : displayName.trim().toLowerCase(Locale.ROOT);

        for (String prefix : IGNORED_NAME_PREFIXES) {
            if (normName.startsWith(prefix)) {
                return true;
            }
        }
        for (String token : IGNORED_DISPLAY_TOKENS) {
            if (normDisplay.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUsablePhysicalInterface(NetworkInterface nif) {
        try {
            if (!nif.isUp() || nif.isLoopback() || nif.isVirtual() || nif.isPointToPoint()) {
                return false;
            }
            return !isVirtualOrIgnoredInterface(nif.getName(), nif.getDisplayName());
        } catch (Exception e) {
            return false;
        }
    }

    private static int scorePhysicalInterface(NetworkInterface nif) {
        int score = 0;
        String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
        String display = nif.getDisplayName() == null ? "" : nif.getDisplayName().toLowerCase(Locale.ROOT);

        if (name.startsWith("en0") || name.startsWith("eth0") || name.startsWith("wlan0")) {
            score += 40;
        } else if (name.startsWith("en") || name.startsWith("eth") || name.startsWith("wlan")
                || name.startsWith("wlp") || name.startsWith("enp")) {
            score += 25;
        }

        if (display.contains("wi-fi") || display.contains("wifi") || display.contains("wireless")
                || display.contains("ethernet") || display.contains("gigabit")) {
            score += 20;
        }

        try {
            byte[] mac = nif.getHardwareAddress();
            if (mac != null && mac.length > 0) {
                score += 10;
            }
        } catch (Exception ignored) {
            // Some OS interfaces restrict MAC lookup; keep scoring without failing
        }
        return score;
    }

    /**
     * Quick check if a remote TCP host:port is reachable.
     */
    public static boolean isHostReachable(String host, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
