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
import java.util.EnumMap;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class CourseSync {
    private static final long INTERVAL = TimeUnit.MINUTES.toMillis(15);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(5);

    record Snapshot(Provider provider, Report report, long lastCheckedAt, long lastAttemptAt, long nextAttemptAt, State problem, String scopeHash,
                    String reportScope) {}

    private final Path directory;
    private final EnumMap<Provider, Snapshot> snapshots = new EnumMap<>(Provider.class);

    CourseSync(Path directory) {
        this.directory = directory;
        var legacy = read(directory.resolve("course-sync.properties"));
        if (legacy != null) snapshots.put(legacy.provider, legacy);
        for (var provider : Provider.values()) {
            var current = read(file(provider));
            if (current != null && current.provider == provider) snapshots.put(provider, current);
        }
    }

    Snapshot snapshot(Provider provider) { return snapshots.get(provider); }
    CourseProgress progress(Provider provider) { return new CourseProgress(directory, provider.name()); }

    private Path file(Provider provider) { return directory.resolve("course-sync-" + provider.name().toLowerCase(Locale.ROOT) + ".properties"); }

    void recordCheckpoints(Provider provider, String scope, String retryScope, String catalog, Set<String> courses, long now) throws IOException {
        progress(provider).remember(retryScope, catalog, courses, now);
        var snapshot = snapshot(provider);
        if (snapshot == null) {
            save(new Snapshot(provider, null, now, now, 0, null, CourseProgress.hash(scope), ""));
        } else if (snapshot.problem == State.LOGIN) {
            long checkedAt = snapshot.report == null ? now : snapshot.lastCheckedAt;
            save(new Snapshot(provider, snapshot.report, checkedAt, now, 0, null, CourseProgress.hash(scope), snapshot.reportScope));
        }
    }

    boolean rememberLogin() {
        Path preference = directory.resolve("course-sign-in.txt");
        if (Files.notExists(preference)) return true;
        try { return !Files.readString(preference).strip().equals("off"); }
        catch (IOException unavailable) { return false; }
    }

    boolean canResume(Provider provider) {
        var snapshot = snapshot(provider);
        return snapshot != null && snapshot.problem != State.LOGIN && rememberLogin();
    }

    long nextCheck(Provider provider, long now, String scope) {
        var snapshot = snapshot(provider);
        if (snapshot == null || !canResume(provider)) return Long.MAX_VALUE;
        if (snapshot.scopeHash.equals(CourseProgress.hash(scope))) return snapshot.nextAttemptAt;
        return snapshot.problem == null ? 0 : Math.max(now, snapshot.nextAttemptAt);
    }

    void restoreLegacy(Iterable<DesktopInbox.Item> items) throws IOException {
        if (!snapshots.isEmpty() || !rememberLogin() || !Files.isRegularFile(directory.resolve("course-work-links.dpapi"))
                || !Files.isDirectory(directory.resolve("chaoxing-webview"))) return;
        var providers = EnumSet.noneOf(Provider.class);
        for (var item : items) {
            if (item.sample() || item.identity() == null || !item.identity().startsWith("live:chaoxing:work:")) continue;
            Provider provider = Provider.forAssignment(item.link());
            if (provider != null) providers.add(provider);
        }
        if (providers.size() == 1) save(new Snapshot(providers.iterator().next(), null, 0, 0, 0, null, "", ""));
    }

    void record(Report report, String scope, long now) throws IOException {
        var snapshot = snapshot(report.provider());
        long previousCheck = snapshot == null ? 0 : snapshot.lastCheckedAt;
        long checkedAt = report.confirmsCoverage() ? now : previousCheck;
        String hash = CourseProgress.hash(scope);
        save(new Snapshot(report.provider(), report, checkedAt, now, now + (report.partial() ? RETRY : INTERVAL), null, hash, hash));
        if (!report.partial()) progress(report.provider()).clear();
    }

    void failed(Provider provider, State problem, String scope, long now) throws IOException {
        if (problem == State.LOGIN) progress(provider).clear();
        var snapshot = snapshot(provider);
        if (snapshot == null && problem == State.LOGIN) {
            save(new Snapshot(provider, null, 0, now, now + RETRY, problem, CourseProgress.hash(scope), ""));
            return;
        }
        if (problem == State.SCANNING || snapshot == null) return;
        save(new Snapshot(provider, snapshot.report, snapshot.lastCheckedAt, now, now + RETRY, problem, CourseProgress.hash(scope), snapshot.reportScope));
    }

    void connected(Provider provider, String scope, long now) throws IOException {
        var prior = snapshot(provider);
        if (prior == null) {
            save(new Snapshot(provider, null, 0, now, now + INTERVAL, null, CourseProgress.hash(scope), ""));
        } else if (prior.problem == State.LOGIN) {
            save(new Snapshot(provider, prior.report, prior.lastCheckedAt, now, Math.max(prior.nextAttemptAt, now + RETRY),
                    null, CourseProgress.hash(scope), prior.reportScope));
        }
    }

    private static Snapshot read(Path file) {
        var values = new Properties();
        try (var input = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(input);
            Provider provider = Provider.valueOf(values.getProperty("provider"));
            Report report = values.containsKey("scanned") ? new Report(provider, values.getProperty("term", ""),
                    Integer.parseInt(values.getProperty("scanned")), Integer.parseInt(values.getProperty("total")),
                    Boolean.parseBoolean(values.getProperty("partial")), values.getProperty("unverified", "").lines().toList()) : null;
            String problem = values.getProperty("problem", "");
            String scope = values.getProperty("scope", "");
            long checkedAt = Long.parseLong(values.getProperty("lastCheckedAt", "0"));
            long attemptedAt = checkedAt;
            String attempted = values.getProperty("lastAttemptAt", "");
            if (!attempted.isEmpty()) {
                try { attemptedAt = Math.max(checkedAt, Long.parseLong(attempted)); }
                catch (NumberFormatException invalid) { /* A damaged optional value cannot erase the saved report. */ }
            }
            return new Snapshot(provider, report, checkedAt, attemptedAt,
                    Long.parseLong(values.getProperty("nextAttemptAt", "0")), problem.isEmpty() ? null : State.valueOf(problem),
                    scope, values.getProperty("reportScope", problem.isEmpty() && report != null ? scope : ""));
        } catch (IOException | IllegalArgumentException | NullPointerException unavailable) {
            return null;
        }
    }

    private void save(Snapshot next) throws IOException {
        Path file = file(next.provider);
        var values = new Properties();
        values.setProperty("provider", next.provider.name());
        values.setProperty("lastCheckedAt", Long.toString(next.lastCheckedAt));
        values.setProperty("lastAttemptAt", Long.toString(next.lastAttemptAt));
        values.setProperty("nextAttemptAt", Long.toString(next.nextAttemptAt));
        values.setProperty("scope", next.scopeHash);
        if (!next.reportScope.isEmpty()) values.setProperty("reportScope", next.reportScope);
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
            snapshots.put(next.provider, next);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
