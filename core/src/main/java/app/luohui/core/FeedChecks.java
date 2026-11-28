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
    private record Check(long lastSuccess, String problem, String address, String identity, int announcements, AnnouncementHistory.Progress history,
                         Map<String, Long> articles, String calendarDetail) {}

    private final Path file;

    public FeedChecks(Path directory) { file = directory.resolve("web-feed-checks.properties"); }

    public void record(List<String> sources, Map<String, Result> results, long now) throws IOException {
        var checks = read(sources);
        for (String source : sources) {
            Result result = results.get(source);
            if (result == null) continue;
            Check previous = checks.get(source);
            String identity = previous != null && !previous.identity.isEmpty() ? previous.identity : result.address();
            checks.put(source, result.problem().isEmpty() ? new Check(now, "", result.address(), identity, result.announcements(), result.history(), result.articles(), result.calendarDetail())
                    : new Check(previous == null ? 0 : previous.lastSuccess, result.problem(),
                    previous == null ? "" : previous.address, previous == null ? "" : previous.identity,
                    previous == null ? -1 : previous.announcements,
                    previous == null ? null : previous.history, previous == null ? Collections.emptyMap() : previous.articles,
                    previous == null ? "" : previous.calendarDetail));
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
                        history, articles, properties.getProperty("calendar." + key, "")));
            }
            catch (IllegalArgumentException invalid) { }
        }
        return checks;
    }

    static String key(String source) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
}
