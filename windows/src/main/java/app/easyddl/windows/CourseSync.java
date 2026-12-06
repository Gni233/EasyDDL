package app.easyddl.windows;

import app.easyddl.windows.ChaoxingConnect.Provider;
import app.easyddl.windows.ChaoxingConnect.Report;
import app.easyddl.windows.ChaoxingConnect.State;
import app.easyddl.core.CourseProgress;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class CourseSync {
    private static final long INTERVAL = TimeUnit.MINUTES.toMillis(15);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(5);
    private static final long RECENT = 30_000;

    record Completion(long at, String scope, String term, int total) {
        boolean matches(String scopeHash) { return scope.equals(scopeHash); }
    }

    record Snapshot(Provider provider, Report report, long lastCheckedAt, long lastAttemptAt, long nextAttemptAt, State problem, String scopeHash,
                    String reportScope, Completion completion) {
        boolean recentlyComplete(String scope, long now) {
            String current = CourseProgress.hash(scope);
            return problem == null && report != null && !report.partial() && completion != null
                    && completion.at == lastAttemptAt && completion.matches(current) && reportScope.equals(current)
                    && completion.at > now - RECENT && completion.at <= now;
        }

        String coverage(String scopeHash) {
            var lines = new ArrayList<String>(3);
            if (report != null && (report.partial() || completion == null)) {
                String label = !reportScope.equals(scopeHash) ? "先前范围核对" : problem == null ? "本次核对" : "上次核对";
                lines.add(label + " " + report.scanned() + " / " + report.total() + " 门" + termSuffix(report.term()));
            }
            if (completion != null) {
                String label = completion.matches(scopeHash) ? "上次完整核对" : "先前范围完整核对";
                lines.add(label + " " + completion.total + " / " + completion.total + " 门" + termSuffix(completion.term));
            }
            if (report != null && !report.unverified().isEmpty()) {
                lines.add((reportScope.equals(scopeHash) ? "待核对" : "先前范围待核对") + " · "
                        + String.join("、", report.unverified().stream().limit(3).toList())
                        + (report.unverified().size() > 3 ? " 等" : ""));
            }
            return String.join("\n", lines);
        }

        private static String termSuffix(String term) { return term.isEmpty() ? "" : " · " + term; }
    }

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
            save(new Snapshot(provider, null, now, now, 0, null, CourseProgress.hash(scope), "", null));
        } else if (snapshot.problem == State.LOGIN) {
            long checkedAt = snapshot.report == null ? now : snapshot.lastCheckedAt;
            save(new Snapshot(provider, snapshot.report, checkedAt, now, 0, null, CourseProgress.hash(scope),
                    snapshot.reportScope, snapshot.completion));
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
        if (providers.size() == 1) save(new Snapshot(providers.iterator().next(), null, 0, 0, 0, null, "", "", null));
    }

    void record(Report report, String scope, long now) throws IOException {
        var snapshot = snapshot(report.provider());
        long previousCheck = snapshot == null ? 0 : snapshot.lastCheckedAt;
        long checkedAt = report.confirmsCoverage() ? now : previousCheck;
        String hash = CourseProgress.hash(scope);
        var completion = !report.partial() ? new Completion(now, hash, report.term(), report.total())
                : snapshot == null ? null : snapshot.completion;
        save(new Snapshot(report.provider(), report, checkedAt, now, now + (report.partial() ? RETRY : INTERVAL),
                null, hash, hash, completion));
        if (!report.partial()) progress(report.provider()).clear();
    }

    void failed(Provider provider, State problem, String scope, long now) throws IOException {
        if (problem == State.LOGIN) progress(provider).clear();
        var snapshot = snapshot(provider);
        if (snapshot == null && problem == State.LOGIN) {
            save(new Snapshot(provider, null, 0, now, now + RETRY, problem, CourseProgress.hash(scope), "", null));
            return;
        }
        if (problem == State.SCANNING || snapshot == null) return;
        save(new Snapshot(provider, snapshot.report, snapshot.lastCheckedAt, now, now + RETRY, problem, CourseProgress.hash(scope),
                snapshot.reportScope, snapshot.completion));
    }

    void connected(Provider provider, String scope, long now) throws IOException {
        var prior = snapshot(provider);
        if (prior == null) {
            save(new Snapshot(provider, null, 0, now, now + INTERVAL, null, CourseProgress.hash(scope), "", null));
        } else if (prior.problem == State.LOGIN) {
            save(new Snapshot(provider, prior.report, prior.lastCheckedAt, now, Math.max(prior.nextAttemptAt, now + RETRY),
                    null, CourseProgress.hash(scope), prior.reportScope, prior.completion));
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
            String reportScope = values.getProperty("reportScope", problem.isEmpty() && report != null ? scope : "");
            var completion = readCompletion(values, attemptedAt);
            if (completion == null && report != null && !report.partial() && checkedAt > 0 && !reportScope.isEmpty()) {
                completion = new Completion(checkedAt, reportScope, report.term(), report.total());
            }
            return new Snapshot(provider, report, checkedAt, attemptedAt,
                    Long.parseLong(values.getProperty("nextAttemptAt", "0")), problem.isEmpty() ? null : State.valueOf(problem),
                    scope, reportScope, completion);
        } catch (IOException | IllegalArgumentException | NullPointerException unavailable) {
            return null;
        }
    }

    private static Completion readCompletion(Properties values, long attemptedAt) {
        try {
            long at = Long.parseLong(values.getProperty("completeAt", "0"));
            int total = Integer.parseInt(values.getProperty("completeTotal", "-1"));
            String scope = values.getProperty("completeScope", "");
            if (at <= 0 || at > attemptedAt || total < 0 || total > 120 || scope.isBlank()) return null;
            return new Completion(at, scope, values.getProperty("completeTerm", ""), total);
        } catch (NumberFormatException invalid) { return null; }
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
        if (next.completion != null) {
            values.setProperty("completeAt", Long.toString(next.completion.at));
            values.setProperty("completeTotal", Integer.toString(next.completion.total));
            values.setProperty("completeScope", next.completion.scope);
            values.setProperty("completeTerm", next.completion.term);
        }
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
