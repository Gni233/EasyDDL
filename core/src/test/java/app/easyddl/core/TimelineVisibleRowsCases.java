package app.easyddl.core;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public final class TimelineVisibleRowsCases {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    public static void main(String[] args) {
        distantBranch(84, 852);
        distantBranch(68, 390);
        clippedBranches();
        widenedBranches();
        processedHistory();
        extremeViewport();
        System.out.println("PASS timeline local row geometry");
    }

    private static void distantBranch(int cellWidth, int viewport) {
        var nearby = List.of(new Timeline.Day(TODAY, 1), new Timeline.Day(TODAY.plusDays(1), 3));
        var baseline = Timeline.layout(nearby, TODAY, TODAY, cellWidth);
        var distant = Timeline.layout(List.of(nearby.get(0), nearby.get(1), new Timeline.Day(TODAY.plusDays(21), 12)),
                TODAY, TODAY, cellWidth);
        var recent = new Timeline.Rows(1, 3);
        require(baseline.visibleRows(baseline.scrollStart(viewport, true), viewport).equals(recent)
                && distant.visibleRows(distant.scrollStart(viewport, true), viewport).equals(recent),
                "a twelve-item branch three weeks away cannot reserve height beside today and tomorrow");
        var far = distant.slots().get(2);
        require(far.above() && far.left() - distant.slots().get(1).left() == 20 * cellWidth,
                "the distant branch retains its original side and proportional location");
        require(distant.visibleRows(far.left(), viewport).equals(new Timeline.Rows(12, 0))
                && distant.visibleRows(0, distant.width()).equals(new Timeline.Rows(12, 3)),
                "panning to the branch or widening to the full layout reserves all rows that have entered view");
    }

    private static void clippedBranches() {
        int cell = 84;
        var layout = Timeline.layout(List.of(new Timeline.Day(TODAY, 4), new Timeline.Day(TODAY.plusDays(2), 7)), TODAY, TODAY, cell);
        require(layout.visibleRows(cell, cell / 2).equals(new Timeline.Rows(4, 0)), "a card can be visible to the right of a hidden date");
        require(layout.visibleRows(2 * cell - 1, 1).equals(new Timeline.Rows(4, 0))
                && layout.visibleRows(2 * cell, 1).equals(new Timeline.Rows(0, 7)), "touching interval edges do not reserve rows");
        require(layout.visibleRows(2 * cell - 1, 2).equals(new Timeline.Rows(4, 7)), "partly visible branches reserve both sides");
        require(layout.visibleRows(4 * cell, cell).equals(new Timeline.Rows(0, 0)), "the empty tail has no branches");
    }

    private static void widenedBranches() {
        int cell = 84;
        var tomorrow = TODAY.plusDays(1);
        var later = TODAY.plusDays(8);
        var layout = Timeline.layout(List.of(new Timeline.Day(TODAY, 4), new Timeline.Day(tomorrow, 0),
                new Timeline.Day(TODAY.plusDays(2), 1), new Timeline.Day(later, 1)), TODAY, TODAY, cell);
        int expanded = 11 * cell / 4;
        require(layout.branchWidthLimits(12).get(TODAY) == expanded && !layout.branchWidthLimits(12).containsKey(tomorrow),
                "a wide label may borrow real empty space without altering future dots");
        int firstRight = 20 + expanded;
        require(layout.visibleRows(firstRight - 1, 1, Map.of(TODAY, firstRight)).equals(new Timeline.Rows(4, 1))
                && layout.visibleRows(firstRight, 1, Map.of(TODAY, firstRight)).equals(new Timeline.Rows(0, 1)),
                "keep the full visible height only until the widened card has actually left view");
        require(layout.visibleRows(2 * cell - 1, 1, Map.of(TODAY, 20)).equals(layout.visibleRows(2 * cell - 1, 1)),
                "short cards retain their previous clip allowance");
        int lastRight = layout.slots().getLast().left() + 20 + expanded;
        require(layout.tail(200, Map.of(later, lastRight)) == lastRight - layout.width(),
                "the last card adds only as much horizontal travel as it needs");

        var dense = Timeline.layout(List.of(new Timeline.Day(TODAY, 1), new Timeline.Day(tomorrow, 1),
                new Timeline.Day(TODAY.plusDays(2), 1)), TODAY, TODAY, cell);
        require(dense.branchWidthLimits(12).get(TODAY) == 2 * cell - 12,
                "a nearby same-side stem limits the title without moving any date");
    }

    private static void processedHistory() {
        int cell = 68;
        var history = Timeline.days(List.of(), List.of(TODAY.minusYears(1), TODAY.minusDays(10), TODAY.minusDays(1)), TODAY);
        var layout = Timeline.layout(history, TODAY, TODAY, cell);
        require(layout.slots().get(3).left() == 3 * cell && layout.recentStart() == 2 * cell,
                "old processed dates stay compressed");
        require(layout.visibleRows(0, layout.width()).equals(new Timeline.Rows(0, 0)), "processed traces add no active rows");
    }

    private static void extremeViewport() {
        var layout = Timeline.layout(List.of(new Timeline.Day(TODAY, 2)), TODAY, TODAY, 1_200_000_000);
        var empty = new Timeline.Rows(0, 0);
        require(layout.visibleRows(0, 0).equals(empty) && layout.visibleRows(0, -1).equals(empty), "an unmeasured or empty viewport has no rows");
        require(layout.visibleRows(Integer.MIN_VALUE, Integer.MAX_VALUE).equals(empty), "a viewport entirely before the layout has no rows");
        require(layout.visibleRows(Integer.MAX_VALUE, Integer.MAX_VALUE).equals(new Timeline.Rows(2, 0)),
                "wide viewport and branch edges do not overflow");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
