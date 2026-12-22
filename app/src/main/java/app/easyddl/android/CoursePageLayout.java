package app.easyddl.android;

/** Width decision is in measured pixels, so system and app font sizes affect the same rule. */
final class CoursePageLayout {
    private CoursePageLayout() {}

    static boolean stackAction(int available, int contentMinimum, int actionNaturalWidth, int gap) {
        return (long) contentMinimum + actionNaturalWidth + gap > available;
    }
}
