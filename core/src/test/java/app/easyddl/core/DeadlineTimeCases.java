package app.easyddl.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

/** Shared time semantics: approximate clocks and date-only deadlines never look exact or schedule reminders. */
public final class DeadlineTimeCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static void main(String[] args) {
        approximateClock();
        approximateDayOnly();
        dateOnlyDeadline();
        nearestAddressableItem();
        historicalItemsDoNotBecomeUrgent();
        reminderEligibility();
        System.out.println("PASS approximate and date-only deadline semantics stay explainable and never look exact");
    }

    private static void approximateClock() {
        long now = time("2026-11-25T13:00");
        var estimate = HomeworkDates.fromTime(time("2026-11-25T14:20"), true, ZONE);
        var point = estimate.point(ZONE);
        check(point.approximate() && estimate.exactTime() == null, "a countdown clock stays an estimate");
        check(point.axisCaption(Intake.Kind.HOMEWORK, false, false).equals("约 14:20 截止"),
                "the timeline marks an approximate clock");
        check(point.scanTime(Intake.Kind.HOMEWORK, point.day(), true).equals("今天 约 14:20 截止"),
                "the scan row marks an approximate clock");
        check(point.recoveredCaption(Intake.Kind.HOMEWORK).equals("2026-11-25 约 14:20 截止"),
                "the recovered caption marks an approximate clock");
        var card = DeadlinePresentation.card(estimate, now, ZONE, true);
        check(card.time().equals("今天约 14:20") && card.remaining().isEmpty(),
                "the card shows the estimate without inventing remaining time");
        check(DeadlinePresentation.row(estimate, now, ZONE, true).equals(new DeadlinePresentation.Row("约 14:20", "今天")),
                "the list row marks the estimate");
        check(DeadlinePresentation.nearest(Stream.of(estimate), now, ZONE).equals("最近的截止时间约为今天 14:20。"),
                "the nearest caption states that the time is approximate");
        var nearest = DeadlinePresentation.nearestItem(
                Stream.of(new DeadlinePresentation.Entry(new AgendaSelection.Ref(5, "estimate"), estimate)), now, ZONE);
        check(nearest != null && nearest.ref().id() == 5
                        && nearest.summary().equals("最近的截止时间约为今天 14:20。"),
                "the nearest projection keeps its item identity and the approximate caption");
    }

    private static void approximateDayOnly() {
        long now = time("2026-11-25T13:00");
        var guess = new HomeworkDates.Date(LocalDate.parse("2026-11-25"), null, true);
        var point = guess.point(ZONE);
        check(point.approximate() && point.time().isEmpty(), "a rough countdown may only establish a day");
        check(DeadlinePresentation.card(guess, now, ZONE, true).time().equals("今天（估算）"),
                "the card marks a day-only estimate");
        check(DeadlinePresentation.nearest(Stream.of(guess), now, ZONE).equals("最近的截止日期约为今天。"),
                "the nearest caption marks a day-only estimate");
        check(DeadlinePresentation.row(guess, now, ZONE, true).equals(new DeadlinePresentation.Row("今天", Timeline.TIME_PENDING)),
                "a day-only estimate still asks for a time");
    }

    private static void dateOnlyDeadline() {
        long now = time("2026-11-25T13:00");
        var dateOnly = new HomeworkDates.Date(LocalDate.parse("2026-12-20"), null, false);
        var point = dateOnly.point(ZONE);
        check(point.axisCaption(Intake.Kind.HOMEWORK, false, false).equals(Timeline.TIME_PENDING),
                "the timeline asks for the time when only a date is known");
        check(point.scanTime(Intake.Kind.HOMEWORK, point.day(), true).equals("今天 " + Timeline.TIME_PENDING),
                "the scan row asks for the time when only a date is known");
        check(point.recoveredCaption(Intake.Kind.HOMEWORK).equals("截止  2026-12-20（" + Timeline.TIME_PENDING + "）"),
                "the recovered caption keeps the missing clock visible");
        check(DeadlinePresentation.row(dateOnly, now, ZONE, false)
                        .equals(new DeadlinePresentation.Row("12月20日", Timeline.TIME_PENDING)),
                "the list row shows a pending time instead of a fake cutoff");
        check(DeadlinePresentation.nearest(Stream.of(dateOnly), now, ZONE).equals("最近的截止日期是12月20日。"),
                "a date-only value still reads as a date");
        check(DeadlineEdit.display(dateOnly, ZONE).equals("2026-12-20 · " + Timeline.TIME_PENDING),
                "editing uses the same pending-time term");
        check(Timeline.WAITING_FOR_DATE.equals("时间待确认") && !Timeline.WAITING_FOR_DATE.equals(Timeline.TIME_PENDING),
                "a missing date and a missing clock keep distinct terms");
    }

    private static void nearestAddressableItem() {
        long now = time("2026-11-25T13:00");
        var exact = HomeworkDates.fromTime(time("2026-11-25T14:20"), false, ZONE);
        var dateOnly = new HomeworkDates.Date(LocalDate.parse("2026-11-25"), null, false);
        var later = HomeworkDates.fromTime(time("2026-11-26T09:00"), false, ZONE);
        var elapsed = HomeworkDates.fromTime(time("2026-11-25T11:00"), false, ZONE);
        var nearest = new AgendaSelection.Ref(20, "nearest");
        var floating = new AgendaSelection.Ref(3, "date-only");
        var future = new AgendaSelection.Ref(1, "later");
        var past = new AgendaSelection.Ref(2, "past");
        var selected = DeadlinePresentation.nearestItem(Stream.of(
                new DeadlinePresentation.Entry(future, later),
                new DeadlinePresentation.Entry(floating, dateOnly),
                new DeadlinePresentation.Entry(nearest, exact),
                new DeadlinePresentation.Entry(past, elapsed)), now, ZONE);
        check(selected != null && selected.ref().equals(nearest) && selected.deadline().equals(exact)
                        && selected.summary().equals("最近的截止时间是今天 14:20。"),
                "the nearest projection carries the actual item ref and the existing caption");
        var reordered = DeadlinePresentation.nearestItem(Stream.of(
                new DeadlinePresentation.Entry(nearest, exact),
                new DeadlinePresentation.Entry(past, elapsed),
                new DeadlinePresentation.Entry(future, later),
                new DeadlinePresentation.Entry(floating, dateOnly)), now, ZONE);
        check(reordered.equals(selected), "nearest identity is independent of list position");
        var lowerIdentity = new AgendaSelection.Ref(4, "same-time");
        var tied = DeadlinePresentation.nearestItem(Stream.of(
                new DeadlinePresentation.Entry(nearest, exact),
                new DeadlinePresentation.Entry(lowerIdentity, exact)), now, ZONE);
        check(tied.ref().equals(lowerIdentity), "equal deadlines use stable ref identity rather than encounter order");
        check(DeadlinePresentation.nearestItem(Stream.of(new DeadlinePresentation.Entry(past, elapsed)), now, ZONE) == null,
                "elapsed deadlines do not produce a nearest highlight");
        var alone = DeadlinePresentation.nearestItem(
                Stream.of(new DeadlinePresentation.Entry(floating, dateOnly)), now, ZONE);
        check(alone != null && alone.ref().equals(floating) && alone.deadline().equals(dateOnly)
                        && alone.summary().equals("最近的截止日期是今天。"),
                "a date-only nearest keeps its ref and reads as a date");
        check(DeadlinePresentation.nearestItem(Stream.of(
                        new DeadlinePresentation.Entry(new AgendaSelection.Ref(0, "unaddressable"), later)), now, ZONE) == null,
                "an entry without a usable item id cannot become the nearest highlight");
    }

    private static void historicalItemsDoNotBecomeUrgent() {
        long now = time("2026-11-25T13:00");
        var soon = HomeworkDates.fromTime(time("2026-11-25T14:00"), false, ZONE);
        var point = soon.point(ZONE);
        var open = Timeline.deadlineStatus(point, soon.exactTime(), false, false, now, ZONE);
        var completed = Timeline.deadlineStatus(point, soon.exactTime(), true, false, now, ZONE);
        var closed = Timeline.deadlineStatus(point, soon.exactTime(), false, true, now, ZONE);
        check(open == Timeline.DeadlineStatus.URGENT && completed == Timeline.DeadlineStatus.COMPLETED
                        && closed == Timeline.DeadlineStatus.PAST,
                "completion and source closure keep their existing non-urgent status");
        check(PaperColors.LIGHT.deadlineText(completed, true) == PaperColors.LIGHT.green()
                        && PaperColors.LIGHT.deadlineText(closed, true) == PaperColors.LIGHT.pastText()
                        && PaperColors.LIGHT.deadlineText(closed, false) == PaperColors.LIGHT.urgentText(),
                "only an open overdue item may use the overdue red role");
    }

    private static void reminderEligibility() {
        long now = time("2026-11-25T13:00");
        var approximate = HomeworkDates.fromTime(time("2026-11-25T14:20"), true, ZONE);
        var dateOnly = new HomeworkDates.Date(LocalDate.parse("2026-12-20"), null, false);
        var exact = HomeworkDates.fromTime(time("2026-11-25T20:00"), false, ZONE);
        var past = HomeworkDates.fromTime(time("2026-11-25T11:00"), false, ZONE);
        check(HomeworkDates.exactTime(null, approximate) == null && HomeworkDates.exactTime(null, dateOnly) == null,
                "estimated and date-only values have no exact instant");
        check(ReminderSchedule.times(HomeworkDates.exactTime(null, approximate), List.of(120)).isEmpty()
                        && ReminderSchedule.times(HomeworkDates.exactTime(null, dateOnly), List.of(120)).isEmpty(),
                "no reminder can be scheduled without a verified clock");
        check(DeadlinePresentation.reminderNotice(approximate, now, ZONE).equals(DeadlinePresentation.APPROXIMATE_REMINDER),
                "an estimate explains why no reminder is scheduled");
        check(DeadlinePresentation.reminderNotice(dateOnly, now, ZONE).equals(DeadlinePresentation.DATE_ONLY_REMINDER),
                "a date-only value explains why no reminder is scheduled");
        check(DeadlinePresentation.reminderNotice(exact, now, ZONE).isEmpty(),
                "an exact future clock still schedules reminders");
        check(DeadlinePresentation.reminderNotice(past, now, ZONE).equals(DeadlinePresentation.PAST_REMINDER),
                "a past deadline explains that its reminder window closed");
        check(DeadlinePresentation.reminderNotice(null, now, ZONE).equals(DeadlinePresentation.MISSING_REMINDER),
                "an undated item explains why no reminder is scheduled");
    }

    private static long time(String value) { return LocalDateTime.parse(value).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
