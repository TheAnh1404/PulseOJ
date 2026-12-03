package com.vku.pulseoj.frontend.ui.client;

import com.vku.pulseoj.backend.client.ClientBackendController;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO.ProblemScoreDetail;
import net.miginfocom.swing.MigLayout;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * [TV3] ACM-ICPC Live Scoreboard View Panel.
 * Synchronized with Master modern FlatLightLaf pastel badges and Vietnamese labels.
 */
public class ScoreboardPanel extends JPanel {

    private static final int FIXED_COLUMN_COUNT = 5;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private record ScoreboardSnapshot(List<String> problemCodes, List<ScoreboardRowDTO> rows) {}

    private final ClientBackendController controller;
    private final DefaultTableModel tableModel;
    private final JTable table;
    private final JLabel lblLastUpdated = new JLabel("♦ Bảng Xếp Hạng Trực Tiếp Chuẩn ACM-ICPC (Penalty: +20 phút / lần nộp sai trước khi AC)");
    private final List<String> knownProblemCodes = new ArrayList<>();
    private final List<String> currentHeaders = new ArrayList<>();
    private List<ScoreboardRowDTO> lastScoreboard = Collections.emptyList();

    public ScoreboardPanel(ClientBackendController controller) {
        this.controller = controller;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        // Top Toolbar
        JPanel topBar = new JPanel(new MigLayout("insets 4 8 8 8, fillx", "[grow][]", "[]"));
        lblLastUpdated.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblLastUpdated.setForeground(new Color(30, 41, 59));
        topBar.add(lblLastUpdated, "align left");

        JButton btnRefresh = new JButton("► Làm Mới Bảng Xếp Hạng");
        btnRefresh.setBackground(new Color(37, 99, 235));
        btnRefresh.setForeground(Color.WHITE);
        btnRefresh.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnRefresh.addActionListener(e -> refreshScoreboardAsync());
        topBar.add(btnRefresh, "align right");
        add(topBar, BorderLayout.NORTH);

        // Table
        tableModel = new DefaultTableModel() {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        table = new JTable(tableModel);
        table.setRowHeight(32);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);

        // Custom Pastel Cell Renderer for FlatLightLaf bright theme
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (isSelected) {
                    return c;
                }

                ContestantDTO current = controller.getCurrentContestant();
                int modelRow = table.convertRowIndexToModel(row);
                int modelCol = table.convertColumnIndexToModel(column);
                String rowUsername = tableModel.getColumnCount() > 1 && tableModel.getValueAt(modelRow, 1) != null
                        ? tableModel.getValueAt(modelRow, 1).toString()
                        : "";
                boolean isCurrentUserRow = current != null && rowUsername.equalsIgnoreCase(current.getUsername());

                if (value != null && modelCol >= FIXED_COLUMN_COUNT) {
                    String str = value.toString();
                    if (str.startsWith("+")) {
                        c.setBackground(new Color(220, 252, 231)); // Soft emerald
                        c.setForeground(new Color(22, 101, 52));
                        c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                    } else if (str.startsWith("-")) {
                        c.setBackground(new Color(254, 226, 226)); // Soft red
                        c.setForeground(new Color(153, 27, 27));
                        c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                    } else if (str.startsWith("?")) {
                        c.setBackground(new Color(254, 243, 199)); // Soft amber
                        c.setForeground(new Color(146, 64, 14));
                        c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                    } else {
                        c.setBackground(isCurrentUserRow ? new Color(239, 246, 255) : table.getBackground());
                        c.setForeground(new Color(148, 163, 184));
                    }
                } else {
                    c.setBackground(isCurrentUserRow ? new Color(239, 246, 255) : table.getBackground());
                    c.setForeground(table.getForeground());
                    if (modelCol == 0 || modelCol == 3 || isCurrentUserRow) {
                        c.setFont(c.getFont().deriveFont(Font.BOLD));
                    }
                }
                return c;
            }
        });

        JScrollPane scrollPane = new JScrollPane(table);
        scrollPane.setBorder(BorderFactory.createLineBorder(new Color(226, 232, 240), 1));
        add(scrollPane, BorderLayout.CENTER);

        refreshScoreboardAsync();
    }

    /**
     * Updates the list of known contest problems so problems with zero submissions
     * are still rendered as columns on the scoreboard.
     */
    public void setContestProblemCodes(List<String> codes) {
        SwingUtilities.invokeLater(() -> {
            List<String> sanitized = new ArrayList<>();
            if (codes != null) {
                for (String code : codes) {
                    if (code != null && !code.isBlank() && !sanitized.contains(code)) {
                        sanitized.add(code);
                    }
                }
            }
            if (!sanitized.equals(knownProblemCodes)) {
                knownProblemCodes.clear();
                knownProblemCodes.addAll(sanitized);
                if (!lastScoreboard.isEmpty() || !knownProblemCodes.isEmpty()) {
                    renderScoreboardOnEdt(lastScoreboard, false);
                }
            }
        });
    }

    public void refreshScoreboardAsync() {
        var problemsFuture = controller.fetchProblemsAsync();
        var boardFuture = controller.fetchScoreboardAsync();

        problemsFuture.thenCombine(boardFuture, (problems, board) -> {
            List<String> codes = new ArrayList<>();
            if (problems != null) {
                for (ProblemDTO p : problems) {
                    if (p != null && p.getCode() != null && !p.getCode().isBlank() && !codes.contains(p.getCode())) {
                        codes.add(p.getCode());
                    }
                }
            }
            return new ScoreboardSnapshot(codes, board != null ? board : Collections.emptyList());
        }).thenAccept(snapshot -> SwingUtilities.invokeLater(() -> {
            if (!snapshot.problemCodes().isEmpty()) {
                knownProblemCodes.clear();
                knownProblemCodes.addAll(snapshot.problemCodes());
            }
            renderScoreboardOnEdt(snapshot.rows(), true);
        })).exceptionally(ex -> {
            SwingUtilities.invokeLater(() ->
                    lblLastUpdated.setText("× Không thể tải bảng xếp hạng: " + ex.getMessage()));
            return null;
        });
    }

    public void updateScoreboard(List<ScoreboardRowDTO> scoreboard) {
        List<ScoreboardRowDTO> safeBoard = scoreboard != null ? scoreboard : Collections.emptyList();
        SwingUtilities.invokeLater(() -> renderScoreboardOnEdt(safeBoard, true));
    }

    private void renderScoreboardOnEdt(List<ScoreboardRowDTO> scoreboard, boolean updateTimestamp) {
        this.lastScoreboard = scoreboard != null ? scoreboard : Collections.emptyList();

        // Preserve selected contestant across refreshes
        String selectedUsername = null;
        int selectedRow = table.getSelectedRow();
        if (selectedRow >= 0 && tableModel.getColumnCount() > 1) {
            int modelRow = table.convertRowIndexToModel(selectedRow);
            Object val = tableModel.getValueAt(modelRow, 1);
            if (val != null) {
                selectedUsername = val.toString();
            }
        }

        // Preserve known contest problem order, then append any extra problem codes found in submissions
        Set<String> orderedCodes = new LinkedHashSet<>(knownProblemCodes);
        Set<String> extraCodes = new HashSet<>();
        for (ScoreboardRowDTO row : this.lastScoreboard) {
            if (row != null && row.getProblemDetails() != null) {
                extraCodes.addAll(row.getProblemDetails().keySet());
            }
        }
        extraCodes.removeAll(orderedCodes);
        orderedCodes.addAll(extraCodes.stream().sorted().toList());

        List<String> problemCodes = new ArrayList<>(orderedCodes);
        List<String> newHeaders = new ArrayList<>();
        newHeaders.add("Hạng");
        newHeaders.add("Tài Khoản");
        newHeaders.add("Họ và Tên Thí Sinh");
        newHeaders.add("Số Bài Giải (AC)");
        newHeaders.add("Tổng Phạt (Phút)");
        newHeaders.addAll(problemCodes);

        boolean structureChanged = !newHeaders.equals(currentHeaders);
        if (structureChanged) {
            Map<String, Integer> savedWidths = captureColumnWidths();
            currentHeaders.clear();
            currentHeaders.addAll(newHeaders);
            tableModel.setDataVector(new Object[0][0], newHeaders.toArray());
            restoreColumnWidths(savedWidths);
        } else {
            tableModel.setRowCount(0);
        }

        for (ScoreboardRowDTO row : this.lastScoreboard) {
            if (row == null) continue;
            List<Object> rowData = new ArrayList<>();
            rowData.add("#" + row.getRank());
            rowData.add(row.getUsername());
            rowData.add(row.getFullName());
            rowData.add(row.getSolvedCount());
            rowData.add(row.getTotalPenaltyMinutes());

            Map<String, ProblemScoreDetail> details = row.getProblemDetails() != null
                    ? row.getProblemDetails()
                    : Collections.emptyMap();
            for (String code : problemCodes) {
                ProblemScoreDetail detail = details.get(code);
                rowData.add(detail != null ? detail.getDisplayCell() : ".");
            }

            tableModel.addRow(rowData.toArray());
        }

        if (selectedUsername != null) {
            for (int r = 0; r < tableModel.getRowCount(); r++) {
                Object val = tableModel.getValueAt(r, 1);
                if (selectedUsername.equals(val)) {
                    table.setRowSelectionInterval(r, r);
                    break;
                }
            }
        }

        if (updateTimestamp) {
            lblLastUpdated.setText(String.format(
                    "♦ Bảng Xếp Hạng Trực Tiếp Chuẩn ACM-ICPC — Cập nhật lúc %s (%d thí sinh)",
                    LocalTime.now().format(TIME_FMT), this.lastScoreboard.size()
            ));
        }
    }

    private Map<String, Integer> captureColumnWidths() {
        Map<String, Integer> widths = new HashMap<>();
        TableColumnModel colModel = table.getColumnModel();
        for (int i = 0; i < colModel.getColumnCount(); i++) {
            TableColumn col = colModel.getColumn(i);
            Object header = col.getHeaderValue();
            if (header != null) {
                widths.put(header.toString(), col.getWidth() > 0 ? col.getWidth() : col.getPreferredWidth());
            }
        }
        return widths;
    }

    private void restoreColumnWidths(Map<String, Integer> savedWidths) {
        TableColumnModel colModel = table.getColumnModel();
        int[] defaultWidths = {60, 120, 190, 115, 115};
        for (int i = 0; i < colModel.getColumnCount(); i++) {
            TableColumn col = colModel.getColumn(i);
            Object header = col.getHeaderValue();
            Integer saved = header != null ? savedWidths.get(header.toString()) : null;
            if (saved != null && saved > 20) {
                col.setPreferredWidth(saved);
            } else if (i < defaultWidths.length) {
                col.setPreferredWidth(defaultWidths[i]);
            } else {
                col.setPreferredWidth(95);
            }
        }
    }
}
