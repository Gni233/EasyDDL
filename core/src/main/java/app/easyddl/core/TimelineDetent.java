package app.easyddl.core;

/** A gesture stops at today before another gesture can enter the history. */
public final class TimelineDetent {
    private boolean historyArmed;
    private boolean thisGestureMayEnterHistory;

    public void begin(int offset, int today) {
        if (offset > today) historyArmed = false;
        thisGestureMayEnterHistory = offset < today || offset == today && historyArmed;
    }

    public int limit(int offset, int requested, int today) {
        if (today < 0) return requested;
        if (requested > today) {
            historyArmed = false;
            thisGestureMayEnterHistory = false;
        } else if (requested < offset && offset >= today && !thisGestureMayEnterHistory) {
            historyArmed = true;
            return today;
        }
        return requested;
    }

    public void reset() {
        historyArmed = false;
        thisGestureMayEnterHistory = false;
    }
}
