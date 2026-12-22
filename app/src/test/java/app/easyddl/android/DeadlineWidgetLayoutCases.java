package app.easyddl.android;

import static app.easyddl.android.DeadlineWidgetDisplay.Mode;

public final class DeadlineWidgetLayoutCases {
    public static void main(String[] args) {
        profile(Mode.NEXT, 0, 0, false, 74);
        profile(Mode.NEXT, 170, 58, false, 74);
        profile(Mode.NEXT, 240, 58, false, 96);
        profile(Mode.NEXT, 208, 75, false, 96);
        profile(Mode.NEXT, 208, 76, true, 96);
        profile(Mode.LIST, 180, 112, false, 74);
        profile(Mode.LIST, 240, 60, false, 96);
        profile(Mode.LIST, 208, 85, false, 96);
        profile(Mode.LIST, 208, 86, true, 96);
        profile(Mode.COUNTDOWN, 130, 82, false, 74);
        profile(Mode.COUNTDOWN, 183, 104, false, 74);
        profile(Mode.COUNTDOWN, 184, 103, false, 74);
        profile(Mode.COUNTDOWN, 184, 104, true, 74);
        course("周四作业", null, "");
        course("周四作业", "  ", "");
        course("线性代数", "线性代数", "");
        course("【线性代数】习题", "线性代数", "");
        course("线性代数：补充练习", "线性代数", "");
        course("[线性代数]习题", "线性代数", "");
        course("周四作业", "  线性代数  ", "线性代数");
        course("跨学科线性代数探究", "线性代数", "线性代数");
        System.out.println("DeadlineWidgetLayout: 21 host-size and course-detail cases passed");
    }

    private static void profile(Mode mode, int width, int height, boolean detail, int timeWidth) {
        var actual = DeadlineWidgetLayout.forHost(mode, width, height);
        if (!actual.equals(new DeadlineWidgetLayout.Profile(detail, timeWidth))) {
            throw new AssertionError(mode + " at " + width + "x" + height + ": " + actual);
        }
    }

    private static void course(String title, String value, String expected) {
        if (!expected.equals(DeadlineWidgetLayout.courseDetail(title, value))) throw new AssertionError(title);
    }
}
