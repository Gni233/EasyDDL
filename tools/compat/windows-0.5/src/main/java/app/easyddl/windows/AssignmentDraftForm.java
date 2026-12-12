package app.easyddl.windows;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

/** A local starting point for composing an answer before opening the official form. */
final class AssignmentDraftForm extends JPanel {
    record Draft(String text, List<String> files) {
        Draft { files = List.copyOf(files); }
        boolean empty() { return text.isEmpty() && files.isEmpty(); }
    }

    private static final String HINT = "输入答案或拖入附件";
    private final javax.swing.JTextArea answer = new javax.swing.JTextArea(5, 35) {
        @Override protected void paintComponent(Graphics canvas) {
            var graphics = inputGraphics(canvas);
            try {
                super.paintComponent(graphics);
                if (getDocument().getLength() != 0) return;
                graphics.setColor(MUTED);
                graphics.setFont(getFont());
                var insets = getInsets();
                graphics.drawString(HINT, insets.left, insets.top + graphics.getFontMetrics().getAscent());
            } finally { graphics.dispose(); }
        }
    };
    private final JPanel attachments = column(SURFACE);
    private final JScrollPane attachmentScroll = new JScrollPane(attachments) {
        @Override public Dimension getPreferredSize() {
            int height = getParent() == null ? 0 : Math.max(0, getParent().getHeight() - 48);
            return new Dimension(0, Math.min(Math.min(height, 72), attachments.getPreferredSize().height));
        }
    };
    private final LinkedHashSet<Path> files = new LinkedHashSet<>();
    private final JButton addFile;
    private final JButton save;
    private final JButton submit;
    private final JButton platform;
    private java.util.function.Consumer<String> finish;
    private Runnable openPlatform;
    private Runnable changed;
    private boolean loading;
    private boolean restoring;
    private long revision;

    AssignmentDraftForm() {
        super(new BorderLayout(0, SPACING_SMALL));
        setBackground(SURFACE);
        setBorder(BorderFactory.createEmptyBorder(SPACING_LARGE, SPACING_LARGE, SPACING_MEDIUM, SPACING_LARGE));
        add(label("作答", SECTION_SIZE, INK, true), BorderLayout.NORTH);
        answer.getAccessibleContext().setAccessibleName("输入答案");
        answer.getAccessibleContext().setAccessibleDescription(HINT);
        answer.setFont(font(BODY_SIZE, false));
        answer.setForeground(INK);
        answer.setBackground(PAPER);
        answer.setOpaque(false);
        answer.setLineWrap(true);
        answer.setWrapStyleWord(true);
        answer.setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));
        answer.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { edited(); }
            @Override public void removeUpdate(DocumentEvent event) { edited(); }
            @Override public void changedUpdate(DocumentEvent event) { edited(); }
        });
        var box = new JScrollPane(answer) {
            @Override protected void paintComponent(Graphics canvas) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int arc = BUTTON_RADIUS * 2;
                g.setColor(PAPER);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
                g.setColor(answer.isFocusOwner() ? AXIS_LINE : EDGE);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                g.dispose();
            }
        };
        box.setOpaque(false);
        box.getViewport().setOpaque(false);
        box.getViewport().setBackground(PAPER);
        box.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        box.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        styleScrollPane(box);
        answer.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { box.repaint(); }
            @Override public void focusLost(FocusEvent event) { box.repaint(); }
        });
        attachmentScroll.setBorder(null);
        attachmentScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        attachmentScroll.setVisible(false);
        styleScrollPane(attachmentScroll);
        var editing = new JPanel(new BorderLayout(0, 5));
        editing.setBackground(SURFACE);
        editing.add(box, BorderLayout.CENTER);
        editing.add(attachmentScroll, BorderLayout.SOUTH);
        add(editing, BorderLayout.CENTER);
        addFile = quietButton("添加附件", event -> chooseFiles());
        save = button("暂存", false, event -> send("save"));
        submit = button("提交", true, event -> send("submit"));
        platform = quietButton("打开平台页面", event -> { if (openPlatform != null) openPlatform.run(); });
        var tools = row(SURFACE, FlowLayout.RIGHT);
        tools.add(addFile);
        tools.add(platform);
        var sending = row(SURFACE, FlowLayout.RIGHT);
        sending.add(save);
        sending.add(submit);
        var footer = new JPanel(new BorderLayout(0, 5));
        footer.setBackground(SURFACE);
        footer.add(tools, BorderLayout.NORTH);
        footer.add(sending, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        if (!GraphicsEnvironment.isHeadless()) {
            new DropTarget(answer, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
                @Override public void dragOver(DropTargetDragEvent event) {
                    if (!loading && event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) event.acceptDrag(DnDConstants.ACTION_COPY);
                    else event.rejectDrag();
                }

                @Override public void drop(DropTargetDropEvent event) {
                    if (loading || !event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) { event.rejectDrop(); return; }
                    event.acceptDrop(DnDConstants.ACTION_COPY);
                    try {
                        var dropped = (List<?>) event.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                        include(dropped.stream().filter(File.class::isInstance).map(File.class::cast).toList());
                        event.dropComplete(true);
                    } catch (java.io.IOException | java.awt.datatransfer.UnsupportedFlavorException unavailable) {
                        event.dropComplete(false);
                    }
                }
            });
        }
    }

    void actions(java.util.function.Consumer<String> action, Runnable original) {
        finish = action;
        openPlatform = original;
    }

    private void send(String action) {
        if (finish == null) return;
        if (!dirty()) {
            SettingsView.dialog(SwingUtilities.getWindowAncestor(this), "作答",
                    SettingsView.prompt("请先输入答案或添加附件。"), 0, "继续作答");
            return;
        }
        if (action.equals("submit") && SettingsView.dialog(SwingUtilities.getWindowAncestor(this), "提交作业",
                SettingsView.prompt("确认提交这份作业？\n提交结果以课程平台的回执为准。"),
                1, "取消", "确认提交") != 1) return;
        finish.accept(action);
    }
    void onChange(Runnable action) { changed = action; }
    long revision() { return revision; }
    boolean loading() { return loading; }

    void loading(boolean busy) {
        loading = busy;
        answer.setEditable(!busy);
        addFile.setEnabled(!busy);
        save.setEnabled(!busy);
        submit.setEnabled(!busy);
        platform.setEnabled(!busy);
    }

    boolean dirty() { return !answer.getText().isEmpty() || !files.isEmpty(); }

    Draft draft() { return new Draft(answer.getText(), files.stream().map(Path::toString).toList()); }

    void restore(Draft value) {
        restoring = true;
        try {
            answer.setText(value.text());
            files.clear();
            value.files().stream().map(Path::of).forEach(files::add);
            revision++;
            showFiles();
        } finally { restoring = false; }
    }

    private void edited() {
        if (restoring) return;
        revision++;
        if (changed != null) changed.run();
    }

    private void chooseFiles() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("添加作业附件");
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) include(Arrays.asList(chooser.getSelectedFiles()));
    }

    private void include(List<File> selected) {
        boolean added = false;
        for (var file : selected) if (file.isFile()) added |= files.add(file.toPath().toAbsolutePath().normalize());
        if (added) {
            showFiles();
            edited();
        }
    }

    private void showFiles() {
        attachments.removeAll();
        attachmentScroll.setVisible(!files.isEmpty());
        for (var file : files) {
            var line = new JPanel(new BorderLayout(8, 0));
            line.setBackground(SURFACE);
            boolean available = Files.isRegularFile(file);
            line.add(label(file.getFileName() + (available ? "" : " · 原文件不可用"), 12, available ? INK : MUTED, false), BorderLayout.CENTER);
            line.add(button("移除", false, event -> {
                files.remove(file);
                showFiles();
                edited();
            }), BorderLayout.EAST);
            Theme.add(attachments, line, 3);
        }
        revalidate();
        repaint();
    }
}
