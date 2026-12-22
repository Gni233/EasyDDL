package app.easyddl.android;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Presentation rules for the home agenda. View construction and store access stay with the caller. */
final class AgendaListPolicy {
    private AgendaListPolicy() {}

    enum Content { ROWS, COMPLETED_ONLY, FIRST_COURSE, RECOVERED_MISSING, NO_MATCHES, NO_PENDING }

    static <T> List<T> matching(Iterable<T> items, String needle,
                                Function<T, String> displayTitle, Function<T, String> originalTitle,
                                Predicate<T> matchesSource) {
        List<T> result = new ArrayList<>();
        for (T item : items) {
            if ((needle.isEmpty() || displayTitle.apply(item).contains(needle)
                    || originalTitle.apply(item).contains(needle)) && matchesSource.test(item)) {
                result.add(item);
            }
        }
        return result;
    }

    static LocalDate availableDay(LocalDate day, Set<LocalDate> days, boolean additionallyFiltered) {
        // Other filters narrow the day branches temporarily. An absent day there is
        // not evidence that the user wanted to change the selected date.
        return day != null && (additionallyFiltered || days.contains(day)) ? day : null;
    }

    record Rows<T>(List<T> items, int firstWaiting, int shown) {
        boolean hasMore() {
            return shown < items.size();
        }
    }

    static <T> Rows<T> rows(List<T> candidates, LocalDate day, Predicate<T> done,
                            Function<T, LocalDate> date, Comparator<T> order,
                            Predicate<T> waitsForDate, int limit) {
        List<T> pending = new ArrayList<>();
        for (T item : candidates) {
            if (!done.test(item) && (day == null || date.apply(item).equals(day))) {
                pending.add(item);
            }
        }
        pending.sort(order);
        List<T> visible = new ArrayList<>();
        List<T> waiting = new ArrayList<>();
        for (T item : pending) (waitsForDate.test(item) ? waiting : visible).add(item);
        int firstWaiting = waiting.isEmpty() ? -1 : visible.size();
        visible.addAll(waiting);
        return new Rows<>(visible, firstWaiting, Math.min(limit, visible.size()));
    }

    static Content content(boolean hasRows, boolean recovered, boolean hasCompleted,
                           boolean sourceFiltered, boolean searched) {
        if (hasRows) return Content.ROWS;
        if (recovered) return hasCompleted ? Content.COMPLETED_ONLY : Content.RECOVERED_MISSING;
        if (sourceFiltered || searched) return Content.NO_MATCHES;
        return hasCompleted ? Content.NO_PENDING : Content.FIRST_COURSE;
    }
}
