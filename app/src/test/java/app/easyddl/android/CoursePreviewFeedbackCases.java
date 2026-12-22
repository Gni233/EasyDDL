package app.easyddl.android;

import static app.easyddl.android.CoursePreviewFeedback.Event;

public final class CoursePreviewFeedbackCases {
    public static void main(String[] args) {
        expect(Event.CLOSE, true, true, false, true, false, true);
        expect(Event.CLOSE, false, true, true, false, false, false);
        expect(Event.FRAME_ERROR, true, false, true, false, false, false);
        expect(Event.FRAME_ERROR, true, true, false, true, true, false);
        expect(Event.FRAME_ERROR, true, true, true, true, true, true);
        expect(Event.RENDERER_GONE, false, true, true, false, false, false);
        expect(Event.RENDERER_GONE, true, true, false, true, true, false);
        expect(Event.RENDERER_GONE, true, true, true, true, true, true);
        // A and B can be different assignment cards with the same attachment name.
        // After close(A), open(B), close(B), both callbacks can observe no current preview.
        restore("A closed; no later preview", 1, 1, false, false, true, true);
        restore("B open while A callback drains", 1, 2, true, false, true, false);
        restore("both closed; old A anchor must not scroll", 1, 2, false, false, true, false);
        restore("both closed; only B anchor may scroll", 2, 2, false, false, true, true);
        restore("detached card", 2, 2, false, false, false, false);
        restore("destroyed activity", 2, 2, false, true, true, false);
        describe("预览", "数学.pdf", "预览，数学.pdf");
        describe("预览", "物理.pdf", "预览，物理.pdf");
        describe("收起预览", "数学.pdf", "收起预览，数学.pdf");
        describe("预览失败，重试", "数学.pdf", "预览失败，重试，数学.pdf");
        describe("查看图片", "  ", "查看图片");
        System.out.println("CoursePreviewFeedback: 19 close, failure, supersession, anchor and spoken action cases passed");
    }

    private static void describe(String action, String subject, String expected) {
        var actual = CoursePreviewFeedback.actionDescription(action, subject);
        if (!expected.equals(actual)) throw new AssertionError(actual);
    }

    private static void restore(String label, long closing, long latest, boolean open, boolean closed,
                                boolean attached, boolean expected) {
        if (CoursePreviewFeedback.canRestoreFocus(closing, latest, open, closed, attached) != expected) {
            throw new AssertionError(label);
        }
    }

    private static void expect(Event event, boolean active, boolean mainFrame, boolean focused,
                               boolean closes, boolean retries, boolean returns) {
        var expected = new CoursePreviewFeedback.Plan(closes, retries, returns);
        var actual = CoursePreviewFeedback.decide(event, active, mainFrame, focused);
        if (!expected.equals(actual)) throw new AssertionError(event + ": " + actual);
    }
}
