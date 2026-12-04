package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.common.dto.TestCaseDTO;
import net.miginfocom.swing.MigLayout;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.DefaultFormatter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Bulk test case importer dialog for Problem Author Studio.
 * Supports Smart Block text parsing (===TEST=== / ---IN--- / ---OUT---)
 * and paired file importing (.in/.out, .inp/.out) with natural sort order.
 */
public class BulkTestCaseImportDialog extends JDialog {

    private static final Pattern BLOCK_SPLIT_PATTERN = Pattern.compile("(?m)^[ \\t]*===TEST===[ \\t]*$");
    private static final Pattern IN_MARKER_PATTERN = Pattern.compile("(?m)^[ \\t]*---IN---[ \\t]*$");
    private static final Pattern OUT_MARKER_PATTERN = Pattern.compile("(?m)^[ \\t]*---OUT---[ \\t]*$");

    private static final Color PRIMARY_BLUE = new Color(37, 99, 235);
    private static final Color SUCCESS_GREEN = new Color(5, 150, 105);
    private static final Color BORDER_SLATE = new Color(226, 232, 240);
    private static final Color CARD_BG = new Color(248, 250, 252);
    private static final Color MUTED_TEXT = new Color(71, 85, 105);

    private static final String DEMO_SMART_TEXT = """
            ===TEST===
            ---IN---
            2 3
            ---OUT---
            5
            ===TEST===
            ---IN---
            -10 10
            ---OUT---
            0
            ===TEST===
            ---IN---
            1000000000 1000000000
            ---OUT---
            2000000000
            ===TEST===
            ---IN---
            -50 -75
            ---OUT---
            -125""";

    private final String problemCode;
    private final int startingTestOrder;

    private final JTextArea txtBulkBlocks = new JTextArea(11, 56);
    private final JSpinner spnTextSampleCount = new JSpinner(new SpinnerNumberModel(2, 0, 1000, 1));
    private final JSpinner spnFileSampleCount = new JSpinner(new SpinnerNumberModel(2, 0, 1000, 1));

    private final JLabel lblFileSourceSummary = new JLabel("Chưa chọn thư mục hoặc danh sách file test.");
    private final JLabel lblPreviewStatus = new JLabel("Chưa có test case nào được phân tích.");

    private final DefaultTableModel previewModel;
    private final JTable previewTable;
    private final JButton btnSaveAll = new JButton("Lưu Tất Cả (0 Test)");

    private final List<TestCaseDTO> parsedTests = new ArrayList<>();
    private boolean syncingSpinners = false;
    private File lastDirectory;
    private List<TestCaseDTO> result;

    private BulkTestCaseImportDialog(Window owner, String problemCode, int startingTestOrder) {
        super(
                owner,
                "Nhập Hàng Loạt Test Cases"
                        + (problemCode != null && !problemCode.isBlank() ? " [" + problemCode + "]" : ""),
                ModalityType.APPLICATION_MODAL
        );
        this.problemCode = problemCode;
        this.startingTestOrder = Math.max(1, startingTestOrder);

        String[] cols = {"Thứ tự", "Loại", "Input", "Expected Output"};
        this.previewModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        this.previewTable = new JTable(previewModel);

        initComponents();
        wireEvents();
        refreshPreviewState();

        setMinimumSize(new Dimension(780, 640));
        setPreferredSize(new Dimension(860, 700));
        pack();
        setLocationRelativeTo(owner);
    }

    public static List<TestCaseDTO> showDialog(Component parent, String problemCode, int startingTestOrder) {
        Window owner = (parent instanceof Window w)
                ? w
                : (parent != null ? SwingUtilities.getWindowAncestor(parent) : null);
        BulkTestCaseImportDialog dialog = new BulkTestCaseImportDialog(owner, problemCode, startingTestOrder);
        dialog.setVisible(true);
        return dialog.result;
    }

    private void initComponents() {
        setLayout(new BorderLayout(0, 0));
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        configureLiveSpinner(spnTextSampleCount, 4);
        configureLiveSpinner(spnFileSampleCount, 4);

        JTabbedPane tabbedPane = new JTabbedPane();
        tabbedPane.addTab("Dán Văn Bản (Smart Block Parser)", buildSmartTextTab());
        tabbedPane.addTab("Nhập Từ File (.in/.out, .inp/.out)", buildFileImportTab());

        JPanel previewPanel = buildPreviewPanel();

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tabbedPane, previewPanel);
        splitPane.setResizeWeight(0.48);
        splitPane.setBorder(BorderFactory.createEmptyBorder(10, 12, 6, 12));

        add(splitPane, BorderLayout.CENTER);
        add(buildBottomBar(), BorderLayout.SOUTH);

        getRootPane().registerKeyboardAction(
                e -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW
        );
    }

    private JPanel buildSmartTextTab() {
        JPanel panel = new JPanel(new MigLayout("insets 10 12 10 12, gap 8, fill", "[grow,fill]", "[]6[grow,fill]8[]"));

        JLabel lblHint = new JLabel(
                "Dán các block test theo định dạng ===TEST===, ---IN---, ---OUT--- (bắt đầu từ Thứ tự #" + startingTestOrder + "):"
        );
        lblHint.setForeground(MUTED_TEXT);
        lblHint.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        JButton btnFillDemo = new JButton("Điền Ví Dụ Mẫu");
        btnFillDemo.setBackground(new Color(224, 242, 254));
        btnFillDemo.setForeground(new Color(3, 105, 161));
        btnFillDemo.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnFillDemo.addActionListener(e -> {
            txtBulkBlocks.setText(DEMO_SMART_TEXT);
            txtBulkBlocks.setCaretPosition(0);
            parseTextBlocksIntoPreview();
        });

        JPanel headerRow = new JPanel(new MigLayout("insets 0, fillx", "[grow,fill][]", "[]"));
        headerRow.add(lblHint);
        headerRow.add(btnFillDemo);

        txtBulkBlocks.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        txtBulkBlocks.setLineWrap(false);
        txtBulkBlocks.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JScrollPane textScroll = new JScrollPane(txtBulkBlocks);
        textScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));

        JButton btnParsePreview = new JButton("Phân Tích & Xem Trước");
        btnParsePreview.setBackground(PRIMARY_BLUE);
        btnParsePreview.setForeground(Color.WHITE);
        btnParsePreview.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnParsePreview.addActionListener(e -> parseTextBlocksIntoPreview());

        JPanel actionRow = new JPanel(new MigLayout("insets 0, gap 8, fillx", "[][][grow,fill][]", "[]"));
        actionRow.add(new JLabel("Đánh dấu N test đầu là Test Mẫu:"));
        actionRow.add(spnTextSampleCount);
        actionRow.add(new JLabel());
        actionRow.add(btnParsePreview);

        panel.add(headerRow, "wrap");
        panel.add(textScroll, "grow, wrap");
        panel.add(actionRow);
        return panel;
    }

    private JPanel buildFileImportTab() {
        JPanel panel = new JPanel(new MigLayout("insets 14 14 14 14, gap 10, fillx", "[grow,fill]", "[]8[]8[]push"));

        JLabel lblGuide = new JLabel(
                "<html>Chọn thư mục chứa bộ test hoặc chọn nhiều file lẻ. Hệ thống tự động ghép cặp cùng tên gốc "
                        + "(ví dụ: <b>01.in</b> + <b>01.out</b>, <b>test1.inp</b> + <b>test1.out</b>) theo thứ tự tự nhiên.</html>"
        );
        lblGuide.setForeground(MUTED_TEXT);

        JButton btnChooseFolder = new JButton("Chọn Thư Mục Chứa Test...");
        btnChooseFolder.setBackground(PRIMARY_BLUE);
        btnChooseFolder.setForeground(Color.WHITE);
        btnChooseFolder.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnChooseFolder.addActionListener(e -> chooseDirectoryAndImport());

        JButton btnChooseFiles = new JButton("Chọn Nhiều File...");
        btnChooseFiles.setBackground(new Color(14, 116, 144));
        btnChooseFiles.setForeground(Color.WHITE);
        btnChooseFiles.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnChooseFiles.addActionListener(e -> chooseMultipleFilesAndImport());

        JPanel buttonRow = new JPanel(new MigLayout("insets 0, gap 10", "[][][][grow,fill]", "[]"));
        buttonRow.add(btnChooseFolder);
        buttonRow.add(btnChooseFiles);
        buttonRow.add(new JLabel("Đánh dấu N test đầu là Test Mẫu:"), "gapleft 12");
        buttonRow.add(spnFileSampleCount, "w 70!");

        lblFileSourceSummary.setOpaque(true);
        lblFileSourceSummary.setBackground(CARD_BG);
        lblFileSourceSummary.setForeground(new Color(30, 41, 59));
        lblFileSourceSummary.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)
        ));

        panel.add(lblGuide, "wrap");
        panel.add(buttonRow, "wrap");
        panel.add(lblFileSourceSummary, "growx");
        return panel;
    }

    private JPanel buildPreviewPanel() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Xem Trước Danh Sách Test Cases Sẽ Nhập"
        ));

        previewTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        previewTable.setRowHeight(28);
        previewTable.getColumnModel().getColumn(0).setPreferredWidth(70);
        previewTable.getColumnModel().getColumn(1).setPreferredWidth(115);
        previewTable.getColumnModel().getColumn(2).setPreferredWidth(300);
        previewTable.getColumnModel().getColumn(3).setPreferredWidth(300);

        previewTable.getColumnModel().getColumn(1).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (!isSelected && value != null) {
                    String text = value.toString();
                    if (text.contains("MẪU")) {
                        c.setForeground(new Color(3, 105, 161));
                        c.setBackground(new Color(224, 242, 254));
                    } else {
                        c.setForeground(new Color(180, 83, 9));
                        c.setBackground(new Color(254, 243, 199));
                    }
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 11f));
                }
                return c;
            }
        });

        DefaultTableCellRenderer snippetRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (c instanceof JLabel label) {
                    String raw = (value != null) ? value.toString() : "";
                    label.setToolTipText(raw.isEmpty() ? null : "<html><pre>" + escapeHtml(raw) + "</pre></html>");
                }
                return c;
            }
        };
        previewTable.getColumnModel().getColumn(2).setCellRenderer(snippetRenderer);
        previewTable.getColumnModel().getColumn(3).setCellRenderer(snippetRenderer);

        JScrollPane tableScroll = new JScrollPane(previewTable);
        tableScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));
        panel.add(tableScroll, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildBottomBar() {
        JPanel bar = new JPanel(new MigLayout("insets 8 14 12 14, gap 10, fillx", "[grow,fill][][]", "[]"));
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_SLATE));

        lblPreviewStatus.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblPreviewStatus.setForeground(MUTED_TEXT);

        JButton btnCancel = new JButton("Hủy");
        btnCancel.addActionListener(e -> {
            result = null;
            dispose();
        });

        btnSaveAll.setBackground(SUCCESS_GREEN);
        btnSaveAll.setForeground(Color.WHITE);
        btnSaveAll.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnSaveAll.setEnabled(false);
        btnSaveAll.addActionListener(e -> {
            if (parsedTests.isEmpty()) {
                return;
            }
            result = new ArrayList<>(parsedTests);
            dispose();
        });

        bar.add(lblPreviewStatus);
        bar.add(btnCancel);
        bar.add(btnSaveAll);
        return bar;
    }

    private void wireEvents() {
        spnTextSampleCount.addChangeListener(e -> syncSampleCountFrom(spnTextSampleCount, spnFileSampleCount));
        spnFileSampleCount.addChangeListener(e -> syncSampleCountFrom(spnFileSampleCount, spnTextSampleCount));
    }

    private void syncSampleCountFrom(JSpinner source, JSpinner target) {
        if (syncingSpinners) {
            return;
        }
        syncingSpinners = true;
        try {
            int sampleCount = ((Number) source.getValue()).intValue();
            target.setValue(sampleCount);
            applySampleFlags(sampleCount);
            refreshPreviewState();
        } finally {
            syncingSpinners = false;
        }
    }

    private void parseTextBlocksIntoPreview() {
        commitSpinner(spnTextSampleCount);
        int sampleCount = ((Number) spnTextSampleCount.getValue()).intValue();
        try {
            List<TestCaseDTO> parsed = parseSmartBlocks(txtBulkBlocks.getText(), startingTestOrder, sampleCount);
            if (parsed.isEmpty()) {
                JOptionPane.showMessageDialog(
                        this,
                        "Không tìm thấy block test nào. Hãy dùng ===TEST===, ---IN---, ---OUT--- hoặc bấm 'Điền Ví Dụ Mẫu'.",
                        "Chưa Có Dữ Liệu",
                        JOptionPane.WARNING_MESSAGE
                );
                return;
            }
            parsedTests.clear();
            parsedTests.addAll(parsed);
            refreshPreviewState();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Lỗi Phân Tích Block", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void chooseDirectoryAndImport() {
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle("Chọn Thư Mục Chứa Bộ Test (.in/.out, .inp/.out)");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);

        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File dir = chooser.getSelectedFile();
        lastDirectory = dir;

        List<Path> regularFiles;
        try (Stream<Path> stream = Files.list(dir.toPath())) {
            regularFiles = stream.filter(Files::isRegularFile).toList();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Không thể đọc thư mục: " + ex.getMessage(), "Lỗi Đọc File", JOptionPane.ERROR_MESSAGE);
            return;
        }
        importPairedFiles(regularFiles, "Thư mục: " + dir.getAbsolutePath());
    }

    private void chooseMultipleFilesAndImport() {
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle("Chọn Nhiều File Test (.in, .inp, .out)");
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setFileFilter(new FileNameExtensionFilter("Test Case Files (*.in, *.inp, *.out)", "in", "inp", "out"));

        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File[] selected = chooser.getSelectedFiles();
        if (selected == null || selected.length == 0) {
            return;
        }
        lastDirectory = selected[0].getParentFile();
        List<Path> paths = Arrays.stream(selected).map(File::toPath).toList();
        importPairedFiles(paths, "Đã chọn " + paths.size() + " file");
    }

    private void importPairedFiles(List<Path> files, String sourceLabel) {
        commitSpinner(spnFileSampleCount);
        int sampleCount = ((Number) spnFileSampleCount.getValue()).intValue();
        try {
            FilePairResult pairResult = pairTestFiles(files, startingTestOrder, sampleCount);
            if (pairResult.testCases().isEmpty()) {
                lblFileSourceSummary.setText(sourceLabel + " → Không tìm thấy cặp .in/.out hoặc .inp/.out khớp tên nào.");
                JOptionPane.showMessageDialog(
                        this,
                        "Không tìm thấy cặp file test nào có cùng tên gốc (.in/.out hoặc .inp/.out).",
                        "Không Có Cặp Test Hợp Lệ",
                        JOptionPane.WARNING_MESSAGE
                );
                return;
            }
            parsedTests.clear();
            parsedTests.addAll(pairResult.testCases());
            lblFileSourceSummary.setText(String.format(
                    "%s → Đã ghép %d cặp test%s.",
                    sourceLabel,
                    pairResult.testCases().size(),
                    pairResult.unmatchedFiles() > 0 ? " (bỏ qua " + pairResult.unmatchedFiles() + " file lẻ)" : ""
            ));
            refreshPreviewState();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Lỗi đọc nội dung file test: " + ex.getMessage(), "Lỗi Đọc File", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void applySampleFlags(int sampleCount) {
        for (int i = 0; i < parsedTests.size(); i++) {
            parsedTests.get(i).setSample(i < sampleCount);
        }
    }

    private void refreshPreviewState() {
        previewModel.setRowCount(0);
        for (TestCaseDTO tc : parsedTests) {
            previewModel.addRow(new Object[]{
                    tc.getTestOrder(),
                    tc.isSample() ? "MẪU (Công khai)" : "ẨN",
                    formatSnippet(tc.getInputData()),
                    formatSnippet(tc.getExpectedOutput())
            });
        }

        int count = parsedTests.size();
        btnSaveAll.setText("Lưu Tất Cả (" + count + " Test)");
        btnSaveAll.setEnabled(count >= 1);

        if (count == 0) {
            lblPreviewStatus.setForeground(MUTED_TEXT);
            lblPreviewStatus.setText("Chưa có test case nào được phân tích.");
        } else {
            long sampleTotal = parsedTests.stream().filter(TestCaseDTO::isSample).count();
            lblPreviewStatus.setForeground(SUCCESS_GREEN);
            lblPreviewStatus.setText(String.format(
                    "Sẵn sàng lưu %d test (%d mẫu, %d ẩn) — Thứ tự #%d → #%d.",
                    count,
                    sampleTotal,
                    count - sampleTotal,
                    startingTestOrder,
                    startingTestOrder + count - 1
            ));
        }
    }

    static List<TestCaseDTO> parseSmartBlocks(String rawText, int startingTestOrder, int sampleCount) {
        if (rawText == null || rawText.isBlank()) {
            return List.of();
        }

        String normalized = rawText.replace("\r\n", "\n").replace("\r", "\n");
        String[] rawBlocks = BLOCK_SPLIT_PATTERN.split(normalized);
        List<TestCaseDTO> resultList = new ArrayList<>();
        int nonBlankBlockIndex = 0;

        for (String rawBlock : rawBlocks) {
            if (rawBlock == null || rawBlock.isBlank()) {
                continue;
            }
            nonBlankBlockIndex++;

            Matcher inMatcher = IN_MARKER_PATTERN.matcher(rawBlock);
            Matcher outMatcher = OUT_MARKER_PATTERN.matcher(rawBlock);
            if (!inMatcher.find() || !outMatcher.find() || outMatcher.start() <= inMatcher.end()) {
                throw new IllegalArgumentException(
                        "Block test #" + nonBlankBlockIndex + " không hợp lệ: cần có dòng ---IN--- trước dòng ---OUT---."
                );
            }

            String inputPart = cleanPayload(rawBlock.substring(inMatcher.end(), outMatcher.start()));
            String outputPart = cleanPayload(rawBlock.substring(outMatcher.end()));

            int index = resultList.size();
            resultList.add(new TestCaseDTO(
                    null,
                    null,
                    startingTestOrder + index,
                    inputPart,
                    outputPart,
                    index < sampleCount
            ));
        }

        return resultList;
    }

    private record FilePairEntry(String baseName, Path inputFile, Path outputFile) {}

    private record FilePairResult(List<TestCaseDTO> testCases, int unmatchedFiles) {}

    private static FilePairResult pairTestFiles(List<Path> files, int startingTestOrder, int sampleCount) throws IOException {
        Map<String, Path> inputs = new LinkedHashMap<>();
        Map<String, Path> outputs = new LinkedHashMap<>();
        Map<String, String> displayNames = new LinkedHashMap<>();
        int recognizedFiles = 0;

        for (Path path : files) {
            if (path == null || !Files.isRegularFile(path)) {
                continue;
            }
            String fileName = path.getFileName().toString();
            int dotIdx = fileName.lastIndexOf('.');
            if (dotIdx <= 0 || dotIdx == fileName.length() - 1) {
                continue;
            }
            String baseName = fileName.substring(0, dotIdx);
            String ext = fileName.substring(dotIdx + 1).toLowerCase(Locale.ROOT);
            Path parent = path.toAbsolutePath().getParent();
            String key = (parent != null ? parent.toString() : "") + "::" + baseName.toLowerCase(Locale.ROOT);

            if ("in".equals(ext) || "inp".equals(ext)) {
                recognizedFiles++;
                displayNames.putIfAbsent(key, baseName);
                // Prefer .in over .inp if both exist
                if ("in".equals(ext) || !inputs.containsKey(key)) {
                    inputs.put(key, path);
                }
            } else if ("out".equals(ext)) {
                recognizedFiles++;
                displayNames.putIfAbsent(key, baseName);
                outputs.put(key, path);
            }
        }

        List<FilePairEntry> pairs = new ArrayList<>();
        for (Map.Entry<String, Path> entry : inputs.entrySet()) {
            Path outPath = outputs.get(entry.getKey());
            if (outPath != null) {
                pairs.add(new FilePairEntry(displayNames.get(entry.getKey()), entry.getValue(), outPath));
            }
        }

        pairs.sort((a, b) -> naturalCompare(a.baseName(), b.baseName()));

        List<TestCaseDTO> testCases = new ArrayList<>(pairs.size());
        for (int i = 0; i < pairs.size(); i++) {
            FilePairEntry pair = pairs.get(i);
            String inputData = cleanPayload(Files.readString(pair.inputFile(), StandardCharsets.UTF_8).replace("\r\n", "\n").replace("\r", "\n"));
            String expectedOutput = cleanPayload(Files.readString(pair.outputFile(), StandardCharsets.UTF_8).replace("\r\n", "\n").replace("\r", "\n"));
            testCases.add(new TestCaseDTO(
                    null,
                    null,
                    startingTestOrder + i,
                    inputData,
                    expectedOutput,
                    i < sampleCount
            ));
        }

        int unmatched = Math.max(0, recognizedFiles - pairs.size() * 2);
        return new FilePairResult(testCases, unmatched);
    }

    static int naturalCompare(String a, String b) {
        int i = 0;
        int j = 0;
        int lenA = a.length();
        int lenB = b.length();

        while (i < lenA && j < lenB) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int startA = i;
                while (i < lenA && Character.isDigit(a.charAt(i))) i++;
                int startB = j;
                while (j < lenB && Character.isDigit(b.charAt(j))) j++;

                String numA = stripLeadingZeros(a.substring(startA, i));
                String numB = stripLeadingZeros(b.substring(startB, j));
                if (numA.length() != numB.length()) {
                    return Integer.compare(numA.length(), numB.length());
                }
                int cmp = numA.compareTo(numB);
                if (cmp != 0) {
                    return cmp;
                }
                // Tie-break equal numeric value by raw digit length (e.g., "01" before "1")
                int rawLenCmp = Integer.compare(j - startB, i - startA);
                if (rawLenCmp != 0) {
                    return rawLenCmp;
                }
            } else {
                int cmp = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
                if (cmp != 0) {
                    return cmp;
                }
                i++;
                j++;
            }
        }
        return Integer.compare(lenA - i, lenB - j);
    }

    private static String stripLeadingZeros(String digits) {
        int idx = 0;
        while (idx < digits.length() - 1 && digits.charAt(idx) == '0') {
            idx++;
        }
        return digits.substring(idx);
    }

    private static String cleanPayload(String text) {
        if (text == null) {
            return "";
        }
        // Strip leading blank newlines right after marker and trailing whitespace/newlines at end
        String stripped = text.replaceFirst("^\\n+", "");
        return stripped.replaceAll("\\s+$", "");
    }

    private static String formatSnippet(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String singleLine = text.replace("\n", " ↵ ").trim();
        return singleLine.length() <= 80 ? singleLine : singleLine.substring(0, 77) + "...";
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void configureLiveSpinner(JSpinner spinner, int columns) {
        if (spinner.getEditor() instanceof JSpinner.DefaultEditor editor) {
            JFormattedTextField tf = editor.getTextField();
            tf.setColumns(columns);
            if (tf.getFormatter() instanceof DefaultFormatter formatter) {
                formatter.setCommitsOnValidEdit(true);
            }
        }
    }

    private static void commitSpinner(JSpinner spinner) {
        try {
            spinner.commitEdit();
        } catch (ParseException ignored) {
            // Keep current valid spinner value
        }
    }
}
