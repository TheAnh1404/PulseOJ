package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.backend.master.MasterUiListener;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.frontend.ui.monitor.ClusterMonitorPanel;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * [TV1 & TV4] Master Server Main Application Window (Teacher's Control Console).
 */
public class MasterMainFrame extends JFrame implements MasterUiListener {

    private static final Logger logger = LoggerFactory.getLogger(MasterMainFrame.class);
    private static final DateTimeFormatter CONTEST_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final MasterBackendController controller;
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    private final ContestantManagementPanel contestantPanel;
    private final ProblemManagementPanel problemPanel;
    private final SubmissionQueuePanel queuePanel;
    private final ClusterMonitorPanel clusterMonitorPanel;

    private final JButton btnAnnounce = new JButton("Thông Báo Phòng Thi");
    private final JLabel lblServerStatus = new JLabel("Status: Initializing...");
    private final JLabel lblDbStatus = new JLabel("DB: Checking...");
    private final JLabel lblRecentEvent = new JLabel("System Ready.");

    private final JLabel lblContestTimer = new JLabel("⏱ Kỳ thi: Mở tự do");
    private final JLabel lblContestTitleInfo = new JLabel("");
    private final JButton btnContestSettings = new JButton("⏱ Cài Đặt Giờ Thi");
    private final JButton btnExtend15Min = new JButton("+15 Phút");
    private final JButton btnEndContest = new JButton("■ Kết Thúc Ngay");
    private final JButton btnSyncClients = new JButton("↻ Đồng Bộ Đề Xuống Client");
    private final Timer contestTimer;
    private volatile ContestStateDTO currentContestState;
    private volatile String lastContestStatus;
    private final AtomicBoolean autoBroadcastInFlight = new AtomicBoolean(false);
    private volatile Long nextProblemBoundaryMs;
    private final AtomicBoolean problemAutoBroadcastInFlight = new AtomicBoolean(false);

    public MasterMainFrame(MasterBackendController controller) {
        super("PulseOJ - Master Server & Distributed Cluster Controller");
        this.controller = controller;

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownGracefully();
            }
        });
        setSize(1180, 780);
        setMinimumSize(new Dimension(950, 600));
        setLocationRelativeTo(null);

        // Instantiate Panels
        contestantPanel = new ContestantManagementPanel(controller);
        problemPanel = new ProblemManagementPanel(controller);
        problemPanel.setOnProblemsScheduleMutated(this::refreshNextProblemBoundaryAsync);
        queuePanel = new SubmissionQueuePanel(controller);
        clusterMonitorPanel = new ClusterMonitorPanel(controller);

        // Main Tabbed Interface
        JTabbedPane tabbedPane = new JTabbedPane();
        tabbedPane.setFont(new Font("Segoe UI", Font.BOLD, 13));
        tabbedPane.addTab("Thí sinh (Neon DB)", contestantPanel);
        tabbedPane.addTab("Đề bài & Test Cases", problemPanel);
        tabbedPane.addTab("Hàng đợi Chấm bài (Live Queue)", queuePanel);
        tabbedPane.addTab("Giám sát Cụm & UDP", clusterMonitorPanel);

        // Top Header Banner (Modern & Bright)
        JPanel headerBanner = new JPanel(new MigLayout("insets 12 18 12 18, fillx", "[grow][]", "[]"));
        headerBanner.setBackground(Color.WHITE);
        headerBanner.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(226, 232, 240)));

        JPanel titleBlock = new JPanel(new MigLayout("insets 0, gap 2", "[grow]", "[][]"));
        titleBlock.setBackground(Color.WHITE);
        JLabel lblAppTitle = new JLabel("♦ PULSE OJ — MASTER SERVER");
        lblAppTitle.setFont(new Font("Segoe UI", Font.BOLD, 18));
        lblAppTitle.setForeground(new Color(15, 23, 42)); // Deep Slate
        lblAppTitle.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 12));

        JLabel lblAppSubtitle = new JLabel("Bảng Điều Khiển Giáo Viên • Neon Cloud Database • Hệ Thống Chấm Phân Tán");
        lblAppSubtitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lblAppSubtitle.setForeground(new Color(100, 116, 139)); // Slate-500
        lblAppSubtitle.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 12));

        titleBlock.add(lblAppTitle, "wrap");
        titleBlock.add(lblAppSubtitle);
        headerBanner.add(titleBlock, "align left");

        // Status Chips Block
        JPanel chipsPanel = new JPanel(new MigLayout("insets 0, gap 10", "[][][]", "[]"));
        chipsPanel.setBackground(Color.WHITE);

        btnAnnounce.setBackground(new Color(37, 99, 235));
        btnAnnounce.setForeground(Color.WHITE);
        btnAnnounce.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnAnnounce.addActionListener(e -> broadcastAnnouncementAction());

        lblServerStatus.setOpaque(true);
        lblServerStatus.setBackground(new Color(241, 245, 249));
        lblServerStatus.setForeground(new Color(51, 65, 85));
        lblServerStatus.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(203, 213, 225), 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)
        ));
        lblServerStatus.setFont(new Font("Segoe UI", Font.BOLD, 12));

        lblDbStatus.setOpaque(true);
        lblDbStatus.setBackground(new Color(254, 243, 199));
        lblDbStatus.setForeground(new Color(146, 64, 14));
        lblDbStatus.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(253, 230, 138), 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)
        ));
        lblDbStatus.setFont(new Font("Segoe UI", Font.BOLD, 12));

        chipsPanel.add(btnAnnounce);
        chipsPanel.add(lblServerStatus);
        chipsPanel.add(lblDbStatus);
        headerBanner.add(chipsPanel, "align right");

        // Contest Time Control Strip (bright FlatLightLaf style, fits cleanly at >= 950px)
        JPanel contestControlStrip = new JPanel(new MigLayout("insets 8 18 8 18, fillx, gap 8", "[grow,fill][]", "[]"));
        contestControlStrip.setBackground(new Color(248, 250, 252));
        contestControlStrip.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(226, 232, 240)));

        JPanel contestInfoPanel = new JPanel(new MigLayout("insets 0, gap 10, fillx", "[][grow,min:0]", "[]"));
        contestInfoPanel.setOpaque(false);
        lblContestTimer.setOpaque(true);
        lblContestTimer.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblContestTitleInfo.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lblContestTitleInfo.setForeground(new Color(71, 85, 105));
        contestInfoPanel.add(lblContestTimer);
        contestInfoPanel.add(lblContestTitleInfo, "minwidth 0, growx");

        JPanel contestActionsPanel = new JPanel(new MigLayout("insets 0, gap 6", "[][][][]", "[]"));
        contestActionsPanel.setOpaque(false);

        styleControlButton(btnContestSettings, new Color(79, 70, 229), Color.WHITE);
        styleControlButton(btnExtend15Min, new Color(5, 150, 105), Color.WHITE);
        styleControlButton(btnEndContest, new Color(220, 38, 38), Color.WHITE);
        styleControlButton(btnSyncClients, new Color(241, 245, 249), new Color(15, 23, 42));

        btnContestSettings.addActionListener(e -> openContestSettingsDialog());
        btnExtend15Min.addActionListener(e -> extendContestAction());
        btnEndContest.addActionListener(e -> endContestAction());
        btnSyncClients.addActionListener(e -> syncProblemsToClientsAction());

        contestActionsPanel.add(btnContestSettings);
        contestActionsPanel.add(btnExtend15Min);
        contestActionsPanel.add(btnEndContest);
        contestActionsPanel.add(btnSyncClients);

        contestControlStrip.add(contestInfoPanel, "growx, minwidth 0");
        contestControlStrip.add(contestActionsPanel, "align right");

        JPanel topContainer = new JPanel(new BorderLayout());
        topContainer.add(headerBanner, BorderLayout.NORTH);
        topContainer.add(contestControlStrip, BorderLayout.SOUTH);

        setLayout(new BorderLayout());
        add(topContainer, BorderLayout.NORTH);
        add(tabbedPane, BorderLayout.CENTER);

        // Status Bar (South)
        JPanel statusBar = new JPanel(new MigLayout("insets 6 16 6 16, fillx", "[][grow]", "[]"));
        statusBar.setBackground(new Color(248, 250, 252));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(226, 232, 240)));

        JLabel lblSystemTag = new JLabel("● TRẠNG THÁI HỆ THỐNG:");
        lblSystemTag.setFont(new Font("Segoe UI", Font.BOLD, 11));
        lblSystemTag.setForeground(new Color(100, 116, 139));
        statusBar.add(lblSystemTag);

        lblRecentEvent.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lblRecentEvent.setForeground(new Color(30, 41, 59));
        statusBar.add(lblRecentEvent, "align left");

        add(statusBar, BorderLayout.SOUTH);

        // Initialize Contest Timer state & 1s Swing Timer
        this.currentContestState = controller.getContestState();
        refreshContestTimerDisplay(false);
        refreshNextProblemBoundaryAsync();
        this.contestTimer = new Timer(1000, e -> onContestTimerTick());
        this.contestTimer.setRepeats(true);
        this.contestTimer.start();

        // Start Master Server Backend in background
        startMasterBackend();
    }

    private void startMasterBackend() {
        new Thread(() -> {
            try {
                controller.startServer(1099, this, clusterMonitorPanel);
                this.nextProblemBoundaryMs = controller.getNextProblemScheduleBoundaryMs(System.currentTimeMillis());
                boolean mockMode = controller.isMockDbMode();
                boolean dbConnected = !mockMode && controller.testDbConnection();

                SwingUtilities.invokeLater(() -> {
                    lblServerStatus.setText(String.format("● Master RMI: %s:%d | UDP: 8888/8889",
                            controller.getServerIp(), controller.getRmiPort()));
                    lblServerStatus.setBackground(new Color(236, 253, 245));
                    lblServerStatus.setForeground(new Color(5, 150, 105));
                    lblServerStatus.setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(new Color(167, 243, 208), 1),
                            BorderFactory.createEmptyBorder(6, 12, 6, 12)
                    ));

                    if (mockMode) {
                        lblDbStatus.setText("[!] Neon DB: MOCK MODE");
                        lblDbStatus.setBackground(new Color(254, 243, 199));
                        lblDbStatus.setForeground(new Color(180, 83, 9));
                        lblDbStatus.setBorder(BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(new Color(253, 230, 138), 1),
                                BorderFactory.createEmptyBorder(6, 12, 6, 12)
                        ));
                    } else if (dbConnected) {
                        lblDbStatus.setText("● Neon DB: CONNECTED SSL");
                        lblDbStatus.setBackground(new Color(239, 246, 255));
                        lblDbStatus.setForeground(new Color(29, 78, 216));
                        lblDbStatus.setBorder(BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(new Color(191, 219, 254), 1),
                                BorderFactory.createEmptyBorder(6, 12, 6, 12)
                        ));
                    } else {
                        lblDbStatus.setText("× Neon DB: DISCONNECTED");
                        lblDbStatus.setBackground(new Color(254, 242, 242));
                        lblDbStatus.setForeground(new Color(220, 38, 38));
                        lblDbStatus.setBorder(BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(new Color(254, 202, 202), 1),
                                BorderFactory.createEmptyBorder(6, 12, 6, 12)
                        ));
                        queuePanel.appendDispatcherLog("CẢNH BÁO: Không thể kết nối tới Neon PostgreSQL.", true);
                    }
                });
            } catch (Exception e) {
                logger.error("Failed to start Master Server: {}", e.getMessage(), e);
                SwingUtilities.invokeLater(() -> {
                    lblServerStatus.setText("× Server Start Failed: " + e.getMessage());
                    lblServerStatus.setBackground(new Color(254, 242, 242));
                    lblServerStatus.setForeground(new Color(220, 38, 38));
                    queuePanel.appendDispatcherLog("LỖI KHỞI ĐỘNG MASTER: " + e.getMessage(), true);
                    JOptionPane.showMessageDialog(this,
                            "Failed to start Master Server: " + e.getMessage(),
                            "Server Error", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "MasterStartup-Thread").start();
    }

    private void broadcastAnnouncementAction() {
        String message = JOptionPane.showInputDialog(
                this,
                "Nhập nội dung thông báo phát sóng tới toàn bộ thí sinh đang trực tuyến:",
                "Thông Báo Phòng Thi",
                JOptionPane.PLAIN_MESSAGE
        );
        if (message == null) {
            return;
        }
        String trimmed = message.trim();
        if (trimmed.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Vui lòng nhập nội dung thông báo.",
                    "Thiếu Thông Tin",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        btnAnnounce.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                int deliveredCount = controller.broadcastSystemAnnouncement(trimmed);
                SwingUtilities.invokeLater(() -> {
                    btnAnnounce.setEnabled(true);
                    lblRecentEvent.setText("Thông báo phòng thi đã gửi tới " + deliveredCount + " máy thí sinh.");
                    queuePanel.appendDispatcherLog(
                            "Phát thông báo phòng thi (" + deliveredCount + " thí sinh): " + trimmed,
                            false
                    );
                    JOptionPane.showMessageDialog(this,
                            "Đã phát thông báo thành công tới " + deliveredCount + " thí sinh đang trực tuyến.",
                            "Thông Báo Phòng Thi",
                            JOptionPane.INFORMATION_MESSAGE);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    btnAnnounce.setEnabled(true);
                    queuePanel.appendDispatcherLog("Lỗi phát thông báo phòng thi: " + ex.getMessage(), true);
                    JOptionPane.showMessageDialog(this,
                            "Không thể phát thông báo: " + ex.getMessage(),
                            "Lỗi Hệ Thống",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void shutdownGracefully() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        if (contestTimer != null) {
            contestTimer.stop();
        }
        lblRecentEvent.setText("Đang dừng Master Server...");
        lblServerStatus.setText("Status: Stopping...");
        CompletableFuture.runAsync(() -> {
            try {
                controller.abortAuthorVerification();
                controller.stopServer();
            } catch (Exception ex) {
                logger.error("Error stopping Master Server during shutdown: {}", ex.getMessage(), ex);
            } finally {
                SwingUtilities.invokeLater(() -> {
                    dispose();
                    System.exit(0);
                });
            }
        });
    }

    private static void styleControlButton(JButton button, Color bg, Color fg) {
        button.setBackground(bg);
        button.setForeground(fg);
        button.setFont(new Font("Segoe UI", Font.BOLD, 12));
        button.setMargin(new Insets(5, 10, 5, 10));
    }

    private void applyTimerChipStyle(String text, Color bg, Color fg, Color borderColor) {
        lblContestTimer.setText(text);
        lblContestTimer.setBackground(bg);
        lblContestTimer.setForeground(fg);
        lblContestTimer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor, 1),
                BorderFactory.createEmptyBorder(5, 10, 5, 10)
        ));
    }

    private void onContestTimerTick() {
        refreshContestTimerDisplay(true);
        problemPanel.refreshScheduleBadges();
        checkProblemScheduleBoundary();
    }

    private void refreshNextProblemBoundaryAsync() {
        if (shuttingDown.get()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                this.nextProblemBoundaryMs = controller.getNextProblemScheduleBoundaryMs(System.currentTimeMillis());
            } catch (Exception ex) {
                logger.warn("Failed to refresh next problem schedule boundary: {}", ex.getMessage());
            }
        });
    }

    private void checkProblemScheduleBoundary() {
        Long boundary = this.nextProblemBoundaryMs;
        if (boundary == null || shuttingDown.get()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now >= boundary && problemAutoBroadcastInFlight.compareAndSet(false, true)) {
            CompletableFuture.runAsync(() -> {
                try {
                    int delivered = controller.broadcastProblemsAndContestState();
                    long freshNow = System.currentTimeMillis();
                    this.nextProblemBoundaryMs = controller.getNextProblemScheduleBoundaryMs(freshNow);
                    SwingUtilities.invokeLater(() -> {
                        problemPanel.refreshScheduleBadges();
                        String note = "Đến mốc lịch đề bài — đã tự động đồng bộ danh sách đề tới " + delivered + " thí sinh.";
                        lblRecentEvent.setText(note);
                        queuePanel.appendDispatcherLog(note, false);
                    });
                } catch (Exception ex) {
                    logger.warn("Auto-broadcast on problem schedule boundary failed: {}", ex.getMessage());
                } finally {
                    problemAutoBroadcastInFlight.set(false);
                }
            });
        }
    }

    private void refreshContestTimerDisplay() {
        refreshContestTimerDisplay(false);
    }

    private void refreshContestTimerDisplay(boolean allowAutoBroadcast) {
        ContestStateDTO state = this.currentContestState;
        long now = System.currentTimeMillis();
        String effectiveStatus = resolveEffectiveStatus(state, now);
        String previousStatus = this.lastContestStatus;
        this.lastContestStatus = effectiveStatus;

        if (allowAutoBroadcast && isAutoBroadcastTransition(previousStatus, effectiveStatus)) {
            triggerAutoBroadcastOnTransition(previousStatus, effectiveStatus);
        }

        if (state == null) {
            lblContestTitleInfo.setText("");
            applyTimerChipStyle(
                    "⏱ Kỳ thi: Mở tự do",
                    new Color(239, 246, 255),
                    new Color(29, 78, 216),
                    new Color(191, 219, 254)
            );
            return;
        }

        String title = state.getContestTitle();
        String safeTitle = (title != null && !title.isBlank()) ? title.trim() : "";
        lblContestTitleInfo.setText(safeTitle);
        lblContestTitleInfo.setToolTipText(safeTitle.isEmpty() ? null : safeTitle);

        if (state.isSubmissionsLocked()) {
            applyTimerChipStyle(
                    "■ ĐÃ KẾT THÚC (Khóa nộp)",
                    new Color(254, 242, 242),
                    new Color(220, 38, 38),
                    new Color(254, 202, 202)
            );
            return;
        }

        Long startMs = state.getContestStartTimeMs();
        Long endMs = state.getContestEndTimeMs();

        if (startMs != null && now < startMs) {
            long untilStart = startMs - now;
            applyTimerChipStyle(
                    "⏳ Sắp mở: " + formatDuration(untilStart),
                    new Color(254, 243, 199),
                    new Color(180, 83, 9),
                    new Color(253, 230, 138)
            );
        } else if (endMs != null) {
            long remaining = endMs - now;
            if (remaining <= 0L) {
                applyTimerChipStyle(
                        "■ ĐÃ KẾT THÚC (Khóa nộp)",
                        new Color(254, 242, 242),
                        new Color(220, 38, 38),
                        new Color(254, 202, 202)
                );
            } else if (remaining <= 60_000L) {
                applyTimerChipStyle(
                        "⏱ Đang thi — Còn lại: " + formatDuration(remaining),
                        new Color(254, 242, 242),
                        new Color(220, 38, 38),
                        new Color(254, 202, 202)
                );
            } else if (remaining <= 300_000L) {
                applyTimerChipStyle(
                        "⏱ Đang thi — Còn lại: " + formatDuration(remaining),
                        new Color(254, 243, 199),
                        new Color(180, 83, 9),
                        new Color(253, 230, 138)
                );
            } else {
                applyTimerChipStyle(
                        "⏱ Đang thi — Còn lại: " + formatDuration(remaining),
                        new Color(236, 253, 245),
                        new Color(5, 150, 105),
                        new Color(167, 243, 208)
                );
            }
        } else if ("ENDED".equals(state.getStatus())) {
            applyTimerChipStyle(
                    "■ ĐÃ KẾT THÚC (Khóa nộp)",
                    new Color(254, 242, 242),
                    new Color(220, 38, 38),
                    new Color(254, 202, 202)
            );
        } else {
            applyTimerChipStyle(
                    "⏱ Kỳ thi: Mở tự do",
                    new Color(239, 246, 255),
                    new Color(29, 78, 216),
                    new Color(191, 219, 254)
            );
        }
    }

    private static String resolveEffectiveStatus(ContestStateDTO state, long now) {
        if (state == null) {
            return "RUNNING";
        }
        if (state.isSubmissionsLocked()) {
            return "ENDED";
        }
        Long startMs = state.getContestStartTimeMs();
        if (startMs != null && now < startMs) {
            return "NOT_STARTED";
        }
        Long endMs = state.getContestEndTimeMs();
        if (endMs != null) {
            return (now >= endMs) ? "ENDED" : "RUNNING";
        }
        return "ENDED".equals(state.getStatus()) ? "ENDED" : "RUNNING";
    }

    private static boolean isAutoBroadcastTransition(String previousStatus, String effectiveStatus) {
        if ("NOT_STARTED".equals(previousStatus)) {
            return "RUNNING".equals(effectiveStatus) || "ENDED".equals(effectiveStatus);
        }
        return "RUNNING".equals(previousStatus) && "ENDED".equals(effectiveStatus);
    }

    private void triggerAutoBroadcastOnTransition(String previousStatus, String effectiveStatus) {
        if (shuttingDown.get() || !autoBroadcastInFlight.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                int delivered = controller.broadcastProblemsAndContestState();
                ContestStateDTO freshState = controller.getContestState();
                SwingUtilities.invokeLater(() -> {
                    this.currentContestState = freshState;
                    refreshContestTimerDisplay(false);
                    String statusNote = "RUNNING".equals(effectiveStatus)
                            ? "Kỳ thi đã đến giờ mở đề — tự động đồng bộ tới " + delivered + " thí sinh."
                            : "Kỳ thi đã hết giờ — tự động khóa nộp và đồng bộ tới " + delivered + " thí sinh.";
                    lblRecentEvent.setText(statusNote);
                    queuePanel.appendDispatcherLog(statusNote, "ENDED".equals(effectiveStatus));
                });
            } catch (Exception ex) {
                logger.warn("Auto-broadcast on contest transition {} -> {} failed: {}",
                        previousStatus, effectiveStatus, ex.getMessage());
            } finally {
                autoBroadcastInFlight.set(false);
            }
        });
    }

    private static String formatDuration(long millis) {
        if (millis <= 0L) {
            return "00:00:00";
        }
        long totalSeconds = (millis + 999L) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }

    private static String formatContestDateTime(long epochMs) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault())
                .format(CONTEST_TIME_FORMAT);
    }

    private static long parseContestDateTime(String input, String fieldLabel) {
        String trimmed = (input != null) ? input.trim() : "";
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Vui lòng nhập " + fieldLabel + " theo định dạng yyyy-MM-dd HH:mm.");
        }
        try {
            return LocalDateTime.parse(trimmed, CONTEST_TIME_FORMAT)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(fieldLabel + " không hợp lệ. Định dạng đúng: yyyy-MM-dd HH:mm (ví dụ: 2026-12-04 09:30).");
        }
    }

    private void openContestSettingsDialog() {
        ContestStateDTO snapshot = this.currentContestState != null ? this.currentContestState : controller.getContestState();
        long now = System.currentTimeMillis();

        JDialog dialog = new JDialog(this, "Cài Đặt Giờ Thi & Khóa Nộp Bài", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new MigLayout("insets 16, gap 10", "[right][grow,fill]", "[]"));

        String initialTitle = (snapshot != null && snapshot.getContestTitle() != null && !snapshot.getContestTitle().isBlank())
                ? snapshot.getContestTitle()
                : "Kỳ Thi Lập Trình PulseOJ";
        JTextField txtTitle = new JTextField(initialTitle, 28);

        boolean scheduledInFuture = snapshot != null
                && "NOT_STARTED".equals(snapshot.getStatus())
                && snapshot.getContestStartTimeMs() != null;
        JRadioButton rbStartNow = new JRadioButton("Bắt đầu ngay", !scheduledInFuture);
        JRadioButton rbStartScheduled = new JRadioButton("Hẹn giờ (yyyy-MM-dd HH:mm):", scheduledInFuture);
        ButtonGroup startGroup = new ButtonGroup();
        startGroup.add(rbStartNow);
        startGroup.add(rbStartScheduled);

        String defaultStartStr = scheduledInFuture
                ? formatContestDateTime(snapshot.getContestStartTimeMs())
                : formatContestDateTime(now + 5L * 60_000L);
        JTextField txtStartTime = new JTextField(defaultStartStr, 18);
        txtStartTime.setEnabled(scheduledInFuture);

        boolean hasEndTime = snapshot != null && snapshot.getContestEndTimeMs() != null;
        JRadioButton rbDuration = new JRadioButton("Thời lượng (phút):", !hasEndTime);
        JRadioButton rbEndExact = new JRadioButton("Giờ kết thúc (yyyy-MM-dd HH:mm):", hasEndTime);
        JRadioButton rbUnlimited = new JRadioButton("Không giới hạn", false);
        if (snapshot != null && snapshot.getContestEndTimeMs() == null) {
            rbDuration.setSelected(false);
            rbUnlimited.setSelected(true);
        }
        ButtonGroup endGroup = new ButtonGroup();
        endGroup.add(rbDuration);
        endGroup.add(rbEndExact);
        endGroup.add(rbUnlimited);

        JTextField txtDurationMinutes = new JTextField("90", 10);
        String defaultEndStr = hasEndTime
                ? formatContestDateTime(snapshot.getContestEndTimeMs())
                : formatContestDateTime(now + 90L * 60_000L);
        JTextField txtEndTime = new JTextField(defaultEndStr, 18);

        txtDurationMinutes.setEnabled(rbDuration.isSelected());
        txtEndTime.setEnabled(rbEndExact.isSelected());

        rbStartNow.addActionListener(e -> txtStartTime.setEnabled(false));
        rbStartScheduled.addActionListener(e -> txtStartTime.setEnabled(true));

        rbDuration.addActionListener(e -> {
            txtDurationMinutes.setEnabled(true);
            txtEndTime.setEnabled(false);
        });
        rbEndExact.addActionListener(e -> {
            txtDurationMinutes.setEnabled(false);
            txtEndTime.setEnabled(true);
        });
        rbUnlimited.addActionListener(e -> {
            txtDurationMinutes.setEnabled(false);
            txtEndTime.setEnabled(false);
        });

        JCheckBox chkLocked = new JCheckBox(
                "Khóa nộp bài (Thí sinh không thể nộp code)",
                snapshot != null && snapshot.isSubmissionsLocked()
        );

        JPanel startPanel = new JPanel(new MigLayout("insets 0, gap 6", "[][grow,fill]", "[][]"));
        startPanel.add(rbStartNow, "span 2, wrap");
        startPanel.add(rbStartScheduled);
        startPanel.add(txtStartTime);

        JPanel endPanel = new JPanel(new MigLayout("insets 0, gap 6", "[][grow,fill]", "[][][]"));
        endPanel.add(rbDuration);
        endPanel.add(txtDurationMinutes, "wrap");
        endPanel.add(rbEndExact);
        endPanel.add(txtEndTime, "wrap");
        endPanel.add(rbUnlimited, "span 2");

        dialog.add(new JLabel("Tên Kỳ Thi:"));
        dialog.add(txtTitle, "wrap");
        dialog.add(new JLabel("Thời Điểm Bắt Đầu:"), "top");
        dialog.add(startPanel, "wrap");
        dialog.add(new JLabel("Thời Gian Kết Thúc:"), "top");
        dialog.add(endPanel, "wrap");
        dialog.add(new JLabel("Trạng Thái Nộp Bài:"));
        dialog.add(chkLocked, "wrap");

        JButton btnCancel = new JButton("Hủy");
        btnCancel.addActionListener(e -> dialog.dispose());

        JButton btnSave = new JButton("Áp Dụng & Đồng Bộ");
        btnSave.setBackground(new Color(79, 70, 229));
        btnSave.setForeground(Color.WHITE);
        btnSave.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnSave.addActionListener(e -> {
            String title = txtTitle.getText().trim();
            if (title.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Vui lòng nhập Tên kỳ thi.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean locked = chkLocked.isSelected();
            Long startMs = null;
            if (rbStartScheduled.isSelected()) {
                try {
                    startMs = parseContestDateTime(txtStartTime.getText(), "Thời gian bắt đầu");
                } catch (IllegalArgumentException ex) {
                    JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                    return;
                }
            }

            boolean useStartForMinutes = false;
            int durationMinutes = 0;
            Long endMs = null;

            if (rbDuration.isSelected()) {
                try {
                    durationMinutes = Integer.parseInt(txtDurationMinutes.getText().trim());
                    if (durationMinutes <= 0) {
                        throw new NumberFormatException("non-positive");
                    }
                } catch (NumberFormatException ex) {
                    JOptionPane.showMessageDialog(dialog, "Thời lượng (phút) phải là số nguyên dương.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                if (rbStartNow.isSelected() && !locked) {
                    useStartForMinutes = true;
                } else {
                    long baseStart = (startMs != null) ? startMs : System.currentTimeMillis();
                    if (startMs == null) {
                        startMs = baseStart;
                    }
                    endMs = baseStart + durationMinutes * 60_000L;
                }
            } else if (rbEndExact.isSelected()) {
                try {
                    endMs = parseContestDateTime(txtEndTime.getText(), "Thời gian kết thúc");
                } catch (IllegalArgumentException ex) {
                    JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                long effectiveStart = (startMs != null) ? startMs : System.currentTimeMillis();
                if (endMs <= effectiveStart) {
                    JOptionPane.showMessageDialog(dialog, "Thời gian kết thúc phải sau thời điểm bắt đầu.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                    return;
                }
            }

            btnSave.setEnabled(false);
            final boolean callStartForMinutes = useStartForMinutes;
            final int finalDuration = durationMinutes;
            final Long finalStartMs = startMs;
            final Long finalEndMs = endMs;

            CompletableFuture.supplyAsync(() -> callStartForMinutes
                            ? controller.startContestForMinutes(finalDuration, title)
                            : controller.setContestWindow(title, finalStartMs, finalEndMs, locked))
                    .whenComplete((updatedState, error) -> SwingUtilities.invokeLater(() -> {
                        if (error != null) {
                            btnSave.setEnabled(true);
                            String msg = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
                            JOptionPane.showMessageDialog(dialog, "Không thể cập nhật giờ thi: " + msg, "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                            return;
                        }
                        this.currentContestState = updatedState;
                        refreshContestTimerDisplay();
                        String logMsg = "Đã cập nhật cấu hình giờ thi [" + title + "] và đồng bộ tới thí sinh.";
                        lblRecentEvent.setText(logMsg);
                        queuePanel.appendDispatcherLog(logMsg, false);
                        dialog.dispose();
                    }));
        });

        JPanel btnPanel = new JPanel(new MigLayout("insets 6 0 0 0, gap 8", "[][]", "[]"));
        btnPanel.add(btnCancel);
        btnPanel.add(btnSave);
        dialog.add(btnPanel, "span 2, align right");

        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void extendContestAction() {
        runContestActionAsync(
                btnExtend15Min,
                "Không thể gia hạn giờ thi",
                () -> controller.extendContestMinutes(15),
                state -> {
                    this.currentContestState = state;
                    refreshContestTimerDisplay();
                    String msg = "Đã gia hạn thời gian làm bài thêm +15 phút.";
                    lblRecentEvent.setText(msg);
                    queuePanel.appendDispatcherLog(msg, false);
                }
        );
    }

    private void endContestAction() {
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Bạn có chắc chắn muốn kết thúc kỳ thi ngay lập tức và khóa nộp bài toàn phòng thi?",
                "Xác Nhận Kết Thúc Kỳ Thi",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }
        runContestActionAsync(
                btnEndContest,
                "Không thể kết thúc kỳ thi",
                controller::endContestNow,
                state -> {
                    this.currentContestState = state;
                    refreshContestTimerDisplay();
                    String msg = "Kỳ thi đã kết thúc và khóa nộp bài.";
                    lblRecentEvent.setText(msg);
                    queuePanel.appendDispatcherLog(msg, true);
                }
        );
    }

    private void syncProblemsToClientsAction() {
        runContestActionAsync(
                btnSyncClients,
                "Không thể đồng bộ đề xuống Client",
                controller::broadcastProblemsAndContestState,
                deliveredCount -> {
                    String msg = "Đã đồng bộ đề bài & giờ thi tới " + deliveredCount + " máy thí sinh đang trực tuyến.";
                    lblRecentEvent.setText(msg);
                    queuePanel.appendDispatcherLog(msg, false);
                    JOptionPane.showMessageDialog(
                            this,
                            msg,
                            "Đồng Bộ Thành Công",
                            JOptionPane.INFORMATION_MESSAGE
                    );
                }
        );
    }

    private <T> void runContestActionAsync(JButton button, String errorPrefix, Supplier<T> task, Consumer<T> onSuccess) {
        button.setEnabled(false);
        CompletableFuture.supplyAsync(task)
                .whenComplete((result, error) -> SwingUtilities.invokeLater(() -> {
                    button.setEnabled(true);
                    if (error != null) {
                        String errMsg = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
                        queuePanel.appendDispatcherLog(errorPrefix + ": " + errMsg, true);
                        JOptionPane.showMessageDialog(
                                this,
                                errorPrefix + ": " + errMsg,
                                "Lỗi Hệ Thống",
                                JOptionPane.ERROR_MESSAGE
                        );
                        return;
                    }
                    onSuccess.accept(result);
                }));
    }

    // =========================================================================
    // MasterUiListener Callbacks (All updates routed to Swing EDT)
    // =========================================================================

    @Override
    public void onContestStateChanged(ContestStateDTO state) {
        SwingUtilities.invokeLater(() -> {
            this.currentContestState = state;
            refreshContestTimerDisplay();
        });
    }

    @Override
    public void onSubmissionQueued(SubmissionDTO submission) {
        SwingUtilities.invokeLater(() -> {
            String msg = "Queued sub #" + submission.getId() + " (" + submission.getProblemCode() + ")";
            lblRecentEvent.setText(msg);
            queuePanel.appendDispatcherLog(msg, false);
            queuePanel.upsertSubmissionRow(submission);
        });
    }

    @Override
    public void onSubmissionRequeued(SubmissionDTO submission, String failedWorkerId, int retryAttempt) {
        SwingUtilities.invokeLater(() -> {
            queuePanel.upsertSubmissionRow(submission);
        });
    }

    @Override
    public void onSubmissionDispatched(int submissionId, String workerId) {
        SwingUtilities.invokeLater(() -> {
            String msg = "Dispatched sub #" + submissionId + " -> [" + workerId + "]";
            lblRecentEvent.setText(msg);
            queuePanel.appendDispatcherLog(msg, false);
            queuePanel.markSubmissionDispatched(submissionId, workerId);
        });
    }

    @Override
    public void onTestProgressUpdate(JudgeResultDTO result) {
        SwingUtilities.invokeLater(() -> {
            queuePanel.updateSubmissionProgress(result);
            lblRecentEvent.setText(String.format("Sub #%d Test %d/%d: %s",
                    result.getSubmissionId(), result.getCurrentTestIndex(), result.getTotalTests(), result.getVerdict()));
        });
    }

    @Override
    public void onSubmissionCompleted(SubmissionDTO submission) {
        SwingUtilities.invokeLater(() -> {
            queuePanel.updateSubmissionFinal(submission);
            String msg = String.format("Sub #%d Completed: %s (%d ms)",
                    submission.getId(), submission.getVerdict(), submission.getExecutionTimeMs());
            lblRecentEvent.setText(msg);
            String compilerOut = submission.getCompilerOutput();
            boolean isAbort = compilerOut != null && compilerOut.toLowerCase().contains("aborted");
            queuePanel.appendDispatcherLog(msg, isAbort);
        });
    }

    @Override
    public void onContestantUpdated(ContestantDTO contestant) {
        SwingUtilities.invokeLater(contestantPanel::refreshTableAsync);
    }

    @Override
    public void onServerLog(String message) {
        SwingUtilities.invokeLater(() -> {
            String safeMsg = (message != null) ? message : "";
            lblRecentEvent.setText(safeMsg);
            String lower = safeMsg.toLowerCase();
            boolean isAlert = lower.contains("failover")
                    || lower.contains("aborted")
                    || lower.contains("crashed")
                    || lower.contains("poison")
                    || lower.contains("error")
                    || lower.contains("died")
                    || lower.contains("offline");
            queuePanel.appendDispatcherLog(safeMsg, isAlert);
        });
    }
}
