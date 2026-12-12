package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** The local view shared by the desktop deadline cards. */
public final class WidgetAgenda {
    private static final int ITEM_LIMIT = 3;
    private static final Pattern WHITESPACE = Pattern.compile("[\\p{Z}\\s]+");
    private static final Comparator<Row> ORDER = Comparator
            .comparing((Row row) -> row.deadline.day())
            .thenComparing(row -> row.deadline.exactTime(), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingLong(row -> row.ref.id())
            .thenComparing(row -> row.ref.evidenceKey())
            .thenComparing(Row::title)
            .thenComparing(Row::scope);

    public record Candidate(AgendaSelection.Ref ref, String title, Intake.Kind kind, String scope,
                            HomeworkDates.Date deadline, GeneralItems.Status status, boolean done, boolean submitted,
                            boolean needsReview, boolean sample) {}

    public record Row(AgendaSelection.Ref ref, String title, Intake.Kind kind, String scope,
                      HomeworkDates.Date deadline, String deadlineLabel, boolean urgent) {}

    private WidgetAgenda() {}

    public static List<Row> nextThree(Iterable<Candidate> candidates, long now, ZoneId zone) {
        return upcoming(candidates, now, zone, ITEM_LIMIT);
    }

    /** Scrollable launcher widgets measure their own viewport. Do not cap them at the tray's three slots. */
    public static List<Row> upcoming(Iterable<Candidate> candidates, long now, ZoneId zone) {
        return upcoming(candidates, now, zone, Integer.MAX_VALUE);
    }

    private static List<Row> upcoming(Iterable<Candidate> candidates, long now, ZoneId zone, int limit) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        var eligible = new ArrayList<Row>();
        for (var candidate : candidates) {
            var row = row(candidate, today, now, zone);
            if (row != null) eligible.add(row);
        }
        eligible.sort(ORDER);

        var rows = new ArrayList<Row>(Math.min(eligible.size(), limit));
        var ids = new HashSet<Long>();
        var originals = new HashSet<String>();
        for (var row : eligible) {
            if (ids.contains(row.ref.id()) || originals.contains(row.ref.evidenceKey())) continue;
            ids.add(row.ref.id());
            originals.add(row.ref.evidenceKey());
            rows.add(row);
            if (rows.size() == limit) break;
        }
        return Collections.unmodifiableList(rows);
    }

    public static String countdown(List<Row> rows, long now, ZoneId zone) {
        if (rows.isEmpty()) return "";
        var deadline = rows.get(0).deadline();
        Long at = deadline.exactTime();
        if (at == null) {
            long days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), deadline.day());
            return days < 0 ? "" : days == 0 ? "今天" : days + "天";
        }
        if (at < now) return "";
        long hours = TimeUnit.MILLISECONDS.toHours(at - now);
        if (hours == 0) return "不到1小时";
        if (hours < 24) return hours + "小时";
        return hours / 24 + "天" + hours % 24 + "小时";
    }

    private static Row row(Candidate candidate, LocalDate today, long now, ZoneId zone) {
        if (candidate == null || candidate.done || candidate.submitted || candidate.sample
                || candidate.ref == null || candidate.ref.id() <= 0
                || singleLine(candidate.ref.evidenceKey()).isEmpty()
                || candidate.kind == null || candidate.status == null) return null;
        var deadline = DeadlinePresentation.eligible(candidate.kind, candidate.status, candidate.needsReview, null, candidate.deadline);
        if (deadline == null || deadline.approximate()) return null;

        Long at = deadline.exactTime();
        if (at != null) {
            if (at < now) return null;
            deadline = HomeworkDates.fromTime(at, false, zone);
        } else if (deadline.day() == null || deadline.day().isBefore(today)) {
            return null;
        }
        String title = singleLine(candidate.title);
        if (title.isEmpty()) return null;
        boolean urgent = at == null ? deadline.day().equals(today) : Timeline.upcomingSoon(at, now);
        return new Row(candidate.ref, title, candidate.kind, singleLine(candidate.scope), deadline,
                DeadlinePresentation.card(deadline, now, zone, false).time(), urgent);
    }

    private static String singleLine(String text) {
        return text == null ? "" : WHITESPACE.matcher(text).replaceAll(" ").trim();
    }
}
