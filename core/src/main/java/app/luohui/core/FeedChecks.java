package app.luohui.core;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Base64;
import java.util.function.LongFunction;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class FeedChecks {
    public record Result(String address, String problem, int announcements, AnnouncementHistory.Progress history) {
        public Result(String address, String problem) { this(address, problem, -1); }
        public Result(String address, String problem, int announcements) { this(address, problem, announcements, null); }
    }
    private record Check(long lastSuccess, String problem, String address, int announcements, AnnouncementHistory.Progress history) {}

    private final Path file;

    public FeedChecks(Path directory) { file = directory.resolve("web-feed-checks.properties"); }

    public void record(List<String> sources, Map<String, Result> results, long now) throws IOException {
        var checks = read(sources);
        for (String source : sources) {
            Result result = results.get(source);
            if (result == null) continue;
            Check previous = checks.get(source);
            checks.put(source, result.problem().isEmpty() ? new Check(now, "", result.address(), result.announcements(), result.history())
                    : new Check(previous == null ? 0 : previous.lastSuccess, result.problem(),
                    previous == null ? "" : previous.address, previous == null ? -1 : previous.announcements, previous == null ? null : previous.history));
        }
        var properties = new Properties();
        checks.forEach((source, check) -> {
            String key = key(source);
            properties.setProperty("success." + key, Long.toString(check.lastSuccess));
            properties.setProperty("problem." + key, check.problem);
            properties.setProperty("address." + key, check.address);
            properties.setProperty("announcements." + key, Integer.toString(check.announcements));
            if (check.history != null) properties.setProperty("history." + key, check.history.encode());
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
        read(sources).forEach((source, check) -> {
            if (!check.address.isEmpty()) addresses.put(source, check.address);
        });
        return addresses;
    }

    public Map<String, AnnouncementHistory.Progress> histories(List<String> sources) {
        var histories = new LinkedHashMap<String, AnnouncementHistory.Progress>();
        read(sources).forEach((source, check) -> {
            if (check.history != null) histories.put(source, check.history);
        });
        return histories;
    }

    public List<String> describe(List<String> sources, LongFunction<String> date) {
        var checks = read(sources);
        var lines = new ArrayList<String>();
        for (String source : sources) {
            String label = label(source);
            Check check = checks.get(source);
            if (check == null) lines.add(label + " · 待更新");
            else lines.add(label + (!check.address.isEmpty() && !check.address.equals(source) ? " → " + label(check.address) : "")
                    + (check.announcements >= 0 ? (check.history == null ? " · 公告列表 " : " · 本次读取 ") + check.announcements + " 条" : "")
                    + (check.history == null ? "" : " · " + check.history.description())
                    + (check.lastSuccess > 0 ? " · 上次成功 " + date.apply(check.lastSuccess) : "")
                    + (check.problem.isEmpty() ? "" : " · " + check.problem));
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
                int announcements = Integer.parseInt(properties.getProperty("announcements." + key, "-1"));
                var history = AnnouncementHistory.Progress.decode(properties.getProperty("history." + key));
                checks.put(source, new Check(Long.parseLong(success), properties.getProperty("problem." + key, ""), address, announcements, history));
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
