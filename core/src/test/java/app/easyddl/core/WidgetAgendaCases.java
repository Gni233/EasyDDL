package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public final class WidgetAgendaCases {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 3);
    private static final long NOW = time("2026-12-03T02:00:00Z");
    private static final HomeworkDates.Date MIDDAY = exact("2026-12-03T04:00:00Z");
    private static final HomeworkDates.Date AFTERNOON = exact("2026-12-03T08:00:00Z");
    private static final HomeworkDates.Date TODAY_ONLY = new HomeworkDates.Date(TODAY, null, false);
    private static final GeneralItems.Status OPEN = GeneralItems.Status.OPEN;

    public static void main(String[] args) {
        showsOnlyThreeOpenDefiniteDeadlines();
        compactRowsUseTheWidgetZone();
        tiesAndDuplicateReferencesStayDeterministic();
        countdownUsesNearestConfirmedDeadline();
        System.out.println("PASS widgets: confirmed open deadlines only, exact/day ordering, local zone, replay and compact labels");
    }

    private static void showsOnlyThreeOpenDefiniteDeadlines() {
        var tomorrow = new HomeworkDates.Date(TODAY.plusDays(1), null, false);
        var yesterday = new HomeworkDates.Date(TODAY.minusDays(1), null, false);
        var approximate = new HomeworkDates.Date(TODAY, MIDDAY.time(), true);
        var candidates = List.of(
                candidate(10, Intake.Kind.HOMEWORK, tomorrow),
                candidate(3, Intake.Kind.REFERENCE, TODAY_ONLY),
                candidate(1, Intake.Kind.HOMEWORK, MIDDAY),
                candidate(2, Intake.Kind.EVENT, AFTERNOON),
                candidate(101, Intake.Kind.SCHEDULE, MIDDAY),
                candidate(102, Intake.Kind.OTHER, MIDDAY),
                candidate(103, Intake.Kind.HOMEWORK, yesterday),
                candidate(104, Intake.Kind.HOMEWORK, exact("2026-12-03T01:59:59Z")),
                candidate(105, Intake.Kind.HOMEWORK, approximate),
                candidate(106, Intake.Kind.HOMEWORK, null),
                flagged(107, OPEN, true, false, false, false),
                flagged(108, OPEN, false, true, false, false),
                flagged(109, OPEN, false, false, true, false),
                flagged(110, OPEN, false, false, false, true),
                flagged(111, GeneralItems.Status.CANCELLED, false, false, false, false),
                flagged(112, GeneralItems.Status.SOURCE_MISSING, false, false, false, false),
                flagged(113, GeneralItems.Status.DEADLINE_PENDING, false, false, false, false));
        var rows = WidgetAgenda.nextThree(candidates, NOW, SHANGHAI);
        var scrollable = WidgetAgenda.upcoming(candidates, NOW, SHANGHAI);
        require(ids(scrollable).equals(List.of(1L, 2L, 3L, 10L)) && scrollable.subList(0, 3).equals(rows),
                "resizable list fills space beyond three slots and shares filtering and order");
        require(ids(rows).equals(List.of(1L, 2L, 3L)), "include only the next three valid upcoming rows across supported kinds");
        require(rows.get(0).deadlineLabel().equals("今天 12:00") && rows.get(1).deadlineLabel().equals("今天 16:00")
                && rows.get(2).deadlineLabel().equals("今天") && rows.get(2).urgent(),
                "date-only stays usable today without an invented time");
        var atMidnight = WidgetAgenda.nextThree(List.of(candidate(3, Intake.Kind.REFERENCE, TODAY_ONLY)),
                TODAY.plusDays(1).atStartOfDay(SHANGHAI).toInstant().toEpochMilli(), SHANGHAI);
        require(atMidnight.isEmpty(), "the date-only deadline has ended at next local midnight");
    }

    private static void compactRowsUseTheWidgetZone() {
        var hongKongDate = exact("2026-12-03T04:00:00Z");
        var item = new WidgetAgenda.Candidate(ref(1, "due"), "制图\n作业", Intake.Kind.HOMEWORK, " 工程\t制图 ",
                hongKongDate, OPEN, false, false, false, false);
        var losAngeles = ZoneId.of("America/Los_Angeles");
        var row = WidgetAgenda.nextThree(List.of(item), NOW, losAngeles).getFirst();
        require(row.deadline().day().equals(LocalDate.of(2026, 12, 2)) && row.deadlineLabel().equals("今天 20:00"),
                "the exact deadline's day is recalculated when the device time zone changes");
        require(row.title().equals("制图 作业") && row.scope().equals("工程 制图") && row.ref().equals(item.ref()),
                "safely compact display text while preserving the original app item reference");
        var at = WidgetAgenda.nextThree(List.of(candidate(3, Intake.Kind.HOMEWORK, MIDDAY)), MIDDAY.time(), SHANGHAI);
        require(at.size() == 1 && at.getFirst().urgent(), "the existing agenda includes the exact deadline instant");
    }

    private static void tiesAndDuplicateReferencesStayDeterministic() {
        var nearMidnight = exact("2026-12-03T15:59:59.999Z");
        var known = candidate(4, Intake.Kind.HOMEWORK, nearMidnight);
        var wrongIdentity = new WidgetAgenda.Candidate(ref(7, known.ref().evidenceKey()), "别名", known.kind(), "",
                known.deadline(), OPEN, false, false, false, false);
        var floating = candidate(3, Intake.Kind.HOMEWORK, TODAY_ONLY);
        var tied = candidate(5, Intake.Kind.HOMEWORK, nearMidnight);
        var rows = WidgetAgenda.nextThree(List.of(floating, wrongIdentity, tied, known, known), NOW, SHANGHAI);
        require(ids(rows).equals(List.of(4L, 5L, 3L)), "stable exact ties precede the same day's date-only entry and duplicate refs do not take a place");
        var later = candidate(8, Intake.Kind.HOMEWORK, new HomeworkDates.Date(TODAY.plusDays(4), null, false));
        var future = WidgetAgenda.nextThree(List.of(later), NOW, SHANGHAI).getFirst();
        require(!future.urgent() && future.deadlineLabel().equals("12月7日"), "later date-only entries remain compact and non-urgent");
    }

    private static void countdownUsesNearestConfirmedDeadline() {
        var next = candidate(1, Intake.Kind.HOMEWORK, exact("2026-12-05T06:00:00Z"));
        var later = candidate(2, Intake.Kind.HOMEWORK, exact("2026-12-06T08:00:00Z"));
        var candidates = List.of(later, next);
        require(WidgetAgenda.countdown(WidgetAgenda.nextThree(candidates, NOW, SHANGHAI), NOW, SHANGHAI).equals("2天4小时"),
                "show the nearest exact deadline by full days and hours");
        long nearlyDue = next.deadline().time() - 30 * 60_000L;
        require(WidgetAgenda.countdown(WidgetAgenda.nextThree(candidates, nearlyDue, SHANGHAI), nearlyDue, SHANGHAI).equals("不到1小时"),
                "the final partial hour remains visible");
        var dateOnly = List.of(candidate(3, Intake.Kind.HOMEWORK, new HomeworkDates.Date(TODAY.plusDays(2), null, false)));
        require(WidgetAgenda.countdown(WidgetAgenda.nextThree(dateOnly, NOW, SHANGHAI), NOW, SHANGHAI).equals("2天")
                && WidgetAgenda.countdown(List.of(), NOW, SHANGHAI).isEmpty(), "no invented time or empty countdown");
    }

    private static WidgetAgenda.Candidate candidate(long id, Intake.Kind kind, HomeworkDates.Date deadline) {
        return new WidgetAgenda.Candidate(ref(id, "original-" + id), "待办 " + id, kind, "", deadline, OPEN,
                false, false, false, false);
    }

    private static WidgetAgenda.Candidate flagged(long id, GeneralItems.Status status, boolean done, boolean submitted,
                                                   boolean review, boolean sample) {
        return new WidgetAgenda.Candidate(ref(id, "original-" + id), "待办 " + id, Intake.Kind.HOMEWORK, "", MIDDAY,
                status, done, submitted, review, sample);
    }

    private static AgendaSelection.Ref ref(long id, String evidence) { return new AgendaSelection.Ref(id, evidence); }
    private static List<Long> ids(List<WidgetAgenda.Row> rows) { return rows.stream().map(row -> row.ref().id()).toList(); }
    private static HomeworkDates.Date exact(String iso) { return HomeworkDates.fromTime(time(iso), false, SHANGHAI); }
    private static long time(String iso) { return Instant.parse(iso).toEpochMilli(); }
    private static void require(boolean condition, String detail) { if (!condition) throw new AssertionError(detail); }
}
