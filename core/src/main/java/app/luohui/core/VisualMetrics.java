package app.luohui.core;

/** Shared logical sizes for the Windows and Android application surfaces. */
public final class VisualMetrics {
    public static final int SPACING_SMALL = 8;
    public static final int SPACING_MEDIUM = 12;
    public static final int SPACING_LARGE = 16;

    public static final int BUTTON_RADIUS = 10;
    public static final int CARD_RADIUS = 14;
    public static final int COMPOSER_RADIUS = 18;

    public static final int CAPTION_SIZE = 12;
    public static final int SECTION_SIZE = 14;
    public static final int BODY_SIZE = 15;
    public static final int DEADLINE_TIME_SIZE = 22;
    public static final int PAGE_TITLE_SIZE = 24;

    public static final int DEADLINE_PADDING_HORIZONTAL = 14;
    public static final int DEADLINE_PADDING_VERTICAL = 10;
    public static final int MOTION_MILLIS = 180;

    public static double revealProgress(double elapsedFraction) {
        double remaining = 1 - Math.max(0, Math.min(1, elapsedFraction));
        return 1 - remaining * remaining * remaining;
    }

    private VisualMetrics() {}
}
