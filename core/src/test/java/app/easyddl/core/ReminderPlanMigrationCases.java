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
            progress.recordSingle(2, deadline, deadline - 24 * 3600000L);
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(120), progress.through(2, deadline, deadline), now), next),
                    "single delivery with accurate receipt permits a later lead");
            require(ReminderSchedule.pending(deadline, List.of(0), progress.through(2, deadline, deadline), now) == null,
                    "disabled plan does not emit a notification");
            // Historical v1 combination: 24h repeated receipt is followed by a 1h single receipt
            // that updated only the deadline marker. Never resurrect the 1h notification on upgrade.
            long early = deadline - 24 * 3600000L, last = deadline - 3600000L;
            Files.writeString(journal, "3\t" + deadline + "\t" + early + "\n");
            progress = ReminderProgress.read(directory, last);
            require(progress.through(3, deadline, deadline) == deadline, "old mixed journal is not trusted over the single marker");
            require(ReminderSchedule.pending(deadline, List.of(60), progress.through(3, deadline, deadline), last) == null,
                    "old single receipt never duplicates even with older repeated progress");
            require(!progress.seedChangedPlan(3, deadline, deadline, List.of(60), List.of(60, 60), last),
                    "same effective plan preserves old suppression");
            require(progress.seedChangedPlan(3, deadline, deadline, List.of(60), List.of(15), last),
                    "real plan edit seeds v2 through change time");
            long later = deadline - 15 * 60_000L;
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(60,15), progress.through(3, deadline, deadline), last), later),
                    "new future threshold can fire without replaying old receipt");
            progress.save(last);
            require(Files.readString(journal).contains("\tv2"), "migration persists provenance");
            progress = ReminderProgress.read(directory, last);
            progress.record(3, deadline, later);
            progress.save(later);
            progress = ReminderProgress.read(directory, later);
            require(progress.through(3, deadline, deadline) == later, "ordinary repeated receipt retains v2 provenance");
            require(ReminderSchedule.pending(deadline, List.of(15), progress.through(3, deadline, deadline), later) == null,
                    "new receipt is not repeated after restart");
            progress.record(4, deadline, early);
            progress.save(later);
            require(Files.readString(journal).lines().anyMatch(line -> line.equals("4\t" + deadline + "\t" + early)),
                    "ordinary legacy-compatible repeated receipt is still three fields");
            progress.recordSingle(5, deadline, last);
            progress.save(later);
            progress = ReminderProgress.read(directory, later);
            require(progress.through(5, deadline, deadline) == last, "new single receipt has trustworthy v2 provenance");
            long rolledBack = deadline - 2 * 3600000L;
            Files.writeString(journal, "6\t" + deadline + "\t" + early + "\n");
            progress = ReminderProgress.read(directory, rolledBack);
            require(progress.seedChangedPlan(6, deadline, deadline, List.of(60), List.of(60, 15), rolledBack),
                    "real plan edit after clock rollback can migrate");
            require(progress.through(6, deadline, deadline) == last,
                    "old plan's delivered threshold is protected despite rollback");
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(60,15), progress.through(6, deadline, deadline), rolledBack), later),
                    "old one-hour alert is not replayed after clock rollback; new fifteen-minute lead remains");
            progress.save(rolledBack);
            progress = ReminderProgress.read(directory, rolledBack);
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(60,15), progress.through(6, deadline, deadline), last), later),
                    "rollback migration survives reopen");
            // Source-verified RETRY clears both the SQL marker and this item's journal receipt.
            long reopenedId = 7;
            progress.recordSingle(reopenedId, deadline, last);
            progress.recordSingle(8, deadline, last);
            progress.record(9, deadline, last);
            progress.save(last);
            progress = ReminderProgress.read(directory, last);
            require(progress.forget(reopenedId), "verified reopening removes the received deadline");
            require(!progress.forget(reopenedId), "no receipt to remove is idempotent");
            progress.save(last);
            progress = ReminderProgress.read(directory, last);
            require(Objects.equals(ReminderSchedule.pending(deadline, List.of(60), progress.through(reopenedId, deadline, null), last), last),
                    "reopened item can receive the same exact deadline again after restart");
            require(progress.through(8, deadline, deadline) == last && progress.through(9, deadline) == last,
                    "reopening preserves other single and repeated receipts");
            progress.recordSingle(reopenedId, deadline, last);
            progress.save(last);
            progress = ReminderProgress.read(directory, last);
            require(ReminderSchedule.pending(deadline, List.of(60), progress.through(reopenedId, deadline, deadline), last) == null,
                    "new lifecycle delivery is still deduplicated");
            System.out.println("PASS reminder plan legacy edit, mixed receipts, v2 reboot, clock rollback, new lead, deadline and disabled rules");
        } finally {
            Files.deleteIfExists(journal);
            Files.delete(directory);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
