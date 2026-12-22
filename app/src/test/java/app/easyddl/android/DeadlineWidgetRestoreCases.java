package app.easyddl.android;

import java.util.Arrays;

public final class DeadlineWidgetRestoreCases {
    public static void main(String[] args) {
        check(!DeadlineWidgetRestore.hasMapping(null, null), "missing");
        check(!DeadlineWidgetRestore.hasMapping(new int[]{5}, new int[]{}), "partial mapping");
        check(!DeadlineWidgetRestore.hasMapping(new int[]{}, new int[]{}), "empty mapping");
        check(DeadlineWidgetRestore.hasMapping(new int[]{5, 8}, new int[]{107, 103}), "IDs assigned anew");
        expect(new int[]{107}, new int[]{107, 103}, new int[]{5, 107, 72});
        expect(new int[]{}, new int[]{107}, new int[]{103});
        expect(new int[]{107, 103}, new int[]{107, 107, 0, -1, 103}, new int[]{-1, 103, 0, 107});
        expect(new int[]{}, null, new int[]{107});
        expect(new int[]{}, new int[]{107}, null);
        System.out.println("DeadlineWidgetRestore: 9 lifecycle boundary cases passed");
    }

    private static void expect(int[] expected, int[] restored, int[] rendered) {
        var actual = DeadlineWidgetRestore.renderedIds(restored, rendered);
        check(Arrays.equals(expected, actual), Arrays.toString(actual));
    }

    private static void check(boolean pass, String detail) {
        if (!pass) throw new AssertionError(detail);
    }
}
