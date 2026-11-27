package app.luohui.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;

public final class Timeline {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M月d日");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private Timeline() {}

    public record Point(LocalDate day, boolean deadline, String time) {
        public String label(LocalDate today) { return Timeline.label(day, today); }
        public String basis() { return deadline ? "截止" : "收录"; }
    }

    public record Day(LocalDate date, int count) {}

    public static Point point(Long due, long received, ZoneId zone) {
        var local = Instant.ofEpochMilli(due == null ? received : due).atZone(zone);
        return new Point(local.toLocalDate(), due != null, CLOCK.format(local));
    }

    public static String label(LocalDate date, LocalDate today) {
        if (date.equals(today)) return "今天";
        if (date.equals(today.plusDays(1))) return "明天";
        if (date.equals(today.minusDays(1))) return "昨天";
        return DAY.format(date);
    }

    public static List<Day> days(Collection<Point> points) {
        var counts = new TreeMap<LocalDate, Integer>();
        for (Point point : points) counts.merge(point.day(), 1, Integer::sum);
        var days = new ArrayList<Day>(counts.size());
        counts.forEach((date, count) -> days.add(new Day(date, count)));
        return days;
    }

    public static int nearest(List<Day> days, LocalDate date) {
        for (int i = 0; i < days.size(); i++) if (!days.get(i).date().isBefore(date)) return i;
        return Math.max(0, days.size() - 1);
    }
}
