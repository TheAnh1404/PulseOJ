package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import net.miginfocom.swing.MigLayout;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Insets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Problem Author Studio panel for Master Console.
 * Provides live problem search/filtering, 1-click schedule controls, client preview,
 * full test-case management (including bulk import), and sandbox dry-run verification.
 */
public class ProblemManagementPanel extends JPanel {

    private static final Logger logger = LoggerFactory.getLogger(ProblemManagementPanel.class);
    private static final DateTimeFormatter SHORT_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm dd/MM");

    private static final Color BORDER_SLATE = new Color(226, 232, 240);
    private static final Color SURFACE_MUTED = new Color(248, 250, 252);
    private static final Color TEXT_DARK = new Color(15, 23, 42);
    private static final Color TEXT_MUTED = new Color(71, 85, 105);

    private static final String FILTER_ALL = "Tất cả";
    private static final String FILTER_OPEN = "Đang mở";
    private static final String FILTER_UPCOMING = "Sắp mở";
    private static final String FILTER_CLOSED = "Đã đóng";

    private static final int TAB_PREVIEW = 0;
    private static final int TAB_TEST_CASES = 1;
    private static final int TAB_VERIFY = 2;

    private final MasterBackendController controller;
    private final AtomicInteger selectionRequestSeq = new AtomicInteger(0);
    private final AtomicInteger verifyRunSeq = new AtomicInteger(0);

    // Top toolbar controls
    private final JTextField txtSearch = new JTextField(20);
    private final JComboBox<String> cbStatusFilter = new JComboBox<>(
            new String[]{FILTER_ALL, FILTER_OPEN, FILTER_UPCOMING, FILTER_CLOSED}
    );
    private final JLabel lblStats = new JLabel("Tổng: 0 đề | Đang mở: 0 | Hẹn giờ: 0");
    private final JButton btnQuickDemo = new JButton("⚡ Tạo Nhanh Đề Mẫu (Demo)");
    private final JButton btnRefresh = new JButton("↻ Làm Mới");

    // Left problem list & actions
    private final DefaultTableModel problemsModel;
    private final JTable problemsTable;
    private final JButton btnNewProblem = new JButton("+ Tạo Đề");
    private final JButton btnEditProblem = new JButton("Sửa Đề");
    private final JButton btnDeleteProblem = new JButton("Xóa Đề");
    private final JButton btnOpenNow = new JButton("Mở Ngay");
    private final JButton btnCloseNow = new JButton("Đóng Đề");

    // Right studio header card
    private final JLabel lblHeaderTitle = new JLabel("Chọn một đề bài từ danh sách bên trái");
    private final JLabel lblPillTime = new JLabel("⏱ -- ms");
    private final JLabel lblPillMemory = new JLabel("💾 -- MB");
    private final JLabel lblPillTests = new JLabel("🧪 0 Tests (0 Mẫu / 0 Ẩn)");
    private final JLabel lblPillSchedule = new JLabel("Chưa chọn");

    // Right tabs
    private final JTabbedPane studioTabs = new JTabbedPane();

    // Tab 1: Client Preview
    private final JTextArea txtPreviewDescription = new JTextArea();
    private final DefaultTableModel samplePreviewModel;
    private final JTable samplePreviewTable;

    // Tab 2: Test Cases Management
    private final DefaultTableModel testCasesModel;
    private final JTable testCasesTable;
    private final JTextArea txtFullTestInput = new JTextArea();
    private final JTextArea txtFullTestOutput = new JTextArea();
    private final JButton btnAddTestCase = new JButton("+ Thêm Test");
    private final JButton btnBulkAddTestCases = new JButton("⚡ Thêm Hàng Loạt");
    private final JButton btnEditTestCase = new JButton("Sửa Test");
    private final JButton btnDeleteTestCase = new JButton("Xóa Test");

    // Tab 3: Author Verification (Dry-Run)
    private final JComboBox<Language> cbVerifyLanguage = new JComboBox<>(Language.values());
    private final JButton btnLoadSampleSolution = new JButton("Nạp Lời Giải Mẫu");
    private final JButton btnRunVerify = new JButton("▶ Chạy Kiểm Chứng Toàn Bộ Test");
    private final JButton btnStopVerify = new JButton("■ Dừng");
    private final RSyntaxTextArea verifyCodeEditor = new RSyntaxTextArea();
    private final JProgressBar pbVerify = new JProgressBar(0, 100);
    private final JLabel lblOverallVerdict = new JLabel("Chưa chạy");
    private final DefaultTableModel verifyResultsModel;
    private final JTable verifyResultsTable;
    private final JTextArea txtVerifyExpected = new JTextArea();
    private final JTextArea txtVerifyActual = new JTextArea();

    // State
    private List<ProblemDTO> allProblems = new ArrayList<>();
    private List<ProblemDTO> filteredProblems = new ArrayList<>();
    private ProblemDTO currentSelectedProblem;
    private List<TestCaseDTO> currentTestCases = new ArrayList<>();
    private final Map<Integer, ProblemTemplates.ProblemTemplate> problemTemplateCache = new HashMap<>();
    private final Map<String, String> verifyDraftCache = new HashMap<>();
    private Language activeVerifyLanguage = Language.JAVA;
    private boolean updatingVerifyEditorProgrammatically = false;

    private volatile boolean verifyInFlight = false;
    private List<TestCaseDTO> verifyTestCasesSnapshot = List.of();
    private final List<VerifyRowData> verifyResultRows = new ArrayList<>();
    private String lastVerifyCompilerOutput = "";

    private Integer pendingPostCreateVerifyProblemId;
    private ProblemTemplates.ProblemTemplate pendingPostCreateTemplate;
    private boolean pendingOpenVerifyTab;

    private Runnable onProblemsScheduleMutated;

    private record VerifyRowData(int testOrder, boolean sample, JudgeResultDTO result, String fullExpected) {}

    public ProblemManagementPanel(MasterBackendController controller) {
        this.controller = controller;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // Build table models upfront
        String[] problemCols = {"ID", "Mã", "Tên Đề Bài", "TL (ms)", "ML (MB)", "Lịch Mở / Đóng"};
        this.problemsModel = new DefaultTableModel(problemCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        this.problemsTable = new JTable(problemsModel);

        String[] sampleCols = {"#", "Đầu Vào (Input)", "Đầu Ra Mẫu (Expected Output)"};
        this.samplePreviewModel = new DefaultTableModel(sampleCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        this.samplePreviewTable = new JTable(samplePreviewModel);

        String[] testCols = {"Thứ Tự", "Loại", "Input", "Expected Output"};
        this.testCasesModel = new DefaultTableModel(testCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        this.testCasesTable = new JTable(testCasesModel);

        String[] verifyCols = {"Test #", "Loại", "Verdict", "Time (ms)", "Memory (KB)"};
        this.verifyResultsModel = new DefaultTableModel(verifyCols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) { return false; }
        };
        this.verifyResultsTable = new JTable(verifyResultsModel);

        add(buildTopToolbar(), BorderLayout.NORTH);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, buildLeftColumn(), buildRightStudio());
        mainSplit.setResizeWeight(0.38);
        add(mainSplit, BorderLayout.CENTER);

        wireEvents();
        updateActionButtonsEnabledState();
        applyVerifyLanguageStyle(Language.JAVA);
        loadVerifyCodeForSelection();
        refreshProblemsAsync();
    }

    /**
     * Registers a callback invoked on EDT whenever a problem's schedule or list is mutated.
     */
    public void setOnProblemsScheduleMutated(Runnable onProblemsScheduleMutated) {
        this.onProblemsScheduleMutated = onProblemsScheduleMutated;
    }

    /**
     * Updates schedule status badges, stats chip, and selected header pill in-place without querying DB.
     */
    public void refreshScheduleBadges() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshScheduleBadges);
            return;
        }
        long nowMs = System.currentTimeMillis();
        updateStatsChip(nowMs);

        String activeFilter = String.valueOf(cbStatusFilter.getSelectedItem());
        if (!FILTER_ALL.equals(activeFilter) && hasFilterMembershipChanged(nowMs)) {
            applyFilterAndPopulateTable(getCurrentSelectedProblemId());
            return;
        }

        for (int i = 0; i < filteredProblems.size() && i < problemsModel.getRowCount(); i++) {
            ProblemDTO p = filteredProblems.get(i);
            String badge = formatScheduleBadge(p, nowMs);
            if (!Objects.equals(badge, problemsModel.getValueAt(i, 5))) {
                problemsModel.setValueAt(badge, i, 5);
            }
        }

        if (currentSelectedProblem != null) {
            updateHeaderSchedulePill(currentSelectedProblem, nowMs);
        }
    }

    public void refreshProblemsAsync() {
        refreshProblemsAsync(getCurrentSelectedProblemId());
    }

    private void refreshProblemsAsync(Integer selectProblemId) {
        CompletableFuture.runAsync(() -> {
            try {
                List<ProblemDTO> list = controller.getAllProblems();
                SwingUtilities.invokeLater(() -> {
                    allProblems = (list != null) ? new ArrayList<>(list) : new ArrayList<>();
                    applyFilterAndPopulateTable(selectProblemId);
                });
            } catch (Exception ex) {
                logger.error("Failed to refresh problems list: {}", ex.getMessage(), ex);
            }
        });
    }

    private JPanel buildTopToolbar() {
        JPanel toolbar = new JPanel(new MigLayout("insets 8 12 8 12, gap 8, fillx", "[grow,fill][][][][]", "[]"));
        toolbar.setBackground(Color.WHITE);
        toolbar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                BorderFactory.createEmptyBorder(2, 2, 2, 2)
        ));

        txtSearch.putClientProperty("JTextField.placeholderText", "Tìm theo mã đề hoặc tên đề...");
        txtSearch.setFont(new Font("Segoe UI", Font.PLAIN, 13));

        cbStatusFilter.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        stylePill(lblStats, new Color(241, 245, 249), new Color(30, 41, 59), new Color(203, 213, 225));

        styleActionButton(btnQuickDemo, new Color(79, 70, 229), Color.WHITE);
        btnQuickDemo.setToolTipText("Mở trình tạo đề và nạp nhanh 1 trong 4 đề mẫu kèm bộ test + lời giải tham chiếu");
        styleActionButton(btnRefresh, new Color(241, 245, 249), new Color(30, 41, 59));

        toolbar.add(txtSearch, "growx, minwidth 160");
        toolbar.add(cbStatusFilter);
        toolbar.add(lblStats);
        toolbar.add(btnQuickDemo);
        toolbar.add(btnRefresh);
        return toolbar;
    }

    private JPanel buildLeftColumn() {
        JPanel leftPanel = new JPanel(new BorderLayout(6, 6));
        leftPanel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Danh Sách Đề Bài Kỳ Thi"
        ));
        leftPanel.setPreferredSize(new Dimension(490, 560));

        problemsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        problemsTable.setRowHeight(30);
        problemsTable.getColumnModel().getColumn(0).setPreferredWidth(36);
        problemsTable.getColumnModel().getColumn(1).setPreferredWidth(84);
        problemsTable.getColumnModel().getColumn(2).setPreferredWidth(155);
        problemsTable.getColumnModel().getColumn(3).setPreferredWidth(52);
        problemsTable.getColumnModel().getColumn(4).setPreferredWidth(52);
        problemsTable.getColumnModel().getColumn(5).setPreferredWidth(145);
        problemsTable.getColumnModel().getColumn(5).setCellRenderer(new ScheduleBadgeCellRenderer());

        JScrollPane leftScroll = new JScrollPane(problemsTable);
        leftScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));
        leftPanel.add(leftScroll, BorderLayout.CENTER);

        JPanel leftActions = new JPanel(new MigLayout("insets 6 4 4 4, gap 6, fillx", "[grow,fill][grow,fill][grow,fill]", "[][]"));
        styleActionButton(btnNewProblem, new Color(37, 99, 235), Color.WHITE);
        styleActionButton(btnEditProblem, new Color(217, 119, 6), Color.WHITE);
        styleActionButton(btnDeleteProblem, new Color(220, 38, 38), Color.WHITE);
        styleActionButton(btnOpenNow, new Color(5, 150, 105), Color.WHITE);
        styleActionButton(btnCloseNow, new Color(185, 28, 28), Color.WHITE);
        btnOpenNow.setToolTipText("Xóa giới hạn thời gian — mở đề ngay cho toàn bộ thí sinh");
        btnCloseNow.setToolTipText("Đặt thời gian đóng về hiện tại — đóng đề ngay lập tức");

        leftActions.add(btnNewProblem);
        leftActions.add(btnEditProblem);
        leftActions.add(btnDeleteProblem, "wrap");

        JPanel quickScheduleRow = new JPanel(new MigLayout("insets 0, gap 6, fillx", "[grow,fill][grow,fill]", "[]"));
        quickScheduleRow.add(btnOpenNow);
        quickScheduleRow.add(btnCloseNow);
        leftActions.add(quickScheduleRow, "span 3, growx");

        leftPanel.add(leftActions, BorderLayout.SOUTH);
        return leftPanel;
    }

    private JPanel buildRightStudio() {
        JPanel rightPanel = new JPanel(new BorderLayout(8, 8));
        rightPanel.add(buildHeaderCard(), BorderLayout.NORTH);

        studioTabs.setFont(new Font("Segoe UI", Font.BOLD, 12));
        studioTabs.addTab("Nội Dung & Xem Trước (Client Preview)", buildClientPreviewTab());
        studioTabs.addTab("Quản Lý Bộ Test Cases", buildTestCaseManagementTab());
        studioTabs.addTab("Kiểm Chứng Bộ Test (Dry-Run)", buildDryRunVerifyTab());

        rightPanel.add(studioTabs, BorderLayout.CENTER);
        return rightPanel;
    }

    private JPanel buildHeaderCard() {
        JPanel card = new JPanel(new MigLayout("insets 10 14 10 14, gap 8, fillx", "[grow,fill]", "[]6[]"));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                BorderFactory.createEmptyBorder(2, 2, 2, 2)
        ));

        lblHeaderTitle.setFont(new Font("Segoe UI", Font.BOLD, 16));
        lblHeaderTitle.setForeground(TEXT_DARK);

        stylePill(lblPillTime, new Color(239, 246, 255), new Color(29, 78, 216), new Color(191, 219, 254));
        stylePill(lblPillMemory, new Color(243, 232, 255), new Color(107, 33, 168), new Color(216, 180, 254));
        stylePill(lblPillTests, new Color(240, 253, 250), new Color(15, 118, 110), new Color(153, 246, 228));
        stylePill(lblPillSchedule, new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225));

        JPanel pillsRow = new JPanel(new MigLayout("insets 0, gap 8", "[][][][]", "[]"));
        pillsRow.setOpaque(false);
        pillsRow.add(lblPillTime);
        pillsRow.add(lblPillMemory);
        pillsRow.add(lblPillTests);
        pillsRow.add(lblPillSchedule);

        card.add(lblHeaderTitle, "growx, minwidth 0, wrap");
        card.add(pillsRow);
        return card;
    }

    private JPanel buildClientPreviewTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        txtPreviewDescription.setEditable(false);
        txtPreviewDescription.setLineWrap(true);
        txtPreviewDescription.setWrapStyleWord(true);
        txtPreviewDescription.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        txtPreviewDescription.setBackground(Color.WHITE);
        txtPreviewDescription.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JScrollPane descScroll = new JScrollPane(txtPreviewDescription);
        descScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Nội Dung Đề Bài (Xem Trước Giao Diện Thí Sinh)"
        ));

        samplePreviewTable.setRowHeight(32);
        samplePreviewTable.getColumnModel().getColumn(0).setMaxWidth(45);
        MultiLineCellRenderer sampleRenderer = new MultiLineCellRenderer();
        samplePreviewTable.getColumnModel().getColumn(1).setCellRenderer(sampleRenderer);
        samplePreviewTable.getColumnModel().getColumn(2).setCellRenderer(sampleRenderer);

        JScrollPane sampleScroll = new JScrollPane(samplePreviewTable);
        sampleScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Bộ Test Mẫu Công Khai (Sample Test Cases)"
        ));
        sampleScroll.setPreferredSize(new Dimension(420, 190));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, descScroll, sampleScroll);
        split.setResizeWeight(0.62);
        panel.add(split, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildTestCaseManagementTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel actionBar = new JPanel(new MigLayout("insets 2 2 6 2, gap 8, fillx", "[][][][]push", "[]"));
        styleActionButton(btnAddTestCase, new Color(5, 150, 105), Color.WHITE);
        styleActionButton(btnBulkAddTestCases, new Color(79, 70, 229), Color.WHITE);
        styleActionButton(btnEditTestCase, new Color(14, 116, 144), Color.WHITE);
        styleActionButton(btnDeleteTestCase, new Color(185, 28, 28), Color.WHITE);

        actionBar.add(btnAddTestCase);
        actionBar.add(btnBulkAddTestCases);
        actionBar.add(btnEditTestCase);
        actionBar.add(btnDeleteTestCase);
        panel.add(actionBar, BorderLayout.NORTH);

        testCasesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        testCasesTable.setRowHeight(28);
        testCasesTable.getColumnModel().getColumn(0).setPreferredWidth(65);
        testCasesTable.getColumnModel().getColumn(1).setPreferredWidth(100);
        testCasesTable.getColumnModel().getColumn(2).setPreferredWidth(240);
        testCasesTable.getColumnModel().getColumn(3).setPreferredWidth(240);
        testCasesTable.getColumnModel().getColumn(1).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (value != null && !isSelected) {
                    String str = value.toString();
                    if (str.contains("MẪU")) {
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

        JScrollPane tableScroll = new JScrollPane(testCasesTable);
        tableScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));

        configureReadOnlyMonoArea(txtFullTestInput);
        configureReadOnlyMonoArea(txtFullTestOutput);

        JScrollPane inputDetailScroll = new JScrollPane(txtFullTestInput);
        inputDetailScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Input Đầy Đủ (Full Input)"
        ));

        JScrollPane outputDetailScroll = new JScrollPane(txtFullTestOutput);
        outputDetailScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Expected Output Đầy Đủ (Full Expected Output)"
        ));

        JSplitPane detailViewerSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputDetailScroll, outputDetailScroll);
        detailViewerSplit.setResizeWeight(0.5);
        detailViewerSplit.setPreferredSize(new Dimension(500, 190));

        JSplitPane verticalSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, detailViewerSplit);
        verticalSplit.setResizeWeight(0.54);
        panel.add(verticalSplit, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildDryRunVerifyTab() {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel toolbar = new JPanel(new MigLayout("insets 2 2 6 2, gap 8, fillx", "[][][][]push[]", "[]"));
        cbVerifyLanguage.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        styleActionButton(btnLoadSampleSolution, new Color(224, 242, 254), new Color(3, 105, 161));
        styleActionButton(btnRunVerify, new Color(5, 150, 105), Color.WHITE);
        styleActionButton(btnStopVerify, new Color(220, 38, 38), Color.WHITE);
        btnStopVerify.setEnabled(false);

        toolbar.add(new JLabel("Ngôn ngữ:"));
        toolbar.add(cbVerifyLanguage);
        toolbar.add(btnLoadSampleSolution);
        toolbar.add(btnRunVerify);
        toolbar.add(btnStopVerify);
        panel.add(toolbar, BorderLayout.NORTH);

        verifyCodeEditor.setCodeFoldingEnabled(true);
        verifyCodeEditor.setAntiAliasingEnabled(true);
        verifyCodeEditor.setFont(new Font("Consolas", Font.PLAIN, 13));
        RTextScrollPane editorScroll = new RTextScrollPane(verifyCodeEditor);
        editorScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));

        // Lower section: progress bar + overall verdict + results table + diff viewer
        JPanel resultsContainer = new JPanel(new BorderLayout(6, 6));
        JPanel statusStrip = new JPanel(new MigLayout("insets 4 2 4 2, gap 10, fillx", "[grow,fill][]", "[]"));
        pbVerify.setStringPainted(true);
        pbVerify.setString("Sẵn sàng kiểm chứng");
        pbVerify.setPreferredSize(new Dimension(260, 22));
        stylePill(lblOverallVerdict, new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225));
        statusStrip.add(pbVerify, "growx");
        statusStrip.add(lblOverallVerdict);
        resultsContainer.add(statusStrip, BorderLayout.NORTH);

        verifyResultsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        verifyResultsTable.setRowHeight(26);
        verifyResultsTable.getColumnModel().getColumn(0).setPreferredWidth(70);
        verifyResultsTable.getColumnModel().getColumn(1).setPreferredWidth(85);
        verifyResultsTable.getColumnModel().getColumn(2).setPreferredWidth(120);
        verifyResultsTable.getColumnModel().getColumn(3).setPreferredWidth(85);
        verifyResultsTable.getColumnModel().getColumn(4).setPreferredWidth(95);
        setupPastelVerdictRenderer(verifyResultsTable, 2);

        JScrollPane resultsScroll = new JScrollPane(verifyResultsTable);
        resultsScroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));

        configureReadOnlyMonoArea(txtVerifyExpected);
        configureReadOnlyMonoArea(txtVerifyActual);

        JScrollPane expectedScroll = new JScrollPane(txtVerifyExpected);
        expectedScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Expected Output"
        ));

        JScrollPane actualScroll = new JScrollPane(txtVerifyActual);
        actualScroll.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Actual Output / Compiler & Runtime Diagnostic"
        ));

        JSplitPane diffSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, expectedScroll, actualScroll);
        diffSplit.setResizeWeight(0.48);

        JSplitPane resultsSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, resultsScroll, diffSplit);
        resultsSplit.setResizeWeight(0.5);
        resultsContainer.add(resultsSplit, BorderLayout.CENTER);

        JSplitPane mainVerifySplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editorScroll, resultsContainer);
        mainVerifySplit.setResizeWeight(0.45);
        panel.add(mainVerifySplit, BorderLayout.CENTER);
        return panel;
    }

    private void wireEvents() {
        txtSearch.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyFilterAndPopulateTable(getCurrentSelectedProblemId()); }
            @Override public void removeUpdate(DocumentEvent e) { applyFilterAndPopulateTable(getCurrentSelectedProblemId()); }
            @Override public void changedUpdate(DocumentEvent e) { applyFilterAndPopulateTable(getCurrentSelectedProblemId()); }
        });

        cbStatusFilter.addActionListener(e -> applyFilterAndPopulateTable(getCurrentSelectedProblemId()));
        btnQuickDemo.addActionListener(e -> showCreateProblemDialog());
        btnRefresh.addActionListener(e -> refreshProblemsAsync());

        problemsTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                onProblemSelected();
            }
        });

        testCasesTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                onTestCaseRowSelected();
            }
        });

        verifyResultsTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                onVerifyResultRowSelected();
            }
        });

        verifyCodeEditor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { saveCurrentVerifyDraft(); }
            @Override public void removeUpdate(DocumentEvent e) { saveCurrentVerifyDraft(); }
            @Override public void changedUpdate(DocumentEvent e) { saveCurrentVerifyDraft(); }
        });

        cbVerifyLanguage.addActionListener(e -> onVerifyLanguageChanged());
        btnLoadSampleSolution.addActionListener(e -> loadSampleSolutionAction());
        btnRunVerify.addActionListener(e -> runAuthorVerificationAction());
        btnStopVerify.addActionListener(e -> stopAuthorVerificationAction());

        btnNewProblem.addActionListener(e -> showCreateProblemDialog());
        btnEditProblem.addActionListener(e -> showEditProblemDialog());
        btnDeleteProblem.addActionListener(e -> deleteProblemAction());
        btnOpenNow.addActionListener(e -> quickScheduleAction(true));
        btnCloseNow.addActionListener(e -> quickScheduleAction(false));

        btnAddTestCase.addActionListener(e -> showAddTestCaseDialog());
        btnBulkAddTestCases.addActionListener(e -> showBulkImportTestCasesDialog());
        btnEditTestCase.addActionListener(e -> showEditTestCaseDialog());
        btnDeleteTestCase.addActionListener(e -> deleteTestCaseAction());
    }

    private void applyFilterAndPopulateTable(Integer selectProblemId) {
        long nowMs = System.currentTimeMillis();
        updateStatsChip(nowMs);

        String query = (txtSearch.getText() != null) ? txtSearch.getText().trim().toLowerCase(Locale.ROOT) : "";
        String statusFilter = String.valueOf(cbStatusFilter.getSelectedItem());

        filteredProblems = new ArrayList<>();
        for (ProblemDTO p : allProblems) {
            if (!matchesSearch(p, query)) {
                continue;
            }
            if (!matchesStatusFilter(p, statusFilter, nowMs)) {
                continue;
            }
            filteredProblems.add(p);
        }

        problemsModel.setRowCount(0);
        int rowToSelect = -1;
        for (int i = 0; i < filteredProblems.size(); i++) {
            ProblemDTO p = filteredProblems.get(i);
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
        } else if (!filteredProblems.isEmpty() && selectProblemId == null && currentSelectedProblem == null) {
            problemsTable.setRowSelectionInterval(0, 0);
        } else if (rowToSelect < 0) {
            clearProblemDetails();
        }
        updateActionButtonsEnabledState();
    }

    private boolean hasFilterMembershipChanged(long nowMs) {
        String activeFilter = String.valueOf(cbStatusFilter.getSelectedItem());
        for (ProblemDTO p : allProblems) {
            boolean shouldBeVisible = matchesSearch(p, txtSearch.getText() != null ? txtSearch.getText().trim().toLowerCase(Locale.ROOT) : "")
                    && matchesStatusFilter(p, activeFilter, nowMs);
            boolean currentlyVisible = filteredProblems.stream().anyMatch(fp -> Objects.equals(fp.getId(), p.getId()));
            if (shouldBeVisible != currentlyVisible) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesSearch(ProblemDTO p, String query) {
        if (query.isEmpty()) {
            return true;
        }
        String code = (p.getCode() != null) ? p.getCode().toLowerCase(Locale.ROOT) : "";
        String title = (p.getTitle() != null) ? p.getTitle().toLowerCase(Locale.ROOT) : "";
        return code.contains(query) || title.contains(query);
    }

    private static boolean matchesStatusFilter(ProblemDTO p, String filter, long nowMs) {
        if (filter == null || FILTER_ALL.equals(filter)) {
            return true;
        }
        String status = p.getScheduleStatus(nowMs);
        return switch (filter) {
            case FILTER_OPEN -> "OPEN".equals(status);
            case FILTER_UPCOMING -> "UPCOMING".equals(status);
            case FILTER_CLOSED -> "CLOSED".equals(status);
            default -> true;
        };
    }

    private void updateStatsChip(long nowMs) {
        int total = allProblems.size();
        int openCount = 0;
        int scheduledCount = 0;
        for (ProblemDTO p : allProblems) {
            if ("OPEN".equals(p.getScheduleStatus(nowMs))) {
                openCount++;
            }
            if (p.getAvailableFrom() != null || p.getAvailableUntil() != null) {
                scheduledCount++;
            }
        }
        lblStats.setText(String.format("Tổng: %d đề | Đang mở: %d | Hẹn giờ: %d", total, openCount, scheduledCount));
    }

    private void clearProblemDetails() {
        currentSelectedProblem = null;
        currentTestCases = new ArrayList<>();
        lblHeaderTitle.setText("Chọn một đề bài từ danh sách bên trái");
        lblPillTime.setText("⏱ -- ms");
        lblPillMemory.setText("💾 -- MB");
        lblPillTests.setText("🧪 0 Tests (0 Mẫu / 0 Ẩn)");
        lblPillSchedule.setText("Chưa chọn");
        stylePill(lblPillSchedule, new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225));

        txtPreviewDescription.setText("");
        samplePreviewModel.setRowCount(0);
        testCasesModel.setRowCount(0);
        txtFullTestInput.setText("");
        txtFullTestOutput.setText("");
        updateActionButtonsEnabledState();
    }

    private void onProblemSelected() {
        int row = problemsTable.getSelectedRow();
        if (row < 0 || row >= filteredProblems.size()) {
            updateActionButtonsEnabledState();
            return;
        }

        ProblemDTO listItem = filteredProblems.get(row);
        int id = listItem.getId();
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
                    ProblemDTO selected = (fullProblem != null) ? fullProblem : listItem;
                    currentSelectedProblem = selected;
                    currentTestCases = safeTests;

                    populateSelectedProblemViews();
                    handlePendingPostCreateTransition(selected);
                });
            } catch (Exception ex) {
                logger.error("Failed to load details for problem #{}: {}", id, ex.getMessage(), ex);
            }
        });
    }

    private void populateSelectedProblemViews() {
        long nowMs = System.currentTimeMillis();
        ProblemDTO selected = currentSelectedProblem;

        String titleText = "[" + safeString(selected.getCode()) + "] " + safeString(selected.getTitle());
        lblHeaderTitle.setText(titleText);
        lblHeaderTitle.setToolTipText(titleText);
        lblPillTime.setText("⏱ " + selected.getTimeLimitMs() + " ms");
        lblPillMemory.setText("💾 " + selected.getMemoryLimitMb() + " MB");

        int totalTests = currentTestCases.size();
        int sampleCount = 0;
        for (TestCaseDTO tc : currentTestCases) {
            if (tc.isSample()) {
                sampleCount++;
            }
        }
        int hiddenCount = totalTests - sampleCount;
        lblPillTests.setText(String.format("🧪 %d Tests (%d Mẫu / %d Ẩn)", totalTests, sampleCount, hiddenCount));
        updateHeaderSchedulePill(selected, nowMs);

        // Tab 1: Client Preview
        String desc = selected.getDescription();
        txtPreviewDescription.setText((desc != null && !desc.isBlank()) ? desc : "Chưa có nội dung mô tả đề bài.");
        txtPreviewDescription.setCaretPosition(0);

        samplePreviewModel.setRowCount(0);
        int sampleIdx = 1;
        for (TestCaseDTO tc : currentTestCases) {
            if (tc.isSample()) {
                samplePreviewModel.addRow(new Object[]{
                        sampleIdx++,
                        safeString(tc.getInputData()),
                        safeString(tc.getExpectedOutput())
                });
            }
        }
        adjustSamplePreviewRowHeights();

        // Tab 2: Test Case Management
        int prevSelectedTestRow = testCasesTable.getSelectedRow();
        testCasesModel.setRowCount(0);
        for (TestCaseDTO tc : currentTestCases) {
            testCasesModel.addRow(new Object[]{
                    tc.getTestOrder(),
                    tc.isSample() ? "MẪU (Công khai)" : "ẨN",
                    formatSingleLineSnippet(tc.getInputData()),
                    formatSingleLineSnippet(tc.getExpectedOutput())
            });
        }
        if (!currentTestCases.isEmpty()) {
            int rowToSelect = (prevSelectedTestRow >= 0 && prevSelectedTestRow < currentTestCases.size())
                    ? prevSelectedTestRow
                    : 0;
            testCasesTable.setRowSelectionInterval(rowToSelect, rowToSelect);
        } else {
            txtFullTestInput.setText("");
            txtFullTestOutput.setText("");
        }

        // Tab 3: Verification Editor
        loadVerifyCodeForSelection();
        resetVerifyResultsPanel();
        updateActionButtonsEnabledState();
    }

    private void handlePendingPostCreateTransition(ProblemDTO selected) {
        if (pendingPostCreateVerifyProblemId == null || !Objects.equals(pendingPostCreateVerifyProblemId, selected.getId())) {
            return;
        }
        ProblemTemplates.ProblemTemplate tpl = pendingPostCreateTemplate;
        boolean switchToVerify = pendingOpenVerifyTab;

        pendingPostCreateVerifyProblemId = null;
        pendingPostCreateTemplate = null;
        pendingOpenVerifyTab = false;

        if (tpl != null) {
            problemTemplateCache.put(selected.getId(), tpl);
            loadSolutionFromTemplateOrStarter(tpl, activeVerifyLanguage);
        }
        if (switchToVerify) {
            studioTabs.setSelectedIndex(TAB_VERIFY);
        }
    }

    private void onTestCaseRowSelected() {
        int row = testCasesTable.getSelectedRow();
        if (row < 0 || row >= currentTestCases.size()) {
            txtFullTestInput.setText("");
            txtFullTestOutput.setText("");
            updateActionButtonsEnabledState();
            return;
        }
        TestCaseDTO tc = currentTestCases.get(row);
        txtFullTestInput.setText(safeString(tc.getInputData()));
        txtFullTestInput.setCaretPosition(0);
        txtFullTestOutput.setText(safeString(tc.getExpectedOutput()));
        txtFullTestOutput.setCaretPosition(0);
        updateActionButtonsEnabledState();
    }

    private void showCreateProblemDialog() {
        ProblemEditorDialog.ProblemEditorResult res = ProblemEditorDialog.showDialog(this, null);
        if (res == null || res.problem() == null) {
            return;
        }

        setProblemCrudButtonsEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                ProblemDTO saved = controller.saveProblem(res.problem());
                Integer savedId = (saved != null) ? saved.getId() : null;
                if (savedId != null && !res.templateTestCases().isEmpty()) {
                    controller.addTestCasesBatch(savedId, res.templateTestCases());
                }
                SwingUtilities.invokeLater(() -> {
                    setProblemCrudButtonsEnabled(true);
                    if (savedId != null && res.selectedTemplate() != null) {
                        problemTemplateCache.put(savedId, res.selectedTemplate());
                    }
                    if (savedId != null && (res.openVerifyTabAfterSave() || res.selectedTemplate() != null)) {
                        pendingPostCreateVerifyProblemId = savedId;
                        pendingPostCreateTemplate = res.selectedTemplate();
                        pendingOpenVerifyTab = true;
                    }
                    notifyProblemsScheduleMutated();
                    refreshProblemsAsync(savedId);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setProblemCrudButtonsEnabled(true);
                    JOptionPane.showMessageDialog(this,
                            "Lỗi tạo đề bài: " + ex.getMessage(),
                            "Lỗi Hệ Thống",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void showEditProblemDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        ProblemEditorDialog.ProblemEditorResult res = ProblemEditorDialog.showDialog(this, currentSelectedProblem);
        if (res == null || res.problem() == null) {
            return;
        }

        setProblemCrudButtonsEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                ProblemDTO updated = controller.updateProblem(res.problem());
                Integer targetId = (updated != null && updated.getId() != null)
                        ? updated.getId()
                        : res.problem().getId();
                SwingUtilities.invokeLater(() -> {
                    setProblemCrudButtonsEnabled(true);
                    notifyProblemsScheduleMutated();
                    refreshProblemsAsync(targetId);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setProblemCrudButtonsEnabled(true);
                    JOptionPane.showMessageDialog(this,
                            "Lỗi cập nhật đề bài: " + ex.getMessage(),
                            "Lỗi Hệ Thống",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        });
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
                        problemTemplateCache.remove(problemId);
                        clearProblemDetails();
                        notifyProblemsScheduleMutated();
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

    private void quickScheduleAction(boolean openNow) {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }

        ProblemDTO src = currentSelectedProblem;
        long nowMs = System.currentTimeMillis();
        Long newFrom;
        Long newUntil;
        if (openNow) {
            newFrom = null;
            newUntil = null;
        } else {
            // Clear a future availableFrom so getScheduleStatus(now) evaluates to CLOSED immediately
            newFrom = (src.getAvailableFrom() != null && src.getAvailableFrom() <= nowMs)
                    ? src.getAvailableFrom()
                    : null;
            newUntil = nowMs;
        }

        ProblemDTO payload = new ProblemDTO(
                src.getId(),
                src.getCode(),
                src.getTitle(),
                src.getDescription(),
                src.getTimeLimitMs(),
                src.getMemoryLimitMb(),
                newFrom,
                newUntil
        );

        btnOpenNow.setEnabled(false);
        btnCloseNow.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                ProblemDTO updated = controller.updateProblem(payload);
                Integer targetId = (updated != null && updated.getId() != null) ? updated.getId() : payload.getId();
                SwingUtilities.invokeLater(() -> {
                    updateActionButtonsEnabledState();
                    notifyProblemsScheduleMutated();
                    refreshProblemsAsync(targetId);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    updateActionButtonsEnabledState();
                    JOptionPane.showMessageDialog(this,
                            "Không thể cập nhật lịch đề bài: " + ex.getMessage(),
                            "Lỗi Hệ Thống",
                            JOptionPane.ERROR_MESSAGE);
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

    private void showBulkImportTestCasesDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int nextOrder = computeNextTestOrder();
        List<TestCaseDTO> batch = BulkTestCaseImportDialog.showDialog(this, currentSelectedProblem.getCode(), nextOrder);
        if (batch == null || batch.isEmpty()) {
            return;
        }

        int problemId = currentSelectedProblem.getId();
        btnBulkAddTestCases.setEnabled(false);
        CompletableFuture.runAsync(() -> {
            try {
                controller.addTestCasesBatch(problemId, batch);
                SwingUtilities.invokeLater(() -> {
                    btnBulkAddTestCases.setEnabled(true);
                    onProblemSelected();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    btnBulkAddTestCases.setEnabled(true);
                    JOptionPane.showMessageDialog(this,
                            "Lỗi thêm hàng loạt test cases: " + ex.getMessage(),
                            "Lỗi Hệ Thống",
                            JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void showEditTestCaseDialog() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int selectedRow = testCasesTable.getSelectedRow();
        if (selectedRow < 0 || selectedRow >= currentTestCases.size()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một test case trong bảng trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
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
                isEdit ? String.valueOf(existingTestCase.getTestOrder()) : String.valueOf(computeNextTestOrder()),
                6
        );
        JCheckBox chkSample = new JCheckBox("Là Test Mẫu Công Khai (Thí sinh nhìn thấy khi đọc đề)",
                isEdit && existingTestCase.isSample());
        JTextArea txtInput = new JTextArea(
                isEdit && existingTestCase.getInputData() != null ? existingTestCase.getInputData() : "",
                6, 36
        );
        txtInput.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JTextArea txtOutput = new JTextArea(
                isEdit && existingTestCase.getExpectedOutput() != null ? existingTestCase.getExpectedOutput() : "",
                6, 36
        );
        txtOutput.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));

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
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một test case trong bảng trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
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

    // =========================================================================
    // Tab 3: Author Verification (Dry-Run)
    // =========================================================================

    private void onVerifyLanguageChanged() {
        saveCurrentVerifyDraft();
        Language lang = (Language) cbVerifyLanguage.getSelectedItem();
        if (lang == null) {
            return;
        }
        activeVerifyLanguage = lang;
        applyVerifyLanguageStyle(lang);
        loadVerifyCodeForSelection();
    }

    private void applyVerifyLanguageStyle(Language lang) {
        switch (lang) {
            case JAVA -> verifyCodeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
            case CPP -> verifyCodeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_CPLUSPLUS);
            case PYTHON -> verifyCodeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_PYTHON);
        }
    }

    private void saveCurrentVerifyDraft() {
        if (updatingVerifyEditorProgrammatically || currentSelectedProblem == null || activeVerifyLanguage == null) {
            return;
        }
        verifyDraftCache.put(draftKey(currentSelectedProblem, activeVerifyLanguage), verifyCodeEditor.getText());
    }

    private void loadVerifyCodeForSelection() {
        Language lang = (activeVerifyLanguage != null) ? activeVerifyLanguage : Language.JAVA;
        String key = (currentSelectedProblem != null) ? draftKey(currentSelectedProblem, lang) : null;
        String cached = (key != null) ? verifyDraftCache.get(key) : null;
        if (cached != null) {
            setVerifyEditorText(cached);
            return;
        }
        ProblemTemplates.ProblemTemplate tpl = resolveTemplateForCurrentProblem();
        if (tpl != null && tpl.sampleSolutions().containsKey(lang)) {
            setVerifyEditorText(tpl.sampleSolutions().get(lang));
        } else {
            setVerifyEditorText(getStarterCode(lang));
        }
    }

    private void loadSampleSolutionAction() {
        Language lang = (Language) cbVerifyLanguage.getSelectedItem();
        if (lang == null) {
            lang = Language.JAVA;
        }
        ProblemTemplates.ProblemTemplate tpl = resolveTemplateForCurrentProblem();
        loadSolutionFromTemplateOrStarter(tpl, lang);
    }

    private void loadSolutionFromTemplateOrStarter(ProblemTemplates.ProblemTemplate tpl, Language lang) {
        String code = (tpl != null && tpl.sampleSolutions().containsKey(lang))
                ? tpl.sampleSolutions().get(lang)
                : getStarterCode(lang);
        setVerifyEditorText(code);
        if (currentSelectedProblem != null) {
            verifyDraftCache.put(draftKey(currentSelectedProblem, lang), code);
        }
    }

    private ProblemTemplates.ProblemTemplate resolveTemplateForCurrentProblem() {
        if (currentSelectedProblem == null) {
            return null;
        }
        if (currentSelectedProblem.getId() != null) {
            ProblemTemplates.ProblemTemplate cached = problemTemplateCache.get(currentSelectedProblem.getId());
            if (cached != null) {
                return cached;
            }
        }
        return ProblemTemplates.findByCode(currentSelectedProblem.getCode());
    }

    private void setVerifyEditorText(String text) {
        updatingVerifyEditorProgrammatically = true;
        try {
            String safe = (text != null) ? text : "";
            if (!safe.equals(verifyCodeEditor.getText())) {
                verifyCodeEditor.setText(safe);
                verifyCodeEditor.setCaretPosition(0);
            }
        } finally {
            updatingVerifyEditorProgrammatically = false;
        }
    }

    private void runAuthorVerificationAction() {
        if (currentSelectedProblem == null || currentSelectedProblem.getId() == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài ở bảng bên trái trước.", "Thông Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (currentTestCases.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Đề bài này chưa có test case nào để kiểm chứng.", "Chưa Có Test Cases", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String sourceCode = verifyCodeEditor.getText();
        if (sourceCode == null || sourceCode.isBlank()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập mã nguồn trước khi chạy kiểm chứng.", "Thiếu Mã Nguồn", JOptionPane.WARNING_MESSAGE);
            return;
        }

        Language lang = (Language) cbVerifyLanguage.getSelectedItem();
        if (lang == null) {
            lang = Language.JAVA;
        }

        saveCurrentVerifyDraft();
        ProblemDTO problemSnap = currentSelectedProblem;
        List<TestCaseDTO> testsSnap = new ArrayList<>(currentTestCases);
        int totalTests = testsSnap.size();
        int runSeq = verifyRunSeq.incrementAndGet();

        verifyInFlight = true;
        verifyTestCasesSnapshot = testsSnap;
        verifyResultRows.clear();
        lastVerifyCompilerOutput = "";
        verifyResultsModel.setRowCount(0);
        txtVerifyExpected.setText("");
        txtVerifyActual.setText("");

        pbVerify.setMinimum(0);
        pbVerify.setMaximum(Math.max(1, totalTests));
        pbVerify.setValue(0);
        pbVerify.setIndeterminate(true);
        pbVerify.setString("Đang biên dịch & chạy kiểm chứng...");
        styleOverallVerdictPill(Verdict.RUNNING, "ĐANG CHẠY...");
        updateActionButtonsEnabledState();

        final Language selectedLang = lang;
        CompletableFuture.runAsync(() -> {
            SubmissionDTO finalSubmission = null;
            Throwable failure = null;
            try {
                finalSubmission = controller.verifyProblemWithSolution(
                        problemSnap,
                        testsSnap,
                        selectedLang,
                        sourceCode,
                        progress -> SwingUtilities.invokeLater(() -> {
                            if (runSeq == verifyRunSeq.get()) {
                                handleVerifyProgress(progress);
                            }
                        })
                );
            } catch (Throwable ex) {
                failure = ex;
            }

            final SubmissionDTO completed = finalSubmission;
            final Throwable err = failure;
            SwingUtilities.invokeLater(() -> {
                if (runSeq != verifyRunSeq.get()) {
                    return;
                }
                verifyInFlight = false;
                pbVerify.setIndeterminate(false);
                updateActionButtonsEnabledState();

                if (err != null) {
                    pbVerify.setString("Lỗi chạy kiểm chứng");
                    styleOverallVerdictPill(Verdict.RE, "ERROR");
                    txtVerifyActual.setText("Lỗi nội bộ: " + err.getMessage());
                    return;
                }

                finishVerifyRun(completed, totalTests);
            });
        });
    }

    private void handleVerifyProgress(JudgeResultDTO progress) {
        if (progress == null) {
            return;
        }
        pbVerify.setIndeterminate(false);
        Verdict v = (progress.getVerdict() != null) ? progress.getVerdict() : Verdict.RUNNING;
        int total = Math.max(1, progress.getTotalTests());
        int idx = progress.getCurrentTestIndex();

        if (v == Verdict.CE || idx <= 0) {
            lastVerifyCompilerOutput = safeString(progress.getErrorMessage());
            verifyResultRows.add(new VerifyRowData(0, false, progress, ""));
            verifyResultsModel.addRow(new Object[]{
                    "Compile",
                    "-",
                    v.name(),
                    0,
                    0
            });
            pbVerify.setValue(0);
            pbVerify.setString("Lỗi biên dịch (CE)");
            return;
        }

        TestCaseDTO tc = (idx >= 1 && idx <= verifyTestCasesSnapshot.size())
                ? verifyTestCasesSnapshot.get(idx - 1)
                : null;
        int testOrder = (tc != null) ? tc.getTestOrder() : idx;
        boolean isSample = tc != null && tc.isSample();
        String fullExpected = (tc != null) ? safeString(tc.getExpectedOutput()) : safeString(progress.getExpectedSnippet());

        verifyResultRows.add(new VerifyRowData(testOrder, isSample, progress, fullExpected));
        verifyResultsModel.addRow(new Object[]{
                "#" + testOrder,
                isSample ? "MẪU" : "ẨN",
                v.name(),
                progress.getExecutionTimeMs(),
                progress.getMemoryUsedKb()
        });

        pbVerify.setMaximum(total);
        pbVerify.setValue(Math.min(idx, total));
        pbVerify.setString(String.format("Test %d/%d: %s", idx, total, v.name()));
    }

    private void finishVerifyRun(SubmissionDTO completed, int totalTests) {
        if (completed == null) {
            pbVerify.setString("Hoàn tất");
            return;
        }
        Verdict finalVerdict = (completed.getVerdict() != null) ? completed.getVerdict() : Verdict.RE;
        String compilerOut = safeString(completed.getCompilerOutput());
        if (!compilerOut.isBlank()) {
            lastVerifyCompilerOutput = compilerOut;
        }

        if (finalVerdict == Verdict.AC) {
            pbVerify.setValue(totalTests);
            pbVerify.setString(String.format("ĐẠT TẤT CẢ (%d/%d tests) — Max %d ms",
                    totalTests, totalTests, completed.getExecutionTimeMs()));
            styleOverallVerdictPill(Verdict.AC, "AC (" + totalTests + "/" + totalTests + ")");
        } else if (finalVerdict == Verdict.CE) {
            pbVerify.setString("Lỗi biên dịch (CE)");
            styleOverallVerdictPill(Verdict.CE, "CE");
            if (verifyResultsTable.getRowCount() == 0) {
                verifyResultRows.add(new VerifyRowData(0, false, null, ""));
                verifyResultsModel.addRow(new Object[]{"Compile", "-", "CE", 0, 0});
            }
        } else {
            String summaryText = finalVerdict.name()
                    + (completed.getExecutionTimeMs() > 0 ? " (" + completed.getExecutionTimeMs() + " ms)" : "");
            pbVerify.setString("Kết quả: " + summaryText);
            styleOverallVerdictPill(finalVerdict, finalVerdict.name());
        }

        if (verifyResultsTable.getRowCount() > 0) {
            int rowToFocus = (finalVerdict == Verdict.AC) ? 0 : verifyResultsTable.getRowCount() - 1;
            verifyResultsTable.setRowSelectionInterval(rowToFocus, rowToFocus);
            onVerifyResultRowSelected();
        } else if (!lastVerifyCompilerOutput.isBlank()) {
            txtVerifyExpected.setText("");
            txtVerifyActual.setText(lastVerifyCompilerOutput);
        }
    }

    private void onVerifyResultRowSelected() {
        int row = verifyResultsTable.getSelectedRow();
        if (row < 0 || row >= verifyResultRows.size()) {
            return;
        }
        VerifyRowData data = verifyResultRows.get(row);
        JudgeResultDTO res = data.result();
        if (data.testOrder() == 0 || (res != null && res.getVerdict() == Verdict.CE)) {
            txtVerifyExpected.setText("Lỗi biên dịch — kiểm tra mã nguồn ở khung soạn thảo phía trên.");
            String msg = (res != null && res.getErrorMessage() != null && !res.getErrorMessage().isBlank())
                    ? res.getErrorMessage()
                    : lastVerifyCompilerOutput;
            txtVerifyActual.setText(msg);
            txtVerifyActual.setCaretPosition(0);
            return;
        }

        txtVerifyExpected.setText(data.fullExpected());
        txtVerifyExpected.setCaretPosition(0);

        if (res == null) {
            txtVerifyActual.setText("");
            return;
        }
        StringBuilder actualInfo = new StringBuilder();
        String actualOut = safeString(res.getActualOutputSnippet());
        actualInfo.append(actualOut.isEmpty() ? "(Không có stdout)" : actualOut);
        String stderr = safeString(res.getErrorMessage());
        if (!stderr.isBlank()) {
            actualInfo.append("\n\n--- STDERR / CHI TIẾT ---\n").append(stderr);
        }
        txtVerifyActual.setText(actualInfo.toString());
        txtVerifyActual.setCaretPosition(0);
    }

    private void stopAuthorVerificationAction() {
        btnStopVerify.setEnabled(false);
        pbVerify.setString("Đang dừng tiến trình kiểm chứng...");
        CompletableFuture.runAsync(controller::abortAuthorVerification);
    }

    private void resetVerifyResultsPanel() {
        verifyResultRows.clear();
        lastVerifyCompilerOutput = "";
        verifyResultsModel.setRowCount(0);
        txtVerifyExpected.setText("");
        txtVerifyActual.setText("");
        pbVerify.setIndeterminate(false);
        pbVerify.setValue(0);
        pbVerify.setString("Sẵn sàng kiểm chứng");
        stylePill(lblOverallVerdict, new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225));
        lblOverallVerdict.setText("Chưa chạy");
    }

    // =========================================================================
    // Helpers & Formatting
    // =========================================================================

    private void updateHeaderSchedulePill(ProblemDTO problem, long nowMs) {
        String badge = formatScheduleBadge(problem, nowMs);
        lblPillSchedule.setText(badge);
        if (badge.startsWith("Đang mở")) {
            stylePill(lblPillSchedule, new Color(236, 253, 245), new Color(5, 150, 105), new Color(167, 243, 208));
        } else if (badge.startsWith("Sắp mở")) {
            stylePill(lblPillSchedule, new Color(254, 243, 199), new Color(180, 83, 9), new Color(253, 230, 138));
        } else if (badge.startsWith("Đã đóng")) {
            stylePill(lblPillSchedule, new Color(254, 242, 242), new Color(220, 38, 38), new Color(254, 202, 202));
        } else {
            stylePill(lblPillSchedule, new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225));
        }
    }

    private void updateActionButtonsEnabledState() {
        boolean hasProblem = currentSelectedProblem != null && currentSelectedProblem.getId() != null;
        boolean hasSelectedTest = hasProblem && testCasesTable.getSelectedRow() >= 0
                && testCasesTable.getSelectedRow() < currentTestCases.size();

        btnEditProblem.setEnabled(hasProblem);
        btnDeleteProblem.setEnabled(hasProblem);
        btnOpenNow.setEnabled(hasProblem);
        btnCloseNow.setEnabled(hasProblem);

        btnAddTestCase.setEnabled(hasProblem);
        btnBulkAddTestCases.setEnabled(hasProblem);
        btnEditTestCase.setEnabled(hasSelectedTest);
        btnDeleteTestCase.setEnabled(hasSelectedTest);

        btnRunVerify.setEnabled(hasProblem && !verifyInFlight);
        btnStopVerify.setEnabled(verifyInFlight);
        cbVerifyLanguage.setEnabled(!verifyInFlight);
        btnLoadSampleSolution.setEnabled(!verifyInFlight);
    }

    private void setProblemCrudButtonsEnabled(boolean enabled) {
        btnNewProblem.setEnabled(enabled);
        btnQuickDemo.setEnabled(enabled);
        if (enabled) {
            updateActionButtonsEnabledState();
        } else {
            btnEditProblem.setEnabled(false);
            btnDeleteProblem.setEnabled(false);
            btnOpenNow.setEnabled(false);
            btnCloseNow.setEnabled(false);
        }
    }

    private void notifyProblemsScheduleMutated() {
        Runnable callback = this.onProblemsScheduleMutated;
        if (callback != null) {
            callback.run();
        }
    }

    private Integer getCurrentSelectedProblemId() {
        return (currentSelectedProblem != null) ? currentSelectedProblem.getId() : null;
    }

    private int computeNextTestOrder() {
        int maxOrder = 0;
        for (TestCaseDTO tc : currentTestCases) {
            if (tc.getTestOrder() > maxOrder) {
                maxOrder = tc.getTestOrder();
            }
        }
        return maxOrder + 1;
    }

    private void adjustSamplePreviewRowHeights() {
        for (int row = 0; row < samplePreviewTable.getRowCount(); row++) {
            int maxLines = 1;
            for (int col = 1; col <= 2; col++) {
                Object val = samplePreviewModel.getValueAt(row, col);
                if (val != null) {
                    int lines = val.toString().split("\r?\n", -1).length;
                    maxLines = Math.max(maxLines, Math.min(lines, 6));
                }
            }
            samplePreviewTable.setRowHeight(row, Math.max(28, maxLines * 18 + 10));
        }
    }

    private static String formatScheduleBadge(ProblemDTO problem, long nowMs) {
        if (problem.getAvailableFrom() == null && problem.getAvailableUntil() == null) {
            return "Luôn mở";
        }
        String status = problem.getScheduleStatus(nowMs);
        if ("UPCOMING".equals(status) && problem.getAvailableFrom() != null) {
            return "Sắp mở (còn " + formatCountdown(problem.getAvailableFrom() - nowMs) + ")";
        }
        if ("CLOSED".equals(status)) {
            return "Đã đóng";
        }
        if (problem.getAvailableUntil() != null) {
            return "Đang mở (còn " + formatCountdown(problem.getAvailableUntil() - nowMs) + ")";
        }
        if (problem.getAvailableFrom() != null) {
            return "Đang mở (từ " + formatDateTime(problem.getAvailableFrom(), SHORT_TIME_FORMAT) + ")";
        }
        return "Luôn mở";
    }

    private static String formatCountdown(long remainingMs) {
        long totalSeconds = Math.max(0L, (remainingMs + 999L) / 1000L);
        if (totalSeconds < 3600L) {
            return String.format("%02d:%02d", totalSeconds / 60L, totalSeconds % 60L);
        }
        if (totalSeconds < 86400L) {
            return String.format("%02d:%02d:%02d", totalSeconds / 3600L, (totalSeconds % 3600L) / 60L, totalSeconds % 60L);
        }
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        return String.format("%dd %02dh", days, hours);
    }

    private static String formatDateTime(long epochMs, DateTimeFormatter formatter) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault()).format(formatter);
    }

    private static String formatSingleLineSnippet(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String singleLine = text.replace("\r\n", "\n").replace("\n", " ↵ ").trim();
        return singleLine.length() <= 70 ? singleLine : singleLine.substring(0, 67) + "...";
    }

    private static String safeString(String s) {
        return s != null ? s : "";
    }

    private static String draftKey(ProblemDTO problem, Language lang) {
        String idPart = (problem.getId() != null) ? "id:" + problem.getId() : "code:" + safeString(problem.getCode());
        return idPart + "::" + lang.name();
    }

    private static String getStarterCode(Language lang) {
        return switch (lang) {
            case JAVA -> """
                    import java.io.BufferedReader;
                    import java.io.InputStreamReader;

                    public class Main {
                        public static void main(String[] args) throws Exception {
                            BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                            // Write solution here
                        }
                    }
                    """;
            case CPP -> """
                    #include <iostream>
                    using namespace std;

                    int main() {
                        ios::sync_with_stdio(false);
                        cin.tie(nullptr);
                        // Write solution here
                        return 0;
                    }
                    """;
            case PYTHON -> """
                    import sys

                    def main():
                        data = sys.stdin.read()
                        # Write solution here

                    if __name__ == "__main__":
                        main()
                    """;
        };
    }

    private static void configureReadOnlyMonoArea(JTextArea area) {
        area.setEditable(false);
        area.setLineWrap(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setBackground(SURFACE_MUTED);
        area.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
    }

    private static void styleActionButton(JButton button, Color bg, Color fg) {
        button.setBackground(bg);
        button.setForeground(fg);
        button.setFont(new Font("Segoe UI", Font.BOLD, 12));
        button.setMargin(new Insets(5, 10, 5, 10));
    }

    private static void stylePill(JLabel label, Color bg, Color fg, Color borderColor) {
        label.setOpaque(true);
        label.setBackground(bg);
        label.setForeground(fg);
        label.setFont(new Font("Segoe UI", Font.BOLD, 11));
        label.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor, 1),
                BorderFactory.createEmptyBorder(4, 9, 4, 9)
        ));
    }

    private void styleOverallVerdictPill(Verdict verdict, String text) {
        Color[] colors = verdictColors(verdict);
        stylePill(lblOverallVerdict, colors[0], colors[1], colors[2]);
        lblOverallVerdict.setText(text);
    }

    private static Color[] verdictColors(Verdict verdict) {
        if (verdict == null) {
            return new Color[]{new Color(241, 245, 249), new Color(51, 65, 85), new Color(203, 213, 225)};
        }
        return switch (verdict) {
            case AC -> new Color[]{new Color(222, 247, 236), new Color(3, 84, 63), new Color(167, 243, 208)};
            case WA -> new Color[]{new Color(253, 232, 232), new Color(155, 28, 28), new Color(254, 202, 202)};
            case TLE -> new Color[]{new Color(254, 240, 138), new Color(113, 63, 18), new Color(253, 224, 71)};
            case RE -> new Color[]{new Color(237, 235, 254), new Color(85, 33, 181), new Color(221, 214, 254)};
            case CE -> new Color[]{new Color(243, 244, 246), new Color(31, 41, 55), new Color(209, 213, 219)};
            case PENDING, RUNNING -> new Color[]{new Color(254, 249, 195), new Color(133, 77, 14), new Color(253, 224, 71)};
        };
    }

    private static void setupPastelVerdictRenderer(JTable table, int colIndex) {
        table.getColumnModel().getColumn(colIndex).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                if (value != null && !isSelected) {
                    Verdict v = null;
                    try {
                        v = Verdict.valueOf(value.toString().trim());
                    } catch (IllegalArgumentException ignored) {
                        // Fall back to default neutral palette
                    }
                    Color[] colors = verdictColors(v);
                    c.setBackground(colors[0]);
                    c.setForeground(colors[1]);
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                } else if (!isSelected) {
                    c.setBackground(tbl.getBackground());
                    c.setForeground(tbl.getForeground());
                }
                return c;
            }
        });
    }

    private static class ScheduleBadgeCellRenderer extends DefaultTableCellRenderer {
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
    }

    private static class MultiLineCellRenderer extends JTextArea implements TableCellRenderer {
        MultiLineCellRenderer() {
            setLineWrap(true);
            setWrapStyleWord(true);
            setOpaque(true);
            setFont(new Font("Consolas", Font.PLAIN, 12));
            setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value,
                                                       boolean isSelected, boolean hasFocus,
                                                       int row, int column) {
            setText(value != null ? value.toString() : "");
            if (isSelected) {
                setBackground(table.getSelectionBackground());
                setForeground(table.getSelectionForeground());
            } else {
                setBackground(table.getBackground());
                setForeground(table.getForeground());
            }
            return this;
        }
    }
}
