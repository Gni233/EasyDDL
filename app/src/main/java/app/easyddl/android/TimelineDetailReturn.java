package app.easyddl.android;

/** Presentation-only return anchor, bound to the ordinary detail that opened from the list. */
record TimelineDetailReturn(long id, int scrollY, boolean keyboardFocus) {
    static TimelineDetailReturn restore(long savedId, int scrollY, boolean keyboardFocus, long visibleId) {
        return savedId > 0 && savedId == visibleId && scrollY >= 0
                ? new TimelineDetailReturn(savedId, scrollY, keyboardFocus) : null;
    }

    boolean restoreFocus(boolean touchMode, boolean rowVisible) {
        return keyboardFocus && !touchMode && rowVisible;
    }
}
