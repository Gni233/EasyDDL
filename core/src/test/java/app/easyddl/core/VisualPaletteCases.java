package app.easyddl.core;

import org.json.JSONObject;
import java.nio.file.Files;
import java.util.List;

public final class VisualPaletteCases {
    public static void main(String[] args) throws Exception {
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
                int amber = palette.deadlineMark(Timeline.DeadlineStatus.FUTURE);
                int outline = palette.deadlineMarkOutline(Timeline.DeadlineStatus.FUTURE);
                require(contrast(outline == 0 ? amber : outline, base) >= 3, "The amber date marker needs a visible edge");
            }
            require(contrast(palette.onAccent(), palette.accent()) >= 4.5, "Primary action text needs contrast");
            require(contrast(palette.urgentText(), palette.urgentSurface()) >= 4.5, "An urgent deadline must remain readable");
            require(palette.deadlineText(Timeline.DeadlineStatus.FUTURE, false) == palette.ochre()
                            && palette.deadlineText(Timeline.DeadlineStatus.URGENT, false) == palette.urgentText()
                            && palette.deadlineText(Timeline.DeadlineStatus.PAST, false) == palette.urgentText()
                            && palette.deadlineText(Timeline.DeadlineStatus.PAST, true) == palette.pastText()
                            && palette.deadlineText(Timeline.DeadlineStatus.COMPLETED, true) == palette.green(),
                    "Future, urgent, open-overdue, historical and completed text keep separate semantic colors");
            require(palette.deadlineMark(Timeline.DeadlineStatus.PAST, false) == palette.urgentMark()
                            && palette.deadlineMark(Timeline.DeadlineStatus.PAST, true) == palette.pastText(),
                    "Only an open overdue marker may turn red; history stays a readable quiet gray");
            requireDeadlineContrast(palette);
            requireDeadlineMarkContrast(palette);
        }
        requireDeadlineContrast(PaperColors.LIME);
        requireDeadlineMarkContrast(PaperColors.LIME);
        verifyTypographyRoles();
        require(contrast(PaperColors.LIME.muted(), PaperColors.LIME.selected()) >= 4.5, "lime captions stay readable");
        verifyComposedAppearance();
        require(!CustomAppearance.requested("汇入本学期作业和讲座"), "ordinary intake does not change appearance");
        for (int color : new int[]{0xff000000, 0xff757575, 0xffffcc28, 0xff542aff, 0xffffffff}) {
            var appearance = new CustomAppearance(color, 0xffe83462, 0xff0a0a0a);
            var selected = appearance.palette();
            require(contrast(selected.body(), selected.surface()) >= 4.5 && contrast(selected.muted(), selected.selected()) >= 4.5,
                    "custom colors preserve contrast on extreme and mid-tone backgrounds");
            require(selected.futureMark() == (appearance.dark() ? PaperColors.DARK : PaperColors.LIGHT).futureMark(),
                    "custom colors preserve the amber deadline marker for their theme");
            require(contrast(selected.urgentText(), selected.urgentSurface()) >= 4.5,
                    "custom urgent text remains readable on its tinted surface");
            requireDeadlineContrast(selected);
            requireDeadlineMarkContrast(selected);
        }
        require(VisualMetrics.timelineDateScale(35, 180, 0, 800) < VisualMetrics.timelineDateScale(125, 180, 0, 800)
                        && VisualMetrics.timelineDateScale(125, 180, 0, 800) < VisualMetrics.timelineDateScale(180, 180, 0, 800)
                        && VisualMetrics.timelineDateScale(180, 180, 0, 800) > VisualMetrics.timelineDateScale(610, 180, 0, 800),
                "date labels grow towards today from either side");
        System.out.println("PASS neutral surfaces, deadline markers, action labels and focus contrast in both themes");
    }

    private static void verifyTypographyRoles() {
        require(VisualMetrics.BODY_TEXT_SIZE == 14 && VisualMetrics.BODY_SIZE == 15,
                "body copy gets a new role without mechanically restyling legacy BODY_SIZE consumers");
        require(VisualMetrics.ITEM_TITLE_SIZE == 15 && VisualMetrics.ITEM_TITLE_WEIGHT == 600,
                "item titles have a compact semibold role");
        require(VisualMetrics.DETAIL_TITLE_SIZE == 24 && VisualMetrics.DETAIL_TITLE_WEIGHT == 650,
                "detail titles have a distinct strong role");
        require(VisualMetrics.DEADLINE_TIME_SIZE == 22 && VisualMetrics.DEADLINE_TIME_WEIGHT == 650,
                "deadline clocks have their own strong role");
        require(VisualMetrics.SUPPORTING_TEXT_SIZE >= 12 && VisualMetrics.CAPTION_SIZE == VisualMetrics.SUPPORTING_TEXT_SIZE,
                "supporting copy never drops below twelve logical pixels");
        require(VisualMetrics.CARD_RADIUS == 10 && VisualMetrics.DEADLINE_CARD_RADIUS == 10
                        && VisualMetrics.CONTROL_RADIUS >= 6 && VisualMetrics.CONTROL_RADIUS <= 8
                        && VisualMetrics.BUTTON_RADIUS >= 6 && VisualMetrics.BUTTON_RADIUS <= 8,
                "cards and small controls use restrained corner roles");
        require(VisualMetrics.MOTION_MILLIS >= 180 && VisualMetrics.MOTION_MILLIS <= 240,
                "shared transitions stay within the quiet motion range");
    }

    private static void requireDeadlineMarkContrast(PaperColors.Palette palette) {
        for (int base : new int[]{palette.paper(), palette.surface(), palette.rail(), palette.panel(), palette.selected()}) {
            for (var status : Timeline.DeadlineStatus.values()) {
                for (boolean historical : new boolean[]{false, true}) {
                    int outline = palette.deadlineMarkOutline(status);
                    int mark = outline == 0 ? palette.deadlineMark(status, historical) : outline;
                    require(contrast(mark, base) >= 3,
                            "deadline marker needs contrast: " + status + ", historical=" + historical
                                    + ", surface=" + CustomAppearance.hex(base));
                }
            }
        }
    }

    private static void requireDeadlineContrast(PaperColors.Palette palette) {
        for (int base : new int[]{palette.paper(), palette.surface(), palette.rail(), palette.panel(), palette.selected()}) {
            for (var status : Timeline.DeadlineStatus.values()) {
                for (boolean historical : new boolean[]{false, true}) {
                    require(contrast(palette.deadlineText(status, historical), base) >= 4.5,
                            "deadline text needs contrast: " + status + ", historical=" + historical
                                    + ", surface=" + CustomAppearance.hex(base));
                }
            }
        }
    }

    private static void verifyComposedAppearance() throws Exception {
        var directory = Files.createTempDirectory("easyddl-style-cases-");
        try {
            var legacy = directory.resolve("appearance-colors.txt");
            Files.write(legacy, List.of("#FAFAFA", "#D82E43", "#FFCC28"));
            var initial = InterfaceStyle.read(directory);
            var tool = InterfaceStyle.tool(directory, PaperColors.LIGHT);
            var form = new JSONObject("""
                    {"colors":{"primary":"#0AE","paper":"#757575","secondary":"#A943FE"},"panes":"list-bottom",
                     "timeline":"hidden","listShare":40,"dock":"right","text":110,"width":600,"motion":false}
                    """);
            var preview = (InterfaceStyle.Change) tool.run(form).proposal().edit();
            require(InterfaceStyle.read(directory).equals(initial), "proposal never writes to the user's file");
            var customized = preview.after();
            require(customized.colors().values().equals(List.of("#757575", "#00AAEE", "#A943FE")), "accept arbitrary short and full HEX values");
            require(customized.stacked() && !customized.listFirst() && customized.listShare() == 40, "compose layout and typography together");
            require(customized.sample(true).get(0).y() > customized.sample(true).get(1).y(), "preview shows reversed vertical layout");
            customized.save(directory);
            require(InterfaceStyle.read(directory).equals(customized), "approved layout reloads after closing the app");
            var overlay = InterfaceStyle.propose(new JSONObject("{\"colors\":{\"primary\":\"#F00\"}}"), customized, PaperColors.LIGHT, false);
            require(overlay.after().colors().secondary() == customized.colors().secondary()
                    && overlay.after().timeline().equals("hidden"), "partial updates preserve the other fields");
            for (String invalid : List.of("{\"script\":\"run\"}", "{\"dock\":\"center\"}", "{\"text\":101.5}", "{\"width\":415}")) {
                try {
                    InterfaceStyle.propose(new JSONObject(invalid), customized, PaperColors.LIGHT, false);
                    throw new AssertionError("reject invalid or unavailable appearance field");
                } catch (IllegalArgumentException expected) {
                    // Invalid proposals do not touch the saved appearance.
                }
            }
            require(IntakeExamples.composer(false).stream().noneMatch(example -> example.text().equals(IntakeExamples.COLOR_EXAMPLE))
                            && IntakeExamples.composer(true).stream().anyMatch(example -> example.text().equals(IntakeExamples.COLOR_EXAMPLE)),
                    "appearance starter is shown only when the Agent is enabled");
            var snapshot = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
            var android = InstructionPlan.model("stub", "把时间轴放到列表下面，主色改成 #AD4800", snapshot, null,
                    InterfaceStyle.DEFAULT, PaperColors.DARK, request ->
                            "{\"routes\":[\"APPEARANCE\",\"APPEARANCE\"],\"appearance\":{\"timeline\":\"below\",\"colors\":{\"primary\":\"#AD4800\"}}}");
            require(android.action() instanceof InterfaceStyle.Change change && change.after().timeline().equals("below"),
                    "Android planner turns a layout request into a typed proposal");
            InterfaceStyle.DEFAULT.save(directory);
            require(InterfaceStyle.read(directory).equals(InterfaceStyle.DEFAULT), "reset takes priority over legacy colors");
        } finally {
            Files.deleteIfExists(directory.resolve("interface-style.json"));
            Files.deleteIfExists(directory.resolve("appearance-colors.txt"));
            Files.deleteIfExists(directory);
        }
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
