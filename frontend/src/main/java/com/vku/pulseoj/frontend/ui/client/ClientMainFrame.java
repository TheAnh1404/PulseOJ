package com.vku.pulseoj.frontend.ui.client;

import com.vku.pulseoj.backend.client.ClientBackendController;
import com.vku.pulseoj.backend.client.ClientUiListener;
import com.vku.pulseoj.common.dto.ContestStateDTO;
import com.vku.pulseoj.common.dto.ContestantDTO;
import com.vku.pulseoj.common.dto.JudgeResultDTO;
import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.ScoreboardRowDTO;
import com.vku.pulseoj.common.dto.SubmissionDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import com.vku.pulseoj.common.enums.Language;
import com.vku.pulseoj.common.enums.Verdict;
import net.miginfocom.swing.MigLayout;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rtextarea.RTextScrollPane;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * [TV3] Contestant Workspace Main Window.
 * Synchronized with Master modern FlatLightLaf design, Top Header Banner,
 * Non-blocking Announcement Banner, Pastel ICPC Verdict Badges, and Draft Preservation.
 */
public class ClientMainFrame extends JFrame implements ClientUiListener {

    private static final int JUDGING_WATCHDOG_TIMEOUT_MS = 30_000;
    private static final int CONTEST_TIMER_INTERVAL_MS = 1_000;
    private static final long FIVE_MINUTES_MS = 5L * 60_000L;
    private static final long ONE_MINUTE_MS = 60_000L;
    private static final DateTimeFormatter CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter SCHEDULE_FMT = DateTimeFormatter.ofPattern("HH:mm dd/MM");

    private final ClientBackendController controller;
    private final List<ProblemDTO> problemsList = new ArrayList<>();
    private final Map<Integer, SubmissionDTO> submissionHistoryCache = new ConcurrentHashMap<>();
    private final Set<Integer> completedSubmissionIds = ConcurrentHashMap.newKeySet();
    private final Map<String, String> codeDraftCache = new ConcurrentHashMap<>();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    private ProblemDTO currentProblem;
    private String activeProblemKey;
    private String lastSelectedProblemKey;
    private Language activeLanguage = Language.JAVA;
    private boolean suppressSelectionEvents = false;

    private ContestStateDTO currentContestState;
    private long serverClockOffsetMs = 0L;
    private String lastObservedContestStatus;
    private boolean autoReloadTriggeredForStart = false;

    private Integer activeSubmissionId;
    private Integer lastProgressSubmissionId;
    private boolean submissionInFlight = false;
    private final Timer judgingWatchdogTimer;
    private final Timer contestTimer;

    // Header Chips & Reconnect
    private final JLabel lblContestTimerChip = new JLabel();
    private final JLabel lblContestantChip = new JLabel();
    private final JLabel lblConnectionChip = new JLabel();
    private final JButton btnReconnect = new JButton("Kết nối lại");

    // Non-blocking Teacher Announcement Banner
    private final JPanel announcementBanner = new JPanel(new MigLayout("insets 8 18 8 18, fillx", "[][grow][]", "[]"));
    private final JLabel lblAnnouncementText = new JLabel();
    private final JButton btnDismissAnnouncement = new JButton("× Đóng");

    // Column 1: Problem Browser
    private final JComboBox<String> cbProblems = new JComboBox<>();
    private final JLabel lblProblemTitle = new JLabel("Chọn một đề bài");
    private final JLabel lblProblemLimits = new JLabel("Giới hạn Thời gian: --- | Bộ nhớ: ---");
    private final JTextArea txtDescription = new JTextArea();
    private final DefaultTableModel sampleTestsModel;
    private final JTable sampleTestsTable;

    // Column 2: Code Editor
    private final JComboBox<Language> cbLanguage = new JComboBox<>(Language.values());
    private final RSyntaxTextArea codeEditor = new RSyntaxTextArea();
    private final JButton btnSubmit = new JButton("► Nộp Bài Chấm (Submit Solution)");
    private final JButton btnResetCode = new JButton("► Khôi Phục Code Mẫu");

    // Column 3: Live Verdicts & Submission History
    private final JLabel lblLiveVerdict = new JLabel("Sẵn sàng nộp bài.");
    private final JProgressBar pbJudging = new JProgressBar(0, 100);
    private final DefaultTableModel testProgressModel;
    private final JTable testProgressTable;
    private final DefaultTableModel historyModel;
    private final JTable historyTable;

    // Scoreboard Panel
    private final ScoreboardPanel scoreboardPanel;

    public ClientMainFrame(ClientBackendController controller) {
        super("PulseOJ — Không Gian Làm Bài Thí Sinh (" +
                (controller.getCurrentContestant() != null ? controller.getCurrentContestant().getFullName() : "Contestant") + ")");
        this.controller = controller;

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownGracefully();
            }
        });
        setSize(1280, 820);
        setMinimumSize(new Dimension(1020, 660));
        setLocationRelativeTo(null);

        this.judgingWatchdogTimer = new Timer(JUDGING_WATCHDOG_TIMEOUT_MS, e -> onJudgingWatchdogExpired());
        this.judgingWatchdogTimer.setRepeats(false);
        this.contestTimer = new Timer(CONTEST_TIMER_INTERVAL_MS, e -> onContestTimerTick());
        this.contestTimer.setRepeats(true);

        // 0. Top Header Banner + Non-blocking Announcement Banner
        JPanel northContainer = new JPanel(new BorderLayout());

        JPanel headerBanner = new JPanel(new MigLayout("insets 12 18 12 18, fillx", "[grow][]", "[]"));
        headerBanner.setBackground(Color.WHITE);
        headerBanner.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(226, 232, 240)));

        JPanel titleBlock = new JPanel(new MigLayout("insets 0, gap 2", "[grow]", "[][]"));
        titleBlock.setBackground(Color.WHITE);
        JLabel lblAppTitle = new JLabel("♦ PULSE OJ — CONTESTANT WORKSPACE");
        lblAppTitle.setFont(new Font("Segoe UI", Font.BOLD, 18));
        lblAppTitle.setForeground(new Color(15, 23, 42));
        lblAppTitle.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 14));

        JLabel lblAppSubtitle = new JLabel("Không Gian Thi Lập Trình Thời Gian Thực • Phản Hồi RMI Callback Từng Test Case • Bảng Xếp Hạng ACM-ICPC");
        lblAppSubtitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lblAppSubtitle.setForeground(new Color(100, 116, 139));
        lblAppSubtitle.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 14));

        titleBlock.add(lblAppTitle, "wrap");
        titleBlock.add(lblAppSubtitle);
        headerBanner.add(titleBlock, "align left");

        JPanel chipsPanel = new JPanel(new MigLayout("insets 0, gap 8", "[][][][]", "[]"));
        chipsPanel.setBackground(Color.WHITE);

        ContestantDTO c = controller.getCurrentContestant();
        String userDisplay = (c != null) ? ("■ " + c.getFullName() + " (@" + c.getUsername() + ")") : "■ Thí sinh";
        lblContestantChip.setText(userDisplay);
        lblContestantChip.setOpaque(true);
        lblContestantChip.setBackground(new Color(239, 246, 255));
        lblContestantChip.setForeground(new Color(29, 78, 216));
        lblContestantChip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(191, 219, 254), 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)
        ));
        lblContestantChip.setFont(new Font("Segoe UI", Font.BOLD, 12));

        btnReconnect.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnReconnect.setBackground(new Color(37, 99, 235));
        btnReconnect.setForeground(Color.WHITE);
        btnReconnect.setFocusable(false);
        btnReconnect.addActionListener(e -> reconnectToMasterAsync());

        refreshContestTimerChip(getServerNowMs());
        styleConnectionChip(controller.isConnected() && controller.isCallbackRegistered());

        chipsPanel.add(lblContestTimerChip);
        chipsPanel.add(lblContestantChip);
        chipsPanel.add(lblConnectionChip);
        chipsPanel.add(btnReconnect, "hidemode 3");
        headerBanner.add(chipsPanel, "align right");

        // Announcement banner (hidden until teacher broadcasts)
        announcementBanner.setBackground(new Color(254, 243, 199));
        announcementBanner.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(245, 158, 11)));
        JLabel lblAnnouncementBadge = new JLabel("[THÔNG BÁO PHÒNG THI]");
        lblAnnouncementBadge.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblAnnouncementBadge.setForeground(new Color(146, 64, 14));
        lblAnnouncementText.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblAnnouncementText.setForeground(new Color(120, 53, 15));
        btnDismissAnnouncement.setFont(new Font("Segoe UI", Font.BOLD, 11));
        btnDismissAnnouncement.setBackground(new Color(253, 230, 138));
        btnDismissAnnouncement.setForeground(new Color(120, 53, 15));
        btnDismissAnnouncement.setFocusable(false);
        btnDismissAnnouncement.addActionListener(e -> announcementBanner.setVisible(false));
        announcementBanner.add(lblAnnouncementBadge);
        announcementBanner.add(lblAnnouncementText, "growx");
        announcementBanner.add(btnDismissAnnouncement, "align right");
        announcementBanner.setVisible(false);

        northContainer.add(headerBanner, BorderLayout.NORTH);
        northContainer.add(announcementBanner, BorderLayout.SOUTH);

        // 1. Column 1: Problem Panel
        JPanel col1 = new JPanel(new BorderLayout(6, 6));
        col1.setBorder(BorderFactory.createTitledBorder("1. Đề Bài & Test Mẫu (Problem Statement)"));
        col1.setPreferredSize(new Dimension(370, 700));

        JPanel col1Header = new JPanel(new MigLayout("insets 6, gap 5, fillx", "[grow][]", "[]"));
        col1Header.add(cbProblems, "growx");
        JButton btnReloadProblems = new JButton("Tải lại");
        btnReloadProblems.setToolTipText("Tải lại danh sách đề bài từ Master");
        btnReloadProblems.addActionListener(e -> loadProblemsAsync());
        col1Header.add(btnReloadProblems, "wrap");

        lblProblemTitle.setFont(new Font("Segoe UI", Font.BOLD, 14));
        lblProblemTitle.setForeground(new Color(15, 23, 42));
        col1Header.add(lblProblemTitle, "span 2, growx, wmin 0, wrap");

        lblProblemLimits.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lblProblemLimits.setForeground(new Color(100, 116, 139));
        col1Header.add(lblProblemLimits, "span 2, growx, wmin 0, wrap");
        col1.add(col1Header, BorderLayout.NORTH);

        txtDescription.setEditable(false);
        txtDescription.setLineWrap(true);
        txtDescription.setWrapStyleWord(true);
        txtDescription.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        txtDescription.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JScrollPane descScroll = new JScrollPane(txtDescription);

        String[] sampleCols = {"#", "Đầu Vào (Input)", "Đầu Ra Mẫu (Expected)"};
        sampleTestsModel = new DefaultTableModel(sampleCols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        sampleTestsTable = new JTable(sampleTestsModel);
        sampleTestsTable.setRowHeight(32);
        sampleTestsTable.getColumnModel().getColumn(0).setMaxWidth(45);
        MultiLineCellRenderer sampleRenderer = new MultiLineCellRenderer();
        sampleTestsTable.getColumnModel().getColumn(1).setCellRenderer(sampleRenderer);
        sampleTestsTable.getColumnModel().getColumn(2).setCellRenderer(sampleRenderer);
        JScrollPane sampleScroll = new JScrollPane(sampleTestsTable);
        sampleScroll.setBorder(BorderFactory.createTitledBorder("Bộ Test Mẫu (Sample Test Cases)"));
        sampleScroll.setPreferredSize(new Dimension(360, 175));

        JSplitPane col1Split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, descScroll, sampleScroll);
        col1Split.setResizeWeight(0.68);
        col1.add(col1Split, BorderLayout.CENTER);

        // 2. Column 2: Code Editor (RSyntaxTextArea)
        JPanel col2 = new JPanel(new BorderLayout(6, 6));
        col2.setBorder(BorderFactory.createTitledBorder("2. Trình Soạn Thảo Mã Nguồn (Source Code Editor)"));
        col2.setPreferredSize(new Dimension(490, 700));

        JPanel editorToolbar = new JPanel(new MigLayout("insets 5, gap 8, fillx", "[][grow][]", "[]"));
        editorToolbar.add(new JLabel("Ngôn ngữ:"));
        editorToolbar.add(cbLanguage);
        btnResetCode.setBackground(new Color(241, 245, 249));
        btnResetCode.setForeground(new Color(51, 65, 85));
        editorToolbar.add(btnResetCode, "align right");
        col2.add(editorToolbar, BorderLayout.NORTH);

        codeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
        codeEditor.setCodeFoldingEnabled(true);
        codeEditor.setAntiAliasingEnabled(true);
        codeEditor.setFont(new Font("Consolas", Font.PLAIN, 14));
        codeEditor.setText(getTemplateCode(Language.JAVA));
        col2.add(new RTextScrollPane(codeEditor), BorderLayout.CENTER);

        JPanel submitBar = new JPanel(new MigLayout("insets 8, gap 10, fillx", "[grow]", "[]"));
        btnSubmit.setFont(new Font("Segoe UI", Font.BOLD, 14));
        btnSubmit.setBackground(new Color(22, 163, 74)); // Emerald-600
        btnSubmit.setForeground(Color.WHITE);
        btnSubmit.setPreferredSize(new Dimension(180, 38));
        submitBar.add(btnSubmit, "growx");
        col2.add(submitBar, BorderLayout.SOUTH);

        // 3. Column 3: Live Judging & History
        JPanel col3 = new JPanel(new BorderLayout(6, 6));
        col3.setBorder(BorderFactory.createTitledBorder("3. Tiến Trình Chấm Trực Tiếp & Lịch Sử Nộp Bài"));
        col3.setPreferredSize(new Dimension(390, 700));

        JPanel liveStatusPanel = new JPanel(new MigLayout("insets 8, gap 6, fillx", "[grow]", "[]"));
        lblLiveVerdict.setFont(new Font("Segoe UI", Font.BOLD, 13));
        lblLiveVerdict.setForeground(new Color(30, 41, 59));
        liveStatusPanel.add(lblLiveVerdict, "wrap");
        pbJudging.setStringPainted(true);
        pbJudging.setString("Chưa có bài chấm (Idle)");
        pbJudging.setPreferredSize(new Dimension(300, 24));
        liveStatusPanel.add(pbJudging, "growx");
        col3.add(liveStatusPanel, BorderLayout.NORTH);

        String[] progCols = {"Test #", "Phán Quyết", "Thời Gian (ms)"};
        testProgressModel = new DefaultTableModel(progCols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        testProgressTable = new JTable(testProgressModel);
        testProgressTable.setRowHeight(26);
        setupPastelVerdictRenderer(testProgressTable, 1);
        JScrollPane progScroll = new JScrollPane(testProgressTable);
        progScroll.setBorder(BorderFactory.createTitledBorder("Kết Quả Từng Test (RMI Callback Tức Thời)"));

        String[] histCols = {"Mã ID", "Đề Bài", "Kết Quả", "Thời Gian (ms)"};
        historyModel = new DefaultTableModel(histCols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        historyTable = new JTable(historyModel);
        historyTable.setRowHeight(28);
        setupPastelVerdictRenderer(historyTable, 2);

        // Double-click history row to view submitted code & compiler diagnostics
        historyTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int row = historyTable.getSelectedRow();
                    if (row >= 0) {
                        Object idVal = historyModel.getValueAt(row, 0);
                        if (idVal instanceof Number num) {
                            showSubmissionDetailsDialog(num.intValue());
                        }
                    }
                }
            }
        });

        JScrollPane histScroll = new JScrollPane(historyTable);
        histScroll.setBorder(BorderFactory.createTitledBorder("Lịch Sử Nộp Bài Của Tôi (Nhấp đúp xem Code/Lỗi)"));

        JSplitPane col3Split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, progScroll, histScroll);
        col3Split.setResizeWeight(0.48);
        col3.add(col3Split, BorderLayout.CENTER);

        // Assemble 3 Columns with SplitPanes
        JSplitPane rightTwoCols = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, col2, col3);
        rightTwoCols.setResizeWeight(0.55);

        JSplitPane mainThreeCols = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, col1, rightTwoCols);
        mainThreeCols.setResizeWeight(0.30);

        // Main Tabbed Interface (Coding Workspace + Scoreboard)
        scoreboardPanel = new ScoreboardPanel(controller);

        JTabbedPane mainTabs = new JTabbedPane();
        mainTabs.setFont(new Font("Segoe UI", Font.BOLD, 13));
        mainTabs.addTab("Không Gian Làm Bài (3 Cột)", mainThreeCols);
        mainTabs.addTab("Bảng Xếp Hạng Trực Tiếp (ACM-ICPC)", scoreboardPanel);

        setLayout(new BorderLayout());
        add(northContainer, BorderLayout.NORTH);
        add(mainTabs, BorderLayout.CENTER);

        // Event Listeners
        cbProblems.addActionListener(e -> {
            if (!suppressSelectionEvents) {
                onProblemSelectionChanged();
            }
        });
        cbLanguage.addActionListener(e -> {
            if (!suppressSelectionEvents) {
                onLanguageChanged();
            }
        });
        btnResetCode.addActionListener(e -> resetTemplateCode(true));
        btnSubmit.addActionListener(e -> submitCurrentCode());

        // Register UI listener AFTER all UI components (including scoreboardPanel) are initialized
        this.controller.setUiListener(this);
        updateSubmitButtonState();
        this.contestTimer.start();

        // Initial Data Fetch
        fetchContestStateAsync();
        loadProblemsAsync();
        refreshHistoryAsync();
    }

    private void shutdownGracefully() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        judgingWatchdogTimer.stop();
        contestTimer.stop();
        controller.disconnectAsync()
                .orTimeout(1500, TimeUnit.MILLISECONDS)
                .whenComplete((v, ex) -> SwingUtilities.invokeLater(() -> {
                    dispose();
                    System.exit(0);
                }));
    }

    private void reconnectToMasterAsync() {
        btnReconnect.setEnabled(false);
        lblLiveVerdict.setText("► Đang thử kết nối lại tới Master RMI Server...");
        lblLiveVerdict.setForeground(new Color(37, 99, 235));

        controller.reconnectAsync().whenComplete((ok, ex) -> SwingUtilities.invokeLater(() -> {
            btnReconnect.setEnabled(true);
            if (Boolean.TRUE.equals(ok)) {
                lblLiveVerdict.setText("[OK] Đã khôi phục kết nối RMI Callback tới Master.");
                lblLiveVerdict.setForeground(new Color(5, 150, 105));
                fetchContestStateAsync();
                loadProblemsAsync();
                refreshHistoryAsync();
                scoreboardPanel.refreshScoreboardAsync();
            } else {
                lblLiveVerdict.setText("× Không thể kết nối lại Master.");
                lblLiveVerdict.setForeground(new Color(220, 38, 38));
            }
        }));
    }

    private void styleConnectionChip(boolean connected) {
        lblConnectionChip.setOpaque(true);
        lblConnectionChip.setFont(new Font("Segoe UI", Font.BOLD, 12));
        if (connected) {
            lblConnectionChip.setText("● RMI Callback: ĐÃ KẾT NỐI");
            lblConnectionChip.setBackground(new Color(236, 253, 245));
            lblConnectionChip.setForeground(new Color(5, 150, 105));
            lblConnectionChip.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(167, 243, 208), 1),
                    BorderFactory.createEmptyBorder(6, 12, 6, 12)
            ));
            btnReconnect.setVisible(false);
        } else {
            lblConnectionChip.setText("× RMI Callback: MẤT KẾT NỐI");
            lblConnectionChip.setBackground(new Color(254, 242, 242));
            lblConnectionChip.setForeground(new Color(220, 38, 38));
            lblConnectionChip.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(254, 202, 202), 1),
                    BorderFactory.createEmptyBorder(6, 12, 6, 12)
            ));
            btnReconnect.setVisible(true);
        }
    }

    private void fetchContestStateAsync() {
        controller.fetchContestStateAsync().thenAccept(state -> {
            if (state == null) {
                return;
            }
            SwingUtilities.invokeLater(() -> applyContestState(state, false));
        }).exceptionally(ex -> null);
    }

    private void loadProblemsAsync() {
        controller.fetchProblemsAsync().thenAccept(list -> SwingUtilities.invokeLater(() -> {
            if ((list == null || list.isEmpty()) && !problemsList.isEmpty() && !controller.isConnected()) {
                return;
            }
            applyProblemsList(list, false);
        })).exceptionally(ex -> {
            SwingUtilities.invokeLater(() -> {
                lblLiveVerdict.setText("× Không thể tải danh sách đề bài: " + ex.getMessage());
                lblLiveVerdict.setForeground(new Color(220, 38, 38));
            });
            return null;
        });
    }

    private void applyProblemsList(List<ProblemDTO> list, boolean notifyIfChanged) {
        List<ProblemDTO> incoming = (list != null) ? list : List.of();
        String oldSignature = buildProblemsSignature(problemsList);
        int oldCount = problemsList.size();

        saveCurrentDraft();
        String previousKey = activeProblemKey != null ? activeProblemKey : lastSelectedProblemKey;

        problemsList.clear();
        problemsList.addAll(incoming);

        List<String> codes = new ArrayList<>();
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        int restoreIndex = 0;
        for (int i = 0; i < problemsList.size(); i++) {
            ProblemDTO p = problemsList.get(i);
            model.addElement(p.getCode() + " — " + p.getTitle());
            if (p.getCode() != null && !p.getCode().isBlank()) {
                codes.add(p.getCode());
            }
            if (previousKey != null && previousKey.equals(problemKey(p))) {
                restoreIndex = i;
            }
        }

        scoreboardPanel.setContestProblemCodes(codes);

        suppressSelectionEvents = true;
        try {
            cbProblems.setModel(model);
            if (!problemsList.isEmpty()) {
                cbProblems.setSelectedIndex(restoreIndex);
            }
        } finally {
            suppressSelectionEvents = false;
        }

        if (problemsList.isEmpty()) {
            clearProblemDisplayForEmptyList();
        } else {
            displayProblemAtIndex(restoreIndex);
        }

        if (notifyIfChanged && !oldSignature.equals(buildProblemsSignature(problemsList))) {
            if (problemsList.isEmpty()) {
                showAnnouncementBanner("Danh sách đề bài đã được cập nhật (hiện chưa có đề bài nào mở).");
            } else if (problemsList.size() > oldCount) {
                showAnnouncementBanner("Master vừa mở đề bài mới (hiện có " + problemsList.size() + " đề bài).");
            } else {
                showAnnouncementBanner("Danh sách đề bài hoặc lịch mở đề vừa được Master cập nhật (" + problemsList.size() + " đề).");
            }
        }
    }

    private static String buildProblemsSignature(List<ProblemDTO> list) {
        if (list == null || list.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ProblemDTO p : list) {
            if (p == null) continue;
            sb.append(problemKey(p)).append('|')
                    .append(Objects.toString(p.getCode(), "")).append('|')
                    .append(Objects.toString(p.getTitle(), "")).append('|')
                    .append(p.getTimeLimitMs()).append('|')
                    .append(p.getMemoryLimitMb()).append('|')
                    .append(Objects.toString(p.getAvailableFrom(), "")).append('|')
                    .append(Objects.toString(p.getAvailableUntil(), "")).append('|')
                    .append(Objects.toString(p.getDescription(), "").hashCode()).append('|')
                    .append(p.getTestCases() != null ? p.getTestCases().size() : 0)
                    .append(';');
        }
        return sb.toString();
    }

    private void clearProblemDisplayForEmptyList() {
        currentProblem = null;
        activeProblemKey = null;
        lblProblemTitle.setText("Chưa có đề bài nào được mở");
        lblProblemTitle.setToolTipText(null);
        lblProblemLimits.setText("Giới hạn thời gian: ---  |  Giới hạn bộ nhớ: ---");
        lblProblemLimits.setToolTipText(null);
        txtDescription.setText("Kỳ thi chưa bắt đầu hoặc chưa có đề bài nào được mở. Đề bài sẽ tự động hiển thị ngay khi Master mở đề!");
        txtDescription.setCaretPosition(0);
        sampleTestsModel.setRowCount(0);
        updateSubmitButtonState();
    }

    private void onProblemSelectionChanged() {
        saveCurrentDraft();
        int idx = cbProblems.getSelectedIndex();
        displayProblemAtIndex(idx);
    }

    private void displayProblemAtIndex(int idx) {
        if (idx < 0 || idx >= problemsList.size()) {
            clearProblemDisplayForEmptyList();
            return;
        }

        currentProblem = problemsList.get(idx);
        activeProblemKey = problemKey(currentProblem);
        if (activeProblemKey != null) {
            lastSelectedProblemKey = activeProblemKey;
        }

        String titleText = "♦ [" + currentProblem.getCode() + "] " + currentProblem.getTitle();
        lblProblemTitle.setText(titleText);
        lblProblemTitle.setToolTipText(titleText);
        updateProblemLimitsLabel(getServerNowMs());
        txtDescription.setText(currentProblem.getDescription() != null ? currentProblem.getDescription() : "");
        txtDescription.setCaretPosition(0);

        sampleTestsModel.setRowCount(0);
        List<TestCaseDTO> testCases = currentProblem.getTestCases();
        if (testCases != null) {
            for (TestCaseDTO tc : testCases) {
                if (tc != null && tc.isSample()) {
                    sampleTestsModel.addRow(new Object[]{
                            tc.getTestOrder(),
                            tc.getInputData() != null ? tc.getInputData() : "",
                            tc.getExpectedOutput() != null ? tc.getExpectedOutput() : ""
                    });
                }
            }
        }
        adjustSampleRowHeights();

        Language lang = (Language) cbLanguage.getSelectedItem();
        if (lang == null) {
            lang = Language.JAVA;
        }
        activeLanguage = lang;
        loadDraftOrTemplate(activeProblemKey, lang);
        updateSubmitButtonState();
    }

    private void onLanguageChanged() {
        saveCurrentDraft();
        Language lang = (Language) cbLanguage.getSelectedItem();
        if (lang == null) return;

        applySyntaxStyle(lang);
        activeLanguage = lang;
        loadDraftOrTemplate(activeProblemKey, lang);
    }

    private void applySyntaxStyle(Language lang) {
        switch (lang) {
            case JAVA -> codeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
            case CPP -> codeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_CPLUSPLUS);
            case PYTHON -> codeEditor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_PYTHON);
        }
    }

    private void saveCurrentDraft() {
        if (activeProblemKey != null && activeLanguage != null) {
            codeDraftCache.put(draftCacheKey(activeProblemKey, activeLanguage), codeEditor.getText());
        }
    }

    private void loadDraftOrTemplate(String problemKey, Language lang) {
        String cached = (problemKey != null && lang != null)
                ? codeDraftCache.get(draftCacheKey(problemKey, lang))
                : null;
        if (cached != null) {
            if (!cached.equals(codeEditor.getText())) {
                codeEditor.setText(cached);
                codeEditor.setCaretPosition(0);
            }
        } else {
            codeEditor.setText(getTemplateCode(lang));
            codeEditor.setCaretPosition(0);
        }
    }

    private static String problemKey(ProblemDTO p) {
        if (p == null) return null;
        if (p.getId() != null) return "id:" + p.getId();
        return "code:" + Objects.toString(p.getCode(), "");
    }

    private static String draftCacheKey(String problemKey, Language lang) {
        return problemKey + "::" + lang.name();
    }

    private void resetTemplateCode(boolean confirmIfEdited) {
        Language lang = (Language) cbLanguage.getSelectedItem();
        if (lang == null) return;

        String template = getTemplateCode(lang);
        String current = codeEditor.getText();
        if (confirmIfEdited && current != null && !current.isBlank() && !current.equals(template)) {
            int choice = JOptionPane.showConfirmDialog(
                    this,
                    "Bạn có chắc muốn khôi phục code mẫu mặc định cho ngôn ngữ " + lang + "?\nMã nguồn đang soạn cho bài này sẽ bị ghi đè.",
                    "Xác Nhận Khôi Phục Code Mẫu",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE
            );
            if (choice != JOptionPane.YES_OPTION) {
                return;
            }
        }

        codeEditor.setText(template);
        codeEditor.setCaretPosition(0);
        if (activeProblemKey != null) {
            codeDraftCache.put(draftCacheKey(activeProblemKey, lang), template);
        }
    }

    private String getTemplateCode(Language lang) {
        return switch (lang) {
            case JAVA -> """
                    import java.util.Scanner;

                    public class Main {
                        public static void main(String[] args) {
                            Scanner sc = new Scanner(System.in);
                            if (sc.hasNextLong()) {
                                long a = sc.nextLong();
                                long b = sc.nextLong();
                                System.out.println(a + b);
                            }
                        }
                    }
                    """;
            case CPP -> """
                    #include <iostream>
                    using namespace std;

                    int main() {
                        ios_base::sync_with_stdio(false);
                        cin.tie(NULL);
                        long long a, b;
                        if (cin >> a >> b) {
                            cout << (a + b) << "\\n";
                        }
                        return 0;
                    }
                    """;
            case PYTHON -> """
                    import sys

                    def main():
                        lines = sys.stdin.read().split()
                        if len(lines) >= 2:
                            a = int(lines[0])
                            b = int(lines[1])
                            print(a + b)

                    if __name__ == '__main__':
                        main()
                    """;
        };
    }

    private void adjustSampleRowHeights() {
        for (int row = 0; row < sampleTestsTable.getRowCount(); row++) {
            int maxLines = 1;
            for (int col = 1; col <= 2; col++) {
                Object val = sampleTestsModel.getValueAt(row, col);
                if (val != null) {
                    String s = val.toString();
                    int lines = s.split("\r?\n", -1).length;
                    maxLines = Math.max(maxLines, Math.min(lines, 6));
                }
            }
            sampleTestsTable.setRowHeight(row, Math.max(28, maxLines * 18 + 10));
        }
    }

    private void submitCurrentCode() {
        if (currentProblem == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một đề bài trước khi nộp.", "Cảnh Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }

        long serverNow = getServerNowMs();
        if (currentContestState != null && !currentContestState.isSubmissionAllowedAt(serverNow)) {
            updateSubmitButtonState(serverNow);
            JOptionPane.showMessageDialog(this,
                    "Hiện tại không thể nộp bài (kỳ thi chưa bắt đầu, đã kết thúc hoặc đã khóa nộp bài).",
                    "Không Thể Nộp Bài",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!currentProblem.isAvailableAt(serverNow)) {
            updateSubmitButtonState(serverNow);
            JOptionPane.showMessageDialog(this,
                    "Đề bài [" + currentProblem.getCode() + "] hiện đang đóng hoặc chưa đến giờ mở.",
                    "Không Thể Nộp Bài",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        // Preserve leading indentation (critical for Python) while rejecting blank submissions
        String sourceCode = codeEditor.getText();
        if (sourceCode == null || sourceCode.isBlank()) {
            JOptionPane.showMessageDialog(this, "Không thể nộp mã nguồn trống.", "Cảnh Báo", JOptionPane.WARNING_MESSAGE);
            return;
        }

        saveCurrentDraft();
        Language lang = (Language) cbLanguage.getSelectedItem();
        if (lang == null) {
            lang = Language.JAVA;
        }

        submissionInFlight = true;
        activeSubmissionId = null;
        lastProgressSubmissionId = null;
        updateSubmitButtonState(serverNow);
        testProgressModel.setRowCount(0);
        lblLiveVerdict.setText("► Đang gửi bài nộp lên hàng đợi Master...");
        lblLiveVerdict.setForeground(new Color(217, 119, 6));
        pbJudging.setValue(0);
        pbJudging.setString("Đang xếp hàng đợi (Queued)...");
        judgingWatchdogTimer.restart();

        controller.submitSolutionAsync(currentProblem, lang, sourceCode)
                .thenAccept(sub -> {
                    if (sub == null || sub.getId() == null) {
                        SwingUtilities.invokeLater(() -> {
                            judgingWatchdogTimer.stop();
                            submissionInFlight = false;
                            activeSubmissionId = null;
                            updateSubmitButtonState();
                            lblLiveVerdict.setText("× Lỗi nộp bài: Phản hồi từ Master không hợp lệ.");
                            lblLiveVerdict.setForeground(new Color(220, 38, 38));
                        });
                        return;
                    }
                    submissionHistoryCache.putIfAbsent(sub.getId(), sub);
                    SwingUtilities.invokeLater(() -> {
                        if (completedSubmissionIds.contains(sub.getId())) {
                            submissionInFlight = false;
                            updateSubmitButtonState();
                            refreshHistoryAsync();
                            return;
                        }
                        activeSubmissionId = sub.getId();
                        judgingWatchdogTimer.restart();
                        lblLiveVerdict.setText(String.format("► Bài nộp #%d đã vào hàng đợi. Đang chờ máy chấm Worker...", sub.getId()));
                        refreshHistoryAsync();
                    });
                })
                .exceptionally(ex -> {
                    SwingUtilities.invokeLater(() -> {
                        judgingWatchdogTimer.stop();
                        submissionInFlight = false;
                        activeSubmissionId = null;
                        updateSubmitButtonState();
                        lblLiveVerdict.setText("× Lỗi nộp bài: " + ex.getMessage());
                        lblLiveVerdict.setForeground(new Color(220, 38, 38));
                        pbJudging.setString("Nộp bài thất bại");
                    });
                    return null;
                });
    }

    private void onJudgingWatchdogExpired() {
        Integer pendingSubId = activeSubmissionId;
        if (pendingSubId == null) {
            submissionInFlight = false;
            updateSubmitButtonState();
            return;
        }

        controller.recoverSubmissionStatusAsync(pendingSubId).whenComplete((recovered, ex) -> SwingUtilities.invokeLater(() -> {
            if (!pendingSubId.equals(activeSubmissionId)) {
                return;
            }
            if (recovered != null && recovered.getVerdict() != null
                    && recovered.getVerdict() != Verdict.PENDING
                    && recovered.getVerdict() != Verdict.RUNNING) {
                onFinalVerdict(recovered);
                return;
            }
            submissionInFlight = false;
            activeSubmissionId = null;
            updateSubmitButtonState();
            if (controller.isConnected()) {
                lblLiveVerdict.setText(String.format("[!] Quá thời gian chờ phản hồi bài #%d. Bạn có thể kiểm tra lịch sử hoặc nộp lại.", pendingSubId));
                lblLiveVerdict.setForeground(new Color(180, 83, 9));
            }
        }));
    }

    private void refreshHistoryAsync() {
        controller.fetchSubmissionHistoryAsync().thenAccept(list -> SwingUtilities.invokeLater(() -> {
            historyModel.setRowCount(0);
            if (list == null) return;
            for (SubmissionDTO s : list) {
                if (s == null || s.getId() == null) continue;
                submissionHistoryCache.put(s.getId(), s);
                historyModel.addRow(new Object[]{
                        s.getId(),
                        s.getProblemCode(),
                        s.getVerdict() != null ? s.getVerdict().name() : Verdict.PENDING.name(),
                        s.getExecutionTimeMs()
                });
            }
        })).exceptionally(ex -> null);
    }

    private void showSubmissionDetailsDialog(int submissionId) {
        SubmissionDTO sub = submissionHistoryCache.get(submissionId);
        if (sub == null) return;

        JDialog dialog = new JDialog(this,
                "Chi Tiết Bài Nộp #" + sub.getId() + " — Đề: " + sub.getProblemCode() + " (" + sub.getLanguage() + ")",
                JDialog.ModalityType.MODELESS);
        dialog.setSize(700, 530);
        dialog.setLocationRelativeTo(this);
        dialog.setLayout(new BorderLayout(10, 10));

        JPanel infoPanel = new JPanel(new MigLayout("insets 10 14 10 14, gap 10", "[right][grow,fill][right][grow,fill][right][grow,fill]", "[][]"));
        infoPanel.setBorder(BorderFactory.createTitledBorder("Thông Tin Bài Nộp"));

        infoPanel.add(new JLabel("Mã Bài Nộp:"));
        infoPanel.add(new JLabel("#" + sub.getId()));
        infoPanel.add(new JLabel("Đề Bài:"));
        infoPanel.add(new JLabel(sub.getProblemCode()));
        infoPanel.add(new JLabel("Ngôn Ngữ:"));
        infoPanel.add(new JLabel(String.valueOf(sub.getLanguage())), "wrap");

        infoPanel.add(new JLabel("Kết Quả:"));
        JLabel lblV = new JLabel(String.valueOf(sub.getVerdict()));
        lblV.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblV.setForeground(sub.getVerdict() == Verdict.AC ? new Color(5, 150, 105) : new Color(220, 38, 38));
        infoPanel.add(lblV);

        infoPanel.add(new JLabel("Thời Gian:"));
        infoPanel.add(new JLabel(sub.getExecutionTimeMs() + " ms"));
        infoPanel.add(new JLabel("Trạm Chấm:"));
        infoPanel.add(new JLabel(sub.getWorkerId() != null ? sub.getWorkerId() : "---"), "wrap");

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

        JButton btnLoadToEditor = new JButton("► Nạp Lại Vào Trình Soạn Thảo");
        btnLoadToEditor.setBackground(new Color(37, 99, 235));
        btnLoadToEditor.setForeground(Color.WHITE);
        btnLoadToEditor.addActionListener(ev -> {
            loadSubmissionIntoEditor(sub);
            dialog.dispose();
        });

        JButton btnClose = new JButton("Đóng");
        btnClose.addActionListener(ev -> dialog.dispose());

        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        south.add(btnLoadToEditor);
        south.add(btnClose);
        dialog.add(south, BorderLayout.SOUTH);

        dialog.setVisible(true);
    }

    private void loadSubmissionIntoEditor(SubmissionDTO sub) {
        if (sub == null) return;
        saveCurrentDraft();

        int targetProblemIdx = -1;
        for (int i = 0; i < problemsList.size(); i++) {
            ProblemDTO p = problemsList.get(i);
            boolean idMatch = sub.getProblemId() != null && sub.getProblemId().equals(p.getId());
            boolean codeMatch = sub.getProblemCode() != null && sub.getProblemCode().equals(p.getCode());
            if (idMatch || codeMatch) {
                targetProblemIdx = i;
                break;
            }
        }

        Language targetLang = sub.getLanguage() != null ? sub.getLanguage() : activeLanguage;
        String targetCode = sub.getSourceCode() != null ? sub.getSourceCode() : "";

        suppressSelectionEvents = true;
        try {
            if (targetProblemIdx >= 0) {
                cbProblems.setSelectedIndex(targetProblemIdx);
            }
            if (targetLang != null) {
                cbLanguage.setSelectedItem(targetLang);
                applySyntaxStyle(targetLang);
                activeLanguage = targetLang;
            }
        } finally {
            suppressSelectionEvents = false;
        }

        if (targetProblemIdx >= 0) {
            displayProblemAtIndex(targetProblemIdx);
        }
        codeEditor.setText(targetCode);
        codeEditor.setCaretPosition(0);
        if (activeProblemKey != null && activeLanguage != null) {
            codeDraftCache.put(draftCacheKey(activeProblemKey, activeLanguage), targetCode);
        }
    }

    /**
     * Multi-line cell renderer for sample test inputs and expected outputs.
     */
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

    /**
     * Synchronized Pastel Verdict Cell Renderer matching Master's SubmissionQueuePanel.
     */
    private void setupPastelVerdictRenderer(JTable table, int colIndex) {
        table.getColumnModel().getColumn(colIndex).setCellRenderer(new DefaultTableCellRenderer() {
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
                    } else {
                        c.setBackground(new Color(254, 249, 195)); // Soft yellow
                        c.setForeground(new Color(133, 77, 14));
                    }
                    c.setFont(c.getFont().deriveFont(Font.BOLD, 12f));
                } else if (!isSelected) {
                    c.setBackground(table.getBackground());
                    c.setForeground(table.getForeground());
                }
                return c;
            }
        });
    }

    // =========================================================================
    // ClientUiListener Callbacks (Dispatched safely on Swing EDT)
    // =========================================================================

    @Override
    public void onTestProgress(JudgeResultDTO result) {
        if (result == null) return;
        SwingUtilities.invokeLater(() -> {
            judgingWatchdogTimer.restart();

            boolean isNewSub = result.getSubmissionId() != null
                    && !result.getSubmissionId().equals(lastProgressSubmissionId);
            if (isNewSub || result.getCurrentTestIndex() <= 1) {
                testProgressModel.setRowCount(0);
            }
            lastProgressSubmissionId = result.getSubmissionId();

            Verdict verdict = result.getVerdict();
            String verdictName = verdict != null ? verdict.name() : "---";
            String workerTag = (result.getWorkerId() != null && !result.getWorkerId().isBlank())
                    ? " [" + result.getWorkerId() + "]"
                    : "";

            // Compile error or pre-test stage (index 0) should not insert a fake "Test #0" row
            if (result.getCurrentTestIndex() <= 0 || verdict == Verdict.CE) {
                pbJudging.setValue(verdict == Verdict.CE ? 100 : 0);
                pbJudging.setString(verdict == Verdict.CE ? "Lỗi biên dịch (CE)" : "Đang chuẩn bị biên dịch...");
                lblLiveVerdict.setText(String.format("► Bài #%d — %s%s",
                        result.getSubmissionId(),
                        verdict == Verdict.CE ? "Lỗi biên dịch (CE)" : verdictName,
                        workerTag));
                lblLiveVerdict.setForeground(verdict == Verdict.CE ? new Color(220, 38, 38) : new Color(37, 99, 235));
                return;
            }

            int total = Math.max(1, result.getTotalTests());
            int percent = Math.min(100, Math.max(0, (int) (((double) result.getCurrentTestIndex() / total) * 100)));
            pbJudging.setValue(percent);
            pbJudging.setString(String.format("Đang chấm Test %d/%d (%d%%)",
                    result.getCurrentTestIndex(), result.getTotalTests(), percent));

            testProgressModel.addRow(new Object[]{
                    "Test #" + result.getCurrentTestIndex(),
                    verdictName,
                    result.getExecutionTimeMs()
            });

            lblLiveVerdict.setText(String.format("► Bài #%d — Test %d/%d → %s%s",
                    result.getSubmissionId(), result.getCurrentTestIndex(), result.getTotalTests(), verdictName, workerTag));
            lblLiveVerdict.setForeground(new Color(37, 99, 235));
        });
    }

    @Override
    public void onFinalVerdict(SubmissionDTO submission) {
        if (submission == null) return;
        if (submission.getId() != null) {
            completedSubmissionIds.add(submission.getId());
            submissionHistoryCache.put(submission.getId(), submission);
        }
        SwingUtilities.invokeLater(() -> {
            if (activeSubmissionId == null || activeSubmissionId.equals(submission.getId())) {
                judgingWatchdogTimer.stop();
                submissionInFlight = false;
                activeSubmissionId = null;
                updateSubmitButtonState();
            }

            Verdict v = submission.getVerdict() != null ? submission.getVerdict() : Verdict.RE;
            pbJudging.setValue(100);
            pbJudging.setString("Kết quả cuối: " + v.name());

            lblLiveVerdict.setText(String.format("[OK] Bài #%d: %s (%s) — %d ms",
                    submission.getId(), v.name(), v.getDescription(), submission.getExecutionTimeMs()));

            if (v == Verdict.AC) {
                lblLiveVerdict.setForeground(new Color(5, 150, 105));
            } else {
                lblLiveVerdict.setForeground(new Color(220, 38, 38));
            }

            refreshHistoryAsync();
        });
    }

    @Override
    public void onScoreboardUpdated(List<ScoreboardRowDTO> scoreboard) {
        if (scoreboardPanel != null) {
            scoreboardPanel.updateScoreboard(scoreboard);
        }
    }

    @Override
    public void onProblemsUpdated(List<ProblemDTO> problems) {
        List<ProblemDTO> safeList = (problems != null) ? problems : List.of();
        SwingUtilities.invokeLater(() -> applyProblemsList(safeList, true));
    }

    @Override
    public void onContestStateUpdated(ContestStateDTO contestState) {
        if (contestState == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> applyContestState(contestState, true));
    }

    @Override
    public void onBroadcastMessage(String message) {
        if (message == null || message.isBlank()) return;
        SwingUtilities.invokeLater(() -> showAnnouncementBanner(message));
    }

    @Override
    public void onConnectionStateChanged(boolean connected, String message) {
        SwingUtilities.invokeLater(() -> {
            styleConnectionChip(connected);
            if (!connected) {
                judgingWatchdogTimer.stop();
                submissionInFlight = false;
                activeSubmissionId = null;
                updateSubmitButtonState();
                lblLiveVerdict.setText("× Mất kết nối: " + message);
                lblLiveVerdict.setForeground(new Color(220, 38, 38));
            }
        });
    }

    // =========================================================================
    // Contest Clock, Availability & Announcement Helpers (EDT only)
    // =========================================================================

    private long getServerNowMs() {
        return System.currentTimeMillis() + serverClockOffsetMs;
    }

    private void onContestTimerTick() {
        long serverNow = getServerNowMs();
        String effectiveStatus = resolveEffectiveStatus(currentContestState, serverNow);
        if (currentContestState != null
                && "NOT_STARTED".equals(lastObservedContestStatus)
                && "RUNNING".equals(effectiveStatus)) {
            lastObservedContestStatus = effectiveStatus;
            if (problemsList.isEmpty() && !autoReloadTriggeredForStart) {
                autoReloadTriggeredForStart = true;
                fetchContestStateAsync();
                loadProblemsAsync();
            }
        } else {
            lastObservedContestStatus = effectiveStatus;
        }

        refreshContestTimerChip(serverNow);
        updateProblemLimitsLabel(serverNow);
        updateSubmitButtonState(serverNow);
    }

    private void applyContestState(ContestStateDTO newState, boolean notifyChanges) {
        if (newState == null) {
            return;
        }
        long localNow = System.currentTimeMillis();
        long newOffset = (newState.getServerTimeMs() > 0) ? (newState.getServerTimeMs() - localNow) : 0L;

        ContestStateDTO oldState = this.currentContestState;
        String oldStatus = (oldState != null)
                ? resolveEffectiveStatus(oldState, localNow + this.serverClockOffsetMs)
                : null;
        Long oldEndMs = (oldState != null) ? oldState.getContestEndTimeMs() : null;
        boolean oldLocked = oldState != null && oldState.isSubmissionsLocked();

        this.currentContestState = newState;
        this.serverClockOffsetMs = newOffset;

        long serverNow = localNow + newOffset;
        String newStatus = resolveEffectiveStatus(newState, serverNow);
        this.lastObservedContestStatus = newStatus;
        if (!"RUNNING".equals(newStatus)) {
            this.autoReloadTriggeredForStart = false;
        }

        refreshContestTimerChip(serverNow);
        updateProblemLimitsLabel(serverNow);
        updateSubmitButtonState(serverNow);

        if (notifyChanges) {
            if ((!"ENDED".equals(oldStatus) && "ENDED".equals(newStatus))
                    || (!oldLocked && newState.isSubmissionsLocked())) {
                showAnnouncementBanner("Kỳ thi đã kết thúc / khóa nộp bài.");
            } else if (oldState != null && !"RUNNING".equals(oldStatus) && "RUNNING".equals(newStatus)) {
                showAnnouncementBanner("Kỳ thi đã bắt đầu! Thí sinh có thể xem đề và nộp bài.");
            } else if (oldState != null && !"NOT_STARTED".equals(oldStatus) && "NOT_STARTED".equals(newStatus)) {
                showAnnouncementBanner("Master đã đặt lịch mở đề kỳ thi. Vui lòng chờ đến giờ bắt đầu.");
            } else if ("RUNNING".equals(newStatus)
                    && newState.getContestEndTimeMs() != null
                    && !Objects.equals(oldEndMs, newState.getContestEndTimeMs())) {
                if (oldEndMs != null && newState.getContestEndTimeMs() > oldEndMs) {
                    long extraMinutes = Math.max(1L, Math.round((newState.getContestEndTimeMs() - oldEndMs) / 60_000.0));
                    showAnnouncementBanner("Master vừa gia hạn thời gian làm bài thêm " + extraMinutes
                            + " phút (kết thúc lúc " + formatEpoch(newState.getContestEndTimeMs()) + ").");
                } else {
                    showAnnouncementBanner("Thời gian kết thúc kỳ thi đã được cập nhật: "
                            + formatEpoch(newState.getContestEndTimeMs()) + ".");
                }
            } else if ("RUNNING".equals(newStatus) && oldEndMs != null && newState.getContestEndTimeMs() == null) {
                showAnnouncementBanner("Master đã chuyển kỳ thi sang chế độ thời gian Tự do.");
            }

            if ("RUNNING".equals(newStatus) && problemsList.isEmpty()) {
                loadProblemsAsync();
            }
        }
    }

    private String resolveEffectiveStatus(ContestStateDTO state, long serverNow) {
        if (state == null) {
            return "RUNNING";
        }
        if (state.isSubmissionsLocked()) {
            return "ENDED";
        }
        if (state.getContestStartTimeMs() != null && serverNow < state.getContestStartTimeMs()) {
            return "NOT_STARTED";
        }
        if (state.getContestEndTimeMs() != null && serverNow >= state.getContestEndTimeMs()) {
            return "ENDED";
        }
        if (state.getContestStartTimeMs() == null && state.getContestEndTimeMs() == null
                && state.getStatus() != null && !state.getStatus().isBlank()) {
            return state.getStatus();
        }
        return "RUNNING";
    }

    private void refreshContestTimerChip(long serverNow) {
        String text;
        Color bg;
        Color fg;
        Color border;

        if (currentContestState == null) {
            text = "⏱ Thời gian: Tự do";
            bg = new Color(241, 245, 249);
            fg = new Color(51, 65, 85);
            border = new Color(203, 213, 225);
        } else {
            String status = resolveEffectiveStatus(currentContestState, serverNow);
            switch (status) {
                case "NOT_STARTED" -> {
                    long untilStart = currentContestState.getContestStartTimeMs() != null
                            ? Math.max(0L, currentContestState.getContestStartTimeMs() - serverNow)
                            : Math.max(0L, currentContestState.getRemainingMs());
                    text = "⏳ Mở đề sau: " + formatDuration(untilStart);
                    bg = new Color(254, 243, 199);
                    fg = new Color(146, 64, 14);
                    border = new Color(252, 211, 77);
                }
                case "ENDED" -> {
                    text = "■ ĐÃ HẾT GIỜ LÀM BÀI";
                    bg = new Color(254, 242, 242);
                    fg = new Color(220, 38, 38);
                    border = new Color(254, 202, 202);
                }
                default -> {
                    Long endMs = currentContestState.getContestEndTimeMs();
                    if (endMs != null) {
                        long remaining = Math.max(0L, endMs - serverNow);
                        text = "⏱ Còn lại: " + formatDuration(remaining);
                        if (remaining <= ONE_MINUTE_MS) {
                            bg = new Color(254, 242, 242);
                            fg = new Color(220, 38, 38);
                            border = new Color(254, 202, 202);
                        } else if (remaining <= FIVE_MINUTES_MS) {
                            bg = new Color(254, 243, 199);
                            fg = new Color(180, 83, 9);
                            border = new Color(252, 211, 77);
                        } else {
                            bg = new Color(236, 253, 245);
                            fg = new Color(5, 150, 105);
                            border = new Color(167, 243, 208);
                        }
                    } else {
                        text = "⏱ Thời gian: Tự do";
                        bg = new Color(241, 245, 249);
                        fg = new Color(51, 65, 85);
                        border = new Color(203, 213, 225);
                    }
                }
            }
        }

        lblContestTimerChip.setOpaque(true);
        lblContestTimerChip.setFont(new Font("Segoe UI", Font.BOLD, 12));
        if (!text.equals(lblContestTimerChip.getText())) {
            lblContestTimerChip.setText(text);
        }
        lblContestTimerChip.setBackground(bg);
        lblContestTimerChip.setForeground(fg);
        lblContestTimerChip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(border, 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)
        ));

        if (currentContestState != null && currentContestState.getContestTitle() != null
                && !currentContestState.getContestTitle().isBlank()) {
            lblContestTimerChip.setToolTipText("Kỳ thi: " + currentContestState.getContestTitle());
        } else {
            lblContestTimerChip.setToolTipText(null);
        }
    }

    private void updateProblemLimitsLabel(long serverNow) {
        if (currentProblem == null) {
            return;
        }
        String base = String.format("Giới hạn thời gian: %d ms  |  Giới hạn bộ nhớ: %d MB",
                currentProblem.getTimeLimitMs(), currentProblem.getMemoryLimitMb());
        Long from = currentProblem.getAvailableFrom();
        Long until = currentProblem.getAvailableUntil();

        String newText;
        String newTooltip;
        if (from != null || until != null) {
            String schedStatus = currentProblem.getScheduleStatus(serverNow);
            String statusTag = switch (schedStatus) {
                case "UPCOMING" -> "SẮP MỞ";
                case "CLOSED" -> "ĐÃ ĐÓNG";
                default -> "ĐANG MỞ";
            };
            String statusColorHex = switch (schedStatus) {
                case "UPCOMING" -> "#B45309";
                case "CLOSED" -> "#DC2626";
                default -> "#059669";
            };
            String windowPart;
            if ("UPCOMING".equals(schedStatus) && from != null) {
                windowPart = " | Mở từ: " + formatEpoch(from) + " [" + statusTag + "]";
            } else if (until != null) {
                windowPart = " | Đóng lúc: " + formatEpoch(until) + " [" + statusTag + "]";
            } else {
                windowPart = " | Mở từ: " + formatEpoch(from) + " [" + statusTag + "]";
            }
            newTooltip = base + windowPart;
            newText = "<html>" + base + "<br><span style='color:" + statusColorHex + ";font-weight:bold'>"
                    + windowPart + "</span></html>";
        } else {
            newTooltip = base;
            newText = base;
        }

        if (!newText.equals(lblProblemLimits.getText())) {
            lblProblemLimits.setText(newText);
            lblProblemLimits.setToolTipText(newTooltip);
        }
    }

    private void updateSubmitButtonState() {
        updateSubmitButtonState(getServerNowMs());
    }

    private void updateSubmitButtonState(long serverNow) {
        boolean enabled;
        String text;
        Color bg;

        if (submissionInFlight || activeSubmissionId != null) {
            enabled = false;
            text = "⏳ Đang Chấm Bài...";
            bg = new Color(148, 163, 184);
        } else if (currentContestState != null && !currentContestState.isSubmissionAllowedAt(serverNow)) {
            enabled = false;
            String status = resolveEffectiveStatus(currentContestState, serverNow);
            if ("NOT_STARTED".equals(status)) {
                text = "⏳ Chưa Đến Giờ Mở Đề";
            } else if (currentContestState.isSubmissionsLocked()) {
                text = "■ Đã Khóa Nộp Bài";
            } else {
                text = "■ Đã Hết Giờ Làm Bài";
            }
            bg = new Color(220, 38, 38);
        } else if (currentProblem == null) {
            enabled = false;
            text = "■ Chưa Có Đề Bài Khả Dụng";
            bg = new Color(148, 163, 184);
        } else if (!currentProblem.isAvailableAt(serverNow)) {
            enabled = false;
            String schedStatus = currentProblem.getScheduleStatus(serverNow);
            text = "UPCOMING".equals(schedStatus) ? "⏳ Đề Bài Chưa Mở" : "■ Đề Bài Đã Đóng";
            bg = new Color(220, 38, 38);
        } else {
            enabled = true;
            text = "► Nộp Bài Chấm (Submit Solution)";
            bg = new Color(22, 163, 74);
        }

        if (btnSubmit.isEnabled() != enabled) {
            btnSubmit.setEnabled(enabled);
        }
        if (!text.equals(btnSubmit.getText())) {
            btnSubmit.setText(text);
        }
        if (!bg.equals(btnSubmit.getBackground())) {
            btnSubmit.setBackground(bg);
        }
    }

    private void showAnnouncementBanner(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String timeTag = LocalTime.now().format(CLOCK_FMT);
        lblAnnouncementText.setText("[" + timeTag + "] " + message);
        lblAnnouncementText.setToolTipText(message);
        announcementBanner.setVisible(true);
        announcementBanner.revalidate();
        announcementBanner.repaint();
    }

    private static String formatDuration(long millis) {
        long totalSeconds = (millis <= 0L) ? 0L : (millis + 999L) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }

    private static String formatEpoch(long epochMs) {
        return Instant.ofEpochMilli(epochMs)
                .atZone(ZoneId.systemDefault())
                .format(SCHEDULE_FMT);
    }
}
