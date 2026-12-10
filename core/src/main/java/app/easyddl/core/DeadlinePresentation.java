package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Objects;
import java.util.stream.Stream;

public final class DeadlinePresentation {
    public static final String APPROXIMATE_BASIS = "根据倒计时估算";
    public static final String APPROXIMATE_REMINDER = "估算时间不会安排截止提醒，可校正截止时间。";
    public static final String DATE_ONLY_REMINDER = "没有具体时刻，暂不安排提前提醒，可校正截止时间。";
    public static final String PAST_REMINDER = "截止时间已过，不再安排提醒。";
    public static final String MISSING_REMINDER = "还没有可用的截止时间，暂不安排提醒。";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private DeadlinePresentation() {}

    public record Card(String time, String remaining) {}
    public record Row(String time, String note) {}
    public record Entry(AgendaSelection.Ref ref, HomeworkDates.Date deadline) {}
    public record Nearest(AgendaSelection.Ref ref, HomeworkDates.Date deadline, String summary) {}

    public static HomeworkDates.Date eligible(Intake.Kind kind, GeneralItems.Status status, boolean uncertain,
                                             LocalDate allDay, HomeworkDates.Date date) {
        if (uncertain || status.sourceClosed() || status.awaitingDeadline()
                || kind == Intake.Kind.SCHEDULE || kind == Intake.Kind.OTHER) return null;
        return allDay == null ? date : new HomeworkDates.Date(allDay, null, false);
    }

    public static String nearest(Stream<HomeworkDates.Date> dates, long now, ZoneId zone) {
        var date = nearestDate(dates, now, zone);
        return date == null ? "" : nearestCaption(date, now, zone);
    }

    /**
     * Select one active, addressable deadline without deriving its identity from a list position.
     * Callers supply only entries that are eligible for a deadline view (no completed, submitted,
     * source-closed, or otherwise historical items); this projection only picks the nearest one.
     */
    public static Nearest nearestItem(Stream<Entry> entries, long now, ZoneId zone) {
        return entries.filter(Objects::nonNull)
                .filter(entry -> entry.ref() != null && entry.ref().id() > 0 && entry.deadline() != null)
                .filter(entry -> entry.deadline().order(zone) >= now)
                .min(Comparator.comparingLong((Entry entry) -> entry.deadline().order(zone))
                        .thenComparingLong(entry -> entry.ref().id())
                        .thenComparing(entry -> entry.ref().evidenceKey(), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(entry -> entry.ref().activity() == null ? "" : entry.ref().activity().encode()))
                .map(entry -> new Nearest(entry.ref(), entry.deadline(), nearestCaption(entry.deadline(), now, zone)))
                .orElse(null);
    }

    private static HomeworkDates.Date nearestDate(Stream<HomeworkDates.Date> dates, long now, ZoneId zone) {
        return dates.filter(Objects::nonNull).filter(date -> date.order(zone) >= now)
                .min(Comparator.comparingLong(date -> date.order(zone)))
                .orElse(null);
    }

    private static String nearestCaption(HomeworkDates.Date date, long now, ZoneId zone) {
        return (date.time() == null ? "最近的截止日期" : "最近的截止时间")
                + (date.approximate() ? "约为" : "是") + format(date, now, zone, true, false) + "。";
    }

    public static Card card(HomeworkDates.Date date, long now, ZoneId zone, boolean urgent) {
        String remaining = "";
        if (urgent && Timeline.upcomingSoon(date.exactTime(), now)) {
            long minutes = (date.exactTime() - now + 59_999) / 60_000;
            remaining = minutes == 0 ? "即将截止" : minutes < 60 ? "剩余 " + minutes + " 分钟" : "剩余 " + minutes / 60 + " 小时";
        }
        return new Card(format(date, now, zone, false, true), remaining);
    }

    public static Row row(HomeworkDates.Date date, long now, ZoneId zone, boolean urgent) {
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        String day = Timeline.label(date.day(), today);
        if (date.time() == null) return new Row(day, Timeline.TIME_PENDING);
        String time = (date.approximate() ? "约 " : "") + CLOCK.format(Instant.ofEpochMilli(date.time()).atZone(zone));
        String remaining = card(date, now, zone, urgent).remaining();
        String note = !remaining.isEmpty() && !date.approximate() && time.equals("23:59") && date.day().equals(today) ? "今晚截止"
                : !remaining.isEmpty() ? remaining : day;
        return new Row(time, note);
    }

    /** Why no advance reminder can be scheduled, or an empty string when one can. */
    public static String reminderNotice(HomeworkDates.Date date, long now, ZoneId zone) {
        if (date == null) return MISSING_REMINDER;
        if (date.time() == null) return DATE_ONLY_REMINDER;
        if (date.approximate()) return APPROXIMATE_REMINDER;
        Long exact = date.exactTime();
        return exact == null || exact <= now ? PAST_REMINDER : "";
    }

    private static String format(HomeworkDates.Date date, long now, ZoneId zone, boolean evening, boolean markApproximate) {
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        String day = Timeline.label(date.day(), today);
        if (date.time() == null) return markApproximate && date.approximate() ? day + "（估算）" : day;
        var time = Instant.ofEpochMilli(date.time()).atZone(zone);
        if (evening && date.day().equals(today) && time.getHour() >= 18) day = "今晚";
        return markApproximate && date.approximate() ? day + "约 " + CLOCK.format(time) : day + " " + CLOCK.format(time);
    }
}
