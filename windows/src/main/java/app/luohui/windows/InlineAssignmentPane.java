package app.luohui.windows;

import app.luohui.core.CourseChecks;
import app.luohui.core.CourseLinks;

import java.awt.BorderLayout;
import java.awt.Canvas;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

final class InlineAssignmentPane extends JPanel {
    private static final int MAX_SESSIONS = 8;
    private final Path directory;
    private final ZoneId zone;
    private final Consumer<String> message;
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<String, AssignmentDraftForm> drafts = new LinkedHashMap<>();
    private final CardLayout cards = new CardLayout();
    private final Canvas form = new Canvas();
    private final JLabel caption = Theme.label("", 14, Theme.INK, true);
    private Session active;
    private String selectedKey;
    private final Timer resize = new Timer(35, event -> transmit(active, "resize"));

    InlineAssignmentPane(Component details, Path directory, ZoneId zone, Consumer<String> message) {
        super();
        this.directory = directory;
        this.zone = zone;
        this.message = message;
        setLayout(cards);
        add(details, "summary");
        var work = new JPanel(new BorderLayout() {
            @Override public void layoutContainer(Container parent) {
                super.layoutContainer(parent);
                clearFloatingNavigation(parent);
            }
        });
        work.setBackground(Theme.SURFACE);
        var header = new JPanel(new BorderLayout(12, 0));
        header.setBackground(Theme.SURFACE);
        header.setBorder(BorderFactory.createEmptyBorder(5, 12, 5, 4));
        header.add(caption, BorderLayout.CENTER);
        header.add(Theme.button("事项摘要", false, event -> {
            if (confirmLeave()) summary();
        }), BorderLayout.EAST);
        work.add(header, BorderLayout.NORTH);
        form.setBackground(Theme.SURFACE);
        form.getAccessibleContext().setAccessibleName("官方作答页");
        form.setFocusable(true);
        work.add(form, BorderLayout.CENTER);
        add(work, "assignment");

        resize.setRepeats(false);
        form.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { resize.restart(); }
            @Override public void componentMoved(ComponentEvent event) { resize.restart(); }
        });
        form.addHierarchyBoundsListener(new java.awt.event.HierarchyBoundsAdapter() {
            @Override public void ancestorMoved(java.awt.event.HierarchyEvent event) { resize.restart(); }
            @Override public void ancestorResized(java.awt.event.HierarchyEvent event) { resize.restart(); }
        });
        form.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { transmit(active, "focus"); }
        });
    }

    private void clearFloatingNavigation(Container parent) {
        if (!(SwingUtilities.getAncestorOfClass(WorkbenchPages.class, parent) instanceof WorkbenchPages pages)) return;
        for (var component : pages.getComponentsInLayer(JLayeredPane.PALETTE_LAYER)) {
            if (!(component instanceof FloatingNavigation dock) || !dock.isVisible()) continue;
            var dockBounds = SwingUtilities.convertRectangle(dock.getParent(), dock.getBounds(), parent);
            var formBounds = form.getBounds();
            if (!formBounds.intersects(dockBounds)) continue;
            form.setBounds(formBounds.x, formBounds.y, formBounds.width, Math.max(0, dockBounds.y - formBounds.y));
        }
    }

    boolean select(String link, String title, Consumer<DesktopInbox.WorkDetail> detail,
                Consumer<CourseChecks.Receipt> receipt, Runnable pending) {
        String key = CourseLinks.assignmentKey(link);
        if (key == null) { summary(); return false; }
        if (active != null && active.key.equals(key)) return true;
        transmit(active, "hide");
        active = null;
        var session = sessions.get(key);
        if (session == null && sessions.size() >= MAX_SESSIONS) { summary(); return false; }

        caption.setText(title);
        caption.setToolTipText(title);
        cards.show(this, "assignment");
        if (session == null) {
            long window = AssignmentHost.window(form);
            if (window == 0) { summary(); return false; }
            try {
                var process = ChaoxingConnect.openInlineAssignment(directory, link, window);
                session = new Session(key, process);
                sessions.put(key, session);
                observe(session, link, detail, receipt, pending);
            } catch (IOException unavailable) {
                summary();
                return false;
            }
        }
        active = session;
        send(session, "show");
        var form = drafts.get(key);
        if (active == session && form != null && form.dirty() && session.transfer == null) {
            var draft = form.draft();
            session.transfer = draft;
            String json = new org.json.JSONObject().put("text", draft.text()).put("files", new org.json.JSONArray(draft.files())).toString();
            send(session, "draft " + java.util.Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));
        }
        resize.restart();
        return active == session;
    }

    void followSelection(String link) {
        selectedKey = CourseLinks.assignmentKey(link);
        if (active != null && !active.key.equals(selectedKey)) summary();
        drafts.entrySet().removeIf(entry -> !entry.getKey().equals(selectedKey) && !entry.getValue().dirty());
    }

    AssignmentDraftForm localDraft(String link, Runnable action) {
        String key = CourseLinks.assignmentKey(link);
        var draft = drafts.computeIfAbsent(key, ignored -> new AssignmentDraftForm());
        draft.action(action);
        return draft;
    }

    boolean hasLocalDraft(String link) {
        var entry = drafts.get(CourseLinks.assignmentKey(link));
        return entry != null && entry.dirty();
    }

    void showing(boolean visible) {
        transmit(active, visible ? "show" : "hide");
        if (visible && active != null) resize.restart();
        else resize.stop();
    }

    boolean confirmLeave() {
        var draft = drafts.get(selectedKey);
        return (active == null || !active.dirty) && (draft == null || !draft.dirty())
                || confirm("返回这项作业后可以继续编辑当前草稿。", "离开作答页");
    }

    boolean confirmExit(boolean separateWindowDirty) {
        return !separateWindowDirty && sessions.values().stream().noneMatch(session -> session.dirty)
                && drafts.values().stream().noneMatch(AssignmentDraftForm::dirty)
                || confirm("退出 EasyDDL 会丢失尚未保存的答案和附件。", "退出 EasyDDL");
    }

    private boolean confirm(String explanation, String leave) {
        Object[] choices = {"继续作答", leave};
        return JOptionPane.showOptionDialog(this, explanation, "作答未保存", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, choices, choices[0]) == 1;
    }

    void summary() {
        var previous = active;
        active = null;
        transmit(previous, "hide");
        cards.show(this, "summary");
    }

    private void observe(Session session, String link, Consumer<DesktopInbox.WorkDetail> detail,
                         Consumer<CourseChecks.Receipt> receipt, Runnable pending) {
        Thread.ofVirtual().name("easyddl-inline-assignment").start(() -> {
            try {
                ChaoxingConnect.readAssignmentOutput(link, zone, session.process, detail, receipt, event -> SwingUtilities.invokeLater(() -> {
                    if (sessions.get(session.key) != session) return;
                    switch (event) {
                        case "WORK_READY" -> { if (active == session) message.accept(""); }
                        case "WORK_LOGIN" -> { if (active == session) message.accept("请在作答区内完成课程平台登录。"); }
                        case "WORK_RETURN" -> pending.run();
                        case "WORK_DRAFT_DIRTY" -> session.dirty = true;
                        case "WORK_DRAFT_CLEAN" -> session.dirty = false;
                        case "WORK_NATIVE_DRAFT_READY" -> {
                            var draft = drafts.get(session.key);
                            if (draft != null && session.transfer != null) draft.transferred(session.transfer);
                            session.transfer = null;
                            if (active == session) message.accept("草稿已带入，请在作答页确认暂存或提交。");
                        }
                        case "WORK_NATIVE_DRAFT_UNAVAILABLE" -> {
                            session.transfer = null;
                            if (active == session) message.accept("当前作答页需要先核对题目或已有答案。事项摘要里的草稿已保留。");
                        }
                        case "WORK_STALE" -> {
                            if (active == session) message.accept("作业入口需要更新，可以同步课程后重试。");
                            remove(session);
                            pending.run();
                        }
                        case "WORK_ERROR", "WORK_INTERRUPTED" -> failed(session);
                        case "WORK_FOCUS_NEXT" -> { if (active == session) form.transferFocus(); }
                        case "WORK_FOCUS_PREVIOUS" -> { if (active == session) form.transferFocusBackward(); }
                    }
                }));
            } finally {
                SwingUtilities.invokeLater(() -> failed(session));
            }
        });
    }

    private void transmit(Session session, String command) {
        if (session != null) send(session, command);
    }

    private void send(Session session, String command) {
        try {
            var input = session.process.getOutputStream();
            input.write((command + '\n').getBytes(StandardCharsets.US_ASCII));
            input.flush();
        } catch (IOException unavailable) { failed(session); }
    }

    private void failed(Session session) {
        if (sessions.get(session.key) != session) return;
        if (active == session) message.accept(session.dirty ? "内嵌作答已中断，未保存的草稿已丢失。" : "内嵌作答已中断，可以在新窗口打开。");
        remove(session);
    }

    private void remove(Session session) {
        if (!sessions.remove(session.key, session)) return;
        if (active == session) {
            active = null;
            cards.show(this, "summary");
        }
        closeInput(session);
    }

    void close() {
        resize.stop();
        active = null;
        sessions.values().forEach(InlineAssignmentPane::closeInput);
        sessions.clear();
        drafts.clear();
    }

    private static void closeInput(Session session) {
        try { session.process.getOutputStream().close(); }
        catch (IOException unavailable) { /* The helper may already have exited. */ }
    }

    private static final class Session {
        final String key;
        final Process process;
        boolean dirty;
        AssignmentDraftForm.Draft transfer;

        Session(String key, Process process) {
            this.key = key;
            this.process = process;
        }
    }
}
