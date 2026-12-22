package app.easyddl.android;

final class SpotlightCardActions {
    private SpotlightCardActions() {}

    /** Zero width represents an action not shown for the current guide step. */
    static boolean stack(int usable, int backWidth, int primaryWidth, int gap) {
        return backWidth > 0 && primaryWidth > 0 && (long) backWidth + gap + primaryWidth > usable;
    }
}
