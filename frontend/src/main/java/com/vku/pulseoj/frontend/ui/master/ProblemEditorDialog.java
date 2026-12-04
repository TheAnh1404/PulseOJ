package com.vku.pulseoj.frontend.ui.master;

import com.vku.pulseoj.common.dto.ProblemDTO;
import com.vku.pulseoj.common.dto.TestCaseDTO;
import net.miginfocom.swing.MigLayout;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.DefaultFormatter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;

/**
 * Modern modal editor dialog for creating and updating problems in Problem Author Studio.
 * Supports 1-click template loading (for new problems) and 4 visual schedule modes with live preview.
 */
public class ProblemEditorDialog extends JDialog {

    public record ProblemEditorResult(
            ProblemDTO problem,
            List<TestCaseDTO> templateTestCases,
            boolean openVerifyTabAfterSave,
            ProblemTemplates.ProblemTemplate selectedTemplate
    ) {
        public ProblemEditorResult {
            templateTestCases = (templateTestCases != null) ? List.copyOf(templateTestCases) : List.of();
        }
    }

    private static final DateTimeFormatter INPUT_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter PREVIEW_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Color PRIMARY_BLUE = new Color(37, 99, 235);
    private static final Color EDIT_AMBER = new Color(217, 119, 6);
    private static final Color CARD_BG = new Color(248, 250, 252);
    private static final Color BORDER_SLATE = new Color(226, 232, 240);
    private static final Color TEXT_DARK = new Color(15, 23, 42);
    private static final Color TEXT_MUTED = new Color(71, 85, 105);
    private static final Color PREVIEW_OK_BG = new Color(236, 253, 245);
    private static final Color PREVIEW_OK_FG = new Color(5, 150, 105);
    private static final Color PREVIEW_WARN_BG = new Color(254, 242, 242);
    private static final Color PREVIEW_WARN_FG = new Color(220, 38, 38);

    private static final String BLANK_TEMPLATE_LABEL = "-- Tạo đề trống --";

    private final ProblemDTO existingProblem;
    private final boolean isEditMode;

    private JComboBox<Object> cmbTemplates;
    private JCheckBox chkIncludeTemplateTests;
    private JCheckBox chkOpenVerifyTab;
    private ProblemTemplates.ProblemTemplate currentTemplate;

    private final JTextField txtCode = new JTextField(18);
    private final JTextField txtTitle = new JTextField(32);
    private final JTextField txtTimeLimit = new JTextField("1000", 8);
    private final JTextField txtMemoryLimit = new JTextField("256", 8);
    private final JTextArea txtDescription = new JTextArea(11, 52);

    private final JRadioButton rbAlwaysOpen = new JRadioButton("Luôn mở (Không giới hạn)");
    private final JRadioButton rbOpenNowMinutes = new JRadioButton("Mở ngay trong:");
    private final JRadioButton rbDemoSchedule = new JRadioButton("Demo hẹn giờ: Mở sau");
    private final JRadioButton rbCustomRange = new JRadioButton("Tùy chỉnh ngày giờ (yyyy-MM-dd HH:mm)");

    private final JSpinner spnOpenMinutes = new JSpinner(new SpinnerNumberModel(60, 1, 600, 5));
    private final JSpinner spnDelaySeconds = new JSpinner(new SpinnerNumberModel(30, 10, 3600, 10));
    private final JSpinner spnDemoDurationMinutes = new JSpinner(new SpinnerNumberModel(15, 1, 600, 5));
    private final JButton btnDemoPreset = new JButton("Preset 30s / 15p");

    private final JTextField txtAvailableFrom = new JTextField(18);
    private final JTextField txtAvailableUntil = new JTextField(18);
    private final JLabel lblSchedulePreview = new JLabel();

    private String initialCustomFromText = "";
    private String initialCustomUntilText = "";
    private Long initialAvailableFromMs;
    private Long initialAvailableUntilMs;

    private ProblemEditorResult result;

    private ProblemEditorDialog(Window owner, ProblemDTO existingProblem) {
        super(
                owner,
                existingProblem != null
                        ? "Sửa Đề Bài [" + existingProblem.getCode() + "]"
                        : "Tạo Đề Bài Mới - Problem Author Studio",
                ModalityType.APPLICATION_MODAL
        );
        this.existingProblem = existingProblem;
        this.isEditMode = existingProblem != null;

        initComponents();
        populateInitialState();
        wireEvents();
        updateScheduleControlStates();
        updateSchedulePreview();

        setMinimumSize(new Dimension(740, 680));
        setPreferredSize(new Dimension(800, 760));
        pack();
        setLocationRelativeTo(owner);
    }

    public static ProblemEditorResult showDialog(Component parent, ProblemDTO existingProblem) {
        Window owner = (parent instanceof Window w)
                ? w
                : (parent != null ? SwingUtilities.getWindowAncestor(parent) : null);
        ProblemEditorDialog dialog = new ProblemEditorDialog(owner, existingProblem);
        dialog.setVisible(true);
        return dialog.result;
    }

    private void initComponents() {
        setLayout(new BorderLayout(0, 0));
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel content = new JPanel(new MigLayout("insets 14 16 10 16, gap 10, fillx", "[grow,fill]", "[]8[]8[grow,fill]8[]"));

        // 1. Top Quick Template Bar (Create mode only)
        if (!isEditMode) {
            content.add(buildTemplateBar(), "wrap");
        }

        // 2. Basic Info + Limits Card
        content.add(buildProblemFieldsCard(), "wrap");

        // 3. Description Card
        content.add(buildDescriptionCard(), "grow, wrap");

        // 4. Schedule Card
        content.add(buildScheduleCard(), "wrap");

        add(content, BorderLayout.CENTER);
        add(buildBottomBar(), BorderLayout.SOUTH);

        getRootPane().registerKeyboardAction(
                e -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW
        );
    }

    private JPanel buildTemplateBar() {
        JPanel panel = new JPanel(new MigLayout("insets 10 12 10 12, gap 8, fillx", "[][grow,fill]", "[]4[]"));
        panel.setBackground(new Color(239, 246, 255));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(191, 219, 254), 1),
                BorderFactory.createEmptyBorder(2, 2, 2, 2)
        ));

        JLabel lblTitle = new JLabel("Nạp Đề Mẫu Nhanh (1-Click):");
        lblTitle.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblTitle.setForeground(new Color(30, 64, 175));

        cmbTemplates = new JComboBox<>();
        cmbTemplates.addItem(BLANK_TEMPLATE_LABEL);
        for (ProblemTemplates.ProblemTemplate template : ProblemTemplates.getAllTemplates()) {
            cmbTemplates.addItem(template);
        }
        cmbTemplates.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof ProblemTemplates.ProblemTemplate t) {
                    setText("[" + t.code() + "] " + t.title() + " (" + t.testCases().size() + " tests)");
                }
                return this;
            }
        });

        chkIncludeTemplateTests = new JCheckBox("Tự động thêm kèm 6 Test Cases (2 mẫu + 4 ẩn)");
        chkIncludeTemplateTests.setOpaque(false);
        chkIncludeTemplateTests.setEnabled(false);

        chkOpenVerifyTab = new JCheckBox("Mở tab Kiểm Chứng Bộ Test ngay sau khi lưu");
        chkOpenVerifyTab.setOpaque(false);

        JPanel optionsPanel = new JPanel(new MigLayout("insets 0, gap 16", "[][]", "[]"));
        optionsPanel.setOpaque(false);
        optionsPanel.add(chkIncludeTemplateTests);
        optionsPanel.add(chkOpenVerifyTab);

        panel.add(lblTitle);
        panel.add(cmbTemplates, "wrap");
        panel.add(optionsPanel, "span 2");
        return panel;
    }

    private JPanel buildProblemFieldsCard() {
        JPanel card = new JPanel(new MigLayout("insets 10 12 10 12, gap 10 8, fillx", "[right][180!][right][grow,fill]", "[][]"));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Thông Tin Đề Bài"
        ));

        JLabel lblCode = new JLabel("Mã Đề:");
        lblCode.setFont(new Font("Segoe UI", Font.BOLD, 12));
        JLabel lblTitle = new JLabel("Tên Đề:");
        lblTitle.setFont(new Font("Segoe UI", Font.BOLD, 12));
        JLabel lblTl = new JLabel("Time Limit (ms):");
        JLabel lblMl = new JLabel("Memory Limit (MB):");

        txtCode.putClientProperty("JTextField.placeholderText", "VD: PALINDROME");
        txtTitle.putClientProperty("JTextField.placeholderText", "VD: Kiểm Tra Chuỗi Đối Xứng");

        card.add(lblCode);
        card.add(txtCode, "growx");
        card.add(lblTitle);
        card.add(txtTitle, "growx, wrap");

        card.add(lblTl);
        card.add(txtTimeLimit, "growx");
        card.add(lblMl);
        card.add(txtMemoryLimit, "w 120!");
        return card;
    }

    private JPanel buildDescriptionCard() {
        JPanel card = new JPanel(new BorderLayout(4, 4));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Mô Tả Đề Bài (Input / Output / Ràng Buộc / Ví Dụ)"
        ));

        txtDescription.setLineWrap(true);
        txtDescription.setWrapStyleWord(true);
        txtDescription.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        txtDescription.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JScrollPane scroll = new JScrollPane(txtDescription);
        scroll.setPreferredSize(new Dimension(680, 210));
        scroll.setBorder(BorderFactory.createLineBorder(BORDER_SLATE, 1));
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildScheduleCard() {
        JPanel card = new JPanel(new MigLayout("insets 10 12 10 12, gap 6, fillx", "[grow,fill]", "[]4[]4[]4[]8[]"));
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                "Lịch Mở / Đóng Đề Bài"
        ));

        ButtonGroup group = new ButtonGroup();
        group.add(rbAlwaysOpen);
        group.add(rbOpenNowMinutes);
        group.add(rbDemoSchedule);
        group.add(rbCustomRange);

        configureLiveSpinner(spnOpenMinutes, 4);
        configureLiveSpinner(spnDelaySeconds, 4);
        configureLiveSpinner(spnDemoDurationMinutes, 4);

        rbAlwaysOpen.setOpaque(false);
        rbOpenNowMinutes.setOpaque(false);
        rbDemoSchedule.setOpaque(false);
        rbCustomRange.setOpaque(false);

        // Mode 2 row
        JPanel rowMode2 = new JPanel(new MigLayout("insets 0, gap 6", "[][][]", "[]"));
        rowMode2.setOpaque(false);
        rowMode2.add(rbOpenNowMinutes);
        rowMode2.add(spnOpenMinutes);
        rowMode2.add(new JLabel("phút (1..600)"));

        // Mode 3 row
        JPanel rowMode3 = new JPanel(new MigLayout("insets 0, gap 6", "[][][][][][]", "[]"));
        rowMode3.setOpaque(false);
        btnDemoPreset.setFont(new Font("Segoe UI", Font.BOLD, 11));
        btnDemoPreset.setBackground(new Color(224, 242, 254));
        btnDemoPreset.setForeground(new Color(3, 105, 161));
        rowMode3.add(rbDemoSchedule);
        rowMode3.add(spnDelaySeconds);
        rowMode3.add(new JLabel("giây, làm trong"));
        rowMode3.add(spnDemoDurationMinutes);
        rowMode3.add(new JLabel("phút"));
        rowMode3.add(btnDemoPreset, "gapleft 6");

        // Mode 4 row
        JPanel rowMode4 = new JPanel(new MigLayout("insets 0, gap 8, fillx", "[][][160!][][160!]", "[]"));
        rowMode4.setOpaque(false);
        txtAvailableFrom.putClientProperty("JTextField.placeholderText", "yyyy-MM-dd HH:mm");
        txtAvailableUntil.putClientProperty("JTextField.placeholderText", "yyyy-MM-dd HH:mm");
        rowMode4.add(rbCustomRange, "wrap, span 5");
        rowMode4.add(new JLabel("Mở từ:"), "gapleft 22");
        rowMode4.add(txtAvailableFrom, "span 2, growx");
        rowMode4.add(new JLabel("Đóng lúc:"), "gapleft 8");
        rowMode4.add(txtAvailableUntil, "growx");

        lblSchedulePreview.setOpaque(true);
        lblSchedulePreview.setFont(new Font("Segoe UI", Font.BOLD, 12));
        lblSchedulePreview.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SLATE, 1),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));

        card.add(rbAlwaysOpen, "wrap");
        card.add(rowMode2, "wrap");
        card.add(rowMode3, "wrap");
        card.add(rowMode4, "wrap");
        card.add(lblSchedulePreview, "growx");
        return card;
    }

    private JPanel buildBottomBar() {
        JPanel bar = new JPanel(new MigLayout("insets 8 16 14 16, gap 10, fillx", "push[][]", "[]"));
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_SLATE));

        JButton btnCancel = new JButton("Hủy");
        btnCancel.addActionListener(e -> {
            result = null;
            dispose();
        });

        JButton btnSave = new JButton(isEditMode ? "Lưu Cập Nhật" : "+ Lưu Đề Bài");
        btnSave.setBackground(isEditMode ? EDIT_AMBER : PRIMARY_BLUE);
        btnSave.setForeground(Color.WHITE);
        btnSave.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btnSave.addActionListener(e -> onSave());
        getRootPane().setDefaultButton(btnSave);

        bar.add(btnCancel);
        bar.add(btnSave);
        return bar;
    }

    private void populateInitialState() {
        if (!isEditMode) {
            rbAlwaysOpen.setSelected(true);
            return;
        }

        txtCode.setText(existingProblem.getCode() != null ? existingProblem.getCode() : "");
        txtTitle.setText(existingProblem.getTitle() != null ? existingProblem.getTitle() : "");
        txtTimeLimit.setText(String.valueOf(existingProblem.getTimeLimitMs() > 0 ? existingProblem.getTimeLimitMs() : 1000));
        txtMemoryLimit.setText(String.valueOf(existingProblem.getMemoryLimitMb() > 0 ? existingProblem.getMemoryLimitMb() : 256));
        txtDescription.setText(existingProblem.getDescription() != null ? existingProblem.getDescription() : "");
        txtDescription.setCaretPosition(0);

        initialAvailableFromMs = existingProblem.getAvailableFrom();
        initialAvailableUntilMs = existingProblem.getAvailableUntil();

        if (initialAvailableFromMs == null && initialAvailableUntilMs == null) {
            rbAlwaysOpen.setSelected(true);
        } else {
            rbCustomRange.setSelected(true);
            initialCustomFromText = (initialAvailableFromMs != null)
                    ? formatDateTime(initialAvailableFromMs, INPUT_TIME_FORMAT)
                    : "";
            initialCustomUntilText = (initialAvailableUntilMs != null)
                    ? formatDateTime(initialAvailableUntilMs, INPUT_TIME_FORMAT)
                    : "";
            txtAvailableFrom.setText(initialCustomFromText);
            txtAvailableUntil.setText(initialCustomUntilText);
        }
    }

    private void wireEvents() {
        if (!isEditMode && cmbTemplates != null) {
            cmbTemplates.addActionListener(e -> onTemplateSelected());
        }

        rbAlwaysOpen.addActionListener(e -> {
            updateScheduleControlStates();
            updateSchedulePreview();
        });
        rbOpenNowMinutes.addActionListener(e -> {
            updateScheduleControlStates();
            updateSchedulePreview();
        });
        rbDemoSchedule.addActionListener(e -> {
            updateScheduleControlStates();
            updateSchedulePreview();
        });
        rbCustomRange.addActionListener(e -> {
            updateScheduleControlStates();
            updateSchedulePreview();
        });

        spnOpenMinutes.addChangeListener(e -> {
            if (!rbOpenNowMinutes.isSelected()) {
                rbOpenNowMinutes.setSelected(true);
                updateScheduleControlStates();
            }
            updateSchedulePreview();
        });
        spnDelaySeconds.addChangeListener(e -> {
            if (!rbDemoSchedule.isSelected()) {
                rbDemoSchedule.setSelected(true);
                updateScheduleControlStates();
            }
            updateSchedulePreview();
        });
        spnDemoDurationMinutes.addChangeListener(e -> {
            if (!rbDemoSchedule.isSelected()) {
                rbDemoSchedule.setSelected(true);
                updateScheduleControlStates();
            }
            updateSchedulePreview();
        });

        btnDemoPreset.addActionListener(e -> {
            rbDemoSchedule.setSelected(true);
            spnDelaySeconds.setValue(30);
            spnDemoDurationMinutes.setValue(15);
            updateScheduleControlStates();
            updateSchedulePreview();
        });

        DocumentListener customRangeListener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { onCustomRangeTextEdited(); }
            @Override
            public void removeUpdate(DocumentEvent e) { onCustomRangeTextEdited(); }
            @Override
            public void changedUpdate(DocumentEvent e) { onCustomRangeTextEdited(); }
        };
        txtAvailableFrom.getDocument().addDocumentListener(customRangeListener);
        txtAvailableUntil.getDocument().addDocumentListener(customRangeListener);
    }

    private void onCustomRangeTextEdited() {
        if (!rbCustomRange.isSelected()) {
            rbCustomRange.setSelected(true);
            updateScheduleControlStates();
        }
        updateSchedulePreview();
    }

    private void onTemplateSelected() {
        Object selected = cmbTemplates.getSelectedItem();
        if (selected instanceof ProblemTemplates.ProblemTemplate template) {
            currentTemplate = template;
            txtCode.setText(template.code());
            txtTitle.setText(template.title());
            txtTimeLimit.setText(String.valueOf(template.timeLimitMs()));
            txtMemoryLimit.setText(String.valueOf(template.memoryLimitMb()));
            txtDescription.setText(template.description());
            txtDescription.setCaretPosition(0);

            chkIncludeTemplateTests.setEnabled(true);
            chkIncludeTemplateTests.setSelected(true);
        } else {
            currentTemplate = null;
            txtCode.setText("");
            txtTitle.setText("");
            txtTimeLimit.setText("1000");
            txtMemoryLimit.setText("256");
            txtDescription.setText("");

            chkIncludeTemplateTests.setSelected(false);
            chkIncludeTemplateTests.setEnabled(false);
        }
    }

    private void updateScheduleControlStates() {
        spnOpenMinutes.setEnabled(rbOpenNowMinutes.isSelected());
        spnDelaySeconds.setEnabled(rbDemoSchedule.isSelected());
        spnDemoDurationMinutes.setEnabled(rbDemoSchedule.isSelected());
        txtAvailableFrom.setEnabled(rbCustomRange.isSelected());
        txtAvailableUntil.setEnabled(rbCustomRange.isSelected());
    }

    private void updateSchedulePreview() {
        long nowMs = System.currentTimeMillis();
        if (rbAlwaysOpen.isSelected()) {
            setPreviewOk("Xem trước lịch: Luôn mở ngay từ bây giờ (Không giới hạn thời gian đóng).");
            return;
        }
        if (rbOpenNowMinutes.isSelected()) {
            int mins = ((Number) spnOpenMinutes.getValue()).intValue();
            long untilMs = nowMs + mins * 60_000L;
            setPreviewOk(String.format(
                    "Xem trước lịch: Mở ngay (%s) → Đóng lúc %s (%d phút).",
                    formatDateTime(nowMs, PREVIEW_TIME_FORMAT),
                    formatDateTime(untilMs, PREVIEW_TIME_FORMAT),
                    mins
            ));
            return;
        }
        if (rbDemoSchedule.isSelected()) {
            int delaySec = ((Number) spnDelaySeconds.getValue()).intValue();
            int durationMin = ((Number) spnDemoDurationMinutes.getValue()).intValue();
            long fromMs = nowMs + delaySec * 1000L;
            long untilMs = fromMs + durationMin * 60_000L;
            setPreviewOk(String.format(
                    "Xem trước lịch (Demo): Mở lúc %s (+%ds) → Đóng lúc %s (%d phút).",
                    formatDateTime(fromMs, PREVIEW_TIME_FORMAT),
                    delaySec,
                    formatDateTime(untilMs, PREVIEW_TIME_FORMAT),
                    durationMin
            ));
            return;
        }

        // Mode 4: Custom range
        try {
            Long[] range = resolveCustomScheduleRange();
            Long fromMs = range[0];
            Long untilMs = range[1];
            if (fromMs != null && untilMs != null && untilMs <= fromMs) {
                setPreviewWarn("Cảnh báo lịch: Thời gian 'Đóng lúc' phải lớn hơn 'Mở từ'.");
                return;
            }
            if (fromMs == null && untilMs == null) {
                setPreviewOk("Xem trước lịch: Luôn mở (cả 'Mở từ' và 'Đóng lúc' đang để trống).");
            } else if (fromMs != null && untilMs != null) {
                setPreviewOk("Xem trước lịch: Mở từ " + formatDateTime(fromMs, PREVIEW_TIME_FORMAT)
                        + " → Đóng lúc " + formatDateTime(untilMs, PREVIEW_TIME_FORMAT) + ".");
            } else if (fromMs != null) {
                setPreviewOk("Xem trước lịch: Mở từ " + formatDateTime(fromMs, PREVIEW_TIME_FORMAT) + " (Không giới hạn đóng).");
            } else {
                setPreviewOk("Xem trước lịch: Mở ngay → Đóng lúc " + formatDateTime(untilMs, PREVIEW_TIME_FORMAT) + ".");
            }
        } catch (IllegalArgumentException ex) {
            setPreviewWarn("Cảnh báo lịch: " + ex.getMessage());
        }
    }

    private void setPreviewOk(String text) {
        lblSchedulePreview.setBackground(PREVIEW_OK_BG);
        lblSchedulePreview.setForeground(PREVIEW_OK_FG);
        lblSchedulePreview.setText(text);
    }

    private void setPreviewWarn(String text) {
        lblSchedulePreview.setBackground(PREVIEW_WARN_BG);
        lblSchedulePreview.setForeground(PREVIEW_WARN_FG);
        lblSchedulePreview.setText(text);
    }

    private void onSave() {
        String code = txtCode.getText().trim().toUpperCase();
        String title = txtTitle.getText().trim();
        if (code.isEmpty() || title.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập đầy đủ Mã đề và Tên đề bài.", "Thiếu Thông Tin", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (code.length() > 32) {
            JOptionPane.showMessageDialog(this, "Mã đề không được vượt quá 32 ký tự.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
            return;
        }

        int timeLimitMs;
        int memoryLimitMb;
        try {
            timeLimitMs = Integer.parseInt(txtTimeLimit.getText().trim());
            memoryLimitMb = Integer.parseInt(txtMemoryLimit.getText().trim());
            if (timeLimitMs <= 0 || memoryLimitMb <= 0) {
                throw new NumberFormatException("Non-positive");
            }
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Time Limit (ms) và Memory Limit (MB) phải là số nguyên dương hợp lệ.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
            return;
        }

        commitSpinner(spnOpenMinutes);
        commitSpinner(spnDelaySeconds);
        commitSpinner(spnDemoDurationMinutes);

        Long availableFrom;
        Long availableUntil;
        long nowMs = System.currentTimeMillis();

        if (rbAlwaysOpen.isSelected()) {
            availableFrom = null;
            availableUntil = null;
        } else if (rbOpenNowMinutes.isSelected()) {
            int mins = ((Number) spnOpenMinutes.getValue()).intValue();
            availableFrom = null;
            availableUntil = nowMs + mins * 60_000L;
        } else if (rbDemoSchedule.isSelected()) {
            int delaySec = ((Number) spnDelaySeconds.getValue()).intValue();
            int durationMin = ((Number) spnDemoDurationMinutes.getValue()).intValue();
            availableFrom = nowMs + delaySec * 1000L;
            availableUntil = availableFrom + durationMin * 60_000L;
        } else {
            try {
                Long[] customRange = resolveCustomScheduleRange();
                availableFrom = customRange[0];
                availableUntil = customRange[1];
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        if (availableFrom != null && availableUntil != null && availableUntil <= availableFrom) {
            JOptionPane.showMessageDialog(this, "Thời gian 'Đóng lúc' phải lớn hơn thời gian 'Mở từ'.", "Lỗi Nhập Liệu", JOptionPane.WARNING_MESSAGE);
            return;
        }

        ProblemDTO problem = new ProblemDTO(
                isEditMode ? existingProblem.getId() : null,
                code,
                title,
                txtDescription.getText(),
                timeLimitMs,
                memoryLimitMb,
                availableFrom,
                availableUntil
        );

        List<TestCaseDTO> templateTests = List.of();
        boolean openVerify = false;
        ProblemTemplates.ProblemTemplate selectedTemplate = null;

        if (!isEditMode) {
            selectedTemplate = currentTemplate;
            if (selectedTemplate != null && chkIncludeTemplateTests != null && chkIncludeTemplateTests.isSelected()) {
                templateTests = selectedTemplate.copyTestCases();
            }
            openVerify = chkOpenVerifyTab != null && chkOpenVerifyTab.isSelected();
        }

        this.result = new ProblemEditorResult(problem, templateTests, openVerify, selectedTemplate);
        dispose();
    }

    private Long[] resolveCustomScheduleRange() {
        String fromText = txtAvailableFrom.getText().trim();
        String untilText = txtAvailableUntil.getText().trim();

        Long fromMs;
        if (isEditMode && Objects.equals(fromText, initialCustomFromText)) {
            fromMs = initialAvailableFromMs;
        } else {
            fromMs = parseOptionalDateTime(fromText, "Mở từ");
        }

        Long untilMs;
        if (isEditMode && Objects.equals(untilText, initialCustomUntilText)) {
            untilMs = initialAvailableUntilMs;
        } else {
            untilMs = parseOptionalDateTime(untilText, "Đóng lúc");
        }

        return new Long[]{fromMs, untilMs};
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
            // Keep last valid spinner model value
        }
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
}
