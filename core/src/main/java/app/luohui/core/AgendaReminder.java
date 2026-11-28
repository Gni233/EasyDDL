package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

public record AgendaReminder(Integer minutes, Intake.Kind kind) {
    private static final String REFERENCE = "(?:刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中的?|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条])";
    private static final String ITEMS = "(?:的|所有|每一[项条]|每[项条]|事项|作业|报名|资料|结果|通知|任务|项目)*";
    private static final Pattern POINTER = Pattern.compile(REFERENCE);
    private static final Pattern KIND = Pattern.compile(REFERENCE + "(?:的|所有|每一[项条]|每[项条])*\\s*(作业|报名|资料)");
    private static final Pattern INTAKE = Pattern.compile("^(?:请|帮我|我想)?\\s*(?:汇入|收录|只收|收(?:集|取)?|跟进|停止汇入|再收)");
    private static final Pattern LEAD = Pattern.compile("^(?:请|帮我)?\\s*(?:给|把|让|只给)?\\s*" + REFERENCE + ITEMS
            + "\\s*(?:截止(?:时间)?前|到期前|提前)\\s*(半|[0-9]{1,5}|[一二两三四五六七八九十]{1,3})\\s*(?:个)?(小时|分钟|天|日)\\s*提醒(?:我)?[。！!？?]*$");
    private static final Pattern MUTE = Pattern.compile("^(?:请|帮我)?\\s*(?:(?:关闭|取消)" + REFERENCE + ITEMS + "的?(?:截止)?提醒|"
            + REFERENCE + ITEMS + "(?:不要|不用|别)(?:再)?提醒(?:我)?)[。！!？?]*$");
    private static final Pattern RESET = Pattern.compile("^(?:请|帮我)?\\s*恢复" + REFERENCE + ITEMS + "的?默认提醒[。！!？?]*$");
    private static final Pattern EVIDENCE_KEY = Pattern.compile("[0-9a-f]{64}");
    public static final String MISSING_SELECTION = "请先查出要设置提醒的事项，再用「继续问」。";
    public static final String STALE = "预览中的事项已变化，请重新查询后再设置。";

    public AgendaReminder {
        if (minutes != null && (minutes < 0 || minutes > ReminderSchedule.MAX_MINUTES)) {
            throw new IllegalArgumentException("可设置的截止提醒范围是提前 1 分钟至 7 天。");
        }
    }

    public String description() { return minutes == null ? "恢复按现行规则计算提醒" : ReminderSchedule.describe(minutes); }

    public boolean applies(Target target) {
        return target != null && (kind == null || kind == target.kind) && !java.util.Objects.equals(target.previous, minutes);
    }

    static boolean refers(String text) {
        return text.contains("提醒") && POINTER.matcher(text).find() && !AgendaQuery.reads(text) && !INTAKE.matcher(text).find();
    }

    static AgendaReminder local(String text) {
        String phrase = Intake.normalize(text);
        var kind = namedKind(phrase);
        if (RESET.matcher(phrase).matches()) return new AgendaReminder(null, kind);
        if (MUTE.matcher(phrase).matches()) return new AgendaReminder(0, kind);
        var lead = LEAD.matcher(phrase);
        if (!lead.matches()) return null;
        String amount = lead.group(1);
        String unit = lead.group(2);
        if (amount.equals("半")) return unit.equals("小时") ? new AgendaReminder(30, kind) : null;
        int value = Intake.number(amount) * switch (unit) {
            case "小时" -> 60;
            case "天", "日" -> 1440;
            default -> 1;
        };
        if (value < 1) throw new IllegalArgumentException("关闭提醒可以说「取消这些事项的提醒」。");
        return new AgendaReminder(value, kind);
    }

    private static Intake.Kind namedKind(String text) {
        var match = KIND.matcher(text);
        if (!match.find()) return null;
        return switch (match.group(1)) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名" -> Intake.Kind.EVENT;
            default -> Intake.Kind.REFERENCE;
        };
    }

    static AgendaReminder model(String model, String text, InstructionPlan.Complete complete) throws Exception {
        var local = local(text);
        if (local != null) return local;
        String guide = """
                Interpret a single per-item deadline reminder change for all items in the user's recent query result.
                You never choose the items. Return exactly {"minutes": integer} for a lead time from 1 to 10080,
                {"minutes":0} to turn off, or {"minutes":null} to restore the app's existing reminder rules.
                If asked to change only part of the result, any recurring rule, an absolute alarm time, or any other action,
                return {"unsupported":true}. Use only the current request. Example: 给刚才查到的事项提前一小时二十分钟提醒 => {"minutes":80}.
                """;
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", guide))
                .put(new JSONObject().put("role", "user").put("content", text));
        var request = ModelRules.jsonRequest(model, messages, 250).put("stream", false).put("temperature", 0);
        var result = ModelRules.object(complete.run(request));
        if (result.length() != 1 || !result.has("minutes")) throw new IllegalArgumentException("请先查出要修改的事项，再说提前多久提醒、关闭提醒或恢复默认提醒。");
        var value = result.get("minutes");
        var kind = namedKind(text);
        if (value == JSONObject.NULL) return new AgendaReminder(null, kind);
        if (!(value instanceof Number number) || number.doubleValue() != number.intValue()) {
            throw new IllegalArgumentException("模型返回的提醒时间无效。");
        }
        return new AgendaReminder(number.intValue(), kind);
    }

    public record Ref(long id, String evidenceKey) {}
    public record Target(Ref ref, long due, Integer previous, String title, Intake.Kind kind) {}

    public record Selection(List<Ref> refs) {
        public Selection { refs = List.copyOf(refs); }

        public JSONArray json() throws Exception {
            var output = new JSONArray();
            for (var ref : refs) output.put(new JSONArray().put(ref.id).put(ref.evidenceKey));
            return output;
        }

        public static Selection stored(String value) {
            if (value.isBlank()) return null;
            try {
                var json = new JSONArray(value);
                var refs = new ArrayList<Ref>();
                var ids = new HashSet<Long>();
                for (int i = 0; i < json.length(); i++) {
                    var ref = json.getJSONArray(i);
                    var id = ref.getLong(0);
                    var key = ref.getString(1);
                    if (id <= 0 || !EVIDENCE_KEY.matcher(key).matches() || !ids.add(id)) return null;
                    refs.add(new Ref(id, key));
                }
                return new Selection(refs);
            } catch (Exception invalid) { return null; }
        }
    }
}
