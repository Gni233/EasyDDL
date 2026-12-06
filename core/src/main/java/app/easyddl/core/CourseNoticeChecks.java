package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** Local coverage for a notice that has a confirmed class but no official assignment. */
public final class CourseNoticeChecks {
    public enum Result { NO_UNIQUE_MATCH, INCOMPLETE, STATUS_UNCONFIRMED }

    public record Check(Result result, long at) {}

    private static final int LIMIT = 512;
    private final Path file;
    private final ZoneId zone;
    private Map<String, Check> checks = new HashMap<>();

    public CourseNoticeChecks(Path directory, ZoneId zone) {
        file = directory.resolve("course-notice-checks.properties");
        this.zone = zone;
        var values = new Properties();
        try (var input = Files.newInputStream(file)) { values.load(input); }
        catch (IOException | IllegalArgumentException unavailable) { return; }
        for (String key : values.stringPropertyNames()) {
            String[] fields = values.getProperty(key).split("\\t", 2);
            if (!CourseProgress.validKey(key) || fields.length != 2) continue;
            try { checks.put(key, new Check(Result.valueOf(fields[0]), Long.parseLong(fields[1]))); }
            catch (IllegalArgumentException invalid) { }
        }
    }

    public Check get(String key, long now) {
        var check = checks.get(key);
        return check != null && recent(check, now) ? check : null;
    }

    public void record(Iterable<String> keys, Result result, long now) throws IOException {
        var results = new HashMap<String, Result>();
        for (String key : keys) results.put(key, result);
        record(results, now);
    }

    public void record(Map<String, Result> results, long now) throws IOException {
        var next = new HashMap<>(checks);
        next.values().removeIf(entry -> !recent(entry, now));
        results.forEach((key, result) -> {
            if (CourseProgress.validKey(key)) next.put(key, new Check(result, now));
        });
        if (next.equals(checks)) return;
        var saved = new Properties();
        next.entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.comparingLong(Check::at).reversed()))
                .limit(LIMIT).forEach(entry -> saved.setProperty(entry.getKey(), entry.getValue().result.name() + "\t" + entry.getValue().at));
        Path temporary = Files.createTempFile(file.getParent(), "course-notice-checks-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { saved.store(output, null); }
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
            next.keySet().retainAll(saved.stringPropertyNames());
            checks = next;
        } finally { Files.deleteIfExists(temporary); }
    }

    private boolean recent(Check check, long now) {
        return check.at > 0 && check.at >= CourseReview.cutoff(now, zone) && check.at <= now;
    }
}
