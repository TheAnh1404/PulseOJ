package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.enums.Verdict;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * [TV1] Master Live Submission Queue & Dispatch Monitor Panel.
 */
public class SubmissionQueuePanel extends JPanel {

    private static final Logger logger = LoggerFactory.getLogger(SubmissionQueuePanel.class);
    private static final int MAX_LOG_LENGTH = 120_000;

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final MasterBackendController controller;
    private final DefaultTableModel tableModel;
    private final JTable table;
    private final JLabel lblStats = new JLabel("Submissions in DB: 0 | Queue: 0");
    private final JTextPane txtDispatcherLog = new JTextPane();

    public SubmissionQueuePanel(MasterBackendController controller) {
        this.controller = controller;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        // Top Stats bar
        JPanel topBar = new JPanel(new MigLayout("insets 4 8 8 8, fillx", "[grow][]", "[]"));
        lblStats.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblStats.setForeground(new Color(51, 65, 85));
        topBar.add(lblStats, "align left");

        JPanel rightControls = new JPanel(new MigLayout("insets 0, gap 10", "[][]", "[]"));
        JLabel lblHint = new JLabel("► Nhấp đúp chuột vào bài nộp để xem mã nguồn & chẩn đoán");
        lblHint.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        lblHint.setForeground(new Color(100, 116, 139));
        rightControls.add(lblHint);

        JButton btnRefresh = new JButton("► Làm Mới Hàng Đợi");
        btnRefresh.setBackground(new Color(37, 99, 235));
        btnRefresh.setForeground(Color.WHITE);
        btnRefresh.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnRefresh.addActionListener(e -> refreshSubmissionsAsync());
        rightControls.add(btnRefresh);

        topBar.add(rightControls, "align right");
        add(topBar, BorderLayout.NORTH);

        // Submissions Table
        String[] cols = {"Mã ID", "Thí Sinh", "Đề Bài", "Ngôn Ngữ", "Kết Quả (Verdict)", "Thời Gian (ms)", "Máy Chấm (Worker)", "Thời Điểm Nộp"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        table = new JTable(tableModel);
        table.setRowHeight(30);

        // Custom Modern Badge Cell Renderer for Verdict column (index 4)
        table.getColumnModel().getColumn(4).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (value != null && !isSelected) {
                    String str = value.toString();
                    if (str.startsWith("AC") || str.contains("Accepted")) {
                        c.setBackground(new Color(222, 247, 236)); // Soft emerald
                        c.setForeground(new Color(3, 84, 63));
                    } else if (str.startsWith("WA")) {
                        c.setBackground(new Color(253, 232, 232)); // Soft red
                        c.setForeground(new Color(155, 28, 28));
                    } else if (str.startsWith("TLE")) {
                        c.setBackground(new Color(254, 240, 138)); // Soft amber
                        c.setForeground(new Color(113, 63, 18));
                    } else if (str.startsWith("RE")) {
                        c.setBackground(new Color(237, 235, 254)); // Soft purple
                        c.setForeground(new Color(85, 33, 181));
                    } else if (str.startsWith("CE")) {
                        c.setBackground(new Color(243, 244, 246)); // Soft gray
                        c.setForeground(new Color(31, 41, 55));
                    } else if (str.startsWith("RUNNING")) {
                        c.setBackground(new Color(225, 239, 254)); // Soft blue
                        c.setForeground(new Color(30, 66, 159));
                    } else {
                        c.setBackground(new Color(254, 249, 195)); // Soft yellow
                        c.setForeground(new Color(133, 77, 14));
                    }
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                }
                return c;
            }
        });

        JScrollPane scrollPane = new JScrollPane(table);
        scrollPane.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));

        JPanel queuePanel = new JPanel(new BorderLayout());
        queuePanel.setBorder(BorderFactory.createTitledBorder("Hàng Đợi Bài Nộp Thời Gian Thực (Live Queue)"));
        queuePanel.add(scrollPane, BorderLayout.CENTER);

        // Bottom Dispatcher & Auto-Failover Log Panel
        txtDispatcherLog.setEditable(false);
        txtDispatcherLog.setFont(new Font("Consolas", Font.PLAIN, 12));
        txtDispatcherLog.setBackground(new Color(248, 250, 252));

        JScrollPane logScrollPane = new JScrollPane(txtDispatcherLog);
        logScrollPane.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));

        JPanel logHeader = new JPanel(new MigLayout("insets 0 4 4 4, fillx", "[grow][]", "[]"));
        JLabel lblLogHint = new JLabel("Theo dõi sự kiện phân phối bài chấm, lỗi worker và thu hồi bài tự động (Auto-Failover)");
        lblLogHint.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        lblLogHint.setForeground(new Color(100, 116, 139));
        JButton btnClearLog = new JButton("Xóa Nhật Ký");
        btnClearLog.setBackground(new Color(241, 245, 249));
        btnClearLog.setForeground(new Color(51, 65, 85));
        btnClearLog.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        btnClearLog.addActionListener(e -> txtDispatcherLog.setText(""));
        logHeader.add(lblLogHint, "align left");
        logHeader.add(btnClearLog, "align right");

        JPanel logPanel = new JPanel(new BorderLayout(4, 4));
        logPanel.setBorder(BorderFactory.createTitledBorder("Nhật Ký Điều Phối & Auto-Failover (Failover & Dispatcher Log)"));
        logPanel.add(logHeader, BorderLayout.NORTH);
        logPanel.add(logScrollPane, BorderLayout.CENTER);

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, queuePanel, logPanel);
        splitPane.setResizeWeight(0.68);
        add(splitPane, BorderLayout.CENTER);

        // Double-click to inspect submission details and source code
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int selectedRow = table.getSelectedRow();
                    if (selectedRow >= 0) {
                        int subId = ((Number) tableModel.getValueAt(selectedRow, 0)).intValue();
                        showSubmissionDetailsDialog(subId);
                    }
                }
            }
        });

        refreshSubmissionsAsync();
    }

    private void showSubmissionDetailsDialog(int submissionId) {
        CompletableFuture.runAsync(() -> {
            SubmissionDTO sub;
            try {
                sub = controller.getSubmissionById(submissionId);
            } catch (Exception ex) {
                logger.error("Failed to fetch details for submission #{}: {}", submissionId, ex.getMessage(), ex);
                return;
            }
            if (sub == null) return;
            SwingUtilities.invokeLater(() -> {
                JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                        "Chi Tiết Bài Nộp #" + sub.getId() + " — Thí sinh: " + sub.getContestantUsername() + " [" + sub.getProblemCode() + "]",
                        JDialog.ModalityType.MODELESS);
                dialog.setSize(700, 540);
                dialog.setLocationRelativeTo(this);
                dialog.setLayout(new BorderLayout(10, 10));

                JPanel infoPanel = new JPanel(new MigLayout("insets 10 14 10 14, gap 10", "[right][grow,fill][right][grow,fill][right][grow,fill]", "[][][]"));
                infoPanel.setBorder(BorderFactory.createTitledBorder("Thông Tin Bài Nộp"));

                infoPanel.add(new JLabel("Mã Bài Nộp:"));
                infoPanel.add(new JLabel("#" + sub.getId()));
                infoPanel.add(new JLabel("Thí Sinh:"));
                infoPanel.add(new JLabel(sub.getContestantUsername()));
                infoPanel.add(new JLabel("Đề Bài:"));
                infoPanel.add(new JLabel(sub.getProblemCode()), "wrap");

                infoPanel.add(new JLabel("Ngôn Ngữ:"));
                infoPanel.add(new JLabel(String.valueOf(sub.getLanguage())));
                infoPanel.add(new JLabel("Kết Quả:"));
                JLabel lblV = new JLabel(String.valueOf(sub.getVerdict()));
                lblV.setFont(new Font("Segoe UI", Font.BOLD, 12));
                if (sub.getVerdict() == Verdict.AC) {
                    lblV.setForeground(new Color(5, 150, 105));
                } else if (sub.getVerdict() == Verdict.PENDING || sub.getVerdict() == Verdict.RUNNING) {
                    lblV.setForeground(new Color(37, 99, 235));
                } else {
                    lblV.setForeground(new Color(220, 38, 38));
                }
                infoPanel.add(lblV);
                infoPanel.add(new JLabel("Trạm Chấm:"));
                infoPanel.add(new JLabel(sub.getWorkerId() != null ? sub.getWorkerId() : "---"), "wrap");

                infoPanel.add(new JLabel("Thời Gian:"));
                infoPanel.add(new JLabel(sub.getExecutionTimeMs() + " ms"));
                infoPanel.add(new JLabel("Bộ Nhớ:"));
                infoPanel.add(new JLabel(sub.getMemoryUsedKb() + " KB"));
                infoPanel.add(new JLabel("Thời Điểm:"));
                infoPanel.add(new JLabel(sub.getSubmittedAt() > 0 ? formatEpochTime(sub.getSubmittedAt()) : "N/A"), "wrap");

                JTabbedPane tabs = new JTabbedPane();

                JTextArea txtSource = new JTextArea(sub.getSourceCode() != null ? sub.getSourceCode() : "");
                txtSource.setEditable(false);
                txtSource.setFont(new Font("Consolas", Font.PLAIN, 13));
                tabs.addTab("Mã Nguồn Đã Nộp", new JScrollPane(txtSource));

                JTextArea txtOutput = new JTextArea(
                        (sub.getCompilerOutput() != null && !sub.getCompilerOutput().isBlank())
                                ? sub.getCompilerOutput()
                                : "Không có lỗi biên dịch hoặc thông báo lỗi hệ thống."
                );
                txtOutput.setEditable(false);
                txtOutput.setFont(new Font("Consolas", Font.PLAIN, 13));
                tabs.addTab("Thông Báo Biên Dịch & Chẩn Đoán", new JScrollPane(txtOutput));

                dialog.add(infoPanel, BorderLayout.NORTH);
                dialog.add(tabs, BorderLayout.CENTER);

                JButton btnClose = new JButton("Đóng");
                btnClose.addActionListener(ev -> dialog.dispose());
                JPanel south = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT));
                south.add(btnClose);
                dialog.add(south, BorderLayout.SOUTH);

                dialog.setVisible(true);
            });
        });
    }

    public void refreshSubmissionsAsync() {
        CompletableFuture.runAsync(() -> {
            try {
                List<SubmissionDTO> list = controller.getAllSubmissions();
                SwingUtilities.invokeLater(() -> {
                    tableModel.setRowCount(0);
                    for (SubmissionDTO s : list) {
                        tableModel.addRow(toRowData(s));
                    }
                    updateStatsLabel();
                });
            } catch (Exception ex) {
                logger.error("Failed to refresh submissions queue: {}", ex.getMessage(), ex);
            }
        });
    }

    public void upsertSubmissionRow(SubmissionDTO sub) {
        if (sub == null || sub.getId() == null) {
            return;
        }
        runOnEdt(() -> {
            int row = findRowBySubmissionId(sub.getId());
            Object[] rowData = toRowData(sub);
            if (row >= 0) {
                for (int col = 0; col < rowData.length; col++) {
                    tableModel.setValueAt(rowData[col], row, col);
                }
            } else {
                tableModel.insertRow(0, rowData);
            }
            updateStatsLabel();
        });
    }

    public void markSubmissionDispatched(int submissionId, String workerId) {
        runOnEdt(() -> {
            int row = findRowBySubmissionId(submissionId);
            if (row >= 0) {
                tableModel.setValueAt(Verdict.RUNNING.name(), row, 4);
                tableModel.setValueAt(workerId != null ? workerId : "---", row, 6);
            } else {
                refreshSubmissionsAsync();
            }
            updateStatsLabel();
        });
    }

    public void updateSubmissionProgress(JudgeResultDTO result) {
        if (result == null) {
            return;
        }
        runOnEdt(() -> {
            int row = findRowBySubmissionId(result.getSubmissionId());
            if (row >= 0) {
                String progressStr = "RUNNING (" + result.getCurrentTestIndex() + "/" + result.getTotalTests() + ")";
                tableModel.setValueAt(progressStr, row, 4);
                tableModel.setValueAt(result.getExecutionTimeMs(), row, 5);
                tableModel.setValueAt(result.getWorkerId() != null ? result.getWorkerId() : "---", row, 6);
            }
        });
    }

    public void updateSubmissionFinal(SubmissionDTO sub) {
        if (sub == null || sub.getId() == null) {
            return;
        }
        runOnEdt(() -> {
            int row = findRowBySubmissionId(sub.getId());
            if (row >= 0) {
                tableModel.setValueAt(sub.getVerdict() != null ? sub.getVerdict().name() : "UNKNOWN", row, 4);
                tableModel.setValueAt(sub.getExecutionTimeMs(), row, 5);
                tableModel.setValueAt(sub.getWorkerId() != null ? sub.getWorkerId() : "---", row, 6);
            } else {
                refreshSubmissionsAsync();
            }
            updateStatsLabel();
        });
    }

    private Object[] toRowData(SubmissionDTO sub) {
        return new Object[]{
                sub.getId(),
                sub.getContestantUsername(),
                sub.getProblemCode(),
                sub.getLanguage() != null ? sub.getLanguage().name() : "N/A",
                sub.getVerdict() != null ? sub.getVerdict().name() : "PENDING",
                sub.getExecutionTimeMs(),
                sub.getWorkerId() != null ? sub.getWorkerId() : "---",
                sub.getSubmittedAt() > 0 ? formatEpochTime(sub.getSubmittedAt()) : "N/A"
        };
    }

    private String formatEpochTime(long epochMillis) {
        return TIME_FMT.format(Instant.ofEpochMilli(epochMillis));
    }

    private int findRowBySubmissionId(int submissionId) {
        for (int r = 0; r < tableModel.getRowCount(); r++) {
            Object val = tableModel.getValueAt(r, 0);
            if (val instanceof Number && ((Number) val).intValue() == submissionId) {
                return r;
            }
        }
        return -1;
    }

    private void updateStatsLabel() {
        int activeLoad = (controller.getDispatcher() != null)
                ? controller.getDispatcher().getTotalActiveQueueLoad()
                : 0;
        lblStats.setText("Submissions in DB: " + tableModel.getRowCount() + " | In-Flight/Queue: " + activeLoad);
    }

    private void runOnEdt(Runnable task) {
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    /**
     * Appends a timestamped and color-coded entry to the Failover & Dispatcher log pane.
     *
     * @param message log content
     * @param isAlert true to force red bold alert styling (failover, error, poison pill)
     */
    public void appendDispatcherLog(String message, boolean isAlert) {
        if (message == null || message.isBlank()) {
            return;
        }
        Runnable task = () -> appendDispatcherLogOnEdt(message, isAlert);
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    private void appendDispatcherLogOnEdt(String message, boolean isAlert) {
        StyledDocument doc = txtDispatcherLog.getStyledDocument();
        try {
            if (doc.getLength() > MAX_LOG_LENGTH) {
                doc.remove(0, doc.getLength() - (MAX_LOG_LENGTH / 2));
            }

            String timestamp = "[" + formatEpochTime(System.currentTimeMillis()) + "] ";
            Style tsStyle = doc.addStyle("timestamp", null);
            StyleConstants.setForeground(tsStyle, new Color(100, 116, 139));
            StyleConstants.setBold(tsStyle, false);

            Style msgStyle = resolveMessageStyle(doc, message, isAlert);

            doc.insertString(doc.getLength(), timestamp, tsStyle);
            doc.insertString(doc.getLength(), message + "\n", msgStyle);
            txtDispatcherLog.setCaretPosition(doc.getLength());
        } catch (BadLocationException e) {
            logger.warn("Failed to append dispatcher log entry: {}", e.getMessage());
        }
    }

    private Style resolveMessageStyle(StyledDocument doc, String message, boolean isAlert) {
        Style msgStyle = doc.addStyle("logEntry", null);
        String upper = message.toUpperCase();
        boolean alertDetected = isAlert
                || upper.contains("FAILOVER")
                || upper.contains("POISON")
                || upper.contains("ABORTED")
                || upper.contains("CRASHED")
                || upper.contains("ERROR")
                || upper.contains("DIED")
                || upper.contains("OFFLINE")
                || upper.contains("LỖI");

        if (alertDetected) {
            StyleConstants.setForeground(msgStyle, new Color(220, 38, 38));
            StyleConstants.setBold(msgStyle, true);
        } else if (upper.contains("COMPLETED") || upper.contains("REGISTERED") || upper.contains("THÀNH CÔNG")) {
            StyleConstants.setForeground(msgStyle, new Color(5, 150, 105));
            StyleConstants.setBold(msgStyle, upper.contains("COMPLETED"));
        } else if (upper.contains("DISPATCHED") || upper.contains("QUEUED") || upper.contains("THÔNG BÁO")) {
            StyleConstants.setForeground(msgStyle, new Color(37, 99, 235));
            StyleConstants.setBold(msgStyle, false);
        } else {
            StyleConstants.setForeground(msgStyle, new Color(30, 41, 59));
            StyleConstants.setBold(msgStyle, false);
        }
        return msgStyle;
    }
}
