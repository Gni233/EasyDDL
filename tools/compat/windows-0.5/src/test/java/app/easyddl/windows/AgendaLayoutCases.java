package app.easyddl.windows;

import java.awt.Rectangle;
import java.time.LocalDate;
import java.util.List;

/** Reading width, centred workspace, dock clearance and stable timeline emphasis. */
public final class AgendaLayoutCases {
    public static void main(String[] args) {
        readingWidth();
        centredWorkspace();
        dockClearance();
        deepLinkLastRow();
        stableTimelineReferences();
        ringPriority();
        feedbackBar();
        compactSemester();
        System.out.println("PASS agenda reading width, centred workspace, dock clearance, transient undo bar and stable timeline emphasis");
    }

    private static void compactSemester() {
        check(AgendaLayout.timelineRow(575, 6) == 24, "six task rows fit a short window");
        check(AgendaLayout.timelineRow(575, 2) == 36, "do not condense a quiet week");
        check(AgendaLayout.timelineRow(750, 6) == 36, "room for full captions");
        check(AgendaLayout.timelineHeight(575, 209) == 209, "six compact rows need no vertical clipping");
        check(AgendaLayout.timelineHeight(575, 620) <= 215, "reading space survives a heavy deadline day");
        check(AgendaLayout.firstDivider(778) == 269 && AgendaLayout.firstDivider(1100) == 308, "short list clears the dock");
        check(AgendaLayout.trailingActions(398, 158, 46), "right-align away from a centred dock");
        check(!AgendaLayout.trailingActions(398, 158, 380), "left-align away from a right dock");
        check(!AgendaLayout.trailingActions(720, 158, 360), "keep natural reading edge when clear");
    }

    private static void readingWidth() {
        check(AgendaLayout.DEFAULT_DIVIDER == 308, "the default divider moved to about 308");
        check(AgendaLayout.readingWidth(1200, 0) == 720, "a wide pane uses the automatic 720px reading column");
        check(AgendaLayout.readingWidth(900, 0) == 720, "automatic width stays near 720 on a wide pane");
        check(AgendaLayout.readingWidth(760, 0) == 720, "automatic width does not exceed its comfort range");
        check(AgendaLayout.readingWidth(700, 0) == 700, "an in-between pane keeps the available width");
        check(AgendaLayout.readingWidth(640, 0) == 640, "the 840x575 window falls back to the available width");
        check(AgendaLayout.readingWidth(0, 0) == 0, "an unmeasured pane reports no reading width");
        check(AgendaLayout.readingWidth(1200, 900) == 900, "an explicit reading width is still honoured");
        check(AgendaLayout.readingWidth(800, 1200) == 800, "an explicit width never exceeds the pane");
        check(AgendaLayout.READING_TARGET >= AgendaLayout.READING_MIN
                        && AgendaLayout.READING_TARGET <= AgendaLayout.READING_MAX,
                "the automatic target sits inside 680-760");
    }

    private static void centredWorkspace() {
        check(AgendaLayout.MAX_WORKSPACE == 1440, "a large window caps the agenda workspace at about 1440");
        check(AgendaLayout.centeredInset(1200) == 0, "a normal window is not inset");
        check(AgendaLayout.centeredInset(1600) == 80, "a wider window centres the capped workspace");
        check(AgendaLayout.workspaceWidth(2000) == 1440, "the workspace never stretches past its cap");
        check(AgendaLayout.workspaceWidth(800) == 800, "a narrow window keeps its full workspace");
    }

    private static void dockClearance() {
        int surfaceBottom = AgendaLayout.NAV_DOCK_OFFSET + AgendaLayout.NAV_SURFACE_MARGIN
                + AgendaLayout.NAV_SURFACE_HEIGHT;
        check(AgendaLayout.NAV_SURFACE_HEIGHT == 46, "the floating surface settles near 46px");
        check(AgendaLayout.NAV_SURFACE_RADIUS == 10, "the floating surface uses a 10px radius");
        check(AgendaLayout.NAV_DOCK_CLEARANCE >= surfaceBottom,
                "scrolling content clears the whole floating surface");
        check(AgendaLayout.NAV_DETAIL_BOTTOM >= surfaceBottom,
                "detail content that passes behind the dock also clears it");
        check(AgendaLayout.NAV_DETAIL_BOTTOM <= AgendaLayout.NAV_DOCK_CLEARANCE,
                "detail inset stays within the shared scroll clearance");
        check(WorkbenchPages.SCROLL_CLEARANCE == AgendaLayout.NAV_DOCK_CLEARANCE,
                "the agenda list and axis reuse the dock clearance");
    }

    private static void deepLinkLastRow() {
        // 840x575: the centred dock crosses the right edge of the list viewport.
        var viewport = new Rectangle(0, 0, 294, 470);
        var dock = new Rectangle(40, 418, 224, 52);
        int covered = AgendaLayout.dockOcclusion(viewport, dock);
        check(covered == 52, "the actual dock surface contributes its covered height");
        var safe = new Rectangle(viewport);
        safe.height = Math.max(1, safe.height - covered - AgendaLayout.NAV_DOCK_GAP);
        var lastRow = new Rectangle(0, 420, 294, 50);
        check(AgendaLayout.scrollDeltaToClear(lastRow, safe) == 60,
                "a last row revealed at the viewport edge scrolls clear of the dock");
        check(AgendaLayout.scrollDeltaToClear(new Rectangle(0, 12, 294, 50), safe) == 0,
                "a row already above the dock keeps the user's scroll position");
        check(AgendaLayout.scrollDeltaToClear(new Rectangle(0, -20, 294, 50), safe) == -20,
                "a row hidden above the safe rectangle scrolls back down");
        check(AgendaLayout.dockOcclusion(viewport, new Rectangle(320, 418, 224, 52)) == 0,
                "a dock that does not cross the list covers nothing");
        check(AgendaLayout.dockOcclusion(viewport, new Rectangle(40, 470, 224, 52)) == 0,
                "a dock entirely below the viewport covers nothing");
    }

    private static void stableTimelineReferences() {
        var spans = List.of(
                new TimelineFocus.Span(7, LocalDate.of(2026, 12, 3)),
                new TimelineFocus.Span(9, LocalDate.of(2026, 12, 8)),
                new TimelineFocus.Span(4, LocalDate.of(2026, 12, 5)));
        check(LocalDate.of(2026, 12, 8).equals(TimelineFocus.dayFor(spans, 9)),
                "a reference resolves its own day even when the list order changes");
        check(LocalDate.of(2026, 12, 3).equals(TimelineFocus.dayFor(spans, 7)),
                "another reference keeps its stable day");
        check(TimelineFocus.dayFor(spans, 99) == null,
                "an absent reference yields no day instead of guessing a list position");
        check(TimelineFocus.dayFor(spans, 0) == null && TimelineFocus.dayFor(null, 9) == null,
                "an invalid reference or missing spans never fabricates a day");
    }

    private static void ringPriority() {
        check(TimelineFocus.ringPriority(true, true) == 2,
                "the current selection outranks the nearest deadline when both overlap");
        check(TimelineFocus.ringPriority(false, true) == 1,
                "the nearest deadline is marked when nothing is selected");
        check(TimelineFocus.ringPriority(false, false) == 0,
                "an ordinary day has no emphasis ring");
    }

    private static void feedbackBar() {
        var shortBar = AgendaLayout.feedbackBounds(720, 600, 260);
        check(shortBar.width >= 220 && shortBar.width <= AgendaLayout.FEEDBACK_MAX_WIDTH,
                "a short message keeps a compact bar");
        check(shortBar.x >= 0 && shortBar.x + shortBar.width <= 720, "the bar stays inside the detail column");
        check(shortBar.y + shortBar.height <= 600 - AgendaLayout.NAV_DOCK_CLEARANCE,
                "the bar sits above the floating dock");
        check(shortBar.height == AgendaLayout.FEEDBACK_HEIGHT, "the bar keeps one compact height");
        var longBar = AgendaLayout.feedbackBounds(720, 600, 900);
        check(longBar.width == AgendaLayout.FEEDBACK_MAX_WIDTH, "a long message is capped, not full-width");
        check(longBar.width > shortBar.width, "a longer message may use a little more width");
        var narrow = AgendaLayout.feedbackBounds(240, 500, 900);
        check(narrow.width == 240 - 2 * AgendaLayout.FEEDBACK_INSET,
                "a narrow detail column never overflows the bar");
        var shallow = AgendaLayout.feedbackBounds(720, 120, 300);
        check(shallow.y >= 8, "a shallow detail pane keeps the bar below its top edge");
        check(AgendaLayout.feedbackInset(8, false) == 8, "the reading inset is unchanged when the bar is hidden");
        check(AgendaLayout.feedbackInset(8, true)
                        == AgendaLayout.NAV_DOCK_CLEARANCE + AgendaLayout.FEEDBACK_HEIGHT + AgendaLayout.NAV_DOCK_GAP + 4,
                "a visible bar reserves space for itself and the dock");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
