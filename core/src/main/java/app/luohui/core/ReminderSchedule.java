package app.luohui.core;

public final class ReminderSchedule {
    public static final int MAX_MINUTES = 7 * 24 * 60;

    private ReminderSchedule() {}

    public static Long at(Long due, int minutes) {
        return due == null || minutes <= 0 ? null : due - minutes * 60_000L;
    }

    public static String describe(int minutes) {
        if (minutes == 0) return "关闭截止提醒";
        int hours = minutes / 60;
        int remainder = minutes % 60;
        return "提前 " + (hours == 0 ? "" : hours + " 小时")
                + (remainder == 0 ? "" : (hours == 0 ? "" : " ") + remainder + " 分钟") + "提醒";
    }
}
