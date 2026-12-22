package app.easyddl.android;

/** Selects a safe presentation from the launcher's smallest declared size, in dp. */
final class DeadlineWidgetLayout {
    static final int COMPACT_TIME_DP = 74;
    private static final int WIDE_TIME_DP = 96;

    record Profile(boolean details, int timeWidthDp) {}

    private DeadlineWidgetLayout() {}

    static Profile forHost(DeadlineWidgetDisplay.Mode mode, int minWidthDp, int minHeightDp) {
        boolean details = switch (mode) {
            case COUNTDOWN -> minWidthDp >= 184 && minHeightDp >= 104;
            case NEXT -> minWidthDp >= 208 && minHeightDp >= 76;
            // 24dp heading + 10dp padding + 48dp row; leave a little room for launcher rounding.
            case LIST -> minWidthDp >= 208 && minHeightDp >= 86;
        };
        return new Profile(details, minWidthDp >= 208 ? WIDE_TIME_DP : COMPACT_TIME_DP);
    }

    static String courseDetail(String title, String course) {
        if (course == null) return "";
        String label = course.trim();
        if (label.isEmpty()) return "";
        if (label.equals(title) || title.startsWith(label + "：") || title.startsWith(label + ":")
                || title.startsWith("【" + label + "】") || title.startsWith("[" + label + "]")) return "";
        return label;
    }
}
