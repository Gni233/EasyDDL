package app.easyddl.android;

/** A recovery found references before the home screen resolves them against the current inbox. */
record CourseRecoveryFeedback(Kind kind, String message) {
    enum Kind { NO_CHANGES, NOT_AVAILABLE, AVAILABLE }

    static CourseRecoveryFeedback of(int recorded, int visible) {
        if (visible > 0) return new CourseRecoveryFeedback(Kind.AVAILABLE, "本次补查有 " + visible + " 项可查看。");
        if (recorded > 0) return new CourseRecoveryFeedback(Kind.NOT_AVAILABLE,
                "本次补查有结果，但已无法从当前事项中打开。可返回「来源」，重新检查该课程平台。");
        return new CourseRecoveryFeedback(Kind.NO_CHANGES, "本次补查未记录事项变更");
    }
}
