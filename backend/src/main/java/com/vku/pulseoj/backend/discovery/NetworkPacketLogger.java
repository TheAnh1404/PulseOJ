package com.vku.pulseoj.backend.discovery;

import com.vku.pulseoj.common.dto.NetworkPacketLogDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [TV4] Thread-safe network packet event collector and dispatcher.
 * Records UDP Discovery, UDP Heartbeat, and RMI events into a bounded ring buffer
 * and forwards them to an optional {@link ClusterMonitorListener}.
 */
public class NetworkPacketLogger {

    private static final Logger logger = LoggerFactory.getLogger(NetworkPacketLogger.class);

    public static final int DEFAULT_MAX_HISTORY = 500;

    private final int maxHistory;
    private final ConcurrentLinkedDeque<NetworkPacketLogDTO> history = new ConcurrentLinkedDeque<>();
    private final AtomicInteger historySize = new AtomicInteger(0);
    private final AtomicLong totalLoggedCount = new AtomicLong(0);

    private volatile ClusterMonitorListener monitorListener;

    public NetworkPacketLogger() {
        this(DEFAULT_MAX_HISTORY);
    }

    public NetworkPacketLogger(int maxHistory) {
        this.maxHistory = Math.max(10, maxHistory);
    }

    public void setMonitorListener(ClusterMonitorListener monitorListener) {
        this.monitorListener = monitorListener;
    }

    /**
     * Records a packet event and notifies any attached monitor listener.
     */
    public void log(NetworkPacketLogDTO packet) {
        if (packet == null) {
            return;
        }

        history.addLast(packet);
        historySize.incrementAndGet();
        while (historySize.get() > maxHistory) {
            if (history.pollFirst() != null) {
                historySize.decrementAndGet();
            } else {
                break;
            }
        }
        totalLoggedCount.incrementAndGet();

        ClusterMonitorListener listener = this.monitorListener;
        if (listener != null) {
            try {
                listener.onPacketLogged(packet);
            } catch (Exception e) {
                logger.debug("Monitor listener failed while logging packet [{}]: {}",
                        packet.getProtocol(), e.getMessage());
            }
        }
    }

    /**
     * Convenience helper that constructs and logs a {@link NetworkPacketLogDTO}.
     */
    public void logPacket(String protocol, String source, String destination,
                          int packetSizeBytes, String summary, String payloadSnippet) {
        log(new NetworkPacketLogDTO(protocol, source, destination, packetSizeBytes, summary, payloadSnippet));
    }

    /**
     * Returns a snapshot of buffered packet events in chronological order.
     */
    public List<NetworkPacketLogDTO> getRecentPackets() {
        return List.copyOf(history);
    }

    /**
     * Returns a snapshot of buffered packet events matching the protocol substring filter.
     */
    public List<NetworkPacketLogDTO> getPacketsByProtocol(String protocolFilter) {
        if (protocolFilter == null || protocolFilter.isBlank()) {
            return getRecentPackets();
        }
        String needle = protocolFilter.trim().toUpperCase(Locale.ROOT);
        List<NetworkPacketLogDTO> filtered = new ArrayList<>();
        for (NetworkPacketLogDTO pkt : history) {
            if (pkt.getProtocol() != null && pkt.getProtocol().toUpperCase(Locale.ROOT).contains(needle)) {
                filtered.add(pkt);
            }
        }
        return List.copyOf(filtered);
    }

    public long getTotalLoggedCount() {
        return totalLoggedCount.get();
    }

    public void clear() {
        history.clear();
        historySize.set(0);
    }
}
