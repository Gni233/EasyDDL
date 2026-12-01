package app.luohui.windows;

import app.luohui.core.AgendaSelection;
import app.luohui.core.CourseLinks;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Stores a follow-up check for an assignment whose return check could not read a receipt. */
final class PendingCourseReceipts {
    private static final long RETRY = 5 * 60_000L;

    record Request(AgendaSelection.Opened work, String key, long earliest, boolean retry) {}

    private final Path file;
    private Map<String, Request> entries = new LinkedHashMap<>();

    PendingCourseReceipts(Path directory) {
        file = directory.resolve("course-return-checks.properties");
        var values = new Properties();
        try (var input = Files.newInputStream(file)) { values.load(input); }
        catch (IOException | IllegalArgumentException unavailable) { return; }
        for (String key : values.stringPropertyNames()) {
            var fields = values.getProperty(key).split("\n", -1);
            if (fields.length != 2 && (fields.length != 3 || !fields[2].equals("once"))
                    || key.length() > 1024 || key.indexOf('|') < 1) continue;
            var work = AgendaSelection.Opened.stored(fields[0]);
            if (work == null) continue;
            try {
                long earliest = Long.parseLong(fields[1]);
                if (earliest >= work.at()) entries.put(key, new Request(work, key, earliest, fields.length == 2));
            } catch (NumberFormatException ignored) { }
        }
    }

    List<Request> ordered() {
        return entries.values().stream().sorted(Comparator.comparingLong(Request::earliest)).toList();
    }

    void add(AgendaSelection.Ref ref, String key, long now, boolean retry) throws IOException {
        boolean keepRetry = retry || entries.values().stream().anyMatch(request -> request.retry()
                && CourseLinks.assignmentMatch(key, request.key()) != 0);
        var updated = new LinkedHashMap<>(entries);
        updated.keySet().removeIf(pending -> CourseLinks.assignmentMatch(key, pending) != 0);
        updated.put(key, new Request(new AgendaSelection.Opened(ref, now), key, now, keepRetry));
        save(updated);
    }

    void finish(Request request, boolean received, long now) throws IOException {
        if (!request.equals(entries.get(request.key()))) return;
        var updated = new LinkedHashMap<>(entries);
        if (received || !request.retry()) updated.remove(request.key());
        else updated.put(request.key(), new Request(request.work(), request.key(), now + RETRY, true));
        save(updated);
    }

    private void save(Map<String, Request> updated) throws IOException {
        var values = new Properties();
        updated.forEach((key, request) -> values.setProperty(key, request.work().encode() + "\n" + request.earliest()
                + (request.retry() ? "" : "\nonce")));
        Path temp = Files.createTempFile(file.getParent(), "course-return-checks-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) { values.store(output, null); }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            entries = updated;
        } finally { Files.deleteIfExists(temp); }
    }
}
