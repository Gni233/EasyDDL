package app.easyddl.android;

import android.content.Context;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import app.easyddl.core.GitHubAuthorization;
import app.easyddl.core.GitHubSync;
import app.easyddl.core.GitHubSyncSession;
import app.easyddl.core.LocalSync;
import app.easyddl.core.SyncEnvelope;
import app.easyddl.core.SyncState;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Keeps one device session alive across activity recreation and serializes cloud exchanges. */
final class AndroidSync {
    record ViewState(GitHubSyncSession.Status status, String activity, String error, String userCode, boolean keyRejected) {
        boolean busy() { return !activity.isEmpty(); }
    }

    @FunctionalInterface interface Routing {
        HttpsURLConnection open(Network network, URI address) throws IOException;
    }

    private static final class Work {
        final boolean authorizing, scheduled;
        Future<?> future;

        private Work(boolean authorizing, boolean scheduled) {
            this.authorizing = authorizing;
            this.scheduled = scheduled;
        }
    }

    private static AndroidSync device;

    static AndroidSync get(Context context) {
        if (BuildConfig.GITHUB_SYNC_CLIENT.isEmpty() || BuildConfig.GITHUB_SYNC_SLUG.isEmpty()) return null;
        if (device == null) device = new AndroidSync(context, new GitHubAuthorization.App(BuildConfig.GITHUB_SYNC_CLIENT,
                BuildConfig.GITHUB_SYNC_SLUG), (network, address) -> (HttpsURLConnection) (network == null
                        ? address.toURL().openConnection() : network.openConnection(address.toURL())));
        return device;
    }

    private final Context context;
    private final GitHubAuthorization.App app;
    private final GitHubAuthorization authorization;
    private final GitHubSyncSession session;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ThreadLocal<Network> jobNetwork = new ThreadLocal<>();
    private final LinkedHashSet<Runnable> observers = new LinkedHashSet<>();

    private GitHubSyncSession.Status status;
    private Work active;
    private boolean keyRejected, repositoryPageOpened;
    private String activity = "", error = "", userCode = "";

    AndroidSync(Context context, GitHubAuthorization.App app, Routing routing) {
        this.context = context.getApplicationContext();
        this.app = app;
        GitHubSync.Connections connections = address -> {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            return routing.open(jobNetwork.get(), address);
        };
        authorization = new GitHubAuthorization(app, connections);
        session = new GitHubSyncSession(app, authorization, new AndroidSyncVault(this.context), connections);
    }

    ViewState view() { return new ViewState(status, activity, error, userCode, keyRejected); }
    URI installPage() { return app.installPage(); }
    void repositoryPageOpened() { repositoryPageOpened = true; }
    void subscribe(Runnable observer) { observers.add(observer); }
    void unsubscribe(Runnable observer) { observers.remove(observer); }

    void restore() {
        if (status == null) run("正在读取同步设置…", false, false, session::status, this::continueSetup, null);
        else if (active == null && (repositoryPageOpened || status.repositoryCheckPending())) finishSetup();
        else GitHubSyncJob.reconcile(context, enabled());
    }

    private void continueSetup(GitHubSyncSession.Status checked) {
        if (checked.repositoryCheckPending()) finishSetup();
    }

    void connect() {
        repositoryPageOpened = false;
        run("正在获取 GitHub 验证码…", true, false, authorization::begin, challenge -> {
            userCode = challenge.userCode();
            run("等待 GitHub 授权…", true, false, () -> authorization.await(challenge), token -> {
                userCode = "";
                run("正在连接 GitHub…", false, false, () -> session.authorize(token), ignored -> finishSetup(), null);
            }, null);
        }, null);
    }

    void cancelAuthorization() {
        if (active != null && active.authorizing) cancel();
    }

    void finishSetup() {
        repositoryPageOpened = false;
        run("正在核对私有同步仓库…", false, false, session::finishSetup, this::kickOff, null);
    }

    void restoreKey(String key) {
        run("正在验证恢复密钥…", false, false, () -> session.restoreKey(key), checked -> {
            keyRejected = false;
            kickOff(checked);
        }, null);
    }

    void showKey(Consumer<String> show) {
        run("正在读取本机恢复密钥…", false, false, session::recoveryKey, show, null);
    }

    void disconnect() {
        repositoryPageOpened = false;
        run("正在断开本机…", false, false, session::disconnect, ignored -> keyRejected = false, null);
    }

    void syncNow() {
        if (enabled()) run("正在同步事项…", false, false, this::exchange, ignored -> {}, null);
    }

    boolean syncScheduled(Network network, Runnable finished) {
        if (status != null && !enabled()) return false;
        return run("正在后台同步…", false, true, () -> {
            jobNetwork.set(network);
            try { return exchange(); }
            finally { jobNetwork.remove(); }
        }, ignored -> {}, finished);
    }

    boolean stopScheduled() {
        if (active != null && active.scheduled) cancel();
        return status == null || enabled();
    }

    private boolean enabled() {
        return status != null && status.phase() == GitHubSyncSession.Phase.CONNECTED && !keyRejected;
    }

    private void kickOff(GitHubSyncSession.Status checked) {
        if (checked.phase() == GitHubSyncSession.Phase.CONNECTED) syncNow();
    }

    private GitHubSyncSession.Status exchange() throws Exception {
        var before = session.status();
        if (before.phase() != GitHubSyncSession.Phase.CONNECTED) return before;
        try (var inbox = new InboxStore(context)) {
            return session.sync(new GitHubSyncSession.Inbox() {
                @Override public SyncState prepare(UUID workspace) throws Exception { return inbox.prepareSync(workspace); }
                @Override public void verify(UUID workspace, SyncState incoming) throws IOException { inbox.verifySync(workspace, incoming); }
                @Override public void apply(UUID workspace, SyncState incoming) throws Exception { inbox.applySync(workspace, incoming); }
            });
        }
    }

    private <T> boolean run(String working, boolean authorizing, boolean scheduled, Callable<T> task,
                            Consumer<T> complete, Runnable finished) {
        if (active != null) return false;
        var work = new Work(authorizing, scheduled);
        active = work;
        activity = working;
        error = "";
        work.future = executor.submit(() -> {
            T result = null;
            Exception failure = null;
            GitHubSyncSession.Status latest = null;
            try { result = task.call(); }
            catch (Exception unavailable) { failure = unavailable; }
            if (!Thread.currentThread().isInterrupted()) {
                try { latest = result instanceof GitHubSyncSession.Status known ? known : session.status(); }
                catch (IOException unavailable) { if (failure == null) failure = unavailable; }
            }
            T value = result;
            Exception problem = failure;
            GitHubSyncSession.Status checked = latest;
            main.post(() -> {
                if (active != work) return;
                active = null;
                activity = "";
                if (checked != null) status = checked;
                if (problem == null) complete.accept(value);
                else {
                    userCode = "";
                    if (problem instanceof SyncEnvelope.KeyMismatch) keyRejected = true;
                    error = failureMessage(problem);
                }
                if (status != null && !GitHubSyncJob.reconcile(context, enabled()) && error.isEmpty() && enabled()) {
                    error = "系统暂未安排后台同步。";
                }
                if (finished != null) finished.run();
                changed();
            });
        });
        changed();
        return true;
    }

    private void cancel() {
        active.future.cancel(true);
        active = null;
        activity = "";
        userCode = "";
        changed();
    }

    private void changed() { new ArrayList<>(observers).forEach(Runnable::run); }

    private static String failureMessage(Exception failure) {
        if (failure.getClass() == IOException.class || failure instanceof GitHubSync.SignInRequired
                || failure instanceof GitHubSync.AppInstallationRequired
                || failure instanceof GitHubSync.RepositoryAccessRequired
                || failure instanceof SyncEnvelope.KeyMismatch || failure instanceof SyncState.NewerVersion
                || failure instanceof LocalSync.SeparationConflict) return failure.getMessage();
        return "暂时无法同步，请检查网络后重试。";
    }
}
