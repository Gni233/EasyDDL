package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** Local delivery thresholds for both single and repeated reminders. */
public final class ReminderProgress {
    private record Delivery(long deadline, long at, boolean markerAware) {}

    private final Path file;
    private final Map<Long, Delivery> sent = new TreeMap<>();

    private ReminderProgress(Path file) { this.file = file; }

    public static ReminderProgress read(Path directory, long now) throws IOException {
        var progress = new ReminderProgress(directory.resolve("reminder-progress.tsv"));
        try (var input = Files.newBufferedReader(progress.file)) {
            for (String line; (line = input.readLine()) != null; ) {
                var fields = line.split("\t");
                if (fields.length != 3 && (fields.length != 4 || !"v2".equals(fields[3]))) continue;
                try {
                    long id = Long.parseLong(fields[0]);
                    long deadline = Long.parseLong(fields[1]);
                    long at = Long.parseLong(fields[2]);
                    // A recovered journal can contain several stages for the same deadline.
                    // Keep the highest stage even if an older row comes last.
                    if (id > 0 && deadline > now && at > 0 && at < deadline) {
                        progress.record(id, deadline, at, fields.length == 4);
                    }
                } catch (NumberFormatException corruptRow) {
                    // Leave other items' receipts intact.
                }
            }
        } catch (NoSuchFileException firstReminder) {
            // The journal is created when the first reminder is sent.
        }
        return progress;
    }

    public boolean isEmpty() { return sent.isEmpty(); }

    public long through(long id, long deadline) {
        var delivered = sent.get(id);
        return delivered != null && delivered.deadline == deadline ? delivered.at : 0L;
    }

    /** A legacy receipt without a threshold suppresses the entire matching deadline. */
    public long through(long id, long deadline, Long legacySentFor) {
        var delivery = sent.get(id);
        boolean sameDeadline = delivery != null && delivery.deadline == deadline;
        // Older builds only journaled repeated reminders; a later single reminder could leave the
        // earlier three-column row behind. Only explicit v2 provenance may override that marker.
        if (Objects.equals(legacySentFor, deadline) && (!sameDeadline || !delivery.markerAware)) return deadline;
        return sameDeadline ? delivery.at : 0L;
    }

    /** Migrate only a legacy receipt whose effective plan really changed, without replaying earlier times. */
    public boolean seedChangedPlan(long id, long deadline, Long legacySentFor,
                                   List<Integer> before, List<Integer> after, long changeTime) {
        if (changeTime <= 0 || changeTime >= deadline || !Objects.equals(legacySentFor, deadline)
                || through(id, deadline, legacySentFor) != deadline || effectiveLeads(before).equals(effectiveLeads(after))) return false;
        // A legacy marker means the old plan was already satisfied. A wall-clock rollback must
        // not rearm its later thresholds when a new lead is added to the same deadline.
        long oldPlanThrough = ReminderSchedule.times(deadline, before).stream()
                .filter(at -> at > 0 && at < deadline).mapToLong(Long::longValue).max().orElse(0L);
        recordSingle(id, deadline, Math.max(changeTime, oldPlanThrough));
        return true;
    }

    private static List<Integer> effectiveLeads(List<Integer> leads) {
        return leads.stream().filter(value -> value != null && value > 0).distinct().sorted().collect(java.util.stream.Collectors.toList());
    }

    /** A verified source reopening starts a new reminder lifecycle for this item only. */
    public boolean forget(long id) { return sent.remove(id) != null; }

    public void record(long id, long deadline, long at) {
        record(id, deadline, at, false);
    }

    /** A successful single reminder (or explicit plan migration) establishes marker-aware provenance. */
    public void recordSingle(long id, long deadline, long at) {
        record(id, deadline, at, true);
    }

    private void record(long id, long deadline, long at, boolean markerAware) {
        if (id <= 0 || at <= 0 || at >= deadline) return;
        var previous = sent.get(id);
        if (previous != null && previous.deadline == deadline) {
            sent.put(id, new Delivery(deadline, Math.max(previous.at, at), previous.markerAware || markerAware));
        } else {
            sent.put(id, new Delivery(deadline, at, markerAware));
        }
    }

    public void save(long now) throws IOException {
        sent.values().removeIf(delivered -> delivered.deadline <= now);
        var temporary = Files.createTempFile(file.getParent(), "reminder-progress-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary)) {
                for (var entry : sent.entrySet()) {
                    var delivery = entry.getValue();
                    output.write(entry.getKey() + "\t" + delivery.deadline + "\t" + delivery.at);
                    if (delivery.markerAware) output.write("\tv2");
                    output.newLine();
                }
            }
            try { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }
}
