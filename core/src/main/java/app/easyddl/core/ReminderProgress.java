package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;

/** Local delivery times for items with more than one reminder. */
public final class ReminderProgress {
    private record Delivery(long deadline, long at) {}

    private final Path file;
    private final Map<Long, Delivery> sent = new TreeMap<>();

    private ReminderProgress(Path file) { this.file = file; }

    public static ReminderProgress read(Path directory, long now) throws IOException {
        var progress = new ReminderProgress(directory.resolve("reminder-progress.tsv"));
        try (var input = Files.newBufferedReader(progress.file)) {
            for (String line; (line = input.readLine()) != null; ) {
                var fields = line.split("\t");
                if (fields.length != 3) continue;
                try {
                    long id = Long.parseLong(fields[0]);
                    long deadline = Long.parseLong(fields[1]);
                    long at = Long.parseLong(fields[2]);
                    // A recovered journal can contain several stages for the same deadline.
                    // Keep the highest stage even if an older row comes last.
                    if (id > 0 && deadline > now && at > 0 && at < deadline) progress.record(id, deadline, at);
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

    public void record(long id, long deadline, long at) {
        if (at > through(id, deadline)) sent.put(id, new Delivery(deadline, at));
    }

    public void save(long now) throws IOException {
        sent.values().removeIf(delivered -> delivered.deadline <= now);
        var temporary = Files.createTempFile(file.getParent(), "reminder-progress-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary)) {
                for (var entry : sent.entrySet()) {
                    var delivery = entry.getValue();
                    output.write(entry.getKey() + "\t" + delivery.deadline + "\t" + delivery.at);
                    output.newLine();
                }
            }
            try { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }
}
