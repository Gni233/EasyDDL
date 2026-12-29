package app.easyddl.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Formal observations are reduced by batch, not iteration order. All data below is synthetic. */
public final class CourseDeadlineBatchCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long NOW = time("2026-12-29T09:00");

    public static void main(String[] args) {
        var early = course("2027-01-05 18:00", NOW, "A");
        var late = course("2027-01-05 20:00", NOW, "B");
        var day = course("2027-01-05", NOW, "day");
        var revision = new HomeworkDates.Evidence("截止时间延后到2027-01-04 10:00", NOW - 1000,
                ItemRules.Source.QQ, "", "chat");
        require(HomeworkDates.revision(revision.body(), revision.observedAt(), ZONE) != null, "revision fixture parses");

        for (var rows : permutations(List.of(early, late, day))) {
            assertConflict(rows);
            var amended = new ArrayList<>(rows);
            amended.add(revision);
            for (var reordered : permutations(amended)) assertConflict(reordered);
        }

        for (var rows : permutations(List.of(early, day))) {
            var basis = explain(rows);
            require(basis.date().exactTime() == time("2027-01-05T18:00")
                    && basis.proofs().getFirst().evidenceKey().equals("A"), "compatible date-only and exact use exact proof");
            require(HomeworkDates.revisionDecision(rows, ZONE) == null, "ordinary formal evidence is not an amendment or change record");
        }
        for (var rows : permutations(List.of(revision, early, day))) {
            var decision = HomeworkDates.revisionDecision(rows, ZONE);
            require(!decision.revised() && !decision.conflict() && decision.exactTime() == time("2027-01-05T18:00"),
                    "a genuine later compatible formal batch supersedes the chat amendment in any order");
        }

        var onlyDay = course("2027-01-05", NOW + 1000, "still only day");
        for (var rows : permutations(List.of(early, late, onlyDay))) assertConflict(rows);
        for (var rows : permutations(List.of(revision, early, late, onlyDay))) assertConflict(rows);

        var confirmed = course("2027-01-05 20:00", NOW + 2000, "confirmed");
        require(HomeworkDates.reobservedCourseChange(List.of(early, late, onlyDay), confirmed.body(), confirmed.observedAt(), ZONE),
                "re-observed exact text that resolves a conflict must not be dropped as unchanged");
        require(!HomeworkDates.reobservedCourseChange(List.of(early, late), onlyDay.body(), onlyDay.observedAt(), ZONE),
                "a repeated calendar day does not settle competing exact clocks");
        for (var rows : permutations(List.of(early, late, onlyDay, confirmed))) {
            var decision = HomeworkDates.revisionDecision(rows, ZONE);
            require(!decision.revised() && !decision.conflict() && decision.exactTime() == time("2027-01-05T20:00")
                    && decision.changedAt() == confirmed.observedAt() && decision.evidenceKey().equals("confirmed"),
                    "fresh exact formal evidence clears a prior conflict even without chat");
            require(explain(rows).date().exactTime().equals(decision.exactTime()), "presentation and intake see the same resolving evidence");
        }

        var nextDay = course("2027-01-06", NOW + 2000, "different day");
        var later = HomeworkDates.revisionDecision(List.of(early, late, nextDay), ZONE);
        require(!later.conflict() && later.date().day().equals(LocalDate.parse("2027-01-06")) && later.exactTime() == null,
                "a fresh different formal date resolves to date-only, not a fabricated time");
        var sameExact = course("2027-01-05 18:00", NOW, "A0");
        var proof = explain(List.of(early, sameExact)).proofs();
        require(proof.equals(explain(List.of(sameExact, early)).proofs()), "identical claims have stable attribution");
        require(proof.getFirst().evidenceKey().equals("A"), "stable proof key ordering");
        var differentDate = course("2027-01-06 20:00", NOW, "other-day");
        for (var rows : permutations(List.of(early, differentDate, day))) assertConflict(rows);
        require(HomeworkDates.learningReference(List.of(early, late, onlyDay), null, ZONE) == null,
                "uncertain formal clocks are unavailable for learning");
        System.out.println("PASS formal deadline batches: permutations, conflicts, compatible precision, re-observation, reminder safety");
    }

    private static HomeworkDates.Evidence course(String cutoff, long at, String key) {
        return new HomeworkDates.Evidence("合成作业\n截止时间 " + cutoff, at, ItemRules.Source.CHAOXING, "", key);
    }

    private static DeadlineBasis explain(List<HomeworkDates.Evidence> rows) {
        return HomeworkDates.explain(rows, "", NOW, ZONE, List.of(), Set.of());
    }

    private static void assertConflict(List<HomeworkDates.Evidence> rows) {
        var basis = explain(rows);
        require(basis.date() == null && basis.proofs().stream().anyMatch(proof -> proof.kind() == DeadlineBasis.Kind.CONFLICT),
                "a disputed formal deadline cannot expose an arbitrary clock");
        var decision = HomeworkDates.revisionDecision(rows, ZONE);
        require(decision != null && decision.conflict() && decision.exactTime() == null,
                "existing platform intake receives an explicit conflict to clear stored clocks");
        require(ReminderSchedule.times(decision.exactTime(), List.of(60)).isEmpty(), "no reminder for disputed source");
        require(SyncFields.sourceWithdrawn(GeneralItems.State.EMPTY, basis), "sync receives source withdrawal rather than stale exact time");
    }

    private static <T> List<List<T>> permutations(List<T> items) {
        if (items.isEmpty()) return List.of(List.of());
        var out = new ArrayList<List<T>>();
        for (int index = 0; index < items.size(); index++) {
            var rest = new ArrayList<>(items);
            var head = rest.remove(index);
            for (var tail : permutations(rest)) {
                var one = new ArrayList<T>();
                one.add(head);
                one.addAll(tail);
                out.add(one);
            }
        }
        return out;
    }

    private static long time(String value) { return LocalDateTime.parse(value).atZone(ZONE).toInstant().toEpochMilli(); }
    private static void require(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
