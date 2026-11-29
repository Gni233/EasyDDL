package app.luohui.core;

import java.time.ZoneId;

public record AgendaUpdate(long sequence, long itemId, AgendaActivity.Key change) {
    public static final String HEADING = "事项更新";
    public static final String REVIEWED = "标为已读";

    public static String countLabel(int count) { return "更新 " + count; }

    public String label() { return change == null ? AgendaActivity.Type.RECEIVED.label : change.type().label; }

    public record Row(AgendaUpdate mark, AgendaSelection.Ref ref, String title, AgendaActivity event) {
        public String caption(ZoneId zone) {
            String detail = event == null ? "" : event.change(zone);
            return mark.label() + (detail.isEmpty() ? "" : " · " + detail);
        }
    }

    public AgendaUpdate at(long id) { return id == itemId ? this : new AgendaUpdate(sequence, id, change); }

    public String encoded() { return Long.toString(sequence) + (change == null ? "" : "\t" + change.encode()); }

    public static AgendaUpdate stored(long id, String value) {
        if (value.isEmpty()) return null;
        var fields = value.split("\t", 2);
        try {
            long seq = Long.parseLong(fields[0]);
            var event = fields.length < 2 ? null : AgendaActivity.Key.stored(fields[1]);
            return seq <= 0 || fields.length > 1 && event == null ? null : new AgendaUpdate(seq, id, event);
        } catch (NumberFormatException invalid) { return null; }
    }
}
