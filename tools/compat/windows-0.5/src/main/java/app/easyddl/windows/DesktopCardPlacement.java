package app.easyddl.windows;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.Comparator;
import java.util.List;

final class DesktopCardPlacement {
    private DesktopCardPlacement() {}

    record Screen(String id, Rectangle area) {}

    record Anchor(String screen, double x, double y) {
        Anchor {
            if (screen == null || screen.isBlank() || !valid(x) || !valid(y)) {
                throw new IllegalArgumentException("Invalid desktop card position");
            }
        }

        private static boolean valid(double ratio) { return ratio >= 0 && ratio <= 1; }
    }

    static Point restore(Anchor anchor, List<Screen> screens, String preferredScreen, Dimension card) {
        Screen fallback = screens.stream().filter(screen -> screen.id().equals(preferredScreen)).findFirst()
                .orElse(screens.getFirst());
        Screen screen = anchor == null ? fallback : screens.stream().filter(candidate -> candidate.id().equals(anchor.screen()))
                .findFirst().orElse(fallback);
        Rectangle area = screen.area();
        int width = Math.max(0, area.width - card.width);
        int height = Math.max(0, area.height - card.height);
        return new Point(area.x + (anchor == null ? Math.max(0, width - 24) : (int) Math.round(width * anchor.x())),
                area.y + (anchor == null ? Math.min(24, height) : (int) Math.round(height * anchor.y())));
    }

    static Anchor capture(Rectangle card, List<Screen> screens) {
        double x = card.getCenterX();
        double y = card.getCenterY();
        Screen screen = screens.stream().min(Comparator.comparingDouble(candidate -> distance(candidate.area(), x, y)))
                .orElseThrow();
        Rectangle area = screen.area();
        return new Anchor(screen.id(), ratio(card.x - area.x, area.width - card.width),
                ratio(card.y - area.y, area.height - card.height));
    }

    private static double distance(Rectangle area, double x, double y) {
        double dx = Math.max(area.x - x, Math.max(0, x - (area.x + area.width)));
        double dy = Math.max(area.y - y, Math.max(0, y - (area.y + area.height)));
        return Math.hypot(dx, dy);
    }

    private static double ratio(int offset, int available) {
        return available > 0 ? Math.min(1, Math.max(0, offset / (double) available)) : 0;
    }
}
