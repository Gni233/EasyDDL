package app.easyddl.core;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Base64;
import java.util.function.LongFunction;
import java.util.regex.Pattern;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class FeedChecks {
    public static final long INTERVAL = 15 * 60_000L;
    private static final long FIRST_RETRY = 2 * 60_000L;
    private static final long MAX_RETRY = 60 * 60_000L;
    private static final int MAX_FAILURES = 6;
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern ACCESS_FAILURE = Pattern.compile("(?:网页源返回 )?HTTP (?:401|403)[.。]?");

    public record Result(String address, String problem, int announcements, AnnouncementHistory.Progress history, Map<String, Long> articles,
                         String calendarDetail, boolean limitedCoverage) {
        public Result(String address, String problem) { this(address, problem, -1); }
        public Result(String address, String problem, int announcements) { this(address, problem, announcements, null); }
        public Result(String address, String problem, int announcements, AnnouncementHistory.Progress history) {
            this(address, problem, announcements, history, Collections.emptyMap());
        }
        public Result(String address, String problem, int announcements, AnnouncementHistory.Progress history, Map<String, Long> articles) {
            this(address, problem, announcements, history, articles, "");
        }

        public Result(String address, String problem, int announcements, AnnouncementHistory.Progress history, Map<String, Long> articles,
                      String calendarDetail) {
            this(address, problem, announcements, history, articles, calendarDetail, false);
        }

        public Result withLimitedCoverage() { return new Result(address, problem, announcements, history, articles, calendarDetail, true); }
    }
    public record Route(String address, String identity) {}
    public record Plan(List<String> due, long nextCheck) {}
    public enum Attempt { UNKNOWN, SUCCEEDED, PARTIAL, PERMISSION_REQUIRED, FAILED }
    public enum Coverage { UNKNOWN, CURRENT, PARTIAL, PREVIOUS }

    /** Announcements and calendar detail describe the last successful check. */
    public record RunHealth(long lastAttemptAt, long lastSuccessAt, Attempt latestAttempt, String lastAttemptScope,
                            String lastSuccessScope, boolean attemptMatchesCurrentScope, Coverage coverage, boolean active,
                            int announcements, String calendarDetail) {
        public boolean currentCoverage() { return coverage == Coverage.CURRENT; }

        public SourceStatistics.Health health() {
            if (!active) return SourceStatistics.Health.PAUSED;
            if (!attemptMatchesCurrentScope) return SourceStatistics.Health.UNKNOWN;
            return switch (latestAttempt) {
                case SUCCEEDED -> currentCoverage() ? SourceStatistics.Health.HEALTHY : SourceStatistics.Health.UNKNOWN;
                case PARTIAL -> SourceStatistics.Health.CHECKING;
                case PERMISSION_REQUIRED, FAILED -> SourceStatistics.Health.ATTENTION;
                case UNKNOWN -> SourceStatistics.Health.UNKNOWN;
            };
        }
    }

    private record Observation(long at, String scope, Attempt result) {}
    private record SuccessScope(String scope, boolean complete) {}
    private record Timing(String scope, long nextCheck, int failures) {}
    private record Check(long lastSuccess, String problem, String address, String identity, int announcements, AnnouncementHistory.Progress history,
                         Map<String, Long> articles, String calendarDetail, Timing timing, Observation attempt, SuccessScope successScope) {}

    private final Path file;

    public FeedChecks(Path directory) { file = directory.resolve("web-feed-checks.properties"); }

    public void record(List<String> sources, Map<String, Result> results, long now) throws IOException {
        record(sources, results, "", false, now);
    }

    public void record(List<String> sources, FeedRefresh.Target target, Result result, boolean retryable, long now) throws IOException {
        record(sources, Map.of(target.address(), result), target.scheduleKey(), retryable, now);
    }

    private void record(List<String> sources, Map<String, Result> results, String scope, boolean retryable, long now) throws IOException {
        var checks = read(sources);
        for (String source : sources) {
            Result result = results.get(source);
            if (result == null) continue;
            Check previous = checks.get(source);
            if (previous != null && previous.attempt.at > now) continue;
            String identity = previous != null && !previous.identity.isEmpty() ? previous.identity : result.address();
            boolean succeeded = result.problem().isEmpty();
            boolean complete = !result.limitedCoverage() && !limitedHistory(result.history());
            var observation = new Observation(now, scope, classifyAttempt(result.problem(), complete));
            Timing timing = scope.isEmpty() ? null : nextTiming(previous, scope, retryable && !succeeded, now);
            checks.put(source, succeeded ? new Check(now, "", result.address(), identity, result.announcements(), result.history(), result.articles(),
                    result.calendarDetail(), timing, observation, new SuccessScope(scope, complete))
                    : new Check(previous == null ? 0 : previous.lastSuccess, result.problem(),
                    previous == null ? "" : previous.address, previous == null ? "" : previous.identity,
                    previous == null ? -1 : previous.announcements,
                    previous == null ? null : previous.history, previous == null ? Collections.emptyMap() : previous.articles,
                    previous == null ? "" : previous.calendarDetail, timing, observation,
                    previous == null ? new SuccessScope("", false) : previous.successScope));
        }
        var properties = new Properties();
        checks.forEach((source, check) -> {
            String key = key(source);
            properties.setProperty("success." + key, Long.toString(check.lastSuccess));
            properties.setProperty("attempt." + key, check.attempt.at + ":" + check.attempt.scope + ":" + check.attempt.result);
            properties.setProperty("success-scope." + key, check.successScope.scope + ":" + check.successScope.complete);
            properties.setProperty("problem." + key, check.problem);
            properties.setProperty("address." + key, check.address);
            if (!check.identity.isEmpty()) properties.setProperty("identity." + key, check.identity);
            properties.setProperty("announcements." + key, Integer.toString(check.announcements));
            if (!check.calendarDetail.isEmpty()) properties.setProperty("calendar." + key, check.calendarDetail);
            if (check.history != null) properties.setProperty("history." + key, check.history.encode());
            if (check.timing != null) {
                properties.setProperty("timing." + key, check.timing.scope + ":" + check.timing.nextCheck + ":" + check.timing.failures);
            }
            if (!check.articles.isEmpty()) {
                var fields = new ArrayList<String>();
                check.articles.forEach((article, until) -> fields.add(article + ":" + until));
                properties.setProperty("articles." + key, String.join(",", fields));
            }
        });
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "feed-checks-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) { properties.store(output, null); }
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private static Timing nextTiming(Check previous, String scope, boolean transientFailure, long now) {
        if (!transientFailure) return new Timing(scope, now + INTERVAL, 0);
        var timing = previous == null ? null : previous.timing;
        int failures = timing != null && timing.scope.equals(scope) ? Math.min(MAX_FAILURES, timing.failures + 1) : 1;
        return new Timing(scope, now + waitAfter(failures), failures);
    }

    private static long waitAfter(int failures) { return failures == 0 ? INTERVAL : Math.min(MAX_RETRY, FIRST_RETRY << (failures - 1)); }

    private static Attempt classifyAttempt(String problem, boolean complete) {
        if (problem.isEmpty()) return complete ? Attempt.SUCCEEDED : Attempt.PARTIAL;
        return ACCESS_FAILURE.matcher(problem).matches() ? Attempt.PERMISSION_REQUIRED : Attempt.FAILED;
    }

    private static boolean limitedHistory(AnnouncementHistory.Progress history) {
        return history != null && switch (history.stop()) {
            case MORE, LIMIT, UNVERIFIED -> true;
            case END, AGE -> false;
        };
    }

    public Plan plan(List<String> sources, Intake.Rule rule, long now) {
        var active = rule.activeWebFeeds(sources);
        var recorded = read(active);
        var due = new ArrayList<String>();
        long earliest = Long.MAX_VALUE;
        for (String source : active) {
            var timing = currentTiming(recorded.get(source), rule, source);
            long next = timing == null || timing.nextCheck - now > MAX_RETRY ? 0 : timing.nextCheck;
            if (next <= now) due.add(source);
            earliest = Math.min(earliest, next);
        }
        return new Plan(List.copyOf(due), earliest == Long.MAX_VALUE ? -1 : earliest);
    }

    private static Timing currentTiming(Check check, Intake.Rule rule, String source) {
        if (check == null || check.timing == null) return null;
        return rule == null || FeedRefresh.Target.from(rule, source).scheduleKey().equals(check.timing.scope) ? check.timing : null;
    }

    public Map<String, String> resolved(List<String> sources) {
        var addresses = new LinkedHashMap<String, String>();
        routes(sources).forEach((source, route) -> addresses.put(source, route.address));
        return addresses;
    }

    public Map<String, Route> routes(List<String> sources) {
        var routes = new LinkedHashMap<String, Route>();
        read(sources).forEach((source, check) -> {
            if (!check.address.isEmpty()) routes.put(source, new Route(check.address, check.identity));
        });
        return routes;
    }

    public Map<String, AnnouncementHistory.Progress> histories(List<String> sources) {
        var histories = new LinkedHashMap<String, AnnouncementHistory.Progress>();
        read(sources).forEach((source, check) -> {
            if (check.history != null) histories.put(source, check.history);
        });
        return histories;
    }

    public Map<String, Map<String, Long>> articles(List<String> sources) {
        var articles = new LinkedHashMap<String, Map<String, Long>>();
        read(sources).forEach((source, check) -> articles.put(source, check.articles));
        return articles;
    }

    public List<String> describe(List<String> sources, LongFunction<String> date) {
        return describe(sources, null, date);
    }

    public List<String> describe(List<String> sources, Intake.Rule rule, LongFunction<String> date) {
        return coverage(sources, rule, date).stream().map(SourceStatus::text).collect(java.util.stream.Collectors.toList());
    }

    public record SourceStatus(boolean calendar, boolean active, String text) {}

    public Map<String, RunHealth> health(List<String> sources, Intake.Rule rule) {
        var checks = read(sources);
        var states = new LinkedHashMap<String, RunHealth>();
        for (String source : sources) {
            boolean active = rule == null || rule.usesWeb(source);
            String scope = rule == null ? "" : FeedRefresh.Target.from(rule, source).scheduleKey();
            var check = checks.get(source);
            if (check == null) {
                states.put(source, new RunHealth(0, 0, Attempt.UNKNOWN, "", "", false, Coverage.UNKNOWN, active, -1, ""));
                continue;
            }
            var attempt = check.attempt;
            var success = check.successScope;
            boolean currentAttempt = !scope.isEmpty() && scope.equals(attempt.scope);
            Coverage coverage = success.scope.isEmpty() || scope.isEmpty() ? Coverage.UNKNOWN
                    : !scope.equals(success.scope) ? Coverage.PREVIOUS : success.complete ? Coverage.CURRENT : Coverage.PARTIAL;
            states.put(source, new RunHealth(attempt.at, check.lastSuccess, attempt.result, attempt.scope,
                    success.scope, currentAttempt, coverage, active, check.lastSuccess > 0 ? check.announcements : -1,
                    check.lastSuccess > 0 ? check.calendarDetail : ""));
        }
        return Collections.unmodifiableMap(states);
    }

    public List<SourceStatus> coverage(List<String> sources, Intake.Rule rule, LongFunction<String> date) {
        var checks = read(sources);
        var lines = new ArrayList<SourceStatus>();
        for (String source : sources) {
            Check check = checks.get(source);
            boolean calendar = rule != null && rule.calendarFeed(source) || check != null && !check.calendarDetail.isEmpty();
            String label = calendar ? "日历 · " + FeedReader.address(source).getHost() : label(source);
            String scope = rule == null ? "" : rule.webSummary(source);
            if (!scope.isEmpty()) label += " · " + scope;
            boolean active = rule == null || rule.usesWeb(source);
            String text;
            if (!active) text = label + " · 已暂停";
            else if (check == null) text = label + " · 待更新";
            else text = label + (!calendar && !check.address.isEmpty() && !check.address.equals(source) ? " → " + label(check.address) : "")
                    + (check.announcements >= 0 ? (check.history == null ? " · 公告列表 " : " · 本次读取 ") + check.announcements + " 条" : "")
                    + (check.history == null ? "" : " · " + check.history.description())
                    + (check.calendarDetail.isEmpty() ? "" : " · " + check.calendarDetail)
                    + (check.lastSuccess > 0 ? " · 上次成功 " + date.apply(check.lastSuccess) : "")
                    + (check.problem.isEmpty() ? "" : " · " + check.problem);
            var timing = active ? currentTiming(check, rule, source) : null;
            if (timing != null && timing.failures > 0) text += " · 下次尝试 " + date.apply(timing.nextCheck);
            lines.add(new SourceStatus(calendar, active, text));
        }
        return lines;
    }

    public static String label(String source) {
        URI url = FeedReader.address(source);
        String path = url.getRawPath();
        String name = url.getHost() + (url.getPort() < 0 ? "" : ":" + url.getPort()) + ("/".equals(path) ? "" : path);
        return name.length() <= 72 ? name : name.substring(0, 71) + "…";
    }

    private Map<String, Check> read(List<String> sources) {
        var checks = new LinkedHashMap<String, Check>();
        var properties = new Properties();
        try (var input = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { properties.load(input); }
        catch (IOException | IllegalArgumentException unavailable) { return checks; }
        for (String source : sources) {
            String key = key(source);
            String success = properties.getProperty("success." + key);
            if (success == null) continue;
            try {
                String address = properties.getProperty("address." + key, "");
                if (!address.isEmpty()) FeedReader.address(address);
                String identity = properties.getProperty("identity." + key, address);
                var origin = FeedReader.address(source);
                if (FeedDiscovery.sameSite(origin, origin, identity) == null) identity = address;
                int announcements = Integer.parseInt(properties.getProperty("announcements." + key, "-1"));
                var history = AnnouncementHistory.Progress.decode(properties.getProperty("history." + key));
                long lastSuccess = Long.parseLong(success);
                if (lastSuccess < 0) continue;
                String problem = properties.getProperty("problem." + key, "");
                String calendarDetail = properties.getProperty("calendar." + key, "");
                var timing = readTiming(properties.getProperty("timing." + key, ""));
                String attemptValue = properties.getProperty("attempt." + key);
                String scopeValue = properties.getProperty("success-scope." + key);
                boolean legacy = attemptValue == null && scopeValue == null;
                var attempt = legacy ? legacyAttempt(lastSuccess, problem, history, calendarDetail, timing) : readAttempt(attemptValue, lastSuccess, problem);
                var scope = legacy && (attempt.result == Attempt.SUCCEEDED || attempt.result == Attempt.PARTIAL)
                        ? new SuccessScope(attempt.scope, attempt.result == Attempt.SUCCEEDED) : readSuccessScope(scopeValue, lastSuccess);
                var articles = new LinkedHashMap<String, Long>();
                for (String field : properties.getProperty("articles." + key, "").split(",")) {
                    int dot = field.indexOf(':');
                    if (dot != 43 || !field.substring(0, dot).matches("[A-Za-z0-9_-]{43}")) continue;
                    try { articles.put(field.substring(0, dot), Long.parseLong(field.substring(dot + 1))); }
                    catch (NumberFormatException invalid) { continue; }
                    if (articles.size() >= FeedDiscovery.MAX_ARTICLE_CHECKS) break;
                }
                checks.put(source, new Check(lastSuccess, problem, address, identity, announcements, history, articles,
                        calendarDetail, timing, attempt, scope));
            }
            catch (IllegalArgumentException invalid) { }
        }
        return checks;
    }

    private static Observation legacyAttempt(long success, String problem, AnnouncementHistory.Progress history, String calendarDetail, Timing timing) {
        if (problem.isEmpty()) {
            if (success <= 0) return new Observation(0, "", Attempt.UNKNOWN);
            boolean complete = !limitedHistory(history) && (calendarDetail.isEmpty() || calendarDetail.matches("本次读取 [0-9]+ 条日程"));
            String scope = timing != null && timing.failures == 0 && timing.nextCheck - INTERVAL == success ? timing.scope : "";
            return new Observation(success, scope, complete ? Attempt.SUCCEEDED : Attempt.PARTIAL);
        }
        long at = timing == null ? 0 : timing.nextCheck - waitAfter(timing.failures);
        var attempt = classifyAttempt(problem, false);
        return at > 0 && at >= success ? new Observation(at, timing.scope, attempt) : new Observation(0, "", attempt);
    }

    private static Observation readAttempt(String encoded, long success, String problem) {
        if (encoded != null) {
            String[] fields = encoded.split(":", -1);
            if (fields.length == 3 && validScope(fields[1])) {
                try {
                    long at = Long.parseLong(fields[0]);
                    var attempt = Attempt.valueOf(fields[2]);
                    boolean worked = attempt == Attempt.SUCCEEDED || attempt == Attempt.PARTIAL;
                    if (at > 0 && at >= success && (worked ? at == success && problem.isEmpty()
                            : attempt == classifyAttempt(problem, false) && !problem.isEmpty())) return new Observation(at, fields[1], attempt);
                } catch (IllegalArgumentException invalid) { }
            }
        }
        return new Observation(0, "", Attempt.UNKNOWN);
    }

    private static SuccessScope readSuccessScope(String encoded, long success) {
        if (encoded != null && success > 0) {
            String[] fields = encoded.split(":", -1);
            if (fields.length == 2 && validScope(fields[0]) && (fields[1].equals("true") || fields[1].equals("false"))) {
                return new SuccessScope(fields[0], Boolean.parseBoolean(fields[1]));
            }
        }
        return new SuccessScope("", false);
    }

    private static boolean validScope(String scope) { return scope.isEmpty() || SCOPE.matcher(scope).matches(); }

    private static Timing readTiming(String text) {
        String[] fields = text.split(":", -1);
        if (fields.length != 3 || !SCOPE.matcher(fields[0]).matches()) return null;
        try {
            long next = Long.parseLong(fields[1]);
            int failures = Integer.parseInt(fields[2]);
            return next > 0 && failures >= 0 && failures <= MAX_FAILURES ? new Timing(fields[0], next, failures) : null;
        } catch (NumberFormatException invalid) { return null; }
    }

    static String key(String source) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
}
