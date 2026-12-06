package app.easyddl.windows;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;

public final class DesktopCardPlacementCases {
    public static void main(String[] args) {
        var first = new DesktopCardPlacement.Screen("primary", new Rectangle(0, 0, 1440, 860));
        var left = new DesktopCardPlacement.Screen("left", new Rectangle(-1366, 24, 1366, 736));
        var size = new Dimension(314, 162);
        var original = new Rectangle(-912, 309, size.width, size.height);
        var saved = DesktopCardPlacement.capture(original, List.of(first, left));
        check(saved.screen().equals("left"), "a screen left of the primary keeps its identity");
        check(DesktopCardPlacement.restore(saved, List.of(first, left), "primary", size).equals(original.getLocation()),
                "restoring a screen at the same scale is exact");
        var fallback = DesktopCardPlacement.restore(saved, List.of(first), "primary", size);
        check(first.area().contains(new Rectangle(fallback, size)), "a disconnected screen falls back visibly");
        check(DesktopCardPlacement.restore(saved, List.of(first, left), "primary", size).equals(original.getLocation()),
                "fallback does not discard the user's screen preference");

        var moved = new DesktopCardPlacement.Screen("left", new Rectangle(1440, -220, 1024, 710));
        var changed = DesktopCardPlacement.restore(saved, List.of(first, moved), "primary", size);
        check(moved.area().contains(new Rectangle(changed, size)), "new geometry keeps the card on its preferred display");
        var edge = DesktopCardPlacement.capture(new Rectangle(-100, 793, size.width, size.height), List.of(first, left));
        var clamped = DesktopCardPlacement.restore(edge, List.of(first, left), "primary", size);
        check(clamped.equals(new Point(0, 698)), "a partially hidden card is clamped to the current work area");
        System.out.println("PASS desktop card work-area placement, topology, disconnection and recovery");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
