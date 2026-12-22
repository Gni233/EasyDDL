package app.easyddl.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class ReminderJournalCases {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("easyddl-reminder-journal-");
        Path file = directory.resolve("reminder-progress.tsv");
        try {
            long deadline = 1_800_000_000_000L;
            var leads = List.of(1440, 120);
            long early = ReminderSchedule.at(deadline, 1440);
            long later = ReminderSchedule.at(deadline, 120);
            long now = later + 5000;
            for (boolean staleLast : List.of(true, false)) {
                long a = staleLast ? later : early;
                long b = staleLast ? early : later;
                Files.writeString(file, "12\t" + deadline + "\t" + a + "\r\n12\t" + deadline
                        + "\t" + b + "\n");
                var progress = ReminderProgress.read(directory, now);
                if (ReminderSchedule.pending(deadline, leads, progress.through(12, deadline), now) != null)
                    throw new AssertionError("A repeated saved receipt must not reissue a delivered alert");
                progress.save(now);
                if (ReminderProgress.read(directory, now).through(12, deadline) != later)
                    throw new AssertionError("A saved receipt cannot regress");
            }
            long changed = deadline - 60_000;
            Files.writeString(file, "12\t" + deadline + "\t" + later + "\n12\t" + changed + "\t" + early + "\n");
            var progress = ReminderProgress.read(directory, now);
            if (progress.through(12, deadline) != 0 || progress.through(12, changed) != early)
                throw new AssertionError("A changed deadline still replaces the old receipt");
            System.out.println("PASS reminder receipts preserve the last delivered stage");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }
}
