package app.easyddl.android;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class AgendaListPolicyCases {
    private record Item(String display, String original, boolean source, boolean done, boolean waiting, LocalDate day) {}

    public static void main(String[] args) {
        var today = LocalDate.of(2026, 12, 22);
        var tomorrow = today.plusDays(1);
        var renamed = new Item("lab", "original", true, false, false, today);
        var wrongSource = new Item("lab", "other", false, false, false, today);
        var otherDay = new Item("lecture", "", true, false, false, tomorrow);
        var waiting = new Item("a waiting", "", true, false, true, today);
        var done = new Item("finished", "", true, true, false, today);
        var all = List.of(waiting, otherDay, done, renamed, wrongSource);
        expect(AgendaListPolicy.matching(all, "lab", Item::display, Item::original, Item::source), List.of(renamed));
        expect(AgendaListPolicy.matching(all, "original", Item::display, Item::original, Item::source), List.of(renamed));
        expect(AgendaListPolicy.matching(all, "", i -> { throw new AssertionError("blank query read title"); },
                i -> { throw new AssertionError("blank query read title"); }, Item::source),
                List.of(waiting, otherDay, done, renamed));
        expect(AgendaListPolicy.availableDay(today, Set.of(today), false), today);
        expect(AgendaListPolicy.availableDay(tomorrow, Set.of(today), false), null);
        expect(AgendaListPolicy.availableDay(null, Set.of(today), false), null);
        var order = Comparator.comparing(Item::display);
        var narrowed = AgendaListPolicy.matching(all, "lecture", Item::display, Item::original, Item::source);
        var retained = AgendaListPolicy.availableDay(today, Set.of(tomorrow), true);
        expect(retained, today);
        expect(AgendaListPolicy.availableDay(today, Set.of(), true), today);
        expect(AgendaListPolicy.availableDay(null, Set.of(tomorrow), true), null);
        expect(AgendaListPolicy.rows(narrowed, retained, Item::done, Item::day, order, Item::waiting, 60).items(),
                List.of());
        expect(AgendaListPolicy.rows(narrowed, null, Item::done, Item::day, order, Item::waiting, 60).items(),
                List.of(otherDay));
        var rows = AgendaListPolicy.rows(List.of(waiting, otherDay, done, renamed), today,
                Item::done, Item::day, order, Item::waiting, 1);
        expect(rows.items(), List.of(renamed, waiting));
        expect(rows.firstWaiting(), 1);
        expect(rows.shown(), 1);
        expect(rows.hasMore(), true);
        var allDays = AgendaListPolicy.rows(List.of(waiting, otherDay, done, renamed), null,
                Item::done, Item::day, order, Item::waiting, 60);
        expect(allDays.items(), List.of(renamed, otherDay, waiting));
        expect(allDays.hasMore(), false);
        var dated = AgendaListPolicy.rows(List.of(otherDay), tomorrow, Item::done, Item::day, order, Item::waiting, 60);
        expect(dated.firstWaiting(), -1);
        for (int mask = 0; mask < 32; mask++) {
            boolean pending = (mask & 1) != 0, recovered = (mask & 2) != 0, completed = (mask & 4) != 0;
            boolean source = (mask & 8) != 0, searched = (mask & 16) != 0;
            String previous;
            if (pending) previous = "ROWS";
            else if (recovered && completed) previous = "COMPLETED_ONLY";
            else if (!recovered && !source && !searched && !completed) previous = "FIRST_COURSE";
            else previous = recovered ? "RECOVERED_MISSING" : source || searched ? "NO_MATCHES" : "NO_PENDING";
            expect(AgendaListPolicy.content(pending, recovered, completed, source, searched).name(), previous);
        }
        System.out.println("AgendaListPolicy: 50 assertions passed");
    }

    private static void expect(Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(actual + " != " + expected);
    }
}
