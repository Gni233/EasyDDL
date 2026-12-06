package app.easyddl.core;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public final class ReminderSchedule {
    public static final int MAX_MINUTES = 7 * 24 * 60;
    public static final int MAX_LEADS = 8;

    private ReminderSchedule() {}

    public static Long at(Long due, int minutes) {
        return due == null || minutes <= 0 ? null : due - minutes * 60_000L;
    }

    public static List<Long> times(Long deadline, List<Integer> minutes) {
        return minutes.stream().map(lead -> at(deadline, lead)).filter(java.util.Objects::nonNull).collect(Collectors.toList());
    }

    public static Long pending(Long deadline, List<Integer> minutes, long deliveredThrough, long now) {
        if (deadline == null || deadline <= now) return null;
        Long missed = null;
        for (int minutesEarly : minutes) {
            Long time = at(deadline, minutesEarly);
            if (time == null || time <= deliveredThrough) continue;
            if (time > now) return missed == null ? time : missed;
            missed = time;
        }
        return missed;
    }

    public static String describe(int minutes) {
        if (minutes == 0) return "关闭截止提醒";
        return "提前 " + duration(minutes) + "提醒";
    }

    public static String describe(List<Integer> minutes) {
        if (minutes.size() == 1) return describe(minutes.get(0));
        return "提前 " + minutes.stream().map(ReminderSchedule::duration).collect(Collectors.joining("、")) + "各提醒一次";
    }

    static List<Integer> normalizeLeads(List<Integer> minutes) {
        if (minutes.isEmpty() || minutes.size() > MAX_LEADS
                || minutes.stream().anyMatch(value -> value == null || value <= 0 || value > MAX_MINUTES)) {
            throw new IllegalArgumentException("可设置 1 至 8 个提前提醒时间，每个为 1 分钟至 7 天。");
        }
        return java.util.Collections.unmodifiableList(minutes.stream().distinct().sorted(Comparator.reverseOrder()).collect(Collectors.toList()));
    }

    private static String duration(int minutes) {
        int hours = minutes / 60;
        int remainder = minutes % 60;
        return (hours == 0 ? "" : hours + " 小时")
                + (remainder == 0 ? "" : (hours == 0 ? "" : " ") + remainder + " 分钟");
    }
}
