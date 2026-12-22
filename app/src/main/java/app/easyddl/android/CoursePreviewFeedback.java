package app.easyddl.android;

/** UI-only decisions; never reload or change attachment data. */
final class CoursePreviewFeedback {
    enum Event { CLOSE, FRAME_ERROR, RENDERER_GONE }
    record Plan(boolean close, boolean retry, boolean returnToTrigger) {}

    private static final Plan IGNORE = new Plan(false, false, false);

    private CoursePreviewFeedback() {}

    static String actionDescription(String action, String subject) {
        return subject.isBlank() ? action : action + "，" + subject.strip();
    }

    static boolean canRestoreFocus(long closingGeneration, long latestGeneration, boolean previewOpen,
                                   boolean hostClosed, boolean triggerAttached) {
        return closingGeneration == latestGeneration && !previewOpen && !hostClosed && triggerAttached;
    }

    static Plan decide(Event event, boolean active, boolean mainFrame, boolean previewFocused) {
        if (!active) return IGNORE;
        return switch (event) {
            case CLOSE -> new Plan(true, false, true);
            case FRAME_ERROR -> mainFrame ? new Plan(true, true, previewFocused) : IGNORE;
            case RENDERER_GONE -> new Plan(true, true, previewFocused);
        };
    }
}
