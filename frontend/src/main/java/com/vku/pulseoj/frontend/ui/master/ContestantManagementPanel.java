package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.dto.ContestantDTO;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * [TV1] Contestant Account Management Panel (Neon PostgreSQL).
 * Allows Teacher/Master to create contestant accounts, lock/unlock them, and view records.
 */
public class ContestantManagementPanel extends JPanel {

    private static final Logger logger = LoggerFactory.getLogger(ContestantManagementPanel.class);
    private static final String PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final MasterBackendController controller;
    private final DefaultTableModel tableModel;
    private final JTable table;
    private final JLabel lblStats = new JLabel("Tổng số thí sinh: 0 | Đang hoạt động: 0 | Bị khóa: 0");

    private final JTextField txtUsername = new JTextField(15);
    private final JPasswordField txtPassword = new JPasswordField(15);
    private final JTextField txtFullName = new JTextField(15);
    private final JButton btnCreate = new JButton("+ Tạo Tài Khoản Thí Sinh");
    private final JButton btnBatchCreate = new JButton("+ Tạo Hàng Loạt");
    private final JButton btnResetPassword = new JButton("Cấp Lại Mật Khẩu");
    private final JButton btnToggleLock = new JButton("■ Khóa / Mở Khóa");
    private final JButton btnRefresh = new JButton("► Làm Mới Danh Sách");

    public ContestantManagementPanel(MasterBackendController controller) {
        this.controller = controller;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        // Top Summary Bar
        JPanel topBar = new JPanel(new MigLayout("insets 4 8 8 8, fillx", "[grow][]", "[]"));
        lblStats.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblStats.setForeground(new Color(51, 65, 85));
        topBar.add(lblStats, "align left");
        add(topBar, BorderLayout.NORTH);

        // 1. Table
        String[] columns = {"ID", "Tên Đăng Nhập", "Họ và Tên", "Trạng Thái", "Ngày Tạo"};
        tableModel = new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        table = new JTable(tableModel);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(30);

        // Status Column Renderer with soft colored pills
        table.getColumnModel().getColumn(3).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (!isSelected) {
                    if (value != null) {
                        String status = value.toString();
                        if ("ACTIVE".equalsIgnoreCase(status) || "HOẠT ĐỘNG".equalsIgnoreCase(status)) {
                            c.setForeground(new Color(22, 101, 52)); // Deep green
                            c.setBackground(new Color(220, 252, 231)); // Soft green
                        } else {
                            c.setForeground(new Color(153, 27, 27)); // Deep red
                            c.setBackground(new Color(254, 226, 226)); // Soft red
                        }
                        c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                    } else {
                        c.setForeground(table.getForeground());
                        c.setBackground(table.getBackground());
                    }
                }
                return c;
            }
        });

        JScrollPane scrollPane = new JScrollPane(table);
        scrollPane.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));
        add(scrollPane, BorderLayout.CENTER);

        // 2. Bottom Input Panel for adding contestants
        JPanel bottomPanel = new JPanel(new MigLayout("insets 12 16 12 16, gap 10", "[][grow][][grow][][grow][]", "[]"));
        bottomPanel.setBackground(new Color(248, 250, 252));
        bottomPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("Đăng Ký Thí Sinh Mới (Lưu Bền Vững Vào Neon Cloud PostgreSQL)"),
                BorderFactory.createEmptyBorder(6, 6, 6, 6)
        ));

        bottomPanel.add(new JLabel("Tên đăng nhập:"));
        bottomPanel.add(txtUsername, "growx");
        bottomPanel.add(new JLabel("Mật khẩu:"));
        bottomPanel.add(txtPassword, "growx");
        bottomPanel.add(new JLabel("Họ tên:"));
        bottomPanel.add(txtFullName, "growx");

        btnCreate.setBackground(new Color(37, 99, 235)); // Vibrant blue
        btnCreate.setForeground(Color.WHITE);
        btnCreate.setFont(new Font("Segoe UI", Font.BOLD, 12));
        bottomPanel.add(btnCreate, "wrap");

        // Action toolbar
        JPanel actionPanel = new JPanel(new MigLayout("insets 8 4 4 4, gap 10"));
        btnBatchCreate.setBackground(new Color(5, 150, 105));
        btnBatchCreate.setForeground(Color.WHITE);
        btnBatchCreate.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnResetPassword.setBackground(new Color(217, 119, 6));
        btnResetPassword.setForeground(Color.WHITE);
        btnResetPassword.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnToggleLock.setBackground(new Color(239, 68, 68)); // Red
        btnToggleLock.setForeground(Color.WHITE);
        btnToggleLock.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnRefresh.setBackground(new Color(241, 245, 249));
        btnRefresh.setForeground(new Color(51, 65, 85));

        actionPanel.add(btnBatchCreate);
        actionPanel.add(btnResetPassword);
        actionPanel.add(btnToggleLock);
        actionPanel.add(btnRefresh);

        JPanel southContainer = new JPanel(new BorderLayout());
        southContainer.add(bottomPanel, BorderLayout.CENTER);
        southContainer.add(actionPanel, BorderLayout.SOUTH);
        add(southContainer, BorderLayout.SOUTH);

        // Event Handlers
        btnCreate.addActionListener(e -> createContestantAction());
        btnBatchCreate.addActionListener(e -> showBatchCreateDialog());
        btnResetPassword.addActionListener(e -> resetPasswordAction());
        btnToggleLock.addActionListener(e -> toggleLockAction());
        btnRefresh.addActionListener(e -> refreshTableAsync());

        // Initial load
        refreshTableAsync();
    }

    public void refreshTableAsync() {
        CompletableFuture.runAsync(() -> {
            try {
                List<ContestantDTO> contestants = controller.getAllContestants();
                long activeCount = contestants.stream().filter(c -> !c.isLocked()).count();
                long lockedCount = contestants.size() - activeCount;

                SwingUtilities.invokeLater(() -> {
                    tableModel.setRowCount(0);
                    for (ContestantDTO c : contestants) {
                        tableModel.addRow(new Object[]{
                                c.getId(),
                                c.getUsername(),
                                c.getFullName(),
                                c.isLocked() ? "LOCKED" : "ACTIVE",
                                c.getCreatedAt() != null ? c.getCreatedAt().toString() : "N/A"
                        });
                    }
                    lblStats.setText(String.format("Tổng số thí sinh: %d  |  ● Đang hoạt động: %d  |  ● Bị khóa: %d",
                            contestants.size(), activeCount, lockedCount));
                });
            } catch (Exception ex) {
                logger.error("Failed to refresh contestants list: {}", ex.getMessage(), ex);
            }
        });
    }

    private void createContestantAction() {
        String username = txtUsername.getText().trim();
        String password = new String(txtPassword.getPassword());
        String fullName = txtFullName.getText().trim();

        if (username.isEmpty() || password.isEmpty() || fullName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập đầy đủ Tên đăng nhập, Mật khẩu và Họ tên.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
            return;
        }

        btnCreate.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                controller.createContestant(username, password, fullName);
                SwingUtilities.invokeLater(() -> {
                    txtUsername.setText("");
                    txtPassword.setText("");
                    txtFullName.setText("");
                    btnCreate.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "Tạo tài khoản thí sinh thành công!", "Thành Công", JOptionPane.INFORMATION_MESSAGE);
                    refreshTableAsync();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    btnCreate.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "Không thể tạo tài khoản: " + ex.getMessage(), "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void toggleLockAction() {
        int selectedRow = table.getSelectedRow();
        if (selectedRow < 0) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một thí sinh trong bảng trước.", "Thông Báo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        int id = ((Number) tableModel.getValueAt(selectedRow, 0)).intValue();
        String currentStatus = String.valueOf(tableModel.getValueAt(selectedRow, 3));
        boolean newLocked = !"LOCKED".equalsIgnoreCase(currentStatus);

        btnToggleLock.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                controller.setContestantLock(id, newLocked);
                refreshTableAsync();
            } catch (Exception ex) {
                logger.error("Failed to toggle lock status for contestant #{}: {}", id, ex.getMessage(), ex);
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                        this,
                        "Không thể cập nhật trạng thái khóa: " + ex.getMessage(),
                        "Lỗi Hệ Thống",
                        JOptionPane.ERROR_MESSAGE
                ));
            } finally {
                SwingUtilities.invokeLater(() -> btnToggleLock.setEnabled(true));
            }
        });
    }

    private void resetPasswordAction() {
        int selectedRow = table.getSelectedRow();
        if (selectedRow < 0) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một thí sinh trong bảng trước.", "Thông Báo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        int id = ((Number) tableModel.getValueAt(selectedRow, 0)).intValue();
        String username = String.valueOf(tableModel.getValueAt(selectedRow, 1));

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                "Cấp Lại Mật Khẩu — " + username, JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new MigLayout("insets 16, gap 10", "[right][grow,fill]", "[]"));

        JRadioButton radManual = new JRadioButton("Nhập mật khẩu thủ công:", true);
        JRadioButton radAuto = new JRadioButton("Tự động sinh mật khẩu ngẫu nhiên:");
        ButtonGroup group = new ButtonGroup();
        group.add(radManual);
        group.add(radAuto);

        JPasswordField txtNewPass = new JPasswordField(18);
        JTextField txtGenerated = new JTextField(generateRandomPassword(10), 18);
        txtGenerated.setEditable(false);
        txtGenerated.setEnabled(false);
        JButton btnRegenerate = new JButton("Sinh Lại");
        btnRegenerate.setEnabled(false);

        radManual.addActionListener(ev -> {
            txtNewPass.setEnabled(true);
            txtGenerated.setEnabled(false);
            btnRegenerate.setEnabled(false);
        });
        radAuto.addActionListener(ev -> {
            txtNewPass.setEnabled(false);
            txtGenerated.setEnabled(true);
            btnRegenerate.setEnabled(true);
        });
        btnRegenerate.addActionListener(ev -> txtGenerated.setText(generateRandomPassword(10)));

        JPanel autoPanel = new JPanel(new MigLayout("insets 0, gap 6", "[grow,fill][]", "[]"));
        autoPanel.add(txtGenerated, "growx");
        autoPanel.add(btnRegenerate);

        dialog.add(new JLabel("Tài Khoản:"));
        dialog.add(new JLabel(username + " (ID: " + id + ")"), "wrap");
        dialog.add(radManual);
        dialog.add(txtNewPass, "wrap");
        dialog.add(radAuto);
        dialog.add(autoPanel, "wrap");

        JButton btnConfirm = new JButton("Lưu Mật Khẩu Mới");
        btnConfirm.setBackground(new Color(217, 119, 6));
        btnConfirm.setForeground(Color.WHITE);
        btnConfirm.setFont(new Font("Segoe UI", Font.BOLD, 12));

        JButton btnCancel = new JButton("Hủy");
        btnCancel.addActionListener(ev -> dialog.dispose());

        btnConfirm.addActionListener(ev -> {
            String rawPassword = radManual.isSelected()
                    ? new String(txtNewPass.getPassword()).trim()
                    : txtGenerated.getText().trim();
            if (rawPassword.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Mật khẩu mới không được để trống.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
                return;
            }

            btnConfirm.setEnabled(false);
            CompletableFuture.runAsync(() -> {
                try {
                    boolean updated = controller.resetContestantPassword(id, rawPassword);
                    SwingUtilities.invokeLater(() -> {
                        if (updated) {
                            dialog.dispose();
                            showSinglePasswordResultDialog(username, rawPassword);
                        } else {
                            btnConfirm.setEnabled(true);
                            JOptionPane.showMessageDialog(dialog,
                                    "Không thể cấp lại mật khẩu cho tài khoản [" + username + "].",
                                    "Cập Nhật Thất Bại", JOptionPane.ERROR_MESSAGE);
                        }
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        btnConfirm.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog,
                                "Lỗi cấp lại mật khẩu: " + ex.getMessage(),
                                "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                    });
                }
            });
        });

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btnRow.add(btnCancel);
        btnRow.add(btnConfirm);
        dialog.add(btnRow, "span 2, align right");

        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void showSinglePasswordResultDialog(String username, String rawPassword) {
        JPanel panel = new JPanel(new MigLayout("insets 8, gap 8", "[right][grow,fill]", "[][]"));
        JTextField txtPassCopy = new JTextField(rawPassword, 22);
        txtPassCopy.setEditable(false);
        txtPassCopy.setFont(new Font("Consolas", Font.BOLD, 13));

        JButton btnCopy = new JButton("Sao Chép");
        btnCopy.addActionListener(ev -> copyToClipboard(rawPassword));

        JPanel passRow = new JPanel(new MigLayout("insets 0, gap 6", "[grow,fill][]", "[]"));
        passRow.add(txtPassCopy, "growx");
        passRow.add(btnCopy);

        panel.add(new JLabel("Tài Khoản:"));
        panel.add(new JLabel(username), "wrap");
        panel.add(new JLabel("Mật Khẩu Mới:"));
        panel.add(passRow, "wrap");

        JOptionPane.showMessageDialog(this, panel, "Cấp Lại Mật Khẩu Thành Công", JOptionPane.INFORMATION_MESSAGE);
    }

    private void showBatchCreateDialog() {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                "Tạo Tài Khoản Thí Sinh Hàng Loạt", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout(10, 10));

        JTabbedPane modeTabs = new JTabbedPane();

        // Tab 1: Prefix + Count
        JPanel prefixPanel = new JPanel(new MigLayout("insets 14, gap 10", "[right][grow,fill]", "[]"));
        JTextField txtPrefix = new JTextField("team_vku_", 18);
        JSpinner spnStart = new JSpinner(new SpinnerNumberModel(1, 0, 9999, 1));
        JSpinner spnCount = new JSpinner(new SpinnerNumberModel(5, 1, 200, 1));
        JTextField txtNamePrefix = new JTextField("Đội Thi VKU ", 18);
        JLabel lblPreview = new JLabel();
        lblPreview.setForeground(new Color(37, 99, 235));
        lblPreview.setFont(new Font("Segoe UI", Font.ITALIC, 12));

        Runnable updatePreview = () -> {
            String prefix = txtPrefix.getText().trim();
            int start = (int) spnStart.getValue();
            int count = (int) spnCount.getValue();
            int end = start + count - 1;
            int width = Math.max(2, String.valueOf(end).length());
            String first = prefix + String.format("%0" + width + "d", start);
            String last = prefix + String.format("%0" + width + "d", end);
            lblPreview.setText("Xem trước: " + first + (count > 1 ? (" ... " + last) : "") + " (" + count + " tài khoản)");
        };
        txtPrefix.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { updatePreview.run(); }
            @Override public void removeUpdate(DocumentEvent e) { updatePreview.run(); }
            @Override public void changedUpdate(DocumentEvent e) { updatePreview.run(); }
        });
        spnStart.addChangeListener(e -> updatePreview.run());
        spnCount.addChangeListener(e -> updatePreview.run());
        updatePreview.run();

        prefixPanel.add(new JLabel("Tiền Tố Username:"));
        prefixPanel.add(txtPrefix, "wrap");
        prefixPanel.add(new JLabel("Số Bắt Đầu:"));
        prefixPanel.add(spnStart, "wrap");
        prefixPanel.add(new JLabel("Số Lượng Tài Khoản:"));
        prefixPanel.add(spnCount, "wrap");
        prefixPanel.add(new JLabel("Tiền Tố Họ Tên:"));
        prefixPanel.add(txtNamePrefix, "wrap");
        prefixPanel.add(lblPreview, "span 2, wrap");
        modeTabs.addTab("Theo Tiền Tố (Prefix + Số Lượng)", prefixPanel);

        // Tab 2: Multi-line username,fullName
        JPanel listPanel = new JPanel(new MigLayout("insets 14, gap 8", "[grow,fill]", "[][grow]"));
        JLabel lblListHint = new JLabel("Nhập mỗi dòng 1 thí sinh theo dạng: username,fullName (hoặc chỉ username)");
        JTextArea txtBatchLines = new JTextArea(8, 36);
        txtBatchLines.setFont(new Font("Consolas", Font.PLAIN, 12));
        txtBatchLines.setText("team_vku_01,Đội VKU 01\nteam_vku_02,Đội VKU 02\nteam_vku_03,Đội VKU 03");
        listPanel.add(lblListHint, "wrap");
        listPanel.add(new JScrollPane(txtBatchLines), "grow");
        modeTabs.addTab("Nhập Danh Sách (username,fullName)", listPanel);

        dialog.add(modeTabs, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        JButton btnCancel = new JButton("Hủy");
        btnCancel.addActionListener(ev -> dialog.dispose());

        JButton btnSubmit = new JButton("+ Tạo Hàng Loạt & Sinh Mật Khẩu");
        btnSubmit.setBackground(new Color(5, 150, 105));
        btnSubmit.setForeground(Color.WHITE);
        btnSubmit.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnSubmit.addActionListener(ev -> {
            List<String[]> entries = new ArrayList<>();
            if (modeTabs.getSelectedIndex() == 0) {
                String prefix = txtPrefix.getText().trim();
                if (prefix.isEmpty()) {
                    JOptionPane.showMessageDialog(dialog, "Vui lòng nhập Tiền Tố Username.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                int start = (int) spnStart.getValue();
                int count = (int) spnCount.getValue();
                String namePrefix = txtNamePrefix.getText();
                int width = Math.max(2, String.valueOf(start + count - 1).length());
                for (int i = 0; i < count; i++) {
                    String suffix = String.format("%0" + width + "d", start + i);
                    String uname = prefix + suffix;
                    String fname = (namePrefix != null && !namePrefix.isBlank()) ? (namePrefix.trim() + " " + suffix) : uname;
                    entries.add(new String[]{uname, fname});
                }
            } else {
                String raw = txtBatchLines.getText();
                if (raw != null) {
                    String[] lines = raw.split("\\R");
                    for (String line : lines) {
                        String trimmedLine = line.trim();
                        if (trimmedLine.isEmpty()) {
                            continue;
                        }
                        String[] parts = trimmedLine.split(",", 2);
                        String uname = parts[0].trim();
                        if (uname.isEmpty()) {
                            JOptionPane.showMessageDialog(dialog, "Dòng không hợp lệ (thiếu username): " + trimmedLine,
                                    "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                            return;
                        }
                        String fname = (parts.length > 1 && !parts[1].trim().isEmpty()) ? parts[1].trim() : uname;
                        entries.add(new String[]{uname, fname});
                    }
                }
            }

            if (entries.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Danh sách tài khoản cần tạo đang trống.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
                return;
            }

            btnSubmit.setEnabled(false);
            CompletableFuture.runAsync(() -> {
                try {
                    var createdList = controller.createContestantsBatch(entries);
                    List<String[]> rows = new ArrayList<>();
                    for (var item : createdList) {
                        ContestantDTO c = item.contestant();
                        rows.add(new String[]{
                                c.getId() != null ? String.valueOf(c.getId()) : "-",
                                c.getUsername(),
                                c.getFullName(),
                                item.rawPassword()
                        });
                    }
                    SwingUtilities.invokeLater(() -> {
                        dialog.dispose();
                        refreshTableAsync();
                        showBatchResultsDialog(rows);
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        btnSubmit.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog,
                                "Không thể tạo hàng loạt: " + ex.getMessage(),
                                "Lỗi Hệ Thống", JOptionPane.ERROR_MESSAGE);
                    });
                }
            });
        });

        footer.add(btnCancel);
        footer.add(btnSubmit);
        dialog.add(footer, BorderLayout.SOUTH);

        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void showBatchResultsDialog(List<String[]> rows) {
        JDialog resultDialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                "Danh Sách Tài Khoản & Mật Khẩu Vừa Tạo (" + rows.size() + " thí sinh)",
                JDialog.ModalityType.APPLICATION_MODAL);
        resultDialog.setLayout(new BorderLayout(10, 10));
        resultDialog.setSize(680, 440);
        resultDialog.setLocationRelativeTo(this);

        String[] cols = {"ID", "Tên Đăng Nhập", "Họ và Tên", "Mật Khẩu Ngẫu Nhiên"};
        DefaultTableModel resultModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        StringBuilder copyBuilder = new StringBuilder("username\tpassword\tfullName\n");
        for (String[] row : rows) {
            resultModel.addRow(row);
            copyBuilder.append(row[1]).append('\t').append(row[3]).append('\t').append(row[2]).append('\n');
        }

        JTable resultTable = new JTable(resultModel);
        resultTable.setRowHeight(28);

        JTextArea txtCopyView = new JTextArea(copyBuilder.toString());
        txtCopyView.setEditable(false);
        txtCopyView.setFont(new Font("Consolas", Font.PLAIN, 12));

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Bảng Tài Khoản", new JScrollPane(resultTable));
        tabs.addTab("Văn Bản Dễ Sao Chép", new JScrollPane(txtCopyView));

        JLabel lblNotice = new JLabel("  Lưu ý: Hãy sao chép danh sách mật khẩu này ngay vì hệ thống chỉ lưu bản băm BCrypt trên Neon DB.");
        lblNotice.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblNotice.setForeground(new Color(180, 83, 9));
        lblNotice.setBorder(BorderFactory.createEmptyBorder(8, 8, 2, 8));

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        JButton btnCopyAll = new JButton("Sao Chép Tất Cả");
        btnCopyAll.setBackground(new Color(37, 99, 235));
        btnCopyAll.setForeground(Color.WHITE);
        btnCopyAll.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnCopyAll.addActionListener(ev -> {
            copyToClipboard(copyBuilder.toString());
            JOptionPane.showMessageDialog(resultDialog,
                    "Đã sao chép danh sách tài khoản và mật khẩu vào Clipboard!",
                    "Đã Sao Chép", JOptionPane.INFORMATION_MESSAGE);
        });

        JButton btnClose = new JButton("Đóng");
        btnClose.addActionListener(ev -> resultDialog.dispose());

        footer.add(btnCopyAll);
        footer.add(btnClose);

        resultDialog.add(lblNotice, BorderLayout.NORTH);
        resultDialog.add(tabs, BorderLayout.CENTER);
        resultDialog.add(footer, BorderLayout.SOUTH);
        resultDialog.setVisible(true);
    }

    private String generateRandomPassword(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(PASSWORD_CHARS.charAt(SECURE_RANDOM.nextInt(PASSWORD_CHARS.length())));
        }
        return sb.toString();
    }

    private void copyToClipboard(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    }
}
