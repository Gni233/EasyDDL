package app.easyddl.android;

public final class SourceHealthAccessibilityCases {
    public static void main(String[] args) {
        expect("", true, true, 0, "0");
        expect("", true, true, 42, "42");
        expect("本机尚无收录时间记录", false, false, 0, "0");
        expect("本周记录不完整，暂无可报条数", false, true, 0, "0");
        expect("至少 3 条；本周记录不完整", false, true, 3, "3");
        expect("至少 1,234 条；本周记录不完整", false, true, 1234, "1,234");
        System.out.println("SourceHealthAccessibility: six exact/unknown/lower-bound cases passed");
    }

    private static void expect(String expected, boolean complete, boolean started, int value, String localized) {
        var actual = SourceCheckSummary.weeklyValueSpeech(complete, started, value, localized);
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
