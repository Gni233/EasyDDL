package app.luohui.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;

public final class Timeline {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M月d日");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private Timeline() {}

    public record Point(LocalDate day, boolean deadline, String time, boolean approximate, boolean pendingDeadline) {
        public Point(LocalDate day, boolean deadline, String time) { this(day, deadline, time, false); }
        public Point(LocalDate day, boolean deadline, String time, boolean approximate) { this(day, deadline, time, approximate, false); }

        public String label(LocalDate today) { return Timeline.label(day, today); }
        public String basis() { return deadline ? "截止" : "收录"; }
        public String basis(Intake.Kind kind) { return deadline && kind == Intake.Kind.SCHEDULE ? "开始"
                : deadline && kind == Intake.Kind.OTHER ? "时间" : basis(); }

        public String axisTime(Intake.Kind kind) {
            if (pendingDeadline) return GeneralItems.Status.DEADLINE_PENDING.label;
            if (!deadline && kind == Intake.Kind.HOMEWORK) return "截止日期待确认";
            if (time.isEmpty()) return "截止时刻待确认";
            return (approximate ? "约 " : "") + time + (deadline && (kind == Intake.Kind.OTHER || kind == Intake.Kind.SCHEDULE) ? "" : " " + basis());
        }

        public String scanTime(Intake.Kind kind, LocalDate today, boolean showDay) {
            if (pendingDeadline) return GeneralItems.Status.DEADLINE_PENDING.label;
            if (!deadline && kind == Intake.Kind.HOMEWORK) return axisTime(kind);
            if (!deadline) return label(today) + "收录";
            return (showDay ? label(today) + " " : "") + axisTime(kind);
        }
    }

    public record Day(LocalDate date, int count) {}
    public record Slot(Day day, int left, boolean above) {}

    public record Layout(List<Slot> slots, int width, int cellWidth, int anchor, int recentStart, int upperRows, int lowerRows) {
        public int scrollStart(int viewport, boolean recentOnly) {
            return Math.max(recentOnly ? recentStart : 0, anchor + cellWidth / 2 - viewport / 2);
        }

        public int tail(int viewport) {
            int itemRoom = slots.get(slots.size() - 1).day().count() > 0 ? cellWidth : 0;
            return Math.max(itemRoom, recentStart + viewport - width);
        }
    }

    public static Point point(Long due, long received, ZoneId zone) {
        var local = Instant.ofEpochMilli(due == null ? received : due).atZone(zone);
        return new Point(local.toLocalDate(), due != null, CLOCK.format(local));
    }

    public static Point pendingDeadline(long changed, ZoneId zone) {
        var day = Instant.ofEpochMilli(changed).atZone(zone).toLocalDate();
        return new Point(day, false, "", false, true);
    }

    public static Point allDay(LocalDate day) { return new Point(day, true, "全天"); }

    public static String label(LocalDate date, LocalDate today) {
        if (date.equals(today)) return "今天";
        if (date.equals(today.plusDays(1))) return "明天";
        if (date.equals(today.minusDays(1))) return "昨天";
        return DAY.format(date);
    }

    public static int scanOrder(Long time, long now) {
        if (time == null) return 2;
        return time >= now ? 0 : 1;
    }

    public static boolean upcomingSoon(Long time, long now) {
        return time != null && time >= now && time - now <= 24L * 60 * 60_000;
    }

    public static LocalDate processedDay(Long completedAt, Long due, long received, LocalDate today, ZoneId zone) {
        long time = completedAt != null ? completedAt : due == null ? received : Math.min(due, received);
        LocalDate day = point(null, time, zone).day();
        return day.isAfter(today) ? today : day;
    }

    public static List<Day> days(Collection<Point> points, Collection<LocalDate> processedDates, LocalDate today) {
        var counts = new TreeMap<LocalDate, Integer>();
        for (Point point : points) counts.merge(point.day(), 1, Integer::sum);
        for (LocalDate date : processedDates) counts.putIfAbsent(date, 0);
        if (!counts.isEmpty()) counts.putIfAbsent(today, 0);
        var days = new ArrayList<Day>(counts.size());
        counts.forEach((date, count) -> days.add(new Day(date, count)));
        return days;
    }

    public static int distance(LocalDate from, LocalDate to, int unitsPerDay) {
        return Math.toIntExact(ChronoUnit.DAYS.between(from, to) * unitsPerDay);
    }

    public static Layout layout(List<Day> days, LocalDate today, LocalDate target, int cellWidth) {
        var slots = new ArrayList<Slot>(days.size());
        LocalDate anchorDay = within(days, target);
        LocalDate cutoff = today.minusDays(7);
        LocalDate previous = days.get(0).date();
        int left = 0;
        int anchor = 0;
        int recentStart = 0;
        int upperRows = 0;
        int lowerRows = 0;
        boolean above = true;
        for (Day day : days) {
            LocalDate date = day.date();
            if (date.isAfter(today)) left += Math.max(0, distance(previous, date, cellWidth) - cellWidth);
            slots.add(new Slot(day, left, above));
            if (day.count() > 0) {
                if (above) upperRows = Math.max(upperRows, day.count());
                else lowerRows = Math.max(lowerRows, day.count());
                above = !above;
            }
            if (!date.isAfter(anchorDay)) anchor = left;
            if (date.isBefore(cutoff)) recentStart = left + cellWidth;
            left += cellWidth;
            previous = date;
        }
        return new Layout(List.copyOf(slots), left, cellWidth, anchor, recentStart, upperRows, lowerRows);
    }

    private static LocalDate within(List<Day> days, LocalDate date) {
        LocalDate first = days.get(0).date();
        LocalDate last = days.get(days.size() - 1).date();
        if (date.isBefore(first)) return first;
        return date.isAfter(last) ? last : date;
    }

}
