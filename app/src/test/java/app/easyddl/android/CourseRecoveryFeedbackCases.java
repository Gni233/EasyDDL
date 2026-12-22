package app.easyddl.android;

import static app.easyddl.android.CourseRecoveryFeedback.Kind.*;

public final class CourseRecoveryFeedbackCases {
    public static void main(String[] args) {
        check(CourseRecoveryFeedback.of(0, 0).kind() == NO_CHANGES);
        check(!CourseRecoveryFeedback.of(0, 0).message().contains("已检查"));
        check(CourseRecoveryFeedback.of(3, 0).kind() == NOT_AVAILABLE);
        check(CourseRecoveryFeedback.of(3, 0).message().contains("重新检查"));
        check(CourseRecoveryFeedback.of(3, 1).kind() == AVAILABLE);
        check(CourseRecoveryFeedback.of(3, 1).message().contains("1 项可查看"));
        check(CourseRecoveryFeedback.of(3, 3).message().contains("3 项可查看"));
        System.out.println("CourseRecoveryFeedback: 7 assertions passed");
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError("Recovery copy confused recorded and available results");
    }
}
