package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [TV1] Problem & Hidden Test Case Management Panel.
 * CRUD for problems, setting time/memory limits, and creating test cases.
 */
public class ProblemManagementPanel extends JPanel {

    private static final Logger logger = LoggerFactory.getLogger(ProblemManagementPanel.class);
    private static final DateTimeFormatter INPUT_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter SHORT_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm dd/MM");
    private final MasterBackendController controller;
    private final AtomicInteger selectionRequestSeq = new AtomicInteger(0);

    private final DefaultTableModel problemsModel;
    private final JTable problemsTable;

    private final DefaultTableModel testCasesModel;
    private final JTable testCasesTable;

    private final JTextArea txtDescription = new JTextArea();
    private final JLabel lblProblemDetails = new JLabel("Chọn một đề bài từ danh sách bên trái để xem chi tiết");

    private final JButton btnNewProblem = new JButton("+ Tạo Đề Bài Mới");
    private final JButton btnEditProblem = new JButton("Sửa Đề Bài");
    private final JButton btnDeleteProblem = new JButton("Xóa Đề Bài");
    private final JButton btnAddTestCase = new JButton("+ Thêm Test Case");
    private final JButton btnEditTestCase = new JButton("Sửa Test");
    private final JButton btnDeleteTestCase = new JButton("Xóa Test");
    private final JButton btnRefresh = new JButton("► Làm Mới");

    private ProblemDTO currentSelectedProblem;
    private List<TestCaseDTO> currentTestCases = new ArrayList<>();

    public ProblemManagementPanel(MasterBackendController controller) {
        this.controller = controller;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        // 1. Problems Table (Left)
        String[] problemCols = {"ID", "Mã", "Tên Đề Bài", "TL (ms)", "ML (MB)", "Lịch Mở / Đóng"};
        problemsModel = new DefaultTableModel(problemCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        problemsTable = new JTable(problemsModel);
        problemsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        problemsTable.setRowHeight(30);
        problemsTable.getColumnModel().getColumn(0).setPreferredWidth(36);
        problemsTable.getColumnModel().getColumn(1).setPreferredWidth(78);
        problemsTable.getColumnModel().getColumn(2).setPreferredWidth(150);
        problemsTable.getColumnModel().getColumn(3).setPreferredWidth(55);
        problemsTable.getColumnModel().getColumn(4).setPreferredWidth(55);
        problemsTable.getColumnModel().getColumn(5).setPreferredWidth(145);
        problemsTable.getColumnModel().getColumn(5).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (!isSelected) {
                    String text = (value != null) ? value.toString() : "";
                    if (text.startsWith("Đang mở")) {
                        c.setForeground(new Color(5, 150, 105));
                        c.setBackground(new Color(236, 253, 245));
                    } else if (text.startsWith("Sắp mở")) {
                        c.setForeground(new Color(180, 83, 9));
                        c.setBackground(new Color(254, 243, 199));
                    } else if (text.startsWith("Đã đóng")) {
                        c.setForeground(new Color(220, 38, 38));
                        c.setBackground(new Color(254, 242, 242));
                    } else {
                        c.setForeground(new Color(51, 65, 85));
                        c.setBackground(new Color(241, 245, 249));
                    }
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 11f));
                }
                return c;
            }
        });

        JPanel leftPanel = new JPanel(new BorderLayout(5, 5));
        leftPanel.setBorder(BorderFactory.createTitledBorder("Danh Sách Đề Bài Kỳ Thi"));
        JScrollPane leftScroll = new JScrollPane(problemsTable);
        leftScroll.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));
        leftPanel.add(leftScroll, BorderLayout.CENTER);
        leftPanel.setPreferredSize(new Dimension(520, 500));

        // 2. Right Panel (Problem details & Test Cases)
        JPanel rightPanel = new JPanel(new BorderLayout(5, 5));
        rightPanel.setBorder(BorderFactory.createTitledBorder("Nội Dung Chi Tiết Đề Bài & Bộ Test"));

        // Description view
        lblProblemDetails.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblProblemDetails.setForeground(new Color(15, 23, 42));
        lblProblemDetails.setBorder(BorderFactory.createEmptyBorder(6, 6, 8, 6));

        txtDescription.setEditable(false);
        txtDescription.setLineWrap(true);
        txtDescription.setWrapStyleWord(true);
        txtDescription.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        txtDescription.setBackground(new Color(248, 250, 252));
        txtDescription.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JScrollPane descScroll = new JScrollPane(txtDescription);
        descScroll.setPreferredSize(new Dimension(400, 160));
        descScroll.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));

        JPanel detailHeader = new JPanel(new BorderLayout());
        detailHeader.add(lblProblemDetails, BorderLayout.NORTH);
        detailHeader.add(descScroll, BorderLayout.CENTER);

        // Test Cases Table
        String[] testCols = {"Thứ Tự", "Loại Test", "Dữ Liệu Input (Mẫu)", "Output Mong Muốn"};
        testCasesModel = new DefaultTableModel(testCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        testCasesTable = new JTable(testCasesModel);
        testCasesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        testCasesTable.setRowHeight(28);

        // Test Case Type Renderer
        testCasesTable.getColumnModel().getColumn(1).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (value != null && !isSelected) {
                    String str = value.toString();
                    if (str.contains("YES") || str.contains("MẪU")) {
                        c.setForeground(new Color(3, 105, 161)); // Blue
                        c.setBackground(new Color(224, 242, 254)); // Soft blue
                    } else {
                        c.setForeground(new Color(180, 83, 9)); // Amber
                        c.setBackground(new Color(254, 243, 199)); // Soft amber
                    }
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 11f));
                }
                return c;
            }
        });

        JPanel testCasesPanel = new JPanel(new BorderLayout());
        testCasesPanel.setBorder(BorderFactory.createTitledBorder("Bộ Test Cases (Test Mẫu Công Khai & Test Ẩn Master/Worker)"));
        JScrollPane testScroll = new JScrollPane(testCasesTable);
        testScroll.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));
        testCasesPanel.add(testScroll, BorderLayout.CENTER);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, detailHeader, testCasesPanel);
        rightSplit.setResizeWeight(0.4);
        rightPanel.add(rightSplit, BorderLayout.CENTER);

        // Split Left and Right
        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel);
        mainSplit.setResizeWeight(0.42);
        add(mainSplit, BorderLayout.CENTER);

        // 3. Bottom Toolbar
        JPanel bottomBar = new JPanel(new MigLayout("insets 8 4 4 4, gap 8, fillx", "[][][]16[][][]push[]", "[]"));

        btnNewProblem.setBackground(new Color(37, 99, 235));
        btnNewProblem.setForeground(Color.WHITE);
        btnNewProblem.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnEditProblem.setBackground(new Color(217, 119, 6));
        btnEditProblem.setForeground(Color.WHITE);
        btnEditProblem.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnDeleteProblem.setBackground(new Color(220, 38, 38));
        btnDeleteProblem.setForeground(Color.WHITE);
        btnDeleteProblem.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnAddTestCase.setBackground(new Color(5, 150, 105));
        btnAddTestCase.setForeground(Color.WHITE);
        btnAddTestCase.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnEditTestCase.setBackground(new Color(14, 116, 144));
        btnEditTestCase.setForeground(Color.WHITE);
        btnEditTestCase.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnDeleteTestCase.setBackground(new Color(185, 28, 28));
        btnDeleteTestCase.setForeground(Color.WHITE);
        btnDeleteTestCase.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnRefresh.setBackground(new Color(241, 245, 249));
        btnRefresh.setForeground(new Color(51, 65, 85));

        bottomBar.add(btnNewProblem);
        bottomBar.add(btnEditProblem);
        bottomBar.add(btnDeleteProblem);
        bottomBar.add(btnAddTestCase);
        bottomBar.add(btnEditTestCase);
        bottomBar.add(btnDeleteTestCase);
        bottomBar.add(btnRefresh);
        add(bottomBar, BorderLayout.SOUTH);

        // Events
        problemsTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                onProblemSelected();
            }
        });

        btnNewProblem.addActionListener(e -> showCreateProblemDialog());
        btnEditProblem.addActionListener(e -> showEditProblemDialog());
        btnDeleteProblem.addActionListener(e -> deleteProblemAction());
        btnAddTestCase.addActionListener(e -> showAddTestCaseDialog());
        btnEditTestCase.addActionListener(e -> showEditTestCaseDialog());
        btnDeleteTestCase.addActionListener(e -> deleteTestCaseAction());
        btnRefresh.addActionListener(e -> refreshProblemsAsync());

        // Initial Load
        refreshProblemsAsync();
    }

    public void refreshProblemsAsync() {
        Integer selectedId = (currentSelectedProblem != null) ? currentSelectedProblem.getId() : null;
        refreshProblemsAsync(selectedId);
    }

    private void refreshProblemsAsync(Integer selectProblemId) {
        CompletableFuture.runAsync(() -> {
            try {
                List<ProblemDTO> list = controller.getAllProblems();
                SwingUtilities.invokeLater(() -> {
                    problemsModel.setRowCount(0);
                    long nowMs = System.currentTimeMillis();
                    int rowToSelect = -1;
                    for (int i = 0; i < list.size(); i++) {
                        ProblemDTO p = list.get(i);
                        problemsModel.addRow(new Object[]{
                                p.getId(),
                                p.getCode(),
                                p.getTitle(),
                                p.getTimeLimitMs(),
                                p.getMemoryLimitMb(),
                                formatScheduleBadge(p, nowMs)
                        });
                        if (selectProblemId != null && selectProblemId.equals(p.getId())) {
                            rowToSelect = i;
                        }
                    }
                    if (rowToSelect >= 0) {
                        problemsTable.setRowSelectionInterval(rowToSelect, rowToSelect);
                    } else {
                        clearProblemDetails();
                    }
                });
            } catch (Exception ex) {
                logger.error("Failed to refresh problems list: {}", ex.getMessage(), ex);
            }
        });
    }

    private void clearProblemDetails() {
        currentSelectedProblem = null;
        currentTestCases = new ArrayList<>();
        lblProblemDetails.setText("Chọn một đề bài từ danh sách bên trái để xem chi tiết");
        txtDescription.setText("");
        testCasesModel.setRowCount(0);
    }

    private void onProblemSelected() {
        int row = problemsTable.getSelectedRow();
        if (row < 0) {
            return;
        }

        int id = ((Number) problemsModel.getValueAt(row, 0)).intValue();
        String fallbackCode = String.valueOf(problemsModel.getValueAt(row, 1));
        String fallbackTitle = String.valueOf(problemsModel.getValueAt(row, 2));
        int fallbackTl = ((Number) problemsModel.getValueAt(row, 3)).intValue();
        int fallbackMl = ((Number) problemsModel.getValueAt(row, 4)).intValue();

        int requestId = selectionRequestSeq.incrementAndGet();
        CompletableFuture.runAsync(() -> {
            try {
                ProblemDTO fullProblem = controller.getProblemById(id, true);
                List<TestCaseDTO> tests = (fullProblem != null && fullProblem.getTestCases() != null)
                        ? fullProblem.getTestCases()
                        : controller.getTestCases(id, true);
                List<TestCaseDTO> safeTests = (tests != null) ? new ArrayList<>(tests) : new ArrayList<>();

                SwingUtilities.invokeLater(() -> {
                    if (requestId != selectionRequestSeq.get()) {
                        return;
                    }
                    ProblemDTO selected = (fullProblem != null)
                            ? fullProblem
                            : new ProblemDTO(id, fallbackCode, fallbackTitle, "", fallbackTl, fallbackMl);
                    currentSelectedProblem = selected;
                    currentTestCases = safeTests;
                    String scheduleSummary = formatScheduleDetails(selected, System.currentTimeMillis());
                    String detailText = String.format("[%s] %s | Time: %d ms | Mem: %d MB | %s",
                            selected.getCode(), selected.getTitle(), selected.getTimeLimitMs(),
                            selected.getMemoryLimitMb(), scheduleSummary);
                    lblProblemDetails.setText(detailText);
                    lblProblemDetails.setToolTipText(detailText);

                    if (selected.getDescription() != null && !selected.getDescription().isEmpty()) {
                        txtDescription.setText(selected.getDescription());
                    } else {
                        txtDescription.setText("No description available.");
                    }
                    txtDescription.setCaretPosition(0);

                    testCasesModel.setRowCount(0);
                    for (TestCaseDTO tc : currentTestCases) {
                        testCasesModel.addRow(new Object[]{
                                tc.getTestOrder(),
                                tc.isSample() ? "YES" : "NO (Hidden)",
                                tc.getInputData() != null ? tc.getInputData().replace("\n", " ").trim() : "",
                                tc.getExpectedOutput() != null ? tc.getExpectedOutput().replace("\n", " ").trim() : ""
                        });
                    }
                });
            } catch (Exception ex) {
                logger.error("Failed to load details for problem #{}: {}", id, ex.getMessage(), ex);
            }
        });
    }

    private void showCreateProblemDialog() {
        openProblemDialog(null);
    }

    private void showEditProblemDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        openProblemDialog(currentSelectedProblem);
    }

    private void openProblemDialog(ProblemDTO existingProblem) {
        boolean isEdit = existingProblem != null;
        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                isEdit ? "Sửa Đề Bài [" + existingProblem.getCode() + "]" : "Tạo Đề Bài Mới",
                JDialog.ModalityType.APPLICATION_MODAL
        );
        dialog.setLayout(new MigLayout("insets 15, gap 10", "[right][grow,fill]", "[]"));

        JTextField txtCode = new JTextField(isEdit && existingProblem.getCode() != null ? existingProblem.getCode() : "", 15);
        JTextField txtTitle = new JTextField(isEdit && existingProblem.getTitle() != null ? existingProblem.getTitle() : "", 25);
        JTextField txtTl = new JTextField(isEdit ? String.valueOf(existingProblem.getTimeLimitMs()) : "1000", 10);
        JTextField txtMl = new JTextField(isEdit ? String.valueOf(existingProblem.getMemoryLimitMb()) : "256", 10);
        JTextArea txtDesc = new JTextArea(
                isEdit && existingProblem.getDescription() != null ? existingProblem.getDescription() : "",
                6, 30
        );
        txtDesc.setLineWrap(true);
        txtDesc.setWrapStyleWord(true);

        JTextField txtAvailableFrom = new JTextField(
                isEdit && existingProblem.getAvailableFrom() != null
                        ? formatDateTime(existingProblem.getAvailableFrom(), INPUT_TIME_FORMAT)
                        : "",
                18
        );
        JTextField txtAvailableUntil = new JTextField(
                isEdit && existingProblem.getAvailableUntil() != null
                        ? formatDateTime(existingProblem.getAvailableUntil(), INPUT_TIME_FORMAT)
                        : "",
                18
        );

        JPanel quickSchedulePanel = new JPanel(new MigLayout("insets 0, gap 6", "[][][]", "[]"));
        JButton btnOpenNow60m = new JButton("Mở ngay +60 phút");
        JButton btnOpenIn1mDemo = new JButton("Mở sau 1 phút (Demo)");
        JButton btnClearSchedule = new JButton("Xóa giới hạn");

        btnOpenNow60m.addActionListener(e -> {
            txtAvailableFrom.setText("");
            txtAvailableUntil.setText(formatDateTime(System.currentTimeMillis() + 60L * 60_000L, INPUT_TIME_FORMAT));
        });
        btnOpenIn1mDemo.addActionListener(e -> {
            txtAvailableFrom.setText(formatDateTime(System.currentTimeMillis() + 60_000L, INPUT_TIME_FORMAT));
            txtAvailableUntil.setText("");
        });
        btnClearSchedule.addActionListener(e -> {
            txtAvailableFrom.setText("");
            txtAvailableUntil.setText("");
        });

        quickSchedulePanel.add(btnOpenNow60m);
        quickSchedulePanel.add(btnOpenIn1mDemo);
        quickSchedulePanel.add(btnClearSchedule);

        dialog.add(new JLabel("Mã Đề Bài:")); dialog.add(txtCode, "wrap");
        dialog.add(new JLabel("Tên Đề Bài:")); dialog.add(txtTitle, "wrap");
        dialog.add(new JLabel("Giới Hạn Thời Gian (ms):")); dialog.add(txtTl, "wrap");
        dialog.add(new JLabel("Giới Hạn Bộ Nhớ (MB):")); dialog.add(txtMl, "wrap");
        dialog.add(new JLabel("Mở từ (yyyy-MM-dd HH:mm, trống = mở ngay):")); dialog.add(txtAvailableFrom, "wrap");
        dialog.add(new JLabel("Đóng lúc (yyyy-MM-dd HH:mm, trống = không giới hạn):")); dialog.add(txtAvailableUntil, "wrap");
        dialog.add(new JLabel("Thiết Lập Nhanh:")); dialog.add(quickSchedulePanel, "wrap");
        dialog.add(new JLabel("Mô Tả Đề Bài:"), "top"); dialog.add(new JScrollPane(txtDesc), "wrap");

        JButton btnSave = new JButton(isEdit ? "Lưu Cập Nhật" : "+ Lưu Đề Bài");
        btnSave.setBackground(isEdit ? new Color(217, 119, 6) : new Color(37, 99, 235));
        btnSave.setForeground(Color.WHITE);
        btnSave.addActionListener(e -> {
            String code = txtCode.getText().trim().toUpperCase();
            String title = txtTitle.getText().trim();
            if (code.isEmpty() || title.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Vui lòng nhập đầy đủ Mã đề và Tên đề bài.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
                return;
            }
            int tl;
            int ml;
            try {
                tl = Integer.parseInt(txtTl.getText().trim());
                ml = Integer.parseInt(txtMl.getText().trim());
                if (tl <= 0 || ml <= 0) {
                    throw new NumberFormatException("Non-positive limit");
                }
            } catch (NumberFormatException nfe) {
                JOptionPane.showMessageDialog(dialog, "Giới hạn thời gian và bộ nhớ phải là số nguyên dương hợp lệ.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                return;
            }

            Long availableFrom;
            Long availableUntil;
            try {
                availableFrom = parseOptionalDateTime(txtAvailableFrom.getText(), "Mở từ");
                availableUntil = parseOptionalDateTime(txtAvailableUntil.getText(), "Đóng lúc");
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (availableFrom != null && availableUntil != null && availableUntil <= availableFrom) {
                JOptionPane.showMessageDialog(dialog, "Thời gian 'Đóng lúc' phải lớn hơn thời gian 'Mở từ'.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                return;
            }

            btnSave.setEnabled(false);
            ProblemDTO payload = new ProblemDTO(
                    isEdit ? existingProblem.getId() : null,
                    code,
                    title,
                    txtDesc.getText(),
                    tl,
                    ml,
                    availableFrom,
                    availableUntil
            );
            CompletableFuture.runAsync(() -> {
                try {
                    ProblemDTO result = isEdit ? controller.updateProblem(payload) : controller.saveProblem(payload);
                    Integer targetId = (result != null && result.getId() != null)
                            ? result.getId()
                            : payload.getId();
                    SwingUtilities.invokeLater(() -> {
                        dialog.dispose();
                        refreshProblemsAsync(targetId);
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        btnSave.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog, "Lỗi lưu đề bài: " + ex.getMessage(), "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                    });
                }
            });
        });

        dialog.add(btnSave, "span 2, align right");
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private static String formatDateTime(long epochMs, DateTimeFormatter formatter) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault()).format(formatter);
    }

    private static Long parseOptionalDateTime(String input, String fieldLabel) {
        String trimmed = (input != null) ? input.trim() : "";
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(trimmed, INPUT_TIME_FORMAT)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(fieldLabel + " phải có định dạng yyyy-MM-dd HH:mm (ví dụ: 2026-12-04 09:30).");
        }
    }

    private static String formatScheduleBadge(ProblemDTO problem, long nowMs) {
        if (problem.getAvailableFrom() == null && problem.getAvailableUntil() == null) {
            return "Luôn mở";
        }
        String status = problem.getScheduleStatus(nowMs);
        if ("UPCOMING".equals(status) && problem.getAvailableFrom() != null) {
            return "Sắp mở (" + formatDateTime(problem.getAvailableFrom(), SHORT_TIME_FORMAT) + ")";
        }
        if ("CLOSED".equals(status) && problem.getAvailableUntil() != null) {
            return "Đã đóng (" + formatDateTime(problem.getAvailableUntil(), SHORT_TIME_FORMAT) + ")";
        }
        if (problem.getAvailableUntil() != null) {
            return "Đang mở (đến " + formatDateTime(problem.getAvailableUntil(), SHORT_TIME_FORMAT) + ")";
        }
        if (problem.getAvailableFrom() != null) {
            return "Đang mở (từ " + formatDateTime(problem.getAvailableFrom(), SHORT_TIME_FORMAT) + ")";
        }
        return "Luôn mở";
    }

    private static String formatScheduleDetails(ProblemDTO problem, long nowMs) {
        Long from = problem.getAvailableFrom();
        Long until = problem.getAvailableUntil();
        if (from == null && until == null) {
            return "Lịch: Luôn mở";
        }
        String status = problem.getScheduleStatus(nowMs);
        String statusLabel = "UPCOMING".equals(status) ? "Sắp mở"
                : ("CLOSED".equals(status) ? "Đã đóng" : "Đang mở");
        if (from != null && until != null) {
            return "Lịch: " + formatDateTime(from, SHORT_TIME_FORMAT)
                    + " → " + formatDateTime(until, SHORT_TIME_FORMAT)
                    + " [" + statusLabel + "]";
        }
        if (from != null) {
            return "Lịch: Mở từ " + formatDateTime(from, SHORT_TIME_FORMAT) + " [" + statusLabel + "]";
        }
        return "Lịch: Đóng lúc " + formatDateTime(until, SHORT_TIME_FORMAT) + " [" + statusLabel + "]";
    }

    private void deleteProblemAction() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }

        int problemId = currentSelectedProblem.getId();
        String label = "[" + currentSelectedProblem.getCode() + "] " + currentSelectedProblem.getTitle();
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Bạn có chắc chắn muốn xóa đề bài " + label + "?\nToàn bộ Test Cases thuộc đề bài này cũng sẽ bị xóa.",
                "Xác Nhận Xóa Đề Bài",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        btnDeleteProblem.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                boolean deleted = controller.deleteProblem(problemId);
                SwingUtilities.invokeLater(() -> {
                    btnDeleteProblem.setEnabled(true);
                    if (deleted) {
                        clearProblemDetails();
                        refreshProblemsAsync(null);
                    } else {
                        JOptionPane.showMessageDialog(this, "Không thể xóa đề bài " + label + ".", "Xóa Thất Bại", JOptionPane.ERROR_MESSAGE);
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    btnDeleteProblem.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "Lỗi xóa đề bài: " + ex.getMessage(), "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void showAddTestCaseDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        openTestCaseDialog(null);
    }

    private void showEditTestCaseDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int selectedRow = testCasesTable.getSelectedRow();
        if (selectedRow < 0 || selectedRow >= currentTestCases.size()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một test case trong bảng bên dưới trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        openTestCaseDialog(currentTestCases.get(selectedRow));
    }

    private void openTestCaseDialog(TestCaseDTO existingTestCase) {
        boolean isEdit = existingTestCase != null;
        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                (isEdit ? "Sửa Test Case" : "Thêm Test Case") + " cho [" + currentSelectedProblem.getCode() + "]",
                JDialog.ModalityType.APPLICATION_MODAL
        );
        dialog.setLayout(new MigLayout("insets 15, gap 10", "[right][grow,fill]", "[]"));

        JTextField txtOrder = new JTextField(
                isEdit ? String.valueOf(existingTestCase.getTestOrder()) : String.valueOf(testCasesModel.getRowCount() + 1),
                6
        );
        JCheckBox chkSample = new JCheckBox("Là Test Mẫu Công Khai (Thí sinh nhìn thấy khi đọc đề)",
                isEdit && existingTestCase.isSample());
        JTextArea txtInput = new JTextArea(
                isEdit && existingTestCase.getInputData() != null ? existingTestCase.getInputData() : "",
                4, 30
        );
        JTextArea txtOutput = new JTextArea(
                isEdit && existingTestCase.getExpectedOutput() != null ? existingTestCase.getExpectedOutput() : "",
                4, 30
        );

        dialog.add(new JLabel("Thứ Tự Test:")); dialog.add(txtOrder, "wrap");
        dialog.add(chkSample, "span 2, wrap");
        dialog.add(new JLabel("Đầu Vào (Input):"), "top"); dialog.add(new JScrollPane(txtInput), "wrap");
        dialog.add(new JLabel("Đầu Ra Mong Muốn:"), "top"); dialog.add(new JScrollPane(txtOutput), "wrap");

        JButton btnSave = new JButton(isEdit ? "Lưu Test Case" : "+ Thêm Test Case");
        btnSave.setBackground(isEdit ? new Color(14, 116, 144) : new Color(5, 150, 105));
        btnSave.setForeground(Color.WHITE);
        btnSave.addActionListener(e -> {
            int order;
            try {
                order = Integer.parseInt(txtOrder.getText().trim());
            } catch (NumberFormatException nfe) {
                JOptionPane.showMessageDialog(dialog, "Thứ tự test phải là số nguyên.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                return;
            }

            btnSave.setEnabled(false);
            Integer problemId = (isEdit && existingTestCase.getProblemId() != null)
                    ? existingTestCase.getProblemId()
                    : currentSelectedProblem.getId();
            TestCaseDTO payload = new TestCaseDTO(
                    isEdit ? existingTestCase.getId() : null,
                    problemId,
                    order,
                    txtInput.getText(),
                    txtOutput.getText(),
                    chkSample.isSelected()
            );
            CompletableFuture.runAsync(() -> {
                try {
                    if (isEdit) {
                        controller.updateTestCase(payload);
                    } else {
                        controller.addTestCase(payload);
                    }
                    SwingUtilities.invokeLater(() -> {
                        dialog.dispose();
                        onProblemSelected();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        btnSave.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog,
                                (isEdit ? "Lỗi cập nhật test case: " : "Lỗi thêm test case: ") + ex.getMessage(),
                                "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                    });
                }
            });
        });

        dialog.add(btnSave, "span 2, align right");
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void deleteTestCaseAction() {
        int selectedRow = testCasesTable.getSelectedRow();
        if (selectedRow < 0 || selectedRow >= currentTestCases.size()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một test case trong bảng bên dưới trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        TestCaseDTO selectedTc = currentTestCases.get(selectedRow);
        if (selectedTc.getId() == null) {
            JOptionPane.showMessageDialog(this, "Test case được chọn không có ID hợp lệ.", "Lỗi Dữ Liệu", JOptionPane.ERROR_MESSAGE);
            return;
        }

        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Bạn có chắc chắn muốn xóa Test Case thứ tự #" + selectedTc.getTestOrder() + "?",
                "Xác Nhận Xóa Test Case",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        int testCaseId = selectedTc.getId();
        btnDeleteTestCase.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                boolean deleted = controller.deleteTestCase(testCaseId);
                SwingUtilities.invokeLater(() -> {
                    btnDeleteTestCase.setEnabled(true);
                    if (deleted) {
                        onProblemSelected();
                    } else {
                        JOptionPane.showMessageDialog(this, "Không thể xóa test case.", "Xóa Thất Bại", JOptionPane.ERROR_MESSAGE);
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    btnDeleteTestCase.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "Lỗi xóa test case: " + ex.getMessage(), "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }
}
