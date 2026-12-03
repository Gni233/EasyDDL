package app.luohui.windows;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetDragEvent;
import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

import static app.luohui.windows.Theme.*;

/** A local starting point for composing an answer before opening the official form. */
final class AssignmentDraftForm extends JPanel {
    record Draft(String text, List<String> files) {}

    private static final String HINT = "输入答案或拖入附件";
    private final javax.swing.JTextArea answer = new javax.swing.JTextArea(5, 35) {
        @Override protected void paintComponent(Graphics canvas) {
            super.paintComponent(canvas);
            if (getDocument().getLength() != 0) return;
            var hint = canvas.create();
            hint.setColor(MUTED);
            hint.setFont(getFont());
            var insets = getInsets();
            hint.drawString(HINT, insets.left, insets.top + hint.getFontMetrics().getAscent());
            hint.dispose();
        }
    };
    private final JPanel attachments = column(SURFACE);
    private final LinkedHashSet<Path> files = new LinkedHashSet<>();
    private Runnable finish;

    AssignmentDraftForm() {
        super(new BorderLayout(0, 8));
        setBackground(SURFACE);
        setBorder(BorderFactory.createEmptyBorder(0, 0, 3, 0));
        var contents = column(SURFACE);
        Theme.add(contents, label("作答", 15, INK, true), 6);
        answer.getAccessibleContext().setAccessibleName("输入答案");
        answer.getAccessibleContext().setAccessibleDescription(HINT);
        answer.setFont(font(14, false));
        answer.setForeground(INK);
        answer.setBackground(PAPER);
        answer.setLineWrap(true);
        answer.setWrapStyleWord(true);
        answer.setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));
        var box = new JScrollPane(answer);
        box.setBorder(BorderFactory.createLineBorder(EDGE));
        box.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        styleScrollPane(box);
        Theme.add(contents, box, 7);
        Theme.add(contents, attachments, 4);
        var actions = row(SURFACE, FlowLayout.LEFT);
        actions.add(button("添加附件", false, event -> chooseFiles()));
        actions.add(button("暂存或提交", true, event -> { if (finish != null) finish.run(); }));
        Theme.add(contents, actions, 0);
        Theme.add(contents, label("暂存或提交时打开课程平台确认。", 12, MUTED, false), 0);
        add(contents, BorderLayout.CENTER);
        if (!GraphicsEnvironment.isHeadless()) {
            new DropTarget(answer, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
                @Override public void dragOver(DropTargetDragEvent event) {
                    if (event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) event.acceptDrag(DnDConstants.ACTION_COPY);
                    else event.rejectDrag();
                }

                @Override public void drop(DropTargetDropEvent event) {
                    if (!event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) { event.rejectDrop(); return; }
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

    void action(Runnable action) { finish = action; }
    boolean dirty() { return !answer.getText().isEmpty() || !files.isEmpty(); }

    Draft draft() { return new Draft(answer.getText(), files.stream().map(Path::toString).toList()); }

    void transferred(Draft value) {
        if (!draft().equals(value)) return;
        answer.setText("");
        files.clear();
        showFiles();
    }

    private void chooseFiles() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("添加作业附件");
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) include(Arrays.asList(chooser.getSelectedFiles()));
    }

    private void include(List<File> selected) {
        for (var file : selected) if (file.isFile()) files.add(file.toPath().toAbsolutePath().normalize());
        showFiles();
    }

    private void showFiles() {
        attachments.removeAll();
        for (var file : files) {
            var line = new JPanel(new BorderLayout(8, 0));
            line.setBackground(SURFACE);
            line.add(label(file.getFileName().toString(), 12, INK, false), BorderLayout.CENTER);
            line.add(button("移除", false, event -> { files.remove(file); showFiles(); }), BorderLayout.EAST);
            Theme.add(attachments, line, 3);
        }
        revalidate();
        repaint();
    }
}
