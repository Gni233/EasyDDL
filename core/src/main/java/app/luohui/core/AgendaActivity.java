package app.luohui.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public record AgendaActivity(Type type, ItemRules.Source source, long at) {
    public enum Type {
        RECEIVED("新收录"), RESCHEDULED("改期"), CANCELLED("取消"), REOPENED("恢复"), SOURCE_MISSING("日历未显示");

        public final String label;
        Type(String label) { this.label = label; }
    }

    public static AgendaActivity transition(GeneralItems.Item before, GeneralItems.Item after, long at) {
        if (before == null || at <= 0) return null;
        var previous = before.state().status();
        var current = after.state().status();
        boolean existingCalendar = before.state().calendar() != null && after.state().calendar() != null;
        boolean moved = !Objects.equals(before.due(), after.due()) || !Objects.equals(before.state().allDay(), after.state().allDay());
        Type type = switch (current) {
            case CANCELLED -> previous != current ? Type.CANCELLED : null;
            case SOURCE_MISSING -> previous != current ? Type.SOURCE_MISSING : null;
            case REOPENED -> previous != current ? Type.REOPENED : moved ? Type.RESCHEDULED : null;
            case RESCHEDULED -> moved ? Type.RESCHEDULED : null;
            default -> existingCalendar && moved ? Type.RESCHEDULED : null;
        };
        return type == null ? null : new AgendaActivity(type, ItemRules.Source.WEB, at);
    }

    public static String encode(Collection<AgendaActivity> entries) {
        return entries.stream().map(entry -> entry.type.name() + "\t" + entry.source.name() + "\t" + entry.at)
                .collect(Collectors.joining("\n"));
    }

    public static List<AgendaActivity> stored(String value) {
        var entries = new ArrayList<AgendaActivity>();
        for (var line : value.split("\n")) {
            var columns = line.split("\t", -1);
            if (columns.length != 3) continue;
            try {
                var type = Type.valueOf(columns[0]);
                var source = ItemRules.Source.valueOf(columns[1]);
                long time = Long.parseLong(columns[2]);
                if (type != Type.RECEIVED && time > 0) entries.add(new AgendaActivity(type, source, time));
            } catch (IllegalArgumentException invalid) {
                // Keep reading valid events if an optional history entry is damaged.
            }
        }
        return List.copyOf(entries);
    }
}
