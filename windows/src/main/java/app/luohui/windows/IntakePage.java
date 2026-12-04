package app.luohui.windows;

import app.luohui.core.AgendaSelection;
import app.luohui.core.DeadlineEdit;
import app.luohui.core.IntakeFeedback;
import app.luohui.core.InstructionPlan;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import static app.luohui.windows.Theme.*;

final class IntakePage extends JPanel {
    record Context(DeadlineEdit.Target target, AgendaSelection.Ref scope) {
        boolean general() { return target == null && scope == null; }
        private DraftKey key() { return new DraftKey(target == null ? scope : target.ref(), target != null); }
    }

    private record DraftKey(AgendaSelection.Ref ref, boolean deadline) {}
    record Submission(Context context, String text, boolean remote, boolean agent, long revision) {}
    record Shortcut(String label, Runnable action) {}

    private final Consumer<Submission> submit;
    private final JTextArea editor = new JTextArea(5, 37) {
        @Override protected void paintComponent(Graphics canvas) {
            super.paintComponent(canvas);
            if (getDocument().getLength() != 0) return;
            var g = (Graphics2D) canvas.create();
            g.setColor(MUTED);
            g.setFont(getFont());
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            String placeholder = context != null && context.target() != null ? "写下新的截止时间"
                    : context != null && context.scope() != null ? "继续问这项事项" : "写下你的汇入要求";
            var insets = getInsets();
            int width = getWidth() - insets.left - insets.right;
            if (width > 0) {
                var text = new java.text.AttributedString(placeholder);
                text.addAttribute(java.awt.font.TextAttribute.FONT, getFont());
                var lines = new java.awt.font.LineBreakMeasurer(text.getIterator(), g.getFontRenderContext());
                float y = insets.top;
                while (lines.getPosition() < placeholder.length()) {
                    var line = lines.nextLayout(width);
                    y += line.getAscent();
                    line.draw(g, insets.left, y);
                    y += line.getDescent() + line.getLeading();
                }
            }
            g.dispose();
        }
    };
    private final JLabel title = label("", 24, INK, true);
    private final JTextArea hint = note();
    private final JTextArea feedback = note();
    private final JLabel mode = label("", 12, MUTED, false);
    private final JCheckBox agentMode = new JCheckBox("事项助手");
    private final JPanel shortcuts = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    private final JPanel suggestion = column(PAPER);
    private final JPanel setup = row(PAPER, FlowLayout.LEFT);
    private final JButton primary = button("本地处理", true, event -> submit(true));
    private final JButton local = button("本地处理", false, event -> submit(false));
    private final WidthPanel composer = new WidthPanel();
    private final WidthPanel review = new WidthPanel();
    private final JPanel examples = new JPanel(new BorderLayout());
    private final Desk desk = new Desk();
    private final JScrollPane scroll = new JScrollPane(desk);
    private final LinkedHashMap<DraftKey, String> drafts = new LinkedHashMap<>();
    private Context context;
    private long revision;
    private boolean changing, configured, busy, sideBySide;
    private boolean arranged;
    private Runnable deferred;

    IntakePage(Consumer<Submission> submit, Runnable cancel, Runnable configure) {
        super(new BorderLayout());
        this.submit = submit;
        setBackground(PAPER);
        editor.setFont(font(16, false));
        editor.setForeground(INK);
        editor.setCaretColor(INK);
        editor.setSelectionColor(SELECTED);
        editor.setBackground(SURFACE);
        editor.setLineWrap(true);
        editor.setWrapStyleWord(true);
        editor.setBorder(BorderFactory.createEmptyBorder(12, 0, 13, 0));
        editor.getAccessibleContext().setAccessibleName("汇入要求");
        editor.registerKeyboardAction(event -> submit(true),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { edited(); }
            @Override public void removeUpdate(DocumentEvent event) { edited(); }
            @Override public void changedUpdate(DocumentEvent event) { edited(); }
        });

        Theme.add(composer, title, 15);
        var card = new Card();
        var prompt = new JScrollPane(editor);
        prompt.setBorder(null);
        prompt.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        prompt.getViewport().setBackground(SURFACE);
        styleScrollPane(prompt);
        card.add(prompt, BorderLayout.CENTER);
        var toolbar = row(SURFACE, FlowLayout.RIGHT);
        toolbar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, EDGE));
        toolbar.add(button("取消", false, event -> cancel.run()));
        toolbar.add(local);
        toolbar.add(primary);
        card.add(toolbar, BorderLayout.SOUTH);
        Theme.add(composer, card, 10);
        var tools = new JPanel(new BorderLayout());
        tools.setOpaque(false);
        shortcuts.setOpaque(false);
        tools.add(shortcuts, BorderLayout.CENTER);
        mode.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 3));
        agentMode.setOpaque(false);
        agentMode.setFont(font(12, false));
        agentMode.setForeground(MUTED);
        agentMode.setFocusable(false);
        agentMode.setVisible(false);
        agentMode.setToolTipText("向所配置的模型服务发送处理所需的事项摘要。");
        agentMode.addActionListener(event -> controls());
        var modes = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        modes.setOpaque(false);
        modes.add(agentMode);
        modes.add(mode);
        tools.add(modes, BorderLayout.EAST);
        Theme.add(composer, tools, 5);
        Theme.add(composer, hint, 4);
        feedback.setForeground(ACCENT_TEXT);
        Theme.add(composer, feedback, 4);
        setup.add(button("配置模型", false, event -> configure.run()));
        Theme.add(composer, setup, 0);
        Theme.add(composer, suggestion, 0);
        examples.setOpaque(false);
        examples.setVisible(false);
        Theme.add(composer, examples, 0);
        feedback.setVisible(false);
        setup.setVisible(false);
        suggestion.setVisible(false);
        review.setVisible(false);

        desk.setBackground(PAPER);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(PAPER);
        scroll.getVerticalScrollBar().setUnitIncrement(22);
        styleScrollPane(scroll);
        scroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { arrange(); }
        });
        add(scroll, BorderLayout.CENTER);
        presentation(false);
        arrange();
    }

    Context context() { return context; }
    String text() { return editor.getText(); }

    void open(Context next, String display, String initial) {
        boolean same = context != null && context.key().equals(next.key());
        boolean explicit = initial != null && !initial.isEmpty();
        boolean replace = !same || explicit && !initial.equals(text());
        if (replace) {
            remember();
            var value = explicit ? initial : drafts.getOrDefault(next.key(), next.general() ? InstructionPlan.INTAKE_EXAMPLE : "");
            changing = true;
            editor.setText(value);
            editor.setCaretPosition(editor.getDocument().getLength());
            changing = false;
        }
        if (replace || !Objects.equals(context, next)) {
            revision++;
            deferred = null;
            clearReview();
            feedback("", false);
        }
        context = next;
        title.setText(display);
        title.setToolTipText(next.general() ? null : display);
        editor.repaint();
        controls();
    }

    private void remember() {
        if (context == null) return;
        drafts.remove(context.key());
        drafts.put(context.key(), text());
        if (drafts.size() > 8) drafts.pollFirstEntry();
    }

    void guidance(String message, List<Shortcut> actions) {
        hint(message);
        shortcuts.removeAll();
        for (var action : actions) shortcuts.add(button(action.label(), false, event -> action.action().run()));
        shortcuts.revalidate();
        shortcuts.repaint();
    }

    void hint(String message) {
        hint.setText(message);
        hint.setVisible(!message.isBlank());
    }

    void suggestion(String message, Runnable inspect, Runnable keep) {
        suggestion.removeAll();
        suggestion.setVisible(message != null && InstructionPlan.readyForSuggestions(text()));
        if (message == null) return;
        var summary = note();
        summary.setText(message);
        Theme.add(suggestion, summary, 3);
        var options = row(PAPER, FlowLayout.LEFT);
        options.add(button(IntakeFeedback.REVIEW, false, event -> inspect.run()));
        options.add(button(IntakeFeedback.KEEP, false, event -> keep.run()));
        Theme.add(suggestion, options, 0);
    }

    void presentation(boolean configured) {
        boolean newlyConfigured = configured && !this.configured;
        this.configured = configured;
        local.setVisible(configured);
        agentMode.setVisible(configured);
        if (!configured) agentMode.setSelected(false);
        mode.setText(configured ? "模型已配置" : "本地处理可用");
        if (newlyConfigured && setup.isVisible()) feedback("", false);
        controls();
    }

    void feedback(String message, boolean offerSetup) {
        if (message == null) message = "暂时无法处理这条要求。";
        feedback.setText(message);
        feedback.setVisible(!message.isBlank());
        setup.setVisible(offerSetup);
        mode.setVisible(!offerSetup);
    }

    void answer(String message) {
        String value = message == null ? "" : message;
        feedback.setText(value);
        feedback.setVisible(!value.isBlank());
        setup.setVisible(false);
        mode.setVisible(true);
        arrange();
    }

    void busy(boolean active) {
        busy = active;
        editor.setEditable(!active);
        controls();
    }

    void fill(String value) {
        editor.setText(value);
        editor.setCaretPosition(editor.getDocument().getLength());
        focusEditor();
    }

    void focusEditor() {
        SwingUtilities.invokeLater(() -> { if (isShowing()) editor.requestFocusInWindow(); });
    }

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
        return expected != null && expected.revision() == revision && Objects.equals(expected.context(), context);
    }

    void review(Submission expected, String heading, Component evidence, Component recent, Runnable apply) {
        if (!current(expected)) return;
        review.removeAll();
        var card = new Card();
        var header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        var caption = label("规则预览", 17, INK, true);
        caption.setToolTipText(heading);
        header.add(caption, BorderLayout.CENTER);
        header.add(label("待确认", 11, ACCENT_TEXT, true), BorderLayout.EAST);
        card.add(header, BorderLayout.NORTH);
        card.add(evidence, BorderLayout.CENTER);
        var actions = row(SURFACE, FlowLayout.RIGHT);
        actions.add(button("继续调整", false, event -> { clearReview(); focusEditor(); }));
        actions.add(button("应用规则", true, event -> { if (current(expected)) apply.run(); }));
        card.add(actions, BorderLayout.SOUTH);
        Theme.add(review, card, 0);
        review.setVisible(true);
        examples.removeAll();
        if (recent != null) examples.add(recent, BorderLayout.CENTER);
        examples.setVisible(recent != null);
        feedback("", false);
        arrange();
        review.revalidate();
        SwingUtilities.invokeLater(() -> { if (!sideBySide && review.isShowing()) review.scrollRectToVisible(new Rectangle(review.getSize())); });
    }

    void applied(Submission expected, String message) {
        if (!current(expected)) return;
        var active = context;
        discard();
        context = active;
        controls();
        feedback(message, false);
    }

    void staleReview(String message) {
        clearReview();
        feedback(message, false);
    }

    void discard() {
        if (context != null) drafts.remove(context.key());
        changing = true;
        editor.setText("");
        changing = false;
        context = null;
        revision++;
        deferred = null;
        clearReview();
        feedback("", false);
        controls();
    }

    private void edited() {
        if (changing) return;
        revision++;
        deferred = null;
        clearReview();
        feedback("", false);
        if (!text().isBlank()) suggestion.setVisible(false);
        controls();
    }

    private void controls() {
        boolean enabled = !busy && context != null && !text().isBlank();
        primary.setText(busy ? "处理中…" : !configured ? "本地处理" : agentMode.isSelected() ? "询问助手" : "继续");
        mode.setText(!configured ? "本地处理可用" : agentMode.isSelected() ? "会向模型发送事项摘要" : "模型已配置");
        primary.setEnabled(enabled);
        local.setEnabled(enabled);
    }

    private void submit(boolean preferModel) {
        if (!primary.isEnabled()) return;
        clearReview();
        feedback("", false);
        boolean agent = preferModel && configured && agentMode.isSelected();
        submit.accept(new Submission(context, text(), preferModel && configured, agent, revision));
    }

    private void clearReview() {
        if (!review.isVisible()) return;
        review.removeAll();
        review.setVisible(false);
        examples.removeAll();
        examples.setVisible(false);
        arrange();
    }

    private void arrange() {
        int width = Math.max(300, scroll.getViewport().getWidth() - 60);
        boolean split = review.isVisible() && width >= 920;
        int reviewWidth = split ? Math.min(410, width / 2 - 12) : Math.min(720, width);
        int composeWidth = split ? Math.min(700, width - reviewWidth - 20) : Math.min(720, width);
        composer.width(composeWidth);
        review.width(reviewWidth);
        if (arranged && sideBySide == split) {
            desk.revalidate();
            desk.repaint();
            return;
        }
        arranged = true;
        sideBySide = split;
        desk.removeAll();
        var primary = new GridBagConstraints();
        primary.gridx = 0;
        primary.gridy = 0;
        primary.anchor = GridBagConstraints.NORTH;
        desk.add(composer, primary);
        var trailing = new GridBagConstraints();
        trailing.gridx = split ? 1 : 0;
        trailing.gridy = split ? 0 : 1;
        trailing.anchor = GridBagConstraints.NORTH;
        trailing.insets = new Insets(split ? title.getPreferredSize().height + 15 : 15, split ? 20 : 0, 0, 0);
        desk.add(review, trailing);
        var filler = new GridBagConstraints();
        filler.gridy = 2;
        filler.weighty = 1;
        var spacer = new JPanel();
        spacer.setOpaque(false);
        desk.add(spacer, filler);
        desk.revalidate();
        desk.repaint();
    }

    private static JTextArea note() {
        var view = new JTextArea();
        view.setFont(font(12, false));
        view.setForeground(MUTED);
        view.setOpaque(false);
        view.setEditable(false);
        view.setFocusable(false);
        view.setLineWrap(true);
        view.setWrapStyleWord(true);
        view.setBorder(null);
        return view;
    }

    private static final class Card extends JPanel {
        Card() {
            super(new BorderLayout(0, 8));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(16, 18, 11, 18));
        }
        @Override protected void paintComponent(Graphics canvas) {
            var g = (Graphics2D) canvas.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(SURFACE);
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 18, 18);
            g.setColor(EDGE);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 18, 18);
            g.dispose();
            super.paintComponent(canvas);
        }
    }

    private static final class WidthPanel extends JPanel {
        private int width = 700;
        WidthPanel() {
            setLayout(new javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS));
            setOpaque(false);
        }
        void width(int size) {
            if (width == size) return;
            width = size;
            revalidate();
        }
        @Override public Dimension getPreferredSize() {
            return new Dimension(width, super.getPreferredSize().height);
        }
    }

    private static final class Desk extends JPanel implements Scrollable {
        Desk() {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(28, 0, WorkbenchPages.SCROLL_CLEARANCE, 0));
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
        @Override public int getScrollableUnitIncrement(Rectangle area, int direction, int step) { return 22; }
        @Override public int getScrollableBlockIncrement(Rectangle area, int direction, int step) { return Math.max(22, area.height - 22); }
    }
}
