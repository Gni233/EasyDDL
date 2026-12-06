package app.easyddl.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public final class FeedRunHealthCases {
    private static final long FIRST = 2_000_000_000_000L;
    private static final long MINUTE = 60_000;
    private static final String ADDRESS = "https://notices.example.org/news.xml";
    private static final List<String> SOURCES = List.of(ADDRESS);
    private static final Intake.Rule RULE = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT),
            EnumSet.of(Intake.Kind.SCHEDULE), 24, true, List.of());
    private static final Intake.Rule DIFFERENT = RULE.withWebScopes(Map.of(ADDRESS,
            new Intake.Scope(EnumSet.of(Intake.Kind.SCHEDULE), List.of("项目"), List.of(), List.of())));

    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("easyddl-feed-health-");
        var file = directory.resolve("web-feed-checks.properties");
        try {
            lastAttemptAndLastSuccessHaveIndependentScopes(directory);
            retainsExactLegacyEvidence(directory, file);
            refusesToInferCurrentEvidenceFromInconsistentMetadata(directory, file);
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
        System.out.println("PASS feed health: zero new originals, current and previous scope, permissions, partial checks and old records");
    }

    private static void lastAttemptAndLastSuccessHaveIndependentScopes(Path directory) throws Exception {
        var checks = new FeedChecks(directory);
        require(read(checks, RULE).health() == SourceStatistics.Health.UNKNOWN && read(checks, RULE).announcements() == -1,
                "an added but unchecked feed is unknown");
        var oldTarget = FeedRefresh.Target.from(RULE, ADDRESS);
        var newTarget = FeedRefresh.Target.from(DIFFERENT, ADDRESS);
        checks.record(SOURCES, oldTarget, new FeedChecks.Result(ADDRESS, "", 0), false, FIRST);
        var ok = read(new FeedChecks(directory), RULE);
        require(ok.health() == SourceStatistics.Health.HEALTHY && ok.lastAttemptAt() == FIRST && ok.lastSuccessAt() == FIRST
                && ok.currentCoverage() && ok.latestAttempt() == FeedChecks.Attempt.SUCCEEDED,
                "an empty but fully checked source is healthy");
        require(read(checks, DIFFERENT).coverage() == FeedChecks.Coverage.PREVIOUS
                && read(checks, DIFFERENT).health() == SourceStatistics.Health.UNKNOWN, "changing rules does not reuse previous coverage");

        checks.record(SOURCES, newTarget, new FeedChecks.Result("", "网页源返回 HTTP 403。"), false, FIRST + MINUTE);
        var denied = read(new FeedChecks(directory), DIFFERENT);
        require(denied.latestAttempt() == FeedChecks.Attempt.PERMISSION_REQUIRED && denied.health() == SourceStatistics.Health.ATTENTION
                && denied.lastAttemptAt() == FIRST + MINUTE && denied.lastSuccessAt() == FIRST
                && denied.lastAttemptScope().equals(newTarget.scheduleKey()) && denied.lastSuccessScope().equals(oldTarget.scheduleKey())
                && denied.coverage() == FeedChecks.Coverage.PREVIOUS && denied.announcements() == 0,
                "403 changes the attempt, preserving older success, its scope and its actual count");
        checks.record(SOURCES, oldTarget, new FeedChecks.Result(ADDRESS, "", 0), false, FIRST);
        require(read(new FeedChecks(directory), DIFFERENT).equals(denied), "an older result cannot overwrite a newer attempt");

        checks.record(SOURCES, newTarget, new FeedChecks.Result(ADDRESS, "", 0).withLimitedCoverage(), false, FIRST + 2 * MINUTE);
        var partial = read(new FeedChecks(directory), DIFFERENT);
        require(partial.latestAttempt() == FeedChecks.Attempt.PARTIAL && partial.health() == SourceStatistics.Health.CHECKING
                && partial.coverage() == FeedChecks.Coverage.PARTIAL && partial.lastSuccessAt() == FIRST + 2 * MINUTE,
                "partial reads have one confirmed fetch but no complete scope claim");
        checks.record(SOURCES, newTarget, new FeedChecks.Result(ADDRESS, "", 0), false, FIRST + 3 * MINUTE);
        checks.record(SOURCES, newTarget, new FeedChecks.Result("", "HTTP 503"), true, FIRST + 4 * MINUTE);
        var failed = read(new FeedChecks(directory), DIFFERENT);
        require(failed.latestAttempt() == FeedChecks.Attempt.FAILED && failed.currentCoverage()
                && failed.health() == SourceStatistics.Health.ATTENTION && failed.lastSuccessAt() == FIRST + 3 * MINUTE,
                "a current successful scope cannot conceal a recent failure");
        var pausedRule = new Intake.Rule(EnumSet.noneOf(Intake.Source.class), EnumSet.of(Intake.Kind.SCHEDULE), 24, true, List.of());
        require(read(checks, pausedRule).health() == SourceStatistics.Health.PAUSED, "paused feeds are never active");
    }

    private static void retainsExactLegacyEvidence(Path directory, Path file) throws Exception {
        var oldTarget = FeedRefresh.Target.from(RULE, ADDRESS);
        var differentTarget = FeedRefresh.Target.from(DIFFERENT, ADDRESS);
        var old = legacy("", oldTarget.scheduleKey(), FIRST + FeedChecks.INTERVAL, 0);
        save(file, old);
        var success = read(new FeedChecks(directory), RULE);
        require(success.lastAttemptAt() == FIRST && success.lastSuccessAt() == FIRST && success.currentCoverage()
                && success.health() == SourceStatistics.Health.HEALTHY, "a successful legacy scheduler record can prove its matching scope");
        old.setProperty(field("calendar"), "本次读取 0 条日程 · 本次仅核对明确更新");
        save(file, old);
        require(read(new FeedChecks(directory), RULE).coverage() == FeedChecks.Coverage.PARTIAL,
                "legacy limited calendar coverage does not become complete");

        save(file, legacy("网页源返回 HTTP 401。", differentTarget.scheduleKey(), FIRST + 3 * MINUTE, 1));
        var denied = read(new FeedChecks(directory), DIFFERENT);
        require(denied.latestAttempt() == FeedChecks.Attempt.PERMISSION_REQUIRED && denied.lastAttemptAt() == FIRST + MINUTE
                && denied.lastSuccessAt() == FIRST && denied.lastSuccessScope().isEmpty() && denied.coverage() == FeedChecks.Coverage.UNKNOWN,
                "legacy failure timing can identify its own scope but cannot explain the preceding success");
        require(read(new FeedChecks(directory), RULE).health() == SourceStatistics.Health.UNKNOWN,
                "a legacy failure of another scope is reported as historical");

        old = legacy("", oldTarget.scheduleKey(), FIRST + FeedChecks.INTERVAL, 0);
        old.remove(field("timing"));
        save(file, old);
        var unscoped = read(new FeedChecks(directory), RULE);
        require(unscoped.lastSuccessAt() == FIRST && unscoped.lastAttemptAt() == FIRST && !unscoped.currentCoverage()
                && unscoped.health() == SourceStatistics.Health.UNKNOWN, "unscoped successful legacy reads keep their dates");
    }

    private static void refusesToInferCurrentEvidenceFromInconsistentMetadata(Path directory, Path file) throws Exception {
        var scope = FeedRefresh.Target.from(RULE, ADDRESS).scheduleKey();
        var malformed = legacy("", scope, FIRST + FeedChecks.INTERVAL, 0);
        malformed.setProperty(field("attempt"), (FIRST + MINUTE) + ":" + scope + ":SUCCEEDED");
        malformed.setProperty(field("success-scope"), scope + ":true");
        save(file, malformed);
        var unknown = read(new FeedChecks(directory), RULE);
        require(unknown.latestAttempt() == FeedChecks.Attempt.UNKNOWN && unknown.health() == SourceStatistics.Health.UNKNOWN
                && unknown.lastSuccessAt() == FIRST, "inconsistent typed attempts are not inferred from legacy scheduling");
    }

    private static FeedChecks.RunHealth read(FeedChecks checks, Intake.Rule rule) { return checks.health(SOURCES, rule).get(ADDRESS); }

    private static Properties legacy(String problem, String scope, long next, int failures) {
        var values = new Properties();
        values.setProperty(field("success"), Long.toString(FIRST));
        values.setProperty(field("problem"), problem);
        values.setProperty(field("address"), ADDRESS);
        values.setProperty(field("timing"), scope + ":" + next + ":" + failures);
        return values;
    }

    private static String field(String name) { return name + "." + FeedChecks.key(ADDRESS); }

    private static void save(Path file, Properties values) throws Exception {
        try (var output = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { values.store(output, null); }
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
