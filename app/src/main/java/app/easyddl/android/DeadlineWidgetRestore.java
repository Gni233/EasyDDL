package app.easyddl.android;

import java.util.Arrays;

/** Identifies restored launcher-owned IDs; EasyDDL persists no per-ID widget settings. */
final class DeadlineWidgetRestore {
    private DeadlineWidgetRestore() {}

    static boolean hasMapping(int[] oldIds, int[] newIds) {
        return oldIds != null && newIds != null && oldIds.length == newIds.length && newIds.length > 0;
    }

    static int[] renderedIds(int[] restoredIds, int[] renderedIds) {
        if (restoredIds == null || renderedIds == null) return new int[0];
        return Arrays.stream(restoredIds).filter(id -> id > 0).distinct()
                .filter(id -> Arrays.stream(renderedIds).anyMatch(rendered -> rendered == id))
                .toArray();
    }
}
