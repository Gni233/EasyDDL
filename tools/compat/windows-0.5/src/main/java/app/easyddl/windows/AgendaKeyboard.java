package app.easyddl.windows;

/**
 * Pure keyboard arithmetic for the Windows agenda. Keeping the clamping here lets the list, the
 * date axis and the tests agree on the same edges instead of duplicating off-by-one handling.
 */
final class AgendaKeyboard {
    private AgendaKeyboard() {}

    /**
     * Next focusable axis index. {@code -1} starts at the first (right) or last (left) node and
     * moving past an edge stays on that edge rather than wrapping into a surprise day.
     */
    static int axisStep(int index, int size, int direction) {
        if (size <= 0) return -1;
        if (index < 0) return direction < 0 ? size - 1 : 0;
        return Math.max(0, Math.min(size - 1, index + Integer.signum(direction)));
    }

    /**
     * Row to select after finishing the current row. A completed item leaves the pending list, so
     * the next pending row is chosen and the last row falls back to the previous one.
     */
    static int nextSelection(int index, int size, boolean wasDone) {
        if (size <= 0) return -1;
        if (wasDone) return Math.max(0, Math.min(size - 1, index));
        if (index < 0) return 0;
        return index + 1 < size ? index + 1 : Math.max(0, index - 1);
    }
}
