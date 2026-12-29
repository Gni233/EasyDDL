package app.easyddl.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public final class ReminderPlanMigrationCases {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("reminder-plan-cases-");
        Path journal = directory.resolve("reminder-progress.tsv");
        try {
            long deadline = Instant.parse("2027-01-01T12:00:00Z").toEpochMilli();
            long now = deadline - 8 * 3600000L;
            long next = deadline - 2 * 3600000L;
            var progress = ReminderProgress.read(directory, now);
            require(progress.through(1, deadline, deadline) == deadline, "old marker remains suppressed");
            require(!progress.seedChangedPlan(1, deadline, deadline, List.of(1440), List.of(1440, 1440), now),
                    "same effective plan must not rearm");
            require(progress.seedChangedPlan(1, deadline, deadline, List.of(1440), List.of(120), now),
                    "explicit effective edit should seed a legacy threshold");
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(1440, 120), progress.through(1, deadline, deadline), now), next),
                    "future new lead is scheduled; older lead not replayed");
            progress.save(now);
            progress = ReminderProgress.read(directory, now);
            require(!progress.seedChangedPlan(1, deadline, deadline, List.of(1440), List.of(120), now),
                    "replaying persisted migration is idempotent");
            progress.record(1, deadline, next);
            progress.save(next);
            progress = ReminderProgress.read(directory, next);
            require(ReminderSchedule.pending(deadline, List.of(1440, 120), progress.through(1, deadline, deadline), next) == null,
                    "old and new deliveries are not duplicated");
            long moved = deadline + 3600000L;
            require(Objects.equals(ReminderSchedule.pending(moved, List.of(120), progress.through(1, moved, deadline), next), moved - 2 * 3600000L),
                    "changed deadline has independent receipt");
            progress.record(2, deadline, deadline - 24 * 3600000L);
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(120), progress.through(2, deadline, deadline), now), next),
                    "single delivery with accurate receipt permits a later lead");
            require(ReminderSchedule.pending(deadline, List.of(0), progress.through(2, deadline, deadline), now) == null,
                    "disabled plan does not emit a notification");
            System.out.println("PASS reminder plan legacy edit, receipt reboot, new lead, deadline and disabled rules");
        } finally {
            Files.deleteIfExists(journal);
            Files.delete(directory);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
