package app.luohui.core;

import java.util.List;

public final class VisualPaletteCases {
    public static void main(String[] args) {
        for (var palette : List.of(PaperColors.LIGHT, PaperColors.DARK)) {
            require(neutral(palette.ink()) && neutral(palette.body()) && neutral(palette.muted()),
                    "The three reading roles must be neutral grays");
            for (int base : new int[]{palette.paper(), palette.surface(), palette.rail(), palette.panel(), palette.selected()}) {
                require(neutral(base), "Navigation and reading surfaces must stay neutral");
                double heading = contrast(palette.ink(), base);
                double body = contrast(palette.body(), base);
                double supporting = contrast(palette.muted(), base);
                require(heading > body && body > supporting && supporting >= 4.5,
                        "Headings, body, and secondary text need distinct contrast on every surface");
                require(contrast(palette.accentText(), base) >= 3, "The keyboard focus indicator must stay visible");
                int yellow = palette.deadlineMark(Timeline.DeadlineStatus.FUTURE);
                int outline = palette.deadlineMarkOutline(Timeline.DeadlineStatus.FUTURE);
                require(contrast(outline == 0 ? yellow : outline, base) >= 3, "The yellow date marker needs a visible edge");
            }
            require(contrast(palette.onAccent(), palette.accent()) >= 4.5, "Primary action text needs contrast");
            require(contrast(palette.urgentText(), palette.urgentSurface()) >= 4.5, "An urgent deadline must remain readable");
        }
        require(contrast(PaperColors.LIME.muted(), PaperColors.LIME.selected()) >= 4.5, "lime captions stay readable");
        var current = CustomAppearance.from(PaperColors.LIGHT);
        var warm = current.resolve("把界面换成红黄色系");
        require(warm.primary() == 0xffd82e43 && warm.secondary() == 0xffffcc28, "red-yellow theme maps to distinct colors");
        var exact = warm.resolve("主色改成 #0AE，底色 #757575，辅色 #A943FE");
        require(exact.values().equals(List.of("#757575", "#00AAEE", "#A943FE")), "accept short and full HEX values for each role");
        require(exact.resolve("把主色换成 #F00").secondary() == exact.secondary(), "leave fields the user did not request");
        require(!CustomAppearance.requested("汇入本学期作业和讲座"), "ordinary intake does not change appearance");
        for (int color : new int[]{0xff000000, 0xff757575, 0xffffcc28, 0xff542aff, 0xffffffff}) {
            var selected = new CustomAppearance(color, 0xffe83462, 0xff0a0a0a).palette();
            require(contrast(selected.body(), selected.surface()) >= 4.5 && contrast(selected.muted(), selected.selected()) >= 4.5,
                    "custom colors preserve contrast on extreme and mid-tone backgrounds");
            require(selected.futureMark() == PaperColors.LIGHT.futureMark(), "custom colors preserve the yellow deadline marker");
        }
        require(VisualMetrics.timelineDateScale(35, 180, 0, 800) < VisualMetrics.timelineDateScale(125, 180, 0, 800)
                        && VisualMetrics.timelineDateScale(125, 180, 0, 800) < VisualMetrics.timelineDateScale(180, 180, 0, 800)
                        && VisualMetrics.timelineDateScale(180, 180, 0, 800) > VisualMetrics.timelineDateScale(610, 180, 0, 800),
                "date labels grow towards today from either side");
        System.out.println("PASS neutral surfaces, deadline markers, action labels and focus contrast in both themes");
    }

    private static boolean neutral(int color) {
        return (color >> 16 & 0xff) == (color >> 8 & 0xff) && (color >> 8 & 0xff) == (color & 0xff);
    }

    private static double contrast(int first, int second) {
        double a = luminance(first) + 0.05;
        double b = luminance(second) + 0.05;
        return Math.max(a, b) / Math.min(a, b);
    }

    private static double luminance(int color) {
        return 0.2126 * linear(color >> 16 & 0xff) + 0.7152 * linear(color >> 8 & 0xff) + 0.0722 * linear(color & 0xff);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static void require(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }
}
