package app.easyddl.android;

import static app.easyddl.android.DeadlineWidgetDisplay.Body;
import static app.easyddl.android.DeadlineWidgetDisplay.Mode;

/** Runs on a plain JDK (no device, Android SDK, Gradle or test dependency). */
public final class DeadlineWidgetDisplayCases {
    public static void main(String[] args) {
        for (var mode : Mode.values()) {
            verify(mode, 0, "", Body.EMPTY, false);
            verify(mode, 0, "stale", Body.EMPTY, false);
        }
        for (int count : new int[]{1, 2, 24}) {
            verify(Mode.COUNTDOWN, count, "", Body.FEATURED, false);
            verify(Mode.COUNTDOWN, count, "今天", Body.FEATURED, false);
            verify(Mode.NEXT, count, "", Body.SINGLE, false);
            verify(Mode.NEXT, count, "不到1小时", Body.SINGLE, true);
            verify(Mode.LIST, count, "", Body.LIST, false);
            verify(Mode.LIST, count, "123天23小时", Body.LIST, true);
        }
        System.out.println("DeadlineWidgetDisplay: 24 state cases passed");
    }

    private static void verify(Mode mode, int count, String countdown, Body body, boolean header) {
        var actual = DeadlineWidgetDisplay.select(mode, count, countdown);
        if (!actual.equals(new DeadlineWidgetDisplay.Plan(body, header))) {
            throw new AssertionError(mode + ", " + count + ", " + countdown + ": " + actual);
        }
    }
}
