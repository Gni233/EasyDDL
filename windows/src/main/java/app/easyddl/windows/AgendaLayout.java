package app.easyddl.windows;

/** Pure layout targets shared by the Windows agenda, detail column and floating dock. */
final class AgendaLayout {
    /** Default list/detail divider once the header gained the nearest-deadline line. */
    static final int DEFAULT_DIVIDER = 308;
    /** A large window centres the agenda workspace instead of stretching the reading column. */
    static final int MAX_WORKSPACE = 1440;
    /** Automatic detail reading column: about 720px, never narrower than the minimum window fallback. */
    static final int READING_TARGET = 720;
    static final int READING_MIN = 680;
    static final int READING_MAX = 760;

    static final int NAV_SURFACE_HEIGHT = 46;
    static final int NAV_SURFACE_RADIUS = 10;
    static final int NAV_DOCK_OFFSET = 12;
    static final int NAV_SURFACE_MARGIN = 6;
    /** Space the scrolling content reserves so the floating dock never covers the last row. */
    static final int NAV_DOCK_CLEARANCE = NAV_DOCK_OFFSET + NAV_SURFACE_MARGIN + NAV_SURFACE_HEIGHT + 6;
    /** Bottom inset used when a detail row actually passes behind the dock. */
    static final int NAV_DETAIL_BOTTOM = NAV_DOCK_OFFSET + NAV_SURFACE_MARGIN + NAV_SURFACE_HEIGHT + 2;
    /** Breathing room between an auto-revealed row and the floating surface. */
    static final int NAV_DOCK_GAP = 8;
    static final int AXIS_ROW = 36;
    static final int AXIS_SINGLE_LINE = 24;
    private static final int HEADER_AND_READING_SPACE = 360;

    /** Use a single line only when a dense semester would push the deadline under the dock.
     * The result is independent of the dates currently passing through the viewport. */
    static int timelineRow(int frameHeight, int rows) {
        return rows >= 3 && 65 + rows * AXIS_ROW > frameHeight - HEADER_AND_READING_SPACE
                ? AXIS_SINGLE_LINE : AXIS_ROW;
    }

    static int timelineHeight(int frameHeight, int content) {
        return Math.min(content, Math.max(145, Math.min(frameHeight / 2, frameHeight - HEADER_AND_READING_SPACE)));
    }

    /** Keep the last few controls on the side of the reading column clear of the dock.
     * This only uses horizontal geometry so scrolling cannot move a button under the pointer. */
    static boolean trailingActions(int width, int content, int dockCenter) {
        int radius = 139;
        int start = dockCenter - radius, end = dockCenter + radius;
        return content > 0 && start < content && end > 0 && width - content >= end;
    }

    static int firstDivider(int width) {
        return Math.clamp(width / 2 - 120, 240, DEFAULT_DIVIDER);
    }
    /** Compact transient undo bar that never becomes a full-width banner. */
    static final int FEEDBACK_HEIGHT = 34;
    static final int FEEDBACK_MAX_WIDTH = 480;
    static final int FEEDBACK_INSET = 16;

    private AgendaLayout() {}

    /**
     * The bar floats over the detail column, centred and above the dock. Its width stays compact
     * so it never looks like the removed full-width header banner.
     */
    static java.awt.Rectangle feedbackBounds(int width, int height) {
        return feedbackBounds(width, height, FEEDBACK_MAX_WIDTH);
    }

    /** A short message keeps a short bar; a long one is capped instead of spanning the column. */
    static java.awt.Rectangle feedbackBounds(int width, int height, int preferredWidth) {
        int available = Math.max(0, width - 2 * FEEDBACK_INSET);
        int compact = Math.min(FEEDBACK_MAX_WIDTH, Math.max(220, preferredWidth));
        int barWidth = Math.min(compact, available);
        int x = Math.max(0, (width - barWidth) / 2);
        int y = Math.max(8, height - NAV_DOCK_CLEARANCE - FEEDBACK_HEIGHT - NAV_DOCK_GAP);
        return new java.awt.Rectangle(x, y, Math.max(0, barWidth), FEEDBACK_HEIGHT);
    }

    /**
     * Bottom reading inset while the undo bar is visible. It covers the dock clearance, the bar and
     * a gap, so source text and submit controls can always scroll clear of the floating controls.
     */
    static int feedbackInset(int baseBottom, boolean visible) {
        if (!visible) return baseBottom;
        return Math.max(baseBottom, NAV_DOCK_CLEARANCE + FEEDBACK_HEIGHT + NAV_DOCK_GAP + 4);
    }

    /** Height of the floating surface that actually covers a viewport at the given bounds. */
    static int dockOcclusion(java.awt.Rectangle visible, java.awt.Rectangle dock) {
        if (visible == null || dock == null || visible.isEmpty() || dock.isEmpty()) return 0;
        var overlap = visible.intersection(dock);
        return overlap.isEmpty() ? 0 : overlap.height;
    }

    /**
     * The vertical scroll delta needed to put a row inside a safe visible rectangle. It returns
     * zero when the row is already clear, so ordinary user scroll positions are left untouched.
     */
    static int scrollDeltaToClear(java.awt.Rectangle row, java.awt.Rectangle safeVisible) {
        if (row == null || safeVisible == null || safeVisible.isEmpty()) return 0;
        if (row.y < safeVisible.y) return row.y - safeVisible.y;
        int below = row.y + row.height - (safeVisible.y + safeVisible.height);
        return Math.max(0, below);
    }

    /**
     * Width of the detail reading column. An explicit appearance width stays a maximum; automatic
     * mode aims at {@link #READING_TARGET} and falls back to the available width on the 840×575
     * minimum window instead of forcing a column wider than the pane.
     */
    static int readingWidth(int available, int configured) {
        if (available <= 0) return 0;
        if (configured > 0) return Math.min(available, configured);
        return available >= READING_MAX ? READING_TARGET : available;
    }

    /** Horizontal inset that centres a workspace capped at {@link #MAX_WORKSPACE}. */
    static int centeredInset(int available) {
        return available > MAX_WORKSPACE ? (available - MAX_WORKSPACE) / 2 : 0;
    }

    static int workspaceWidth(int available) {
        return Math.max(0, Math.min(available, MAX_WORKSPACE));
    }
}
