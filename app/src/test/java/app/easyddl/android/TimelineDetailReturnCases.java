package app.easyddl.android;

public final class TimelineDetailReturnCases {
    public static void main(String[] args) {
        var keyboard = TimelineDetailReturn.restore(4, 832, true, 4);
        check(keyboard != null && keyboard.scrollY() == 832 && keyboard.restoreFocus(false, true));
        check(!keyboard.restoreFocus(true, true));
        check(!keyboard.restoreFocus(false, false));
        var touch = TimelineDetailReturn.restore(5, 0, false, 5);
        check(touch != null && touch.scrollY() == 0 && !touch.restoreFocus(false, true));
        check(TimelineDetailReturn.restore(4, 832, true, 7) == null);
        check(TimelineDetailReturn.restore(4, -1, true, 4) == null);
        check(TimelineDetailReturn.restore(-1, 832, true, -1) == null);
        System.out.println("TimelineDetailReturn: 7 assertions passed");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Invalid timeline detail return anchor");
    }
}
