package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Pattern;

public record AgendaStatus(boolean done, Intake.Kind kind) implements AgendaAction {
    private static final String OBJECT = AgendaSelection.REFERENCE + "\\s*" + AgendaSelection.ITEMS;
    private static final String SUBJECT = "^(?:请\\s*)?(?:帮我\\s*)?(?:只|仅)?(?:把|将)?\\s*" + OBJECT + "\\s*(?:都|全部)?\\s*";
    private static final String ENDING = "(?:吧|一下)?[。！!？?]*$";
    private static final String COMPLETE = "(?:(?:标记|标|设|改)(?:为|成)?(?:已处理|已完成|完成)|(?:移|挪|归)(?:入|到)(?:已处理|已完成))";
    private static final String RESTORE = "(?:(?:恢复|改|设|标记|标)(?:为|成|回|到)?(?:待处理|待办)|(?:移|放|列)(?:回|到|入)待办)";
    private static final Pattern FINISH = Pattern.compile(SUBJECT + COMPLETE + ENDING);
    private static final Pattern REOPEN = Pattern.compile(SUBJECT + RESTORE + ENDING);
    private static final Pattern REOPEN_FIRST = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*)?恢复" + OBJECT + "\\s*(?:为|成)?(?:待办|待处理)" + ENDING);
    private static final Pattern STATUS_CUE = Pattern.compile(COMPLETE + "|" + RESTORE
            + "|(?:归|收|放|挪)(?:到|进|入)已处理|恢复[^。！!？?，,]{0,30}(?:待办|待处理)");
    private static final Pattern NEGATIVE = Pattern.compile("(?:别|不要|不用|无需|不必|暂不)(?:把|将|帮我|先)?[^。！!？?，,]{0,30}(?:" + COMPLETE + "|" + RESTORE + ")");
    private static final Pattern NARROWER = Pattern.compile("(?:第|最前面|前|最后)[0-9一二两三四五六七八九十]+(?:项|条|个)|标题(?:里|含|包含)|关键词(?:为|是)");
    private static final Pattern ITEM_DONE = Pattern.compile("^(?:" + COMPLETE + "|我已处理|已处理完)" + ENDING);
    private static final Pattern ITEM_REOPEN = Pattern.compile("^" + RESTORE + ENDING);
    private static final Pattern ITEM_CUE = Pattern.compile("^(?:" + COMPLETE + "|" + RESTORE
            + "|(?:归|收|放|挪)(?:到|进|入)已处理|我已处理|已处理完)");
    private static final String ITEM_UNKNOWN = "可以说「把刚才那条标记已处理」或「把刚才那条恢复待办」。";
    static final String UNKNOWN = "可以说「把这些事项标记为已处理」或「把这些事项恢复为待办」。";

    public static final String UNDO = "撤销";

    public String description() { return done ? "标记为已处理" : "恢复为待办"; }
    public String applied(int count) { return done ? "已处理 " + count + " 项" : "已恢复 " + count + " 项待办"; }

    /** The inverse edit used by undo; applying it to freshly read targets restores the old state. */
    public AgendaStatus reverse() { return new AgendaStatus(!done, kind); }

    public String undoLabel() { return UNDO; }

    /** The action the undo affordance will perform, e.g. "恢复为待办". */
    public String undoDescription() { return reverse().description(); }

    /** Confirmation copy after undo, i.e. the inverse operation's {@link #applied(int)}. */
    public String undoApplied(int count) { return reverse().applied(count); }

    public boolean applies(Target target) { return target != null && target.done != done && matchesKind(target.kind); }

    static boolean refers(String text) {
        return AgendaSelection.refers(text) && STATUS_CUE.matcher(Intake.normalize(text)).find();
    }

    static AgendaStatus local(String text) {
        String phrase = Intake.normalize(text);
        var kind = AgendaSelection.namedKind(phrase);
        if (FINISH.matcher(phrase).matches()) return new AgendaStatus(true, kind);
        if (REOPEN.matcher(phrase).matches() || REOPEN_FIRST.matcher(phrase).matches()) return new AgendaStatus(false, kind);
        return null;
    }

    static AgendaStatus model(String model, String text, InstructionPlan.Complete complete) throws Exception {
        var local = local(text);
        if (local != null) return local;
        String phrase = Intake.normalize(text);
        if (NEGATIVE.matcher(phrase).find()) throw new IllegalArgumentException(UNKNOWN);
        if (NARROWER.matcher(phrase).find()) throw new IllegalArgumentException("请先查出这一部分事项，再确认批量处理。");
        String guide = """
                Interpret a single explicit user request to change the app's local review state of its most recent query results.
                Output exactly {"operation":"COMPLETE"} to mark items handled or {"operation":"RESTORE"} to restore them as pending.
                The app chooses the affected records. A request for all queried items or an explicitly named kind (作业, 报名, 资料, 日程) is supported.
                Return {"unsupported":true} for any narrower subset, ambiguous or negative requests, requests to submit work, register,
                send, delete, change reminders or rules, or any combination of actions. Do not treat a statement about events as a command.
                Example: 可以把刚才查到的资料归到已处理那边吗 => {"operation":"COMPLETE"}.
                """;
        return parseModel(model, text, AgendaSelection.namedKind(phrase), guide, complete, UNKNOWN);
    }

    static boolean itemCue(String text) { return ITEM_CUE.matcher(text).find(); }

    static AgendaStatus localItem(String text, Intake.Kind kind) {
        if (ITEM_DONE.matcher(text).matches()) return new AgendaStatus(true, kind);
        if (ITEM_REOPEN.matcher(text).matches()) return new AgendaStatus(false, kind);
        return null;
    }

    static AgendaStatus requireItem(String text, Intake.Kind kind) {
        var result = localItem(text, kind);
        if (result == null) throw new IllegalArgumentException(ITEM_UNKNOWN);
        return result;
    }

    static AgendaStatus modelItem(String model, String text, Intake.Kind kind, InstructionPlan.Complete complete) throws Exception {
        if (NEGATIVE.matcher(text).find()) throw new IllegalArgumentException(ITEM_UNKNOWN);
        var guide = """
                Interpret an explicit request to change the local review state of one item already selected by the app.
                Return only {"operation":"COMPLETE"} to mark handled or {"operation":"RESTORE"} to restore pending.
                Return {"unsupported":true} for ambiguity, negation, multiple operations, changing other items or actual submission.
                """;
        return parseModel(model, text, kind, guide, complete, ITEM_UNKNOWN);
    }

    private static AgendaStatus parseModel(String model, String text, Intake.Kind kind, String guide,
                                           InstructionPlan.Complete complete, String unsupported) throws Exception {
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", guide))
                .put(new JSONObject().put("role", "user").put("content", text));
        var request = ModelRules.jsonRequest(model, messages, 200).put("stream", false).put("temperature", 0);
        var response = ModelRules.object(complete.run(request));
        if (response.length() != 1 || !response.has("operation")) throw new IllegalArgumentException(unsupported);
        boolean done = switch (response.getString("operation")) {
            case "COMPLETE" -> true;
            case "RESTORE" -> false;
            default -> throw new IllegalArgumentException(unsupported);
        };
        return new AgendaStatus(done, kind);
    }

    public record Target(AgendaSelection.Ref ref, Intake.Kind kind, String title, boolean done, Long completedAt,
                         long updated, Long due, boolean sample) implements AgendaReference.Item {}
}
