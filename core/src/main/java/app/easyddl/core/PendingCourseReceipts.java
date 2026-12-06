package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Stores a follow-up check for an assignment whose return check could not read a receipt. */
public final class PendingCourseReceipts {
    private static final long RETRY = 5 * 60_000L;
    private static final long SUBMISSION_GRACE = 20_000L;
    private static final long SUBMISSION_EXPIRY = 30 * 60_000L;

    public record Request(AgendaSelection.Opened work, String key, long earliest, boolean retry, boolean submittedOnly) {
        public boolean accepts(CourseChecks.Receipt receipt) {
            return receipt != null && receipt.checkedAt() >= work.at()
                    && (!submittedOnly || receipt.status() == CourseChecks.Status.SUBMITTED);
        }

        public boolean expired(long now) { return pastRetryWindow(now) && earliest > work.at() + SUBMISSION_GRACE; }

        private boolean pastRetryWindow(long now) { return submittedOnly && now - work.at() >= SUBMISSION_EXPIRY; }
    }

    private final Path file;
    private Map<String, Request> entries = new LinkedHashMap<>();

    public PendingCourseReceipts(Path directory) {
        file = directory.resolve("course-return-checks.properties");
        var values = new Properties();
        try (var input = Files.newInputStream(file)) { values.load(input); }
        catch (IOException | IllegalArgumentException unavailable) { return; }
        for (String key : values.stringPropertyNames()) {
            var fields = values.getProperty(key).split("\n", -1);
            if (fields.length != 2 && (fields.length != 3 || !fields[2].equals("once") && !fields[2].equals("submission"))
                    || key.length() > 1024 || key.indexOf('|') < 1) continue;
            var work = AgendaSelection.Opened.stored(fields[0]);
            if (work == null) continue;
            try {
                long earliest = Long.parseLong(fields[1]);
                boolean submission = fields.length == 3 && fields[2].equals("submission");
                if (earliest >= work.at()) entries.put(key, new Request(work, key, earliest, fields.length == 2 || submission, submission));
            } catch (NumberFormatException ignored) { }
        }
    }

    public synchronized List<Request> ordered() {
        var ordered = new ArrayList<>(entries.values());
        ordered.sort(Comparator.comparingLong(Request::earliest));
        return List.copyOf(ordered);
    }

    public synchronized boolean current(Request request) { return request.equals(entries.get(request.key())); }

    public synchronized void add(AgendaSelection.Ref ref, String key, long now, boolean retry) throws IOException {
        var current = entries.get(key);
        if (current != null && current.submittedOnly() && !current.expired(now)) return;
        if (entries.values().stream().anyMatch(request -> request.submittedOnly() && !request.expired(now)
                && request.work().ref().equals(ref) && CourseLinks.issuedAnswerOf(key, request.key()))) return;
        boolean keepRetry = retry || entries.values().stream().anyMatch(request -> request.retry()
                && CourseLinks.assignmentMatch(key, request.key()) != 0);
        var updated = new LinkedHashMap<>(entries);
        updated.values().removeIf(pending -> CourseLinks.assignmentMatch(key, pending.key()) != 0
                && (!pending.submittedOnly() || pending.expired(now)));
        updated.put(key, new Request(new AgendaSelection.Opened(ref, now), key, now, keepRetry, false));
        save(updated);
    }

    public synchronized void addSubmission(AgendaSelection.Ref ref, String key, long sentAt) throws IOException {
        var current = entries.get(key);
        if (current != null && current.submittedOnly() && current.work().at() >= sentAt) return;
        var updated = new LinkedHashMap<>(entries);
        updated.values().removeIf(request -> !request.submittedOnly() && request.work().ref().equals(ref)
                && CourseLinks.issuedAnswerOf(request.key(), key));
        updated.put(key, new Request(new AgendaSelection.Opened(ref, sentAt), key, sentAt + SUBMISSION_GRACE, true, true));
        save(updated);
    }

    public synchronized void finish(Request request, boolean received, long now) throws IOException {
        if (!current(request)) return;
        var updated = new LinkedHashMap<>(entries);
        if (received || !request.retry() || request.pastRetryWindow(now)) updated.remove(request.key());
        else updated.put(request.key(), new Request(request.work(), request.key(), now + RETRY, true, request.submittedOnly()));
        save(updated);
    }

    private void save(Map<String, Request> updated) throws IOException {
        var values = new Properties();
        updated.forEach((key, request) -> values.setProperty(key, request.work().encode() + "\n" + request.earliest()
                + (request.submittedOnly() ? "\nsubmission" : request.retry() ? "" : "\nonce")));
        Path temp = Files.createTempFile(file.getParent(), "course-return-checks-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) { values.store(output, null); }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            entries = updated;
        } finally { Files.deleteIfExists(temp); }
    }
}
