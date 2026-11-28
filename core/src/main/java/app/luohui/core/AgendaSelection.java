package app.luohui.core;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

public record AgendaSelection(List<AgendaSelection.Ref> refs) {
    static final String REFERENCE = "(?:刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中的?|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条])";
    static final String ITEMS = "(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办|事项|作业|报名|资料|日程|结果|通知|提醒|任务|项目)*";
    private static final Pattern POINTER = Pattern.compile(REFERENCE);
    private static final Pattern KIND = Pattern.compile(REFERENCE + "(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办)*\\s*(作业|报名|资料|日程)");
    private static final Pattern INTAKE = Pattern.compile("^(?:请|帮我|我想)?\\s*(?:汇入|收录|只收|收(?:集|取)?|跟进|停止汇入|再收)");
    private static final Pattern EVIDENCE_KEY = Pattern.compile("[0-9a-f]{64}");
    public static final String MISSING = "请先查出要操作的事项，再点「继续问」。";
    public static final String STALE = "预览中的事项已变化，请重新查询后再操作。";

    public record Ref(long id, String evidenceKey) {}

    public AgendaSelection { refs = List.copyOf(refs); }

    static boolean refers(String text) {
        return POINTER.matcher(text).find() && !AgendaQuery.reads(text) && !INTAKE.matcher(text).find();
    }

    static Intake.Kind namedKind(String text) {
        var match = KIND.matcher(text);
        if (!match.find()) return null;
        return switch (match.group(1)) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名" -> Intake.Kind.EVENT;
            case "日程" -> Intake.Kind.SCHEDULE;
            default -> Intake.Kind.REFERENCE;
        };
    }

    public JSONArray json() throws Exception {
        var output = new JSONArray();
        for (var ref : refs) output.put(new JSONArray().put(ref.id).put(ref.evidenceKey));
        return output;
    }

    public static AgendaSelection stored(String value) {
        if (value.isBlank()) return null;
        try {
            var json = new JSONArray(value);
            var refs = new ArrayList<Ref>();
            var ids = new HashSet<Long>();
            for (int i = 0; i < json.length(); i++) {
                var ref = json.getJSONArray(i);
                var id = ref.getLong(0);
                var key = ref.getString(1);
                if (ref.length() != 2 || id <= 0 || !EVIDENCE_KEY.matcher(key).matches() || !ids.add(id)) return null;
                refs.add(new Ref(id, key));
            }
            return new AgendaSelection(refs);
        } catch (Exception invalid) { return null; }
    }
}
