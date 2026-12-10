package app.easyddl.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Keeps both update screens in step with the download and installation handoff. */
public final class UpdateSession implements AutoCloseable {
    public static final int NOTICE_MILLIS = 8_000;
    public enum Phase { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, VERIFYING }

    public record Screen(Phase phase, ReleaseUpdates.Release release, long received, String feedback) {
        public boolean busy() { return phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.VERIFYING; }
        public int percent() { return release == null ? 0 : (int) (received * 100 / release.bytes()); }
        public String action() {
            return switch (phase) {
                case AVAILABLE -> "下载更新";
                case READY -> "安装更新";
                case DOWNLOADING -> "下载中…";
                case VERIFYING -> "正在准备…";
                case CHECKING -> "正在检查…";
                default -> "检查更新";
            };
        }
        public String message() {
            if (!feedback.isEmpty()) return feedback;
            return switch (phase) {
                case IDLE -> "可检查 GitHub 上是否有新版。";
                case CHECKING -> "正在检查更新…";
                case CURRENT -> "当前已是最新版本。";
                case AVAILABLE -> "发现新版 " + release.version();
                case DOWNLOADING -> "正在下载 " + release.version() + " · " + percent() + "%";
                case READY -> "新版 " + release.version() + " 已下载并通过校验。";
                case VERIFYING -> "正在核对安装文件…";
            };
        }
    }

    @FunctionalInterface public interface InstallAction { void open() throws IOException; }
    @FunctionalInterface public interface Installer {
        InstallAction prepare(Path packageFile, ReleaseUpdates.Release release) throws IOException;
    }

    private final Path directory;
    private final Path preferenceDirectory;
    private final ReleaseUpdates.Kind kind;
    private final String version;
    private final Executor ui;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(action -> {
        var thread = new Thread(action, "easyddl-update");
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<Screen> changed;
    private Screen screen = new Screen(Phase.IDLE, null, 0, "");
    private boolean announceAutomatically;
    private String lastNotice;
    private boolean closed;

    public UpdateSession(Path directory, Path preferenceDirectory, ReleaseUpdates.Kind kind, String version,
                         Executor ui, Consumer<Screen> changed) {
        this.directory = directory;
        this.preferenceDirectory = preferenceDirectory;
        this.kind = kind;
        this.version = version;
        this.ui = ui;
        this.changed = changed;
    }

    public static Path directory(Path cache) { return cache.resolve("updates"); }
    public Screen screen() { return screen; }

    /** Called when the app can show a foreground update notice. */
    public ReleaseUpdates.Release takeNotice() {
        var release = screen.release();
        if (closed || !announceAutomatically || release == null || screen.busy()) return null;
        announceAutomatically = false;
        if (lastNotice != null && !ReleaseUpdates.newer(release.version(), lastNotice)) return null;
        lastNotice = release.version();
        var remembered = mutedNotice();
        try {
            if (Files.exists(remembered) && Files.size(remembered) <= 32) {
                String previous = new String(Files.readAllBytes(remembered), StandardCharsets.UTF_8).trim();
                if (ReleaseUpdates.validVersion(previous) && !ReleaseUpdates.newer(release.version(), previous)) return null;
            }
        } catch (IOException ignored) {
            // A missing preference should not hide an available update.
        }
        return release;
    }

    public void muteNotice(ReleaseUpdates.Release release) throws IOException {
        if (release == null || release.kind() != kind) return;
        Files.createDirectories(preferenceDirectory);
        Files.write(mutedNotice(), release.version().getBytes(StandardCharsets.UTF_8));
    }

    private Path mutedNotice() {
        return preferenceDirectory.resolve("update-muted-" + kind.name().toLowerCase(Locale.ROOT) + ".txt");
    }

    public void reopen() {
        lastNotice = null;
        if (screen.release() != null) announceAutomatically = true;
        check(true);
    }

    public void check(boolean automatic) {
        if (closed || screen.busy()) return;
        if (!automatic) announceAutomatically = false;
        var previous = screen;
        show(Phase.CHECKING, previous.release(), 0, "");
        worker.execute(() -> {
            try {
                var release = ReleaseUpdates.check(directory, kind, version, automatic);
                boolean cached = release != null && ReleaseUpdates.verified(directory.resolve(release.fileName()), release);
                post(() -> {
                    announceAutomatically = automatic && release != null;
                    show(release == null ? Phase.CURRENT : cached ? Phase.READY : Phase.AVAILABLE,
                            release, cached ? release.bytes() : 0, "");
                });
            } catch (IOException | RuntimeException failure) {
                post(() -> show(previous.phase(), previous.release(), previous.received(),
                        automatic ? previous.feedback() : "暂时无法检查更新，请稍后重试。"));
            }
        });
    }

    public void act(Installer installer) {
        if (closed) return;
        switch (screen.phase()) {
            case AVAILABLE -> download();
            case READY -> install(installer);
            case IDLE, CURRENT -> check(false);
            default -> { }
        }
    }

    public void download() { download(null); }

    public void downloadAndInstall(Installer installer) {
        if (closed) return;
        if (screen.phase() == Phase.READY) install(installer);
        else download(installer);
    }

    private void download(Installer installer) {
        if (closed || screen.phase() != Phase.AVAILABLE) return;
        var release = screen.release();
        show(Phase.DOWNLOADING, release, 0, "");
        worker.execute(() -> {
            try {
                ReleaseUpdates.download(directory, release, bytes -> post(() -> show(Phase.DOWNLOADING, release, bytes, "")));
                post(() -> {
                    show(Phase.READY, release, release.bytes(), "");
                    if (installer != null && !closed && screen.phase() == Phase.READY) install(installer);
                });
            } catch (IOException | RuntimeException failure) {
                post(() -> show(Phase.AVAILABLE, release, 0, "下载未完成或校验未通过，请重新下载。"));
            }
        });
    }

    private void install(Installer installer) {
        var release = screen.release();
        show(Phase.VERIFYING, release, release.bytes(), "");
        worker.execute(() -> {
            try {
                var file = directory.resolve(release.fileName());
                if (!ReleaseUpdates.verified(file, release)) {
                    post(() -> show(Phase.AVAILABLE, release, 0, "安装包已失效，请重新下载。"));
                    return;
                }
                var action = installer.prepare(file, release);
                post(() -> {
                    show(Phase.READY, release, release.bytes(), "");
                    try { action.open(); }
                    catch (IOException | RuntimeException failure) {
                        show(Phase.READY, release, release.bytes(), "暂时无法打开安装，可重试或使用发布页。");
                    }
                });
            } catch (IOException | RuntimeException failure) {
                post(() -> show(Phase.READY, release, release.bytes(), "暂时无法准备安装，可重试或使用发布页。"));
            }
        });
    }

    private void show(Phase phase, ReleaseUpdates.Release release, long received, String feedback) {
        screen = new Screen(phase, release, received, feedback);
        changed.accept(screen);
    }

    private void post(Runnable action) { ui.execute(() -> { if (!closed) action.run(); }); }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
    }
}
