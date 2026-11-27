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
    private record Check(long lastSuccess, String problem) {}

    private final Path file;

    public FeedChecks(Path directory) { file = directory.resolve("web-feed-checks.properties"); }

    public void record(List<String> sources, Map<String, String> results, long now) throws IOException {
        var checks = read(sources);
        for (String source : sources) {
            String problem = results.get(source);
            if (problem == null) continue;
            Check previous = checks.get(source);
            checks.put(source, new Check(problem.isEmpty() ? now : previous == null ? 0 : previous.lastSuccess, problem));
        }
        var properties = new Properties();
        checks.forEach((source, check) -> {
            String key = key(source);
            properties.setProperty("success." + key, Long.toString(check.lastSuccess));
            properties.setProperty("problem." + key, check.problem);
        });
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "feed-checks-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) { properties.store(output, null); }
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    public List<String> describe(List<String> sources, LongFunction<String> date) {
        var checks = read(sources);
        var lines = new ArrayList<String>();
        for (String source : sources) {
            String label = label(source);
            Check check = checks.get(source);
            if (check == null) lines.add(label + " · 待更新");
            else lines.add(label + (check.lastSuccess > 0 ? " · 上次成功 " + date.apply(check.lastSuccess) : "")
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
            try { checks.put(source, new Check(Long.parseLong(success), properties.getProperty("problem." + key, ""))); }
            catch (NumberFormatException invalid) { }
        }
        return checks;
    }

    private static String key(String source) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
}
