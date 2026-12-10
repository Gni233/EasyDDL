package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public record AgendaActivity(Type type, ItemRules.Source source, long at, Moment before, Moment after) {
    public AgendaActivity(Type type, ItemRules.Source source, long at) { this(type, source, at, null, null); }

    public enum Type {
        RECEIVED("新收录"), RESCHEDULED("改期"), CANCELLED("取消"), REOPENED("恢复"), SOURCE_MISSING("日历未显示"),
        SUBMITTED("已提交"), APPROVAL_CONFIRMED("审批通过"), MANUAL_REOPENED_APPROVAL("已恢复待办"),
        NOTICE_SPLIT("已分开收录作业"), NOTICE_STATUS_CHOSEN("已调整通知处理状态");

        public final String label;
        Type(String label) { this.label = label; }

        public boolean appearsInUpdates() {
            return this != SUBMITTED && this != APPROVAL_CONFIRMED && this != MANUAL_REOPENED_APPROVAL
                    && this != NOTICE_SPLIT && this != NOTICE_STATUS_CHOSEN;
        }

        public boolean protectsApproval() { return this == APPROVAL_CONFIRMED || this == MANUAL_REOPENED_APPROVAL; }
    }

    public record Key(Type type, ItemRules.Source source, long at) {
        public String encode() { return type.name() + ":" + source.name() + ":" + at; }

        public static Key stored(String value) {
            var fields = value.split(":", -1);
            if (fields.length != 3) return null;
            try {
                long at = Long.parseLong(fields[2]);
                return at <= 0 ? null : new Key(Type.valueOf(fields[0]), ItemRules.Source.valueOf(fields[1]), at);
            } catch (IllegalArgumentException invalid) { return null; }
        }
    }

    public record Moment(Long time, LocalDate day, boolean allDay) {
        public static Moment known(Long time, HomeworkDates.Date date) {
            if (time != null) return new Moment(time, null, false);
            if (date == null || date.approximate()) return null;
            return date.time() == null ? new Moment(null, date.day(), false) : new Moment(date.time(), null, false);
        }

        private static Moment schedule(GeneralItems.Item item) {
            if (item.state().status().awaitingDeadline()) return new Moment(null, null, false);
            var day = item.state().allDay();
            return day == null ? known(item.due(), item.state().dateOnlyDeadline()) : new Moment(null, day, true);
        }

        public String display(ZoneId zone) {
            if (pending()) return GeneralItems.Status.DEADLINE_PENDING.label;
            if (time != null) return DeadlineEdit.display(HomeworkDates.fromTime(time, false, zone), zone);
            return day + (allDay ? " 全天" : "（" + Timeline.TIME_PENDING + "）");
        }

        private boolean pending() { return time == null && day == null; }

        public String encode() { return pending() ? "P" : time != null ? "T" + time : (allDay ? "A" : "D") + day; }

        public static Moment stored(String value) {
            if ("P".equals(value)) return new Moment(null, null, false);
            if (value == null || value.length() < 2) return null;
            String content = value.substring(1);
            try {
                return switch (value.charAt(0)) {
                    case 'T' -> new Moment(Long.parseLong(content), null, false);
                    case 'A', 'D' -> new Moment(null, LocalDate.parse(content), value.charAt(0) == 'A');
                    default -> null;
                };
            } catch (IllegalArgumentException | java.time.DateTimeException invalid) { return null; }
        }
    }

    public Key key() { return new Key(type, source, at); }

    public AgendaActivity withPreviousDate(HomeworkDates.Date date) {
        var time = Moment.known(null, date);
        return before != null || time == null ? this : new AgendaActivity(type, source, at, time, after);
    }

    public static AgendaActivity answer(Key key, Collection<AgendaActivity> changes) {
        if (key == null) {
            AgendaActivity latest = null;
            for (var event : changes) if (latest == null || event.at >= latest.at) latest = event;
            return latest;
        }
        if (key.type == Type.RECEIVED) return new AgendaActivity(key.type, key.source, key.at);
        return changes.stream().filter(event -> key.equals(event.key())).findFirst().orElse(null);
    }

    public String change(ZoneId zone) {
        if (before != null && after != null && !before.equals(after)) return before.display(zone) + " → " + after.display(zone);
        if (after != null && after.pending()) return after.display(zone);
        return type == Type.RESCHEDULED && after != null ? "改至 " + after.display(zone) : "";
    }

    public String description(ZoneId zone) {
        String values = change(zone);
        return Instant.ofEpochMilli(at).atZone(zone).toLocalDate() + " · " + type.label + " · " + source.label
                + (values.isEmpty() ? "" : "\n" + values);
    }

    public static AgendaActivity transition(GeneralItems.Item before, GeneralItems.Item after, long at) {
        return transition(before, after, at, ItemRules.Source.WEB);
    }

    public static AgendaActivity transition(GeneralItems.Item before, GeneralItems.Item after, long at, ItemRules.Source source) {
        if (before == null || at <= 0) return null;
        var previous = before.state().status();
        var current = after.state().status();
        boolean existingCalendar = before.state().calendar() != null && after.state().calendar() != null;
        boolean moved = !Objects.equals(before.due(), after.due()) || !Objects.equals(before.state().allDay(), after.state().allDay())
                || !Objects.equals(before.state().deadlineDay(), after.state().deadlineDay());
        Type type = switch (current) {
            case CANCELLED -> previous != current ? Type.CANCELLED : null;
            case SOURCE_MISSING -> previous != current ? Type.SOURCE_MISSING : null;
            case REOPENED -> previous != current ? Type.REOPENED : moved ? Type.RESCHEDULED : null;
            case RESCHEDULED -> moved ? Type.RESCHEDULED : null;
            case DEADLINE_PENDING -> previous != current ? Type.RESCHEDULED : null;
            default -> existingCalendar && moved ? Type.RESCHEDULED : null;
        };
        if (type == null) return null;
        return (moved || current.awaitingDeadline()) && (type == Type.RESCHEDULED || type == Type.REOPENED)
                ? new AgendaActivity(type, source, at, Moment.schedule(before), Moment.schedule(after))
                : new AgendaActivity(type, source, at);
    }

    public static String encode(Collection<AgendaActivity> entries) {
        return entries.stream().map(entry -> entry.type.name() + "\t" + entry.source.name() + "\t" + entry.at
                        + (entry.before == null && entry.after == null ? "" : "\t" + encoded(entry.before) + "\t" + encoded(entry.after)))
                .collect(Collectors.joining("\n"));
    }

    private static String encoded(Moment moment) { return moment == null ? "" : moment.encode(); }

    public static List<AgendaActivity> stored(String value) {
        var entries = new ArrayList<AgendaActivity>();
        for (var line : value.split("\n")) {
            var columns = line.split("\t", -1);
            if (columns.length != 3 && columns.length != 5) continue;
            try {
                var type = Type.valueOf(columns[0]);
                var source = ItemRules.Source.valueOf(columns[1]);
                long time = Long.parseLong(columns[2]);
                if (type != Type.RECEIVED && time > 0) entries.add(columns.length == 3 ? new AgendaActivity(type, source, time)
                        : new AgendaActivity(type, source, time, Moment.stored(columns[3]), Moment.stored(columns[4])));
            } catch (IllegalArgumentException invalid) {
                // Keep reading valid events if an optional history entry is damaged.
            }
        }
        return List.copyOf(entries);
    }
}
