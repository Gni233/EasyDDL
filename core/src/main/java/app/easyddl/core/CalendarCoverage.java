package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

public record CalendarCoverage(String sourceKey, long checkedAt, LocalDate through, ZoneId zone,
                               Set<String> present, Set<String> incompleteSeries, boolean canCheckAbsences) {
    private static final long MIN_CONFIRMATION_GAP = 10 * 60_000L;

    public CalendarCoverage {
        present = Set.copyOf(present);
        incompleteSeries = Set.copyOf(incompleteSeries);
    }

    public String summary(int updates) {
        String detail = "本次读取 " + updates + " 条日程";
        if (!incompleteSeries.isEmpty()) detail += " · " + incompleteSeries.size() + " 组日程待核对";
        if (!canCheckAbsences) detail += " · 本次仅核对明确更新";
        return detail;
    }

    public GeneralItems.Item reconcile(GeneralItems.Item previous) {
        var state = previous.state();
        var entry = state.calendar();
        if (entry == null || !sourceKey.equals(entry.sourceKey()) || state.status().sourceClosed()) return previous;
        if (present.contains(state.reference())) {
            return entry.missingSince() == 0 || checkedAt < entry.missingSince() ? previous : withObservation(previous, 0, false);
        }
        if (!canCheckAbsences || incompleteSeries.contains(entry.seriesKey()) || entry.seriesKey().isEmpty()
                || previous.done() || previous.due() == null) return previous;
        var today = Instant.ofEpochMilli(checkedAt).atZone(zone).toLocalDate();
        var day = entry.day() == null ? Instant.ofEpochMilli(previous.due()).atZone(zone).toLocalDate() : entry.day();
        boolean started = entry.day() == null ? previous.due() <= checkedAt : !day.isAfter(today);
        if (day.isAfter(through) || started) return previous;
        if (entry.missingSince() == 0) return withObservation(previous, checkedAt, false);
        return checkedAt - entry.missingSince() >= MIN_CONFIRMATION_GAP ? withObservation(previous, entry.missingSince(), true) : previous;
    }

    private GeneralItems.Item withObservation(GeneralItems.Item previous, long missingSince, boolean removed) {
        var old = previous.state();
        var slot = old.calendar();
        var state = new GeneralItems.State(old.reference(), old.publisher(), old.decidedAt(),
                removed ? GeneralItems.Status.SOURCE_MISSING : old.status(), old.articleDecision(),
                new GeneralItems.CalendarSlot(slot.day(), slot.sequence(), slot.sourceKey(), slot.seriesKey(), missingSince));
        Long completed = removed ? Long.valueOf(checkedAt) : previous.completedAt();
        return new GeneralItems.Item(previous.due(), previous.link(), removed || previous.done(), previous.attention(), completed, state);
    }
}
