package app.easyddl.windows;

import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseLinks;

import java.awt.BorderLayout;
import java.awt.Canvas;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

final class InlineAssignmentPane extends JPanel {
    private static final int MAX_SESSIONS = 8;
    private final Path directory;
    private final ZoneId zone;
    private final Consumer<String> message;
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<String, AssignmentDraftForm> drafts = new LinkedHashMap<>();
    private final DesktopAssignmentDrafts local;
    private final java.util.concurrent.ExecutorService draftIo = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("easyddl-assignment-drafts").factory());
    private record Write(AssignmentDraftForm.Draft value) {}
    private final Map<String, Write> pendingWrites = new LinkedHashMap<>();
    private final Map<String, Write> latestWrites = new LinkedHashMap<>();
    private final Timer autosave = new Timer(350, event -> flushDrafts(null));
    private boolean closing;
    private final CardLayout cards = new CardLayout();
    private final Canvas form = new Canvas();
    private final JLabel caption = Theme.label("", 14, Theme.INK, true);
    private Session active;
    private Process preview;
    private String selectedKey;
    private String expandedArchive;
    private final Timer resize = new Timer(35, event -> control("resize"));

    InlineAssignmentPane(Component details, Path directory, ZoneId zone, Consumer<String> message) {
        super();
        this.directory = directory;
        this.zone = zone;
        this.message = message;
        local = new DesktopAssignmentDrafts(directory);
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
        header.add(Theme.button("事项摘要", false, event -> returnToSummary()), BorderLayout.EAST);
        work.add(header, BorderLayout.NORTH);
        form.setBackground(Theme.SURFACE);
        form.getAccessibleContext().setAccessibleName("官方作答页");
        form.setFocusable(true);
        work.add(form, BorderLayout.CENTER);
        add(work, "assignment");

        resize.setRepeats(false);
        autosave.setRepeats(false);
        form.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { resize.restart(); }
            @Override public void componentMoved(ComponentEvent event) { resize.restart(); }
        });
        form.addHierarchyBoundsListener(new java.awt.event.HierarchyBoundsAdapter() {
            @Override public void ancestorMoved(java.awt.event.HierarchyEvent event) { resize.restart(); }
            @Override public void ancestorResized(java.awt.event.HierarchyEvent event) { resize.restart(); }
        });
        form.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { control("focus"); }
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
                Consumer<CourseChecks.Receipt> receipt, LongPredicate submitted, Runnable pending, String action) {
        String key = CourseLinks.assignmentKey(link);
        if (key == null) { summary(); return false; }
        stopPreview();
        var summaryDraft = drafts.get(key);
        if (summaryDraft != null && summaryDraft.loading()) return false;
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
                observe(session, link, detail, receipt, submitted, pending);
            } catch (IOException unavailable) {
                summary();
                return false;
            }
        }
        active = session;
        send(session, "show");
        if (active == session && summaryDraft != null && summaryDraft.dirty() && session.transfer == null) {
            flushDrafts(null);
            var transfer = new DraftTransfer(UUID.randomUUID().toString(), summaryDraft.revision(), summaryDraft.draft());
            session.transfer = transfer;
            var draft = transfer.value();
            String json = new org.json.JSONObject().put("id", transfer.id()).put("text", draft.text())
                    .put("files", new org.json.JSONArray(draft.files())).put("action", action).toString();
            send(session, "draft " + java.util.Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));
        }
        resize.restart();
        return active == session;
    }

    void followSelection(String link) {
        String next = CourseLinks.assignmentKey(link);
        if (preview != null && !java.util.Objects.equals(next, selectedKey)) summary();
        selectedKey = next;
        if (expandedArchive != null && !expandedArchive.equals(selectedKey)) expandedArchive = null;
        if (active != null && !active.key.equals(selectedKey)) summary();
        drafts.entrySet().removeIf(entry -> !entry.getKey().equals(selectedKey) && !entry.getValue().dirty()
                && !entry.getValue().loading() && !pendingWrites.containsKey(entry.getKey()));
    }

    AssignmentDraftForm localDraft(String link, java.util.function.Consumer<String> action, Runnable original) {
        String key = CourseLinks.assignmentKey(link);
        var draft = drafts.computeIfAbsent(key, this::openDraft);
        draft.actions(action, original);
        return draft;
    }

    boolean canStandby() {
        return !closing && active == null && sessions.isEmpty() && preview == null && latestWrites.isEmpty() && pendingWrites.isEmpty()
                && drafts.values().stream().noneMatch(draft -> draft.dirty() || draft.loading());
    }

    boolean hasLocalDraft(String link) {
        String key = CourseLinks.assignmentKey(link);
        if (key == null) return false;
        var entry = drafts.get(key);
        return entry == null ? local.exists(key) : entry.dirty() || entry.loading();
    }

    JPanel archivedDraft(String link) {
        String key = CourseLinks.assignmentKey(link);
        if (key == null || !latestWrites.containsKey(key) && !local.exists(key) && !local.editorExists(key)) return null;
        var section = Theme.column(Theme.SURFACE);
        var contents = Theme.column(Theme.SURFACE);
        boolean open = key.equals(expandedArchive);
        contents.setVisible(open);
        var toggle = Theme.quietButton(open ? "收起本机草稿" : "本机草稿", event -> {
            boolean expand = !contents.isVisible();
            expandedArchive = expand ? key : null;
            contents.removeAll();
            contents.setVisible(expand);
            var button = (javax.swing.JButton) event.getSource();
            button.setText(expand ? "收起本机草稿" : "本机草稿");
            Theme.disclosure(button, expand);
            if (expand) readArchive(key, contents);
            section.revalidate();
            section.repaint();
        });
        Theme.disclosure(toggle, open);
        Theme.add(section, toggle, 5);
        Theme.add(section, contents, 0);
        if (open) readArchive(key, contents);
        return section;
    }

    private void readArchive(String key, JPanel contents) {
        var loading = Theme.label("正在读取本机草稿…", 12, Theme.MUTED, false);
        Theme.add(contents, loading, 0);
        var current = latestWrites.get(key);
        draftIo.execute(() -> {
            var editors = List.<AssignmentDraftForm.Draft>of();
            var summary = current == null ? null : current.value();
            boolean incomplete = false;
            try {
                editors = local.readEditorDrafts(key);
            } catch (IOException | InterruptedException unavailable) {
                incomplete = true;
            }
            try {
                if (summary == null && local.exists(key)) summary = local.read(key);
            } catch (IOException | InterruptedException unavailable) {
                incomplete = true;
            }
            var summaryAnswer = summary != null && !summary.empty() && !editors.contains(summary) ? summary : null;
            var editorAnswers = editors;
            boolean failed = incomplete;
            SwingUtilities.invokeLater(() -> {
                if (loading.getParent() != contents || !key.equals(expandedArchive) || contents.getParent() == null) return;
                contents.removeAll();
                if (summaryAnswer != null) {
                    Theme.add(contents, Theme.label("事项摘要草稿", 12, Theme.MUTED, true), 4);
                    addArchivedAnswer(contents, "事项摘要草稿", summaryAnswer);
                }
                if (!editorAnswers.isEmpty()) {
                    Theme.add(contents, Theme.label("答题区草稿", 12, Theme.MUTED, true), 4);
                    for (int index = 0; index < editorAnswers.size(); index++) {
                        addArchivedAnswer(contents, "答题区草稿 " + (index + 1), editorAnswers.get(index));
                    }
                }
                if (failed || summaryAnswer == null && editorAnswers.isEmpty()) {
                    Theme.add(contents, Theme.label(failed ? "有本机草稿暂时无法读取，收起后可重试。" : "没有保留的本机草稿。",
                            12, Theme.MUTED, false), 5);
                }
                contents.revalidate();
                contents.repaint();
            });
        });
    }

    private void addArchivedAnswer(JPanel contents, String heading, AssignmentDraftForm.Draft draft) {
        if (!draft.text().isEmpty()) {
            var text = Theme.area(draft.text(), (int) Math.min(6, Math.max(3, draft.text().lines().count())));
            text.setEditable(false);
            text.setCaretPosition(0);
            text.getAccessibleContext().setAccessibleName(heading + "的答案");
            var scroll = new JScrollPane(text, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.setBorder(BorderFactory.createLineBorder(Theme.EDGE));
            Theme.styleScrollPane(scroll);
            Theme.add(contents, scroll, 8);
        }
        for (String path : draft.files()) {
            var attachment = Theme.row(Theme.SURFACE, FlowLayout.LEFT);
            String name = Path.of(path).getFileName().toString();
            var file = Theme.label(name, 12, Theme.INK, false);
            file.setToolTipText(path);
            attachment.add(file);
            var copyPath = Theme.quietButton("复制路径", event -> {
                try {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(path), null);
                    message.accept("已复制附件路径。");
                } catch (IllegalStateException unavailable) {
                    message.accept("剪贴板暂不可用。");
                }
            });
            copyPath.getAccessibleContext().setAccessibleName("复制附件路径 " + name);
            attachment.add(copyPath);
            Theme.add(contents, attachment, 4);
        }
    }

    private AssignmentDraftForm openDraft(String key) {
        var draft = new AssignmentDraftForm();
        draft.onChange(() -> {
            queueDraft(key, new Write(draft.draft()));
            if (!closing) autosave.restart();
        });
        if (!local.exists(key)) return draft;
        draft.loading(true);
        draftIo.execute(() -> {
            try {
                var recovered = local.read(key);
                SwingUtilities.invokeLater(() -> {
                    if (drafts.get(key) != draft) return;
                    draft.restore(recovered);
                    draft.loading(false);
                });
            } catch (IOException | InterruptedException unavailable) {
                SwingUtilities.invokeLater(() -> {
                    if (drafts.get(key) != draft) return;
                    drafts.remove(key);
                    message.accept("暂时无法读取本机草稿，可以重新打开这项作业。");
                });
            }
        });
        return draft;
    }

    private void queueDraft(String key, Write write) {
        latestWrites.put(key, write);
        pendingWrites.put(key, write);
    }

    private void flushDrafts(Consumer<Boolean> complete) {
        autosave.stop();
        if (pendingWrites.isEmpty() && complete == null) return;
        var batch = new LinkedHashMap<>(pendingWrites);
        pendingWrites.clear();
        draftIo.execute(() -> {
            var failed = new LinkedHashMap<String, Write>();
            for (var entry : batch.entrySet()) {
                try { local.save(entry.getKey(), entry.getValue().value()); }
                catch (IOException | InterruptedException unavailable) { failed.put(entry.getKey(), entry.getValue()); }
            }
            SwingUtilities.invokeLater(() -> {
                for (var entry : batch.entrySet()) if (!failed.containsKey(entry.getKey())) latestWrites.remove(entry.getKey(), entry.getValue());
                failed.entrySet().removeIf(entry -> latestWrites.get(entry.getKey()) != entry.getValue());
                pendingWrites.putAll(failed);
                if (!failed.isEmpty()) message.accept("本机作答草稿暂时无法保存。");
                if (complete != null) complete.accept(failed.isEmpty());
            });
        });
    }

    void discard(String link) {
        String key = CourseLinks.assignmentKey(link);
        if (key == null) return;
        var form = drafts.remove(key);
        var session = sessions.get(key);
        if (session != null) remove(session);
        if (form == null && !local.exists(key) && !pendingWrites.containsKey(key)) return;
        queueDraft(key, new Write(new AssignmentDraftForm.Draft("", List.of())));
        flushDrafts(null);
    }

    void preview(String title, String address) {
        if (address.isEmpty()) return;
        stopPreview();
        transmit(active, "hide");
        active = null;
        caption.setText(title);
        caption.setToolTipText(title);
        cards.show(this, "assignment");
        long handle = AssignmentHost.window(form);
        if (handle == 0) { summary(); return; }
        try {
            var process = WindowsBridge.start("course-media", "preview", directory.resolve("chaoxing-webview").toString(),
                    address, Long.toString(handle), Long.toString(ProcessHandle.current().pid()));
            preview = process;
            process.onExit().thenRun(() -> SwingUtilities.invokeLater(() -> {
                if (preview != process) return;
                preview = null;
                summary();
                message.accept("暂时无法预览附件。");
            }));
            resize.restart();
        } catch (IOException unavailable) {
            summary();
            message.accept("暂时无法预览附件。");
        }
    }

    private void control(String command) {
        if (preview == null) transmit(active, command);
        else {
            try { ChaoxingConnect.sendAssignmentCommand(preview, command); }
            catch (IOException unavailable) { summary(); }
        }
    }

    private void stopPreview() {
        var current = preview;
        preview = null;
        if (current != null) {
            current.destroy();
        }
    }

    void showing(boolean visible) {
        control(visible ? "show" : "hide");
        if (visible && (active != null || preview != null)) resize.restart();
        else resize.stop();
    }

    boolean confirmLeave() {
        var draft = drafts.get(selectedKey);
        return (active == null || !active.dirty) && (draft == null || !draft.dirty())
                || confirm("作答还没有在课程平台暂存或提交。\n回到这项作业后，可以继续编辑。", "离开作答页");
    }

    // A local draft can exist before the first WebView has ever been opened.
    // Persisting it on this computer is not a receipt from the course platform.
    boolean hasUnconfirmedAnswer() {
        return drafts.values().stream().anyMatch(AssignmentDraftForm::dirty)
                || sessions.values().stream().anyMatch(session -> session.dirty);
    }

    void requestExit(boolean separateWindowDirty, Runnable exit) {
        if (closing) return;
        if ((separateWindowDirty || hasUnconfirmedAnswer())
                && !confirm("课程平台尚未确认暂存或提交。\n已保存在本机的草稿下次仍可编辑。", "退出 EasyDDL")) return;
        closing = true;
        finishExit(exit);
    }

    private void finishExit(Runnable exit) {
        flushDrafts(saved -> {
            if (!saved) closing = false;
            else if (!pendingWrites.isEmpty()) finishExit(exit);
            else exit.run();
        });
    }

    private boolean confirm(String explanation, String leave) {
        return SettingsView.dialog(SwingUtilities.getWindowAncestor(this), "作答未保存",
                SettingsView.prompt(explanation), 0, "继续作答", leave) == 1;
    }

    void returnToSummary() {
        if (active == null || preview != null || confirmLeave()) summary();
    }

    void summary() {
        stopPreview();
        var previous = active;
        active = null;
        transmit(previous, "hide");
        cards.show(this, "summary");
    }

    private void observe(Session session, String link, Consumer<DesktopInbox.WorkDetail> detail,
                         Consumer<CourseChecks.Receipt> receipt, LongPredicate submitted, Runnable pending) {
        Thread.ofVirtual().name("easyddl-inline-assignment").start(() -> {
            try {
                ChaoxingConnect.readAssignmentOutput(directory, link, zone, session.process, detail, receipt, submitted,
                        event -> SwingUtilities.invokeLater(() -> {
                    if (sessions.get(session.key) != session) return;
                    int delimiter = event.indexOf('\t');
                    String kind = delimiter < 0 ? event : event.substring(0, delimiter);
                    String id = delimiter < 0 ? "" : event.substring(delimiter + 1);
                    switch (kind) {
                        case "WORK_READY" -> { if (active == session) message.accept(""); }
                        case "WORK_LOGIN" -> { if (active == session) message.accept("请在作答区内完成课程平台登录。"); }
                        case "WORK_RETURN" -> pending.run();
                        case "WORK_DRAFT_DIRTY" -> session.dirty = true;
                        case "WORK_DRAFT_CLEAN" -> session.dirty = false;
                        case "WORK_EDITOR_BACKED_UP" -> session.backedUp = true;
                        case "WORK_EDITOR_UNSAVED" -> session.backedUp = false;
                        case "WORK_EDITOR_SAVE_FAILED" -> {
                            if (active == session) message.accept("本机作答草稿暂时无法保存。");
                        }
                        case "WORK_EDITOR_UNMATCHED" -> {
                            if (active == session) message.accept("本机草稿仍保留，当前课程页面暂时无法对应答题区。");
                        }
                        case "WORK_EDITOR_ATTACHMENT_UNAVAILABLE" -> {
                            if (active == session) message.accept("这个附件暂时无法保留到下次打开。");
                        }
                        case "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE" -> {
                            if (session.transfer != null && session.transfer.id().equals(id) && active == session) {
                                message.accept("请在平台作答区确认所选操作，草稿仍保留。");
                            }
                        }
                        case "WORK_NATIVE_DRAFT_UNAVAILABLE" -> {
                            if (session.transfer != null && session.transfer.id().equals(id)) {
                                session.transfer = null;
                                if (active == session) message.accept("当前作答页需要先核对题目或已有答案。事项摘要里的草稿已保留。");
                            }
                        }
                        case "WORK_NATIVE_DRAFT_CONFIRMED" -> confirmDraft(session, id);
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

    private void confirmDraft(Session session, String id) {
        var transfer = session.transfer;
        if (transfer == null || !transfer.id().equals(id)) return;
        session.transfer = null;
        var draft = drafts.get(session.key);
        if (draft == null || draft.revision() != transfer.revision()) return;
        flushDrafts(null);
        draftIo.execute(() -> {
            try {
                if (local.retire(session.key, transfer.value())) SwingUtilities.invokeLater(() -> {
                    if (drafts.get(session.key) == draft && draft.revision() == transfer.revision()) {
                        draft.restore(new AssignmentDraftForm.Draft("", List.of()));
                    }
                });
            } catch (IOException | InterruptedException unavailable) {
                SwingUtilities.invokeLater(() -> message.accept("已确认的本机草稿暂时无法清理。"));
            }
        });
    }

    private void transmit(Session session, String command) {
        if (session != null) send(session, command);
    }

    private void send(Session session, String command) {
        try { ChaoxingConnect.sendAssignmentCommand(session.process, command); }
        catch (IOException unavailable) { failed(session); }
    }

    private void failed(Session session) {
        if (sessions.get(session.key) != session) return;
        if (active == session) {
            var draft = drafts.get(session.key);
            if (session.backedUp) message.accept("内嵌作答已中断，重新打开可恢复本机草稿。");
            else if (draft != null && draft.dirty()) message.accept("内嵌作答已中断。事项摘要保留了本机草稿。");
            else message.accept("内嵌作答已中断，可以重新打开。");
        }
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
        stopPreview();
        resize.stop();
        active = null;
        sessions.values().forEach(InlineAssignmentPane::closeInput);
        sessions.clear();
        flushDrafts(null);
        draftIo.shutdown();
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
        boolean backedUp;
        DraftTransfer transfer;

        Session(String key, Process process) {
            this.key = key;
            this.process = process;
        }
    }

    private record DraftTransfer(String id, long revision, AssignmentDraftForm.Draft value) {}
}
