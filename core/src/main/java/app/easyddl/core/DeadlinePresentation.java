package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Objects;
import java.util.stream.Stream;

public final class DeadlinePresentation {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private DeadlinePresentation() {}

    public record Card(String time, String remaining) {}
    public record Row(String time, String note) {}

    public static HomeworkDates.Date eligible(Intake.Kind kind, GeneralItems.Status status, boolean uncertain,
                                             LocalDate allDay, HomeworkDates.Date date) {
        if (uncertain || status.sourceClosed() || status.awaitingDeadline()
                || kind == Intake.Kind.SCHEDULE || kind == Intake.Kind.OTHER) return null;
        return allDay == null ? date : new HomeworkDates.Date(allDay, null, false);
    }

    public static String nearest(Stream<HomeworkDates.Date> dates, long now, ZoneId zone) {
        return dates.filter(Objects::nonNull).filter(date -> date.order(zone) >= now)
                .min(Comparator.comparingLong(date -> date.order(zone)))
                .map(date -> (date.time() == null ? "最近的截止日期是" : "最近的截止时间是")
                        + format(date, now, zone, true) + "。")
                .orElse("");
    }

    public static Card card(HomeworkDates.Date date, long now, ZoneId zone, boolean urgent) {
        String remaining = "";
        if (urgent && Timeline.upcomingSoon(date.exactTime(), now)) {
            long minutes = (date.exactTime() - now + 59_999) / 60_000;
            remaining = minutes == 0 ? "即将截止" : minutes < 60 ? "剩余 " + minutes + " 分钟" : "剩余 " + minutes / 60 + " 小时";
        }
        return new Card(format(date, now, zone, false), remaining);
    }

    public static Row row(HomeworkDates.Date date, long now, ZoneId zone, boolean urgent) {
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        String day = Timeline.label(date.day(), today);
        if (date.time() == null) return new Row(day, "截止");
        String time = CLOCK.format(Instant.ofEpochMilli(date.time()).atZone(zone));
        String remaining = card(date, now, zone, urgent).remaining();
        String note = !remaining.isEmpty() && time.equals("23:59") && date.day().equals(today) ? "今晚截止"
                : !remaining.isEmpty() ? remaining : day;
        return new Row(time, note);
    }

    private static String format(HomeworkDates.Date date, long now, ZoneId zone, boolean evening) {
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        String day = Timeline.label(date.day(), today);
        if (date.time() == null) return day;
        var time = Instant.ofEpochMilli(date.time()).atZone(zone);
        if (evening && date.day().equals(today) && time.getHour() >= 18) day = "今晚";
        return day + " " + CLOCK.format(time);
    }
}
