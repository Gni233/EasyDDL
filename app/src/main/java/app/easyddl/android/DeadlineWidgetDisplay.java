package app.easyddl.android;

/** Presentation only: does not select, cap or reorder deadline rows. */
final class DeadlineWidgetDisplay {
    enum Mode { COUNTDOWN, NEXT, LIST }
    enum Body { EMPTY, FEATURED, SINGLE, LIST }
    record Plan(Body body, boolean headerCountdown) {}

    private DeadlineWidgetDisplay() {}

    static Plan select(Mode mode, int rowCount, String countdown) {
        if (rowCount == 0) return new Plan(Body.EMPTY, false);
        var body = switch (mode) {
            case COUNTDOWN -> Body.FEATURED;
            case NEXT -> Body.SINGLE;
            case LIST -> Body.LIST;
        };
        // The featured panel owns the countdown and can fall back to the full due date.
        return new Plan(body, body != Body.FEATURED && !countdown.isEmpty());
    }
}
