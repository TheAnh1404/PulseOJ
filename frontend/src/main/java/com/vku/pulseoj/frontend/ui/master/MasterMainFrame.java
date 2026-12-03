package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.backend.master.MasterUiListener;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.frontend.ui.monitor.ClusterMonitorPanel;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * [TV1 & TV4] Master Server Main Application Window (Teacher's Control Console).
 */
public class MasterMainFrame extends JFrame implements MasterUiListener {

    private static final Logger logger = LoggerFactory.getLogger(MasterMainFrame.class);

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

        setLayout(new BorderLayout());
        add(headerBanner, BorderLayout.NORTH);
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

        // Start Master Server Backend in background
        startMasterBackend();
    }

    private void startMasterBackend() {
        new Thread(() -> {
            try {
                controller.startServer(1099, this, clusterMonitorPanel);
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
        lblRecentEvent.setText("Đang dừng Master Server...");
        lblServerStatus.setText("Status: Stopping...");
        CompletableFuture.runAsync(() -> {
            try {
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

    // =========================================================================
    // MasterUiListener Callbacks (All updates routed to Swing EDT)
    // =========================================================================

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
