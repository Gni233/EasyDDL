package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

public record AgendaSelection(List<AgendaSelection.Ref> refs, AgendaQuery template) {
    static final String REFERENCE = "(?:刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中的?|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条])";
    static final String ITEMS = "(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办|事项|作业|报名|资料|日程|结果|通知|提醒|任务|项目)*";
    private static final Pattern POINTER = Pattern.compile(REFERENCE);
    private static final Pattern KIND = Pattern.compile(REFERENCE + "(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办)*\\s*(作业|报名|资料|日程)");
    private static final Pattern INTAKE = Pattern.compile("^(?:请|帮我|我想)?\\s*(?:汇入|收录|只收|收(?:集|取)?|跟进|停止汇入|再收)");
    private static final Pattern EVIDENCE_KEY = Pattern.compile("[0-9a-f]{64}");
    public static final String MISSING = "请先查出要操作的事项，再点「继续问」。";
    public static final String STALE = "预览中的事项已变化，请重新查询后再操作。";

    public record Ref(long id, String evidenceKey, AgendaActivity.Key activity) {
        public Ref(long id, String evidenceKey) { this(id, evidenceKey, null); }
        public Ref at(long currentId) { return id == currentId ? this : new Ref(currentId, evidenceKey, activity); }
        public Ref withActivity(AgendaActivity.Key event) { return event == null ? this : new Ref(id, evidenceKey, event); }
    }

    public record Opened(Ref ref, long at) {
        private static final long RECENT = java.time.Duration.ofHours(24).toMillis();

        public boolean recent(long now) { return at > 0 && at <= now && now - at < RECENT; }

        public boolean repeated(Ref next, long now) { return ref.equals(next) && now >= at && now - at < 60_000L; }

        public String encode() {
            return ref.id + "\t" + ref.evidenceKey + "\t" + at + (ref.activity == null ? "" : "\t" + ref.activity.encode());
        }

        public static Opened stored(String value) {
            var parts = value.split("\t", -1);
            if ((parts.length != 3 && parts.length != 4) || !EVIDENCE_KEY.matcher(parts[1]).matches()) return null;
            try {
                long id = Long.parseLong(parts[0]);
                long at = Long.parseLong(parts[2]);
                var activity = parts.length == 4 ? AgendaActivity.Key.stored(parts[3]) : null;
                if (parts.length == 4 && activity == null) return null;
                return id > 0 && at > 0 ? new Opened(new Ref(id, parts[1], activity), at) : null;
            } catch (NumberFormatException invalid) { return null; }
        }
    }

    public AgendaSelection { refs = List.copyOf(refs); }
    public AgendaSelection(List<Ref> refs) { this(refs, null); }

    public <T extends AgendaReference.Item> List<T> targets(Function<Ref, T> read) {
        var targets = new ArrayList<T>();
        var used = new HashSet<Long>();
        for (var ref : refs) {
            var item = read.apply(ref);
            if (item != null && used.add(item.ref().id())) targets.add(item);
        }
        return targets;
    }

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
        for (var ref : refs) {
            var value = new JSONArray().put(ref.id).put(ref.evidenceKey);
            if (ref.activity != null) value.put(ref.activity.encode());
            output.put(value);
        }
        return output;
    }

    public String encoded() throws Exception {
        return template == null ? json().toString()
                : new JSONObject().put("refs", json()).put("query", template.json()).toString();
    }

    public static AgendaSelection stored(String value) {
        if (value.isBlank()) return null;
        try {
            var document = value.stripLeading().startsWith("{") ? new JSONObject(value) : null;
            var json = document == null ? new JSONArray(value) : document.getJSONArray("refs");
            var refs = new ArrayList<Ref>();
            var ids = new HashSet<Long>();
            for (int i = 0; i < json.length(); i++) {
                var ref = json.getJSONArray(i);
                var id = ref.getLong(0);
                var key = ref.getString(1);
                if ((ref.length() != 2 && ref.length() != 3) || id <= 0 || !EVIDENCE_KEY.matcher(key).matches() || !ids.add(id)) return null;
                var activity = ref.length() == 3 ? AgendaActivity.Key.stored(ref.getString(2)) : null;
                if (ref.length() == 3 && activity == null) return null;
                refs.add(new Ref(id, key, activity));
            }
            var query = document == null ? null : document.optJSONObject("query");
            return new AgendaSelection(refs, query == null ? null : AgendaQuery.stored(query.toString()));
        } catch (Exception invalid) { return null; }
    }
}
