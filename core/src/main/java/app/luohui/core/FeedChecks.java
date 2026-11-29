package app.luohui.core;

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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class FeedChecks {
    public static final long INTERVAL = 15 * 60_000L;
    private static final long FIRST_RETRY = 2 * 60_000L;
    private static final long MAX_RETRY = 60 * 60_000L;
    private static final int MAX_FAILURES = 6;

    public record Result(String address, String problem, int announcements, AnnouncementHistory.Progress history, Map<String, Long> articles,
                         String calendarDetail) {
        public Result(String address, String problem) { this(address, problem, -1); }
        public Result(String address, String problem, int announcements) { this(address, problem, announcements, null); }
        public Result(String address, String problem, int announcements, AnnouncementHistory.Progress history) {
            this(address, problem, announcements, history, Collections.emptyMap());
        }
        public Result(String address, String problem, int announcements, AnnouncementHistory.Progress history, Map<String, Long> articles) {
            this(address, problem, announcements, history, articles, "");
        }
    }
    public record Route(String address, String identity) {}
    public record Plan(List<String> due, long nextCheck) {}
    private record Timing(String scope, long nextCheck, int failures) {}
    private record Check(long lastSuccess, String problem, String address, String identity, int announcements, AnnouncementHistory.Progress history,
                         Map<String, Long> articles, String calendarDetail, Timing timing) {}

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
            String identity = previous != null && !previous.identity.isEmpty() ? previous.identity : result.address();
            boolean succeeded = result.problem().isEmpty();
            Timing timing = scope.isEmpty() ? null : nextTiming(previous, scope, retryable && !succeeded, now);
            checks.put(source, succeeded ? new Check(now, "", result.address(), identity, result.announcements(), result.history(), result.articles(),
                    result.calendarDetail(), timing)
                    : new Check(previous == null ? 0 : previous.lastSuccess, result.problem(),
                    previous == null ? "" : previous.address, previous == null ? "" : previous.identity,
                    previous == null ? -1 : previous.announcements,
                    previous == null ? null : previous.history, previous == null ? Collections.emptyMap() : previous.articles,
                    previous == null ? "" : previous.calendarDetail, timing));
        }
        var properties = new Properties();
        checks.forEach((source, check) -> {
            String key = key(source);
            properties.setProperty("success." + key, Long.toString(check.lastSuccess));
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
        return new Timing(scope, now + Math.min(MAX_RETRY, FIRST_RETRY << (failures - 1)), failures);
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
                var articles = new LinkedHashMap<String, Long>();
                for (String field : properties.getProperty("articles." + key, "").split(",")) {
                    int dot = field.indexOf(':');
                    if (dot != 43 || !field.substring(0, dot).matches("[A-Za-z0-9_-]{43}")) continue;
                    try { articles.put(field.substring(0, dot), Long.parseLong(field.substring(dot + 1))); }
                    catch (NumberFormatException invalid) { continue; }
                    if (articles.size() >= FeedDiscovery.MAX_ARTICLE_CHECKS) break;
                }
                checks.put(source, new Check(Long.parseLong(success), properties.getProperty("problem." + key, ""), address, identity, announcements,
                        history, articles, properties.getProperty("calendar." + key, ""), readTiming(properties.getProperty("timing." + key, ""))));
            }
            catch (IllegalArgumentException invalid) { }
        }
        return checks;
    }

    private static Timing readTiming(String text) {
        String[] fields = text.split(":", -1);
        if (fields.length != 3 || !fields[0].matches("[A-Za-z0-9_-]{43}")) return null;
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
