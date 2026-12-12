package app.easyddl.windows;

import app.easyddl.core.GitHubAuthorization;
import app.easyddl.core.GitHubSync;
import app.easyddl.core.GitHubSyncSession;
import app.easyddl.core.LocalSync;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.SyncEnvelope;
import app.easyddl.core.SyncRules;
import app.easyddl.core.SyncState;

import javax.net.ssl.HttpsURLConnection;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.HierarchyEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.BODY_SIZE;

/** Windows settings surface and scheduler. Native inbox changes stay on the event dispatch thread. */
final class DesktopSync {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm");
    private final GitHubAuthorization.App app;
    private final GitHubAuthorization authorization;
    private final GitHubSyncSession session;
    private final GitHubSyncSession.Inbox nativeInbox;
    private static final int SYNC_INTERVAL = 300_000;
    private static final int START_DELAY = 5_000;
    private long nextSync;
    private final Timer timer = new Timer(SYNC_INTERVAL, event -> {
        nextSync = System.currentTimeMillis() + SYNC_INTERVAL;
        sync();
    });
    private final JPanel content = column(SURFACE);
    private final JPanel actions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
    private final javax.swing.JTextArea message = SettingsView.status("");
    private final JPanel sourceActions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
    private final JButton sourceStatus;
    private final IntSupplier missingSources;
    private GitHubSyncSession.Status status;
    private GitHubAuthorization.Challenge challenge;
    private SwingWorker<?, ?> worker;
    private boolean stopped, waitForAuthorization, keyRejected, repositoryPageOpened;
    private String activity = "", error = "";

    DesktopSync(DesktopInbox inbox, Consumer<SyncRules.SourceChanges> updated, IntSupplier missingSources, Runnable openSources) {
        app = configuration();
        this.missingSources = missingSources;
        sourceStatus = button("", false, event -> openSources.run());
        GitHubSync.Connections connections = address -> (HttpsURLConnection) WebFeeds.open(address);
        authorization = app == null ? null : new GitHubAuthorization(app, connections);
        session = app == null ? null : new GitHubSyncSession(app, authorization, new ProtectedSettings(inbox.directory()), connections);
        nativeInbox = new GitHubSyncSession.Inbox() {
            @Override public SyncState prepare(UUID workspace) throws Exception {
                return onUi(() -> inbox.prepareSync(workspace));
            }

            @Override public void verify(UUID workspace, SyncState incoming) throws IOException {
                try { onUi(() -> { inbox.verifySync(workspace, incoming); return null; }); }
                catch (IOException unavailable) { throw unavailable; }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new IOException("已取消同步。", stopped); }
                catch (Exception unavailable) { throw new IOException("无法核对本机同步记录。", unavailable); }
            }

            @Override public void apply(UUID workspace, SyncState incoming) throws Exception {
                onUi(() -> {
                    var previous = inbox.rule();
                    var previousFeeds = inbox.feeds();
                    var previousPending = inbox.pendingWebsites();
                    inbox.applySync(workspace, incoming);
                    boolean webConnectionsChanged = !previousFeeds.equals(inbox.feeds()) || !previousPending.equals(inbox.pendingWebsites());
                    updated.accept(SyncRules.sourceChanges(previous, inbox.rule(), inbox.feeds(), webConnectionsChanged));
                    return null;
                });
            }
        };
        add(content, message, 7);
        add(content, actions, 0);
        sourceActions.add(sourceStatus);
        sourceActions.setOpaque(false);
        content.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !content.isShowing()) cancelAuthorization();
        });
        render();
    }

    boolean available() { return session != null; }

    JPanel content() { return content; }
    JPanel sourceActions() { return sourceActions; }

    void returnedToWindow() {
        if (repositoryPageOpened && worker == null) finishSetup();
    }

    void refreshSources() {
        int count = SourceCoverage.recoveryAvailable(status) ? missingSources.getAsInt() : 0;
        if (count > 0) sourceStatus.setText(SourceCoverage.recoveryLabel(count));
        sourceActions.setVisible(count > 0);
    }

    private void start() { start(false); }

    void start(boolean resuming) {
        if (available()) request("正在读取同步设置…", session::status, checked -> {
            long now = System.currentTimeMillis();
            int delay = firstDelay(checked, now, resuming);
            nextSync = now + delay;
            timer.setInitialDelay(delay);
            timer.restart();
            if (checked.repositoryCheckPending()) finishSetup();
        });
    }

    // A card action or an earlier deadline can wake us before the next sync is due.
    // Preserve the regular interval, without keeping the credentials in the resident.
    static int firstDelay(GitHubSyncSession.Status status, long now, boolean resuming) {
        if (!resuming || !status.hasSynced() || status.lastSuccess() > now) return START_DELAY;
        long age = now - status.lastSuccess();
        return (int) Math.max(START_DELAY, SYNC_INTERVAL - age);
    }

    static long standbyCheck(GitHubSyncSession.Status status, long scheduled) {
        if (status == null || status.repositoryCheckPending() || status.repositoryAccessRequired()) return -1;
        if (status.phase() == GitHubSyncSession.Phase.SIGN_IN) return Long.MAX_VALUE;
        return status.hasSynced() && scheduled > 0 ? scheduled : -1;
    }

    long nextCheck() {
        if (!available()) return Long.MAX_VALUE;
        if (worker != null || challenge != null || waitForAuthorization || repositoryPageOpened
                || keyRejected || !error.isEmpty() || !timer.isRunning()) return -1;
        return standbyCheck(status, nextSync);
    }

    void stop() {
        stopped = true;
        timer.stop();
        if (worker != null) worker.cancel(true);
    }

    private void connect() {
        if (worker != null) return;
        repositoryPageOpened = false;
        waitForAuthorization = true;
        request("正在向 GitHub 获取验证码…", authorization::begin, next -> {
            if (!content.isShowing()) { waitForAuthorization = false; return; }
            challenge = next;
            request("等待 GitHub 授权…", () -> authorization.await(next), token -> {
                challenge = null;
                waitForAuthorization = false;
                request("正在连接 GitHub…", () -> session.authorize(token), authorized -> finishSetup());
            });
        });
    }

    private void cancelAuthorization() {
        if (!waitForAuthorization) return;
        waitForAuthorization = false;
        challenge = null;
        if (worker != null) worker.cancel(true);
    }

    private void finishSetup() {
        repositoryPageOpened = false;
        request("正在核对私有同步仓库…", session::finishSetup, checked -> {
            if (checked.phase() == GitHubSyncSession.Phase.CONNECTED) sync();
        });
    }

    private void sync() {
        if (status == null || status.phase() != GitHubSyncSession.Phase.CONNECTED || keyRejected) return;
        request("正在同步事项…", () -> session.sync(nativeInbox), checked -> {});
    }

    private void enterRecoveryKey() {
        var form = SettingsView.form();
        var field = new JPasswordField(32);
        SettingsView.addField(form, "恢复密钥", field);
        String key;
        try {
            if (SettingsView.dialog(SwingUtilities.getWindowAncestor(content), "输入另一台设备的恢复密钥", form,
                    1, "取消", "连接") != 1) return;
            var entered = field.getPassword();
            try { key = new String(entered); }
            finally { Arrays.fill(entered, '\0'); }
        } finally {
            field.setText("");
        }
        request("正在验证恢复密钥…", () -> session.restoreKey(key), checked -> { keyRejected = false; sync(); });
    }

    private void showRecoveryKey() {
        request("正在读取本机恢复密钥…", session::recoveryKey, key -> {
            if (!content.isShowing()) return;
            var form = SettingsView.form();
            var field = new JTextField(key, 36);
            field.setEditable(false);
            SettingsView.addField(form, "本机恢复密钥", field);
            field.setFont(new Font(Font.MONOSPACED, Font.PLAIN, BODY_SIZE));
            field.selectAll();
            try {
                if (SettingsView.dialog(SwingUtilities.getWindowAncestor(content), "查看恢复密钥", form, 1, "复制", "关闭") == 0) copy(key);
            } finally {
                field.setText("");
            }
        });
    }

    private boolean openGitHub(URI page) {
        try { Desktop.getDesktop().browse(page); return true; }
        catch (IOException | UnsupportedOperationException unavailable) {
            error = "无法打开浏览器。可在浏览器中打开 " + page;
            render();
            return false;
        }
    }

    private void openRepositoryPage() { repositoryPageOpened = openGitHub(app.installPage()); }

    private void copy(String value) {
        try { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(value), null); }
        catch (IllegalStateException unavailable) { error = "剪贴板正忙，可以再次复制。"; render(); }
    }

    private void render() {
        actions.removeAll();
        String label = "正在读取同步设置…";
        if (challenge != null) {
            String code = challenge.userCode();
            label = "在 GitHub 输入验证码 " + code;
            action("复制验证码并前往 GitHub", true, () -> { copy(code); openGitHub(GitHubAuthorization.VERIFY); });
            action("取消", false, this::cancelAuthorization);
        } else if (status != null) {
            label = switch (status.phase()) {
                case SIGN_IN -> status.hasRecoveryKey() ? "同步已断开" : "使用 GitHub 私有仓库加密同步事项";
                case INSTALL_APP -> status.lastSuccess() == 0 ? "GitHub 已登录 · 待安装同步应用"
                        : "同步暂停 · 待重新安装同步应用";
                case FINISH_SETUP -> "GitHub 已登录，等待仓库连接";
                case RECOVERY_KEY -> "输入另一台设备的恢复密钥";
                case CONNECTED -> status.lastSuccess() == 0 ? "已连接 · 等待首次同步" : "上次同步 · " +
                        TIME.format(Instant.ofEpochMilli(status.lastSuccess()).atZone(ZoneId.systemDefault()));
            };
            if (worker == null) {
                switch (status.phase()) {
                    case SIGN_IN -> action("连接 GitHub", true, this::connect);
                    case INSTALL_APP -> {
                        action("在 GitHub 安装", true, this::openRepositoryPage);
                        action("安装后继续", false, this::finishSetup);
                    }
                    case FINISH_SETUP -> {
                        action(status.repositoryCheckPending() ? "继续连接" : "重试连接", true, this::finishSetup);
                        action("管理 GitHub 仓库授权", false, this::openRepositoryPage);
                    }
                    case RECOVERY_KEY -> action("输入恢复密钥", true, this::enterRecoveryKey);
                    case CONNECTED -> {
                        if (keyRejected) action("输入恢复密钥", true, this::enterRecoveryKey);
                        else action(status.repositoryAccessRequired() ? "重试同步" : "立即同步", false, this::sync);
                    }
                }
                if (status.repositoryAccessRequired() && status.phase() != GitHubSyncSession.Phase.FINISH_SETUP) {
                    action("管理 GitHub 仓库授权", true, this::openRepositoryPage);
                }
                if (status.hasRecoveryKey() && !keyRejected) action("恢复密钥", false, this::showRecoveryKey);
                if (status.phase() != GitHubSyncSession.Phase.SIGN_IN) action("断开本机", false, () -> {
                    repositoryPageOpened = false;
                    request("正在断开本机…", session::disconnect, checked -> keyRejected = false);
                });
            }
        } else if (worker == null && !error.isEmpty()) {
            label = "同步设置暂不可用";
            action("重试", false, this::start);
        }
        if (worker != null && challenge == null) label = activity;
        String note = error;
        if (note.isEmpty() && worker == null && status != null && status.repositoryAccessRequired()) {
            note = GitHubSync.RepositoryAccessRequired.MESSAGE;
        }
        message.setForeground(note.isEmpty() ? MUTED : INK);
        message.setText(note.isEmpty() ? label : label + "\n" + note);
        refreshSources();
        content.revalidate();
        content.repaint();
    }

    private void action(String name, boolean primary, Runnable run) {
        JButton control = button(name, primary, event -> run.run());
        actions.add(control);
    }

    private record Result<T>(T value, GitHubSyncSession.Status status, Exception failure) {}

    private <T> void request(String working, Callable<T> action, Consumer<T> complete) {
        if (stopped || worker != null) return;
        activity = working;
        error = "";
        worker = new SwingWorker<Result<T>, Void>() {
            @Override protected Result<T> doInBackground() {
                T value = null;
                Exception failure = null;
                try { value = action.call(); }
                catch (Exception unavailable) { failure = unavailable; }
                GitHubSyncSession.Status latest = null;
                if (!isCancelled()) {
                    try { latest = session.status(); }
                    catch (IOException unavailable) { if (failure == null) failure = unavailable; }
                }
                return new Result<>(value, latest, failure);
            }

            @Override protected void done() {
                worker = null;
                if (stopped) return;
                try {
                    Result<T> result = get();
                    if (result.status != null) status = result.status;
                    if (result.failure == null) complete.accept(result.value);
                    else {
                        challenge = null;
                        waitForAuthorization = false;
                        if (result.failure instanceof SyncEnvelope.KeyMismatch) keyRejected = true;
                        error = visibleFailure(result.failure);
                    }
                } catch (CancellationException cancelled) {
                    challenge = null;
                    waitForAuthorization = false;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failed) { error = "暂时无法完成同步，请稍后重试。"; }
                render();
            }
        };
        render();
        worker.execute();
    }

    private static String visibleFailure(Exception failure) {
        if (failure.getClass() == IOException.class || failure instanceof GitHubSync.SignInRequired
                || failure instanceof GitHubSync.AppInstallationRequired
                || failure instanceof GitHubSync.RepositoryAccessRequired
                || failure instanceof SyncEnvelope.KeyMismatch || failure instanceof SyncState.NewerVersion
                || failure instanceof LocalSync.SeparationConflict) return failure.getMessage();
        return "暂时无法完成同步，请检查网络后重试。";
    }

    private static GitHubAuthorization.App configuration() {
        try (var input = DesktopSync.class.getResourceAsStream("github-sync.properties")) {
            if (input == null) return null;
            var properties = new Properties();
            properties.load(input);
            return new GitHubAuthorization.App(properties.getProperty("client"), properties.getProperty("slug"));
        } catch (IOException | IllegalArgumentException invalid) { return null; }
    }

    private static <T> T onUi(Callable<T> action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return action.call();
        var call = new FutureTask<>(action);
        SwingUtilities.invokeLater(call);
        try { return call.get(); }
        catch (InterruptedException cancelled) { call.cancel(false); throw cancelled; }
        catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    static final class ProtectedSettings implements GitHubSyncSession.Vault {
        private final Path file;

        ProtectedSettings(Path folder) { file = folder.resolve("github-sync.dpapi"); }

        @Override public String read() throws IOException {
            try { return WindowsBridge.readKey(file); }
            catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new IOException("已取消同步。"); }
            catch (IOException unavailable) { throw new IOException("Windows 暂时无法读取同步设置。", unavailable); }
        }

        @Override public void write(String text) throws IOException {
            char[] clear = text.toCharArray();
            try { WindowsBridge.writeKey(file, clear); }
            catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new IOException("已取消同步。"); }
            catch (IOException unavailable) { throw new IOException("Windows 暂时无法保存同步设置。", unavailable); }
            finally { Arrays.fill(clear, '\0'); }
        }
    }
}
