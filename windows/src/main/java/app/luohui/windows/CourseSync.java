package app.luohui.windows;

import app.luohui.windows.ChaoxingConnect.Provider;
import app.luohui.windows.ChaoxingConnect.Report;
import app.luohui.windows.ChaoxingConnect.State;
import app.luohui.core.CourseProgress;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

final class CourseSync {
    private static final long INTERVAL = TimeUnit.MINUTES.toMillis(15);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(5);

    record Snapshot(Provider provider, Report report, long lastCheckedAt, long nextAttemptAt, State problem) {}

    private final Path directory;
    private final Path file;
    private Snapshot snapshot;

    CourseSync(Path directory) {
        this.directory = directory;
        file = directory.resolve("course-sync.properties");
        snapshot = read();
    }

    Snapshot snapshot() { return snapshot; }
    CourseProgress progress(Provider provider) { return new CourseProgress(directory, provider.name()); }

    void recordCheckpoint(Provider provider, String scope, String catalog, String course, long now) throws IOException {
        progress(provider).remember(scope, catalog, course, now);
        if (snapshot == null || snapshot.provider != provider) save(new Snapshot(provider, null, now, 0, null));
    }

    boolean rememberLogin() {
        Path preference = directory.resolve("course-sign-in.txt");
        if (Files.notExists(preference)) return true;
        try { return !Files.readString(preference).strip().equals("off"); }
        catch (IOException unavailable) { return false; }
    }

    boolean due(long now) {
        return snapshot != null && snapshot.problem != State.LOGIN && snapshot.nextAttemptAt <= now && rememberLogin();
    }

    void restoreLegacy(Iterable<DesktopInbox.Item> items) throws IOException {
        if (snapshot != null || !rememberLogin() || !Files.isRegularFile(directory.resolve("course-work-links.dpapi"))
                || !Files.isDirectory(directory.resolve("chaoxing-webview"))) return;
        var providers = EnumSet.noneOf(Provider.class);
        for (var item : items) {
            if (item.sample() || item.identity() == null || !item.identity().startsWith("live:chaoxing:work:")) continue;
            Provider provider = Provider.forAssignment(item.link());
            if (provider != null) providers.add(provider);
        }
        if (providers.size() == 1) save(new Snapshot(providers.iterator().next(), null, 0, 0, null));
    }

    void record(Report report, long now) throws IOException {
        long previousCheck = snapshot != null && snapshot.provider == report.provider() ? snapshot.lastCheckedAt : 0;
        long checkedAt = report.confirmsCoverage() ? now : previousCheck;
        save(new Snapshot(report.provider(), report, checkedAt, now + (report.partial() ? RETRY : INTERVAL), null));
        if (!report.partial()) progress(report.provider()).clear();
    }

    void failed(Provider provider, State problem, long now) throws IOException {
        if (problem == State.LOGIN) progress(provider).clear();
        if (problem == State.SCANNING || snapshot == null || snapshot.provider != provider) return;
        save(new Snapshot(provider, snapshot.report, snapshot.lastCheckedAt, now + RETRY, problem));
    }

    private Snapshot read() {
        var values = new Properties();
        try (var input = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(input);
            Provider provider = Provider.valueOf(values.getProperty("provider"));
            Report report = values.containsKey("scanned") ? new Report(provider, values.getProperty("term", ""),
                    Integer.parseInt(values.getProperty("scanned")), Integer.parseInt(values.getProperty("total")),
                    Boolean.parseBoolean(values.getProperty("partial")), values.getProperty("unverified", "").lines().toList()) : null;
            String problem = values.getProperty("problem", "");
            return new Snapshot(provider, report, Long.parseLong(values.getProperty("lastCheckedAt", "0")),
                    Long.parseLong(values.getProperty("nextAttemptAt", "0")), problem.isEmpty() ? null : State.valueOf(problem));
        } catch (IOException | IllegalArgumentException | NullPointerException unavailable) {
            return null;
        }
    }

    private void save(Snapshot next) throws IOException {
        var values = new Properties();
        values.setProperty("provider", next.provider.name());
        values.setProperty("lastCheckedAt", Long.toString(next.lastCheckedAt));
        values.setProperty("nextAttemptAt", Long.toString(next.nextAttemptAt));
        if (next.problem != null) values.setProperty("problem", next.problem.name());
        if (next.report != null) {
            values.setProperty("term", next.report.term());
            values.setProperty("scanned", Integer.toString(next.report.scanned()));
            values.setProperty("total", Integer.toString(next.report.total()));
            values.setProperty("partial", Boolean.toString(next.report.partial()));
            values.setProperty("unverified", String.join("\n", next.report.unverified()));
        }
        Path temporary = Files.createTempFile(directory, "course-sync-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) { values.store(output, null); }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            snapshot = next;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
