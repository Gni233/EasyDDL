package app.easyddl.core;

/** Shared logical sizes for the Windows and Android application surfaces. */
public final class VisualMetrics {
    public static final int SPACING_SMALL = 8;
    public static final int SPACING_MEDIUM = 12;
    public static final int SPACING_LARGE = 16;

    public static final int CONTROL_RADIUS = 6;
    public static final int BUTTON_RADIUS = 8;
    public static final int CARD_RADIUS = 10;
    public static final int DEADLINE_CARD_RADIUS = CARD_RADIUS;

    public static float timelineDateScale(int marker, int today, int scroll, int viewport) {
        if (viewport <= 0) return 1f;
        if (marker < today) return (float) (1.06 - .21 * Math.min(1, (today - marker) / (double) viewport));
        int anchor = Math.min(viewport - 1, Math.max(0, today - scroll));
        double across = Math.min(1, Math.max(0, (marker - scroll - anchor) / (double) (viewport - anchor)));
        return (float) (1.06 - .17 * across);
    }
    public static final int COMPOSER_RADIUS = 18;

    /** Reading roles for new views; weights use the CSS/OpenType 100–900 scale. */
    public static final int SUPPORTING_TEXT_SIZE = 12;
    public static final int BODY_TEXT_SIZE = 14;
    public static final int ITEM_TITLE_SIZE = 15;
    public static final int ITEM_TITLE_WEIGHT = 600;
    public static final int DETAIL_TITLE_SIZE = 24;
    public static final int DETAIL_TITLE_WEIGHT = 650;
    public static final int DEADLINE_TIME_SIZE = 22;
    public static final int DEADLINE_TIME_WEIGHT = 650;

    /** Legacy aliases kept for existing surfaces instead of silently restyling them. */
    public static final int CAPTION_SIZE = SUPPORTING_TEXT_SIZE;
    public static final int SECTION_SIZE = BODY_TEXT_SIZE;
    public static final int BODY_SIZE = 15;
    public static final int PAGE_TITLE_SIZE = DETAIL_TITLE_SIZE;

    public static final int DEADLINE_PADDING_HORIZONTAL = 14;
    public static final int DEADLINE_PADDING_VERTICAL = 10;
    public static final int MOTION_MILLIS = 180;

    /** Android interactive controls never drop below 48dp; appearance styles do not scale this. */
    public static final int MIN_TOUCH_TARGET_DP = 48;

    public static double revealProgress(double elapsedFraction) {
        double remaining = 1 - Math.max(0, Math.min(1, elapsedFraction));
        return 1 - remaining * remaining * remaining;
    }

    private VisualMetrics() {}
}
