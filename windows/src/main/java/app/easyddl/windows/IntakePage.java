package app.easyddl.windows;

import app.easyddl.core.ActionGuard;
import app.easyddl.core.AgentMarkdown;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.IntakeConversation;
import app.easyddl.core.IntakeOverview;
import app.easyddl.core.IntakeFeedback;
import app.easyddl.core.InstructionPlan;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

final class IntakePage extends JPanel {
    record Context(DeadlineEdit.Target target, AgendaSelection.Ref scope) {
        boolean general() { return target == null && scope == null; }
        private DraftKey key() { return new DraftKey(target == null ? scope : target.ref(), target != null); }
    }

    private record DraftKey(AgendaSelection.Ref ref, boolean deadline) {}
    private record Draft(String text, IntakeConversation conversation) {}
    record Submission(Context context, String text, boolean agent, long revision) {}
    record Shortcut(String label, Runnable action) {}

    private final Consumer<Submission> submit;
    private final JTextArea editor = new JTextArea(2, 38) {
        @Override protected void paintComponent(Graphics canvas) {
            super.paintComponent(canvas);
            if (getDocument().getLength() != 0) return;
            var g = inputGraphics(canvas);
            try {
                g.setColor(MUTED);
                g.setFont(getFont());
                String placeholder = context != null && context.target() != null ? "写下新的截止时间"
                        : context != null && context.scope() != null ? "继续问这项事项" : "输入你想汇入或处理的内容";
                var insets = getInsets();
                g.drawString(placeholder, insets.left, insets.top + g.getFontMetrics().getAscent());
            } finally { g.dispose(); }
        }
    };
    private static final String PREVIEW_REPLY = "已生成规则预览。";
    private final JLabel title = label("", PAGE_TITLE_SIZE, INK, true);
    private final JTextArea hint = note(CAPTION_SIZE, MUTED);
    private final JToggleButton agentMode = modeToggle("启用 Agent");
    private final JButton primary = button("处理", true, event -> submit());
    private final JPanel welcome = column(PAPER);
    private final JPanel suggestions = SettingsView.actions(PAPER, FlowLayout.LEFT);
    private final JPanel suggestion = column(PAPER);
    private final JPanel messages = column(PAPER);
    private final JPanel responseActions = row(PAPER, FlowLayout.LEFT);
    private final JPanel responseContent = column(PAPER);
    private final JPanel review = column(PAPER);
    private final JPanel examples = new JPanel(new BorderLayout());
    private final Column composer = new Column();
    private final JPanel dock = new JPanel(new GridBagLayout());
    private final Column history = new Column();
    private final Desk desk = new Desk();
    private final JScrollPane scroll = new JScrollPane(desk);
    private final LinkedHashMap<DraftKey, Draft> drafts = new LinkedHashMap<>();
    private final ActionGuard sendGuard = new ActionGuard();
    private final Runnable configure;
    private Context context;
    private IntakeConversation conversation = new IntakeConversation();
    private Submission active;
    private List<Shortcut> shortcuts = List.of();
    private String notice = "";
    private int columnWidth = 640;
    private long revision;
    private boolean changing, configured, busy;

    IntakePage(Consumer<Submission> submit, Runnable cancel, Runnable configure, Runnable startNew) {
        super(new BorderLayout());
        this.submit = submit;
        this.configure = configure;
        setBackground(PAPER);
        editor.setFont(font(BODY_SIZE, false));
        editor.setForeground(INK);
        editor.setCaretColor(INK);
        editor.setSelectionColor(SELECTED);
        editor.setBackground(SURFACE);
        editor.setLineWrap(true);
        editor.setWrapStyleWord(true);
        editor.setBorder(BorderFactory.createEmptyBorder(5, 0, 6, 0));
        editor.getAccessibleContext().setAccessibleName("汇入要求");
        for (int modifiers : new int[]{0, InputEvent.CTRL_DOWN_MASK}) {
            editor.registerKeyboardAction(event -> submit(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, modifiers), JComponent.WHEN_FOCUSED);
        }
        editor.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break");
        registerKeyboardAction(event -> { if (!busy) cancel.run(); }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        installDrop();
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { edited(); }
            @Override public void removeUpdate(DocumentEvent event) { edited(); }
            @Override public void changedUpdate(DocumentEvent event) { edited(); }
        });

        Theme.add(welcome, title, SPACING_MEDIUM);
        Theme.add(welcome, hint, 0);
        Theme.add(welcome, suggestions, 0);
        Theme.add(welcome, suggestion, 0);
        Theme.add(history, welcome, 0);
        Theme.add(history, messages, 0);
        Theme.add(history, responseContent, 0);
        Theme.add(history, responseActions, 0);
        Theme.add(history, review, 0);
        Theme.add(history, examples, 0);
        var reading = track();
        reading.weighty = 1;
        desk.add(history, reading);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(PAPER);
        scroll.getVerticalScrollBar().setUnitIncrement(22);
        styleScrollPane(scroll);
        var header = row(PAPER, FlowLayout.RIGHT);
        header.setBorder(BorderFactory.createEmptyBorder(4, SPACING_MEDIUM, 0, SPACING_MEDIUM));
        header.add(quietButton("新会话", event -> startNew.run()));
        add(header, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);

        var card = new Card(SURFACE, COMPOSER_RADIUS, true) {
            @Override Color outline() { return editor.isFocusOwner() ? AXIS_LINE : EDGE; }
        };
        editor.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { card.repaint(); }
            @Override public void focusLost(FocusEvent event) { card.repaint(); }
        });
        var prompt = new JScrollPane(editor);
        prompt.setBorder(null);
        prompt.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        prompt.getViewport().setBackground(SURFACE);
        styleScrollPane(prompt);
        card.add(prompt, BorderLayout.CENTER);
        var toolbar = new JPanel(new BorderLayout());
        toolbar.setOpaque(false);
        var options = row(SURFACE, FlowLayout.LEFT);
        options.setOpaque(false);
        var more = moreButton(event -> showOptions((JButton) event.getSource()));
        more.putClientProperty("quietBorder", Boolean.TRUE);
        more.getAccessibleContext().setAccessibleName("更多汇入操作");
        more.setToolTipText("更多汇入操作");
        options.add(more);
        options.add(agentMode);
        toolbar.add(options, BorderLayout.WEST);
        var send = row(SURFACE, FlowLayout.RIGHT);
        send.setOpaque(false);
        send.add(primary);
        toolbar.add(send, BorderLayout.EAST);
        card.add(toolbar, BorderLayout.SOUTH);
        agentMode.addActionListener(event -> {
            if (agentMode.isSelected() && !configured) {
                agentMode.setSelected(false);
                configure.run();
                agentMode.setSelected(configured);
            }
            controls();
            refreshExamples();
        });
        Theme.add(composer, card, 0);
        dock.setBackground(PAPER);
        dock.setBorder(BorderFactory.createEmptyBorder(SPACING_SMALL, 0, WorkbenchPages.SCROLL_CLEARANCE + 7, 0));
        dock.add(composer, track());
        add(dock, BorderLayout.SOUTH);
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { fit(); }
        });
        scroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { fit(); }
        });
        presentation(false);
        redraw();
    }

    Context context() { return context; }
    String text() { return editor.getText(); }

    void open(Context next, String display, String initial) {
        boolean same = context != null && context.key().equals(next.key());
        boolean explicit = initial != null && !initial.isEmpty() && (!same || !initial.equals(text()));
        if (!same) {
            remember();
            var draft = drafts.get(next.key());
            conversation = draft == null ? new IntakeConversation() : draft.conversation();
            setText(draft == null ? next.general() ? InstructionPlan.INTAKE_EXAMPLE : "" : draft.text());
        }
        if (explicit) setText(initial);
        if (!same || explicit || !Objects.equals(context, next)) {
            revision++;
            active = null;
            notice = "";
            clearReview();
            responseActions.removeAll();
            responseContent.removeAll();
        }
        context = next;
        title.setText(display);
        title.setToolTipText(next.general() ? null : display);
        editor.repaint();
        controls();
        redraw();
        followEnd();
    }

    boolean canStandby() {
        return !busy && active == null && drafts.isEmpty() && conversation.isEmpty() && deferred == null
                && (context == null || text().isBlank() || text().equals(InstructionPlan.INTAKE_EXAMPLE));
    }

    private void remember() {
        if (context == null) return;
        drafts.remove(context.key());
        drafts.put(context.key(), new Draft(text(), conversation));
        if (drafts.size() > 8) drafts.pollFirstEntry();
    }

    void guidance(String message, List<Shortcut> actions) {
        this.shortcuts = List.copyOf(actions);
        hint(message);
        refreshExamples();
    }

    private void refreshExamples() {
        suggestions.removeAll();
        if (context != null && context.general()) {
            for (var example : app.easyddl.core.IntakeExamples.composer(agentEnabled())) {
                var option = quietButton(example.label(), event -> {
                    fill(example.text());
                    if (example.text().startsWith(app.easyddl.core.IntakeExamples.PASTE_PLACEHOLDER)) {
                        editor.select(0, app.easyddl.core.IntakeExamples.PASTE_PLACEHOLDER.length());
                    }
                });
                option.setBackground(RAIL);
                option.setForeground(INK);
                option.setFont(font(CAPTION_SIZE, false));
                suggestions.add(option);
            }
        }
        suggestions.setVisible(suggestions.getComponentCount() > 0);
        suggestions.revalidate();
        suggestions.repaint();
    }

    void hint(String message) {
        hint.setText(message);
        hint.setVisible(!message.isBlank());
    }

    void suggestion(String message, Runnable inspect, Runnable keep) {
        suggestion.removeAll();
        suggestion.setVisible(message != null && InstructionPlan.readyForSuggestions(text()));
        if (message == null) return;
        var summary = note(12, MUTED);
        summary.setText(message);
        Theme.add(suggestion, summary, 3);
        var options = row(PAPER, FlowLayout.LEFT);
        options.add(button(IntakeFeedback.REVIEW, false, event -> inspect.run()));
        options.add(button(IntakeFeedback.KEEP, false, event -> keep.run()));
        Theme.add(suggestion, options, 0);
    }

    private void showOptions(JButton anchor) {
        var menu = roundedMenu();
        for (var shortcut : shortcuts) {
            menu.add(menuAction(shortcut.label(), event -> shortcut.action().run()));
        }
        menu.add(menuAction("配置模型", event -> configure.run()));
        menu.show(anchor, 0, -menu.getPreferredSize().height - 6);
    }

    void presentation(boolean configured) {
        this.configured = configured;
        if (!configured) agentMode.setSelected(false);
        controls();
        refreshExamples();
    }

    void feedback(String message, boolean offerSetup) {
        answer(message == null ? "暂时无法处理这条要求。" : message, offerSetup
                ? List.of(new Shortcut("配置模型", configure)) : List.of());
    }

    void answer(String message) { answer(message, List.of()); }

    void answer(String message, List<Shortcut> actions) { answer(message, null, actions); }

    void answer(String message, Component content, List<Shortcut> actions) {
        if (message == null || message.isBlank()) return;
        if (active == null) notice = message;
        else conversation.reply(message);
        setResponse(content, actions);
    }

    /** Keep the saved rule and its next steps in the same turn, also on return from a login. */
    void connections(String message, Component form) {
        if (conversation.isEmpty()) notice = message;
        else {
            notice = "";
            conversation.reply(message);
        }
        setResponse(form, List.of());
    }

    private void setResponse(Component content, List<Shortcut> actions) {
        responseActions.removeAll();
        responseContent.removeAll();
        if (content != null) Theme.add(responseContent, content, 6);
        for (var action : actions) responseActions.add(button(action.label(), false, event -> action.action().run()));
        redraw();
        followEnd();
    }

    void busy(boolean active) {
        busy = active;
        editor.setEditable(!active);
        controls();
        redraw();
        if (active) followEnd();
    }

    void fill(String value) {
        editor.setText(value);
        editor.setCaretPosition(editor.getDocument().getLength());
        focusEditor();
    }

    /** Dropping text or a readable transcript inserts it at the caret instead of replacing a draft. */
    private void installDrop() {
        new DropTarget(editor, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
            @Override public void dragOver(DropTargetDragEvent event) {
                if (accepts(event.getTransferable())) event.acceptDrag(DnDConstants.ACTION_COPY);
                else event.rejectDrag();
            }

            @Override public void drop(DropTargetDropEvent event) {
                if (busy) {
                    event.rejectDrop();
                    feedback("正在处理上一条要求，完成后再拖入。", false);
                    return;
                }
                try {
                    var transfer = event.getTransferable();
                    if (transfer.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        event.acceptDrop(DnDConstants.ACTION_COPY);
                        var files = (List<?>) transfer.getTransferData(DataFlavor.javaFileListFlavor);
                        String text = files.stream().filter(File.class::isInstance).map(File.class::cast)
                                .filter(file -> file.isFile() && file.length() <= 2_000_000L)
                                .map(IntakePage::readText).filter(Objects::nonNull)
                                .collect(Collectors.joining("\n\n"));
                        if (text.isBlank()) {
                            event.dropComplete(false);
                            feedback("拖入的文件没有可读取的文本。", false);
                        } else {
                            insert(text);
                            event.dropComplete(true);
                        }
                    } else if (transfer.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                        event.acceptDrop(DnDConstants.ACTION_COPY);
                        insert((String) transfer.getTransferData(DataFlavor.stringFlavor));
                        event.dropComplete(true);
                    } else {
                        event.rejectDrop();
                    }
                } catch (Exception unavailable) {
                    event.dropComplete(false);
                    feedback("无法读取拖入的内容，可以直接粘贴文本。", false);
                }
            }

            private boolean accepts(java.awt.datatransfer.Transferable transfer) {
                return transfer != null && (transfer.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
                        || transfer.isDataFlavorSupported(DataFlavor.stringFlavor));
            }
        });
    }

    private void insert(String dropped) {
        if (dropped == null || dropped.isBlank()) return;
        int caret = editor.getCaretPosition();
        try {
            editor.getDocument().insertString(caret, dropped, null);
        } catch (javax.swing.text.BadLocationException unavailable) {
            editor.append(dropped);
        }
        editor.setCaretPosition(Math.min(editor.getDocument().getLength(), caret + dropped.length()));
        focusEditor();
    }

    private static String readText(File file) {
        try {
            return Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return null;
        }
    }

    void focusEditor() {
        SwingUtilities.invokeLater(() -> { if (editor.isShowing()) editor.requestFocusInWindow(); });
    }

    private Runnable deferred;

    void resume() {
        var ready = deferred;
        deferred = null;
        if (ready != null) SwingUtilities.invokeLater(ready);
        focusEditor();
    }

    void deliver(Submission expected, Runnable show) {
        if (!current(expected)) return;
        if (isShowing()) show.run();
        else deferred = () -> deliver(expected, show);
    }

    boolean current(Submission expected) {
        return expected != null && expected == active && expected.revision() == revision && Objects.equals(expected.context(), context);
    }

    void review(Submission expected, String heading, IntakeOverview overview, Component evidence, Component recent, Runnable apply) {
        if (!current(expected)) return;
        clearReview();
        responseActions.removeAll();
        responseContent.removeAll();
        conversation.reply(PREVIEW_REPLY);
        var card = new Card(SURFACE, CARD_RADIUS, false);
        var caption = label("规则预览 · 待确认", BODY_SIZE, INK, true);
        caption.setToolTipText(heading);
        card.add(caption, BorderLayout.NORTH);
        card.add(overview == null ? evidence : overview(overview, evidence), BorderLayout.CENTER);
        var actions = row(SURFACE, FlowLayout.RIGHT);
        actions.add(button("继续调整", false, event -> {
            conversation.withdrawPreview(PREVIEW_REPLY);
            clearReview();
            fill(expected.text());
            redraw();
        }));
        actions.add(button("应用规则", true, event -> { if (current(expected)) apply.run(); }));
        card.add(actions, BorderLayout.SOUTH);
        Theme.add(review, card, 8);
        review.setVisible(true);
        composer.setVisible(false);
        dock.revalidate();
        if (recent != null) {
            var samples = new Card(SURFACE, CARD_RADIUS, false);
            samples.add(recent, BorderLayout.CENTER);
            examples.add(samples, BorderLayout.CENTER);
        }
        examples.setVisible(recent != null);
        redraw();
        SwingUtilities.invokeLater(() -> review.scrollRectToVisible(new Rectangle(0, 0, review.getWidth(), Math.min(320, review.getHeight()))));
    }

    private static JPanel overview(IntakeOverview overview, Component details) {
        var block = column(SURFACE);
        for (var field : overview.fields()) {
            var line = new JPanel(new BorderLayout(SPACING_LARGE, 0));
            line.setBackground(SURFACE);
            line.add(label(field.name(), BODY_SIZE, MUTED, false), BorderLayout.WEST);
            var value = note(BODY_SIZE, INK);
            value.setText(field.value());
            line.add(value, BorderLayout.CENTER);
            Theme.add(block, line, SPACING_SMALL);
        }
        if (!overview.note().isBlank()) {
            var hint = note(CAPTION_SIZE, MUTED);
            hint.setText(overview.note());
            Theme.add(block, hint, 3);
        }
        details.setVisible(false);
        var disclosure = quietButton("查看规则明细", null);
        disclosure.setFont(font(CAPTION_SIZE, false));
        disclosure.addActionListener(event -> {
            boolean show = !details.isVisible();
            details.setVisible(show);
            disclosure.setText(show ? "收起规则明细" : "查看规则明细");
            block.revalidate();
            block.repaint();
        });
        Theme.add(block, disclosure, 0);
        Theme.add(block, details, 0);
        return block;
    }

    void applied(Submission expected, String message) {
        if (!current(expected)) return;
        clearReview();
        answer(message);
        active = null;
        focusEditor();
    }

    void staleReview(String message) {
        clearReview();
        answer(message);
    }

    void discard() {
        if (context != null) {
            setText("");
            remember();
        }
        context = null;
        active = null;
        revision++;
        deferred = null;
        clearReview();
        controls();
    }

    void newConversation() {
        discard();
        drafts.clear();
        conversation.clear();
        notice = "";
        responseActions.removeAll();
        responseContent.removeAll();
        setText("");
        busy(false);
    }

    private void setText(String value) {
        changing = true;
        editor.setText(value);
        editor.setCaretPosition(editor.getDocument().getLength());
        changing = false;
    }

    private void edited() {
        if (changing) return;
        if (review.isVisible()) conversation.withdrawPreview(PREVIEW_REPLY);
        revision++;
        active = null;
        deferred = null;
        clearReview();
        if (!text().isBlank()) suggestion.setVisible(false);
        controls();
    }

    private void controls() {
        boolean enabled = !busy && context != null && !text().isBlank();
        String action = agentEnabled() ? "发送" : "处理";
        if (busy) action = active != null && active.agent() ? "发送中…" : "处理中…";
        primary.setText(action);
        primary.setEnabled(enabled);
        agentMode.setEnabled(!busy);
        agentMode.setToolTipText(configured ? "向所配置的模型服务发送处理所需的事项摘要。" : "配置模型以启用 Agent");
    }

    private boolean agentEnabled() { return configured && agentMode.isSelected(); }

    private void submit() {
        if (!primary.isEnabled()) return;
        if (!sendGuard.begin("intake:send")) return;
        try {
            String message = text().strip();
            int limit = context.target() == null ? 1000 : 200;
            if (message.length() > limit) { feedback("请输入 1 至 " + limit + " 字的要求。", false); return; }
            clearReview();
            responseActions.removeAll();
            responseContent.removeAll();
            notice = "";
            conversation.send(message);
            setText("");
            active = new Submission(context, message, agentEnabled(), ++revision);
            controls();
            redraw();
            followEnd();
            submit.accept(active);
        } finally {
            sendGuard.end("intake:send");
        }
    }

    private void clearReview() {
        review.removeAll();
        review.setVisible(false);
        composer.setVisible(true);
        dock.revalidate();
        examples.removeAll();
        examples.setVisible(false);
        desk.revalidate();
        desk.repaint();
    }

    private void redraw() {
        boolean empty = conversation.isEmpty();
        welcome.setVisible(empty);
        var layout = (GridBagLayout) desk.getLayout();
        var reading = layout.getConstraints(history);
        reading.anchor = empty ? GridBagConstraints.SOUTH : GridBagConstraints.NORTH;
        layout.setConstraints(history, reading);
        messages.removeAll();
        var turns = conversation.turns();
        for (var turn : turns) {
            Theme.add(messages, messageBubble(turn.message(), true), SPACING_MEDIUM);
            boolean inlinePreview = turn == turns.getLast() && review.isVisible() && PREVIEW_REPLY.equals(turn.reply());
            if (!turn.reply().isEmpty() && !inlinePreview) Theme.add(messages, messageBubble(turn.reply(), false), SPACING_LARGE);
        }
        if (!notice.isBlank()) Theme.add(messages, messageBubble(notice, false), 10);
        if (busy) Theme.add(messages, label("正在处理…", 12, MUTED, false), 12);
        desk.revalidate();
        desk.repaint();
    }

    private Component messageBubble(String text, boolean sent) {
        var row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        var bubble = new Card(sent ? RAIL : SURFACE, CARD_RADIUS, false);
        bubble.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        int limit = sent ? Math.min(515, columnWidth * 3 / 4) : Math.min(620, columnWidth - 40);
        var plain = note(BODY_SIZE, BODY);
        plain.setText(text);
        plain.setLineWrap(false);
        int unwrappedWidth = plain.getPreferredSize().width + 12;
        plain.setLineWrap(true);
        int width = Math.min(limit, Math.max(40, unwrappedWidth));
        var content = sent ? plain : formattedReply(text);
        content.setFocusable(true);
        content.setSize(width, Short.MAX_VALUE);
        content.setPreferredSize(new Dimension(width, content.getPreferredSize().height));
        bubble.add(content);
        row.add(bubble, sent ? BorderLayout.EAST : BorderLayout.WEST);
        return row;
    }

    private static javax.swing.JEditorPane formattedReply(String text) {
        var view = new javax.swing.JEditorPane();
        var kit = new javax.swing.text.html.HTMLEditorKit();
        var css = new javax.swing.text.html.StyleSheet();
        css.addStyleSheet(kit.getStyleSheet());
        kit.setStyleSheet(css);
        var reading = font(BODY_SIZE, false);
        css.addRule("body {margin: 0; font-family: '" + reading.getFamily() + "'; font-size: " + BODY_SIZE
                + "pt; color: " + app.easyddl.core.CustomAppearance.hex(BODY.getRGB()) + "}");
        css.addRule("a {color: " + app.easyddl.core.CustomAppearance.hex(ACCENT_TEXT.getRGB()) + "}");
        css.addRule("p {margin-top: 0; margin-bottom: 4px}");
        view.setEditorKit(kit);
        view.setText("<html><body>" + AgentMarkdown.html(text) + "</body></html>");
        view.setCaretPosition(0);
        view.setEditable(false);
        view.setOpaque(false);
        view.setBorder(null);
        view.addHyperlinkListener(event -> {
            if (event.getEventType() != javax.swing.event.HyperlinkEvent.EventType.ACTIVATED) return;
            var link = AgentMarkdown.webLink(event.getDescription());
            if (link == null || !java.awt.Desktop.isDesktopSupported()) return;
            try { java.awt.Desktop.getDesktop().browse(link); }
            catch (java.io.IOException | UnsupportedOperationException unavailable) { java.awt.Toolkit.getDefaultToolkit().beep(); }
        });
        return view;
    }

    private void fit() {
        int available = scroll.getViewport().getWidth();
        if (available <= 0) return;
        int width = Math.max(250, Math.min(Theme.style().readingWidth(720), available - 44));
        if (columnWidth == width) return;
        columnWidth = width;
        for (var column : List.of(history, composer)) column.revalidate();
        redraw();
        revalidate();
    }

    private void followEnd() {
        SwingUtilities.invokeLater(() -> {
            var vertical = scroll.getVerticalScrollBar();
            vertical.setValue(vertical.getMaximum());
        });
    }

    private static GridBagConstraints track() {
        var layout = new GridBagConstraints();
        layout.anchor = GridBagConstraints.NORTH;
        return layout;
    }

    private static JTextArea note(int size, Color ink) {
        var view = new JTextArea();
        view.setFont(font(size, false));
        view.setForeground(ink);
        view.setOpaque(false);
        view.setEditable(false);
        view.setFocusable(false);
        view.setLineWrap(true);
        view.setWrapStyleWord(true);
        view.setBorder(null);
        return view;
    }

    private final class Column extends JPanel {
        Column() {
            setLayout(new javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS));
            setBackground(PAPER);
        }

        @Override public Dimension getPreferredSize() {
            return new Dimension(columnWidth, super.getPreferredSize().height);
        }
    }

    private static class Card extends JPanel {
        private final Color color;
        private final int radius;
        private final boolean elevated;
        Card(Color color, int radius, boolean elevated) {
            super(new BorderLayout(0, SPACING_SMALL));
            this.color = color;
            this.radius = radius;
            this.elevated = elevated;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(SPACING_MEDIUM, SPACING_LARGE, SPACING_MEDIUM, SPACING_LARGE));
        }
        Color outline() { return color == RAIL ? null : EDGE; }
        @Override protected void paintComponent(Graphics canvas) {
            int height = getHeight() - (elevated ? 3 : 0);
            if (elevated) {
                paintRounded(canvas, 0, 3, getWidth(), height, radius, new Color(0, 0, 0, 12), null);
            }
            paintRounded(canvas, 0, 0, getWidth(), height, radius, color, outline());
            super.paintComponent(canvas);
        }
    }

    private static final class Desk extends JPanel implements Scrollable {
        Desk() {
            super(new GridBagLayout());
            setBackground(PAPER);
            setBorder(BorderFactory.createEmptyBorder(28, 0, SPACING_LARGE, 0));
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return getParent() != null && getPreferredSize().height <= getParent().getHeight(); }
        @Override public int getScrollableUnitIncrement(Rectangle area, int direction, int step) { return 22; }
        @Override public int getScrollableBlockIncrement(Rectangle area, int direction, int step) { return Math.max(22, area.height - 22); }
    }
}
