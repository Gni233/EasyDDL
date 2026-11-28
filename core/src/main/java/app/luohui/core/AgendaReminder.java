package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Pattern;

public record AgendaReminder(Integer minutes, Intake.Kind kind) implements AgendaAction {
    private static final String OBJECT = AgendaSelection.REFERENCE + AgendaSelection.ITEMS;
    private static final Pattern LEAD = Pattern.compile("^(?:请|帮我)?\\s*(?:给|把|让|只给)?\\s*" + OBJECT
            + "\\s*(?:截止(?:时间)?前|到期前|提前)\\s*(半|[0-9]{1,5}|[一二两三四五六七八九十]{1,3})\\s*(?:个)?(小时|分钟|天|日)\\s*提醒(?:我)?[。！!？?]*$");
    private static final Pattern MUTE = Pattern.compile("^(?:请|帮我)?\\s*(?:(?:关闭|取消)" + OBJECT + "的?(?:截止)?提醒|"
            + OBJECT + "(?:不要|不用|别)(?:再)?提醒(?:我)?)[。！!？?]*$");
    private static final Pattern RESET = Pattern.compile("^(?:请|帮我)?\\s*恢复" + OBJECT + "的?默认提醒[。！!？?]*$");

    public AgendaReminder {
        if (minutes != null && (minutes < 0 || minutes > ReminderSchedule.MAX_MINUTES)) {
            throw new IllegalArgumentException("可设置的截止提醒范围是提前 1 分钟至 7 天。");
        }
    }

    public String description() { return minutes == null ? "恢复按现行规则计算提醒" : ReminderSchedule.describe(minutes); }

    public boolean applies(Target target) {
        return target != null && matchesKind(target.kind) && !java.util.Objects.equals(target.previous, minutes);
    }

    static boolean refers(String text) {
        return text.contains("提醒") && AgendaSelection.refers(text);
    }

    static AgendaReminder local(String text) {
        String phrase = Intake.normalize(text);
        var kind = AgendaSelection.namedKind(phrase);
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
        var kind = AgendaSelection.namedKind(Intake.normalize(text));
        if (value == JSONObject.NULL) return new AgendaReminder(null, kind);
        if (!(value instanceof Number number) || number.doubleValue() != number.intValue()) {
            throw new IllegalArgumentException("模型返回的提醒时间无效。");
        }
        return new AgendaReminder(number.intValue(), kind);
    }

    public record Target(AgendaSelection.Ref ref, long due, Integer previous, String title, Intake.Kind kind) {}
}
