package app.easyddl.core;

public final class TimelineDetentCases {
    public static void main(String[] args) {
        var today = 100;
        var detent = new TimelineDetent();
        detent.begin(280, today);
        equal(160, detent.limit(280, 160, today));
        equal(100, detent.limit(160, 40, today));
        equal(100, detent.limit(100, 0, today));
        detent.begin(100, today);
        equal(75, detent.limit(100, 75, today));
        equal(40, detent.limit(75, 40, today));
        equal(145, detent.limit(40, 145, today));
        equal(100, detent.limit(145, 25, today));
        detent.reset();
        detent.begin(today, today);
        equal(today, detent.limit(today, 60, today));
        detent.begin(today, today);
        equal(60, detent.limit(today, 60, today));
        detent.reset();
        detent.begin(70, today);
        equal(50, detent.limit(70, 50, today));
        equal(0, detent.limit(50, 0, -1));
        System.out.println("PASS today detent distinguishes a continued gesture from a new history gesture");
    }

    private static void equal(int expected, int actual) {
        if (expected != actual) throw new AssertionError("Expected " + expected + " but was " + actual);
    }
}
