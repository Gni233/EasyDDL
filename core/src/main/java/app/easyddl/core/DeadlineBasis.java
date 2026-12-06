package app.easyddl.core;

import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** The effective date and the local records that can account for it. */
public record DeadlineBasis(HomeworkDates.Date date, List<Proof> proofs) {
    public enum Kind {
        MANUAL, COURSE_LIST, COURSE_DETAIL, COUNTDOWN, NOTICE, LEARNED_NOTICE, REVISION, RULE, STORED, SYNCED, CONFLICT
    }

    public record Proof(Kind kind, ItemRules.Source source, String evidenceKey) {}

    public DeadlineBasis { proofs = List.copyOf(proofs); }

    private static final DeadlineBasis EMPTY = new DeadlineBasis(null, List.of());

    public static DeadlineBasis empty() { return EMPTY; }
    public boolean applicationConflict() {
        return date == null && proofs.stream().anyMatch(proof -> proof.kind == Kind.CONFLICT && proof.source == ItemRules.Source.APP);
    }

    static DeadlineBasis conflict() { return new DeadlineBasis(null, List.of(new Proof(Kind.CONFLICT, null, null))); }

    static DeadlineBasis conflict(HomeworkDates.Evidence first, HomeworkDates.Evidence second) {
        return new DeadlineBasis(null, java.util.stream.Stream.of(first, second)
                .map(original -> new Proof(Kind.CONFLICT, original.source(), original.key())).distinct()
                .collect(java.util.stream.Collectors.toList()));
    }

    static DeadlineBasis observed(HomeworkDates.Date date, Kind kind, HomeworkDates.Evidence evidence) {
        return new DeadlineBasis(date, List.of(new Proof(kind, evidence.source(), evidence.key())));
    }

    public static DeadlineBasis stored(HomeworkDates.Date date) {
        return date == null ? EMPTY : new DeadlineBasis(date, List.of(new Proof(Kind.STORED, null, null)));
    }

    public static HomeworkDates.Date source(Long stored, ZoneId zone, Supplier<HomeworkDates.Date> recover) {
        return stored == null ? recover.get() : HomeworkDates.fromTime(stored, false, zone);
    }

    public static HomeworkDates.Date effective(HomeworkDates.Date correction, Supplier<HomeworkDates.Date> source) {
        return correction == null ? source.get() : correction;
    }

    public static DeadlineBasis explain(HomeworkDates.Date correction, Long stored, ZoneId zone, boolean restoredWithoutEvidence,
                                        Supplier<DeadlineBasis> readEvidence) {
        if (correction != null) return new DeadlineBasis(correction, List.of(new Proof(Kind.MANUAL, null, null)));
        var reading = readEvidence.get();
        var date = source(stored, zone, reading::date);
        if (restoredWithoutEvidence) {
            return date == null ? EMPTY : new DeadlineBasis(date, List.of(new Proof(Kind.SYNCED, null, null)));
        }
        return Objects.equals(date, reading.date()) ? reading : stored(date);
    }
}
