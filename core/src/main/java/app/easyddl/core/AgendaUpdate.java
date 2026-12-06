package app.easyddl.core;

import java.time.ZoneId;
import java.util.List;
import java.util.regex.Pattern;

public record AgendaUpdate(long sequence, long itemId, AgendaActivity.Key change) {
    public static final String HEADING = "事项更新";
    public static final String REVIEWED = "标为已读";
    public static final String RETURN = "返回更新";
    public static final String ENTRY_CHANGED = "处理入口有变化，请在事项详情中核对。";
    public static final String FOCUS = "关注清单";
    public static final String BY_TIME = "按更新时间";
    private static final String POLITE = "^(?:请(?:帮我)?|帮我|我想)?\\s*";
    private static final String NAME = "(?:(?:常用查询)\\s*[:：]?\\s*)?(.+?)";
    private static final String END = "\\s*[。！!？?]*$";
    private static final Pattern FOLLOW = Pattern.compile(POLITE + "(?:优先(?:显示|看)\\s*" + NAME + "\\s*的?更新"
            + "|(?:把|将)\\s*" + NAME + "\\s*(?:设为|设成)关注(?:清单)?)" + END);
    private static final Pattern CLEAR = Pattern.compile(POLITE + "(?:取消(?:更新关注|关注清单)|更新恢复按时间(?:排列)?|更新按时间(?:排列)?)" + END);

    public static String countLabel(int count) { return "更新 " + count; }

    public String label() { return change == null ? AgendaActivity.Type.RECEIVED.label : change.type().label; }

    public static String focusLabel(SavedAgendaQuery query) { return FOCUS + " · " + query.name(); }

    public static String focusResult(SavedAgendaQuery query) { return query == null ? "更新已恢复按时间排列。" : "已优先显示「" + query.name() + "」的更新。"; }

    public record Focus(SavedAgendaQuery query) {}

    public static Focus focusRequest(String raw, InstructionMemory memory) {
        String input = raw.strip();
        if (CLEAR.matcher(input).matches()) return new Focus(null);
        var match = FOLLOW.matcher(input);
        if (!match.matches()) return null;
        String name = InstructionMemory.unquote(match.group(1) == null ? match.group(2) : match.group(1));
        var query = memory.savedQuery(name);
        if (query == null) throw new IllegalArgumentException(SavedAgendaQuery.NOT_FOUND);
        return new Focus(query);
    }

    public record Row(AgendaUpdate mark, AgendaSelection.Ref ref, String title, AgendaActivity event, boolean focused, ItemActions.Entry entry) {
        public String caption(ZoneId zone) {
            String detail = event == null ? "" : event.change(zone);
            return (focused ? "关注 · " : "") + mark.label() + (detail.isEmpty() ? "" : " · " + detail);
        }
    }

    public record Position(long itemId, int index, int offset) {
        public int in(List<Row> rows) {
            if (rows.isEmpty()) return -1;
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).mark.itemId == itemId) return i;
            return Math.max(0, Math.min(index, rows.size() - 1));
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
