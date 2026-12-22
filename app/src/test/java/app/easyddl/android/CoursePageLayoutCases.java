package app.easyddl.android;

public final class CoursePageLayoutCases {
    public static void main(String[] args) {
        check(!CoursePageLayout.stackAction(360, 144, 110, 8), "ordinary heading stays inline");
        check(!CoursePageLayout.stackAction(262, 144, 110, 8), "exactly enough width");
        check(CoursePageLayout.stackAction(261, 144, 110, 8), "one pixel too narrow");
        check(CoursePageLayout.stackAction(258, 180, 152, 8), "large text keeps title space");
        check(CoursePageLayout.stackAction(256, 168, 88, 8), "large-font retry moves below error");
        check(!CoursePageLayout.stackAction(480, 168, 88, 8), "wider landscape restores inline retry");
        System.out.println("CoursePageLayout: six width budget cases passed");
    }

    private static void check(boolean valid, String label) {
        if (!valid) throw new AssertionError(label);
    }
}
