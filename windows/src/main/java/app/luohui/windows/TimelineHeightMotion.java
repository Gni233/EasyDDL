package app.luohui.windows;

import app.luohui.core.VisualMetrics;
import java.util.function.Consumer;
import javax.swing.Timer;

final class TimelineHeightMotion {
    record Height(int above, int below) {}

    private final Consumer<Height> render;
    private final Timer timer = new Timer(15, event -> advance());
    private Height shown = new Height(0, 0), from = shown, target = shown;
    private long started;

    TimelineHeightMotion(Consumer<Height> render) { this.render = render; }

    Height height() { return shown; }

    void moveTo(Height next, boolean animate) {
        if (animate && next.equals(target) && timer.isRunning()) return;
        target = next;
        if (!animate || shown.equals(next)) {
            timer.stop();
            apply(next);
            return;
        }
        from = shown;
        started = System.nanoTime();
        timer.restart();
    }

    void stop() { timer.stop(); }

    private void advance() {
        double elapsed = Math.min(1, (System.nanoTime() - started) / 210_000_000.0);
        double ease = VisualMetrics.revealProgress(elapsed);
        var next = new Height(interpolate(from.above, target.above, ease), interpolate(from.below, target.below, ease));
        if (!shown.equals(next)) apply(next);
        if (elapsed >= 1) timer.stop();
    }

    private void apply(Height next) {
        shown = next;
        render.accept(next);
    }

    private static int interpolate(int first, int last, double progress) {
        return first + (int) Math.round((last - first) * progress);
    }
}
