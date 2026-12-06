package app.easyddl.core;

import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

public record DuplicateQuestion(Action action, AgendaReference first, AgendaReference other, boolean lastPair) {
    public enum Action { REVIEW, MERGE, KEEP }
    public record Selection(Action action, AgendaSelection.Ref first, AgendaSelection.Ref other) {}

    private static final String POINTER = "(?:" + AgendaReference.SINGLE_POINTER + "|它|那条)";
    private static final String TWO = "(?:这|那|刚才查到的|上次查询的)(?:两|2)[条项](?:事项|作业|报名|资料|日程)?";
    private static final String SAME = "(?:是|是不是|是否是?|算不算|属于)?\\s*(?:同一个?|同一份|同一项|同一场|重复的?)(?:事项|作业|报名|资料|日程|通知|吗|么|呢)*";
    private static final String COMPARE = "(?:是否重复|重复吗|一样吗|有何区别|有什么区别|为什么分开(?:保留)?|" + SAME + ")";
    private static final Pattern NEAR = Pattern.compile("^" + AgendaReference.POLITE + "(?:看看|查查|核对)?\\s*(" + POINTER
            + ")?\\s*(?:还有|有没有|有|是否有|是否存在|查找|找找)(?:其他)?(?:疑似)?重复(?:的)?(?:事项|作业|报名|记录)?(?:吗|么|呢)?$");
    private static final Pattern PAIR = Pattern.compile("^" + AgendaReference.POLITE
            + "(?:比较|核对|看看)?\\s*(?:(" + POINTER + ")\\s*(?:和|与|跟|、)\\s*(" + POINTER + ")|(" + TWO + "))\\s*(?:" + COMPARE + ")?$");
    private static final Pattern EDIT = Pattern.compile("^" + AgendaReference.POLITE + "(?:把|将)?\\s*(?:(" + POINTER
            + ")\\s*(?:和|与|跟|、)\\s*(" + POINTER + ")|(" + TWO + "))\\s*(归并|合并|并成一条|分别保留|分开保留|保留为两条)(?:一下)?(?:成(?:同一|一)[条项])?$");
    private static final Pattern MODAL = Pattern.compile("^(?:那(?:就)?|请|帮我)?\\s*(?:把)?(?:" + TWO
            + ")?\\s*(归并|合并|确认归并|分别保留|分开保留|保留为两条|是两[条项]|是同一[条项])$");
    private static final Pattern WORD = Pattern.compile("重复|同(?:一[个份场项]?|一个)?(?:作业|报名|事项|资料)|重合|是一个|归并|分别保留");
    private static final Pattern NAMED_REFERENCE = Pattern.compile(POINTER + "|" + TWO);
    public static final String NEED_PAIR = "请先查出两条事项，或用「第一条和第三条」指定要核对的记录。";
    public static final String STALE = "这两条事项已变化，请重新核对后再确认。";

    public static DuplicateQuestion read(String raw, boolean inConversation) {
        String text = clean(raw);
        var exact = EDIT.matcher(text);
        if (exact.matches()) return pair(edit(exact.group(4)), exact, inConversation);
        var pair = PAIR.matcher(text);
        if (pair.matches()) return pair(Action.REVIEW, pair, inConversation);
        var near = NEAR.matcher(text);
        if (!near.matches()) return null;
        return new DuplicateQuestion(Action.REVIEW, pointer(near.group(1), inConversation), null, false);
    }

    private static DuplicateQuestion pair(Action action, java.util.regex.Matcher match, boolean scope) {
        return match.group(3) != null ? new DuplicateQuestion(action, null, null, true)
                : new DuplicateQuestion(action, pointer(match.group(1), scope), pointer(match.group(2), scope), false);
    }

    private static AgendaReference pointer(String text, boolean scope) {
        return text == null || text.equals("它") || text.equals("那条")
                ? new AgendaReference(false, 0, null, scope) : AgendaReference.from(text, scope);
    }

    public static Action pairReply(String raw) {
        var match = MODAL.matcher(clean(raw));
        return match.matches() ? edit(match.group(1)) : null;
    }

    private static Action edit(String word) {
        return switch (word) {
            case "分别保留", "分开保留", "保留为两条", "是两条", "是两项" -> Action.KEEP;
            default -> Action.MERGE;
        };
    }

    private static String clean(String raw) {
        return Intake.normalize(raw).replaceFirst("[。！!?？]+$", "").strip();
    }

    public static boolean mightAskModel(String raw, boolean scope) {
        String text = clean(raw);
        return WORD.matcher(text).find() && (scope || NAMED_REFERENCE.matcher(text).find());
    }

    public static DuplicateQuestion model(String model, String raw, boolean scope, InstructionPlan.Complete complete) throws Exception {
        var prompt = """
                Interpret a read-only Chinese question about possible duplicate agenda records.
                Return {"question":"刚才那条还有重复吗"} for one already opened record,
                {"question":"这两条是同一个报名吗"} for exactly two previous results, or
                {"question":"第一条和第三条是否重复"} using the literal positions named by the user.
                Preserve the references and item types. Do not infer an ordinal. Return {} for unrelated or mixed requests.
                Any request to merge or keep separate is only a request to review the same two items. Never return commands.
                """;
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", prompt))
                .put(new JSONObject().put("role", "user").put("content", raw.strip()));
        var value = ModelRules.object(complete.run(ModelRules.jsonRequest(model, messages, 160).put("temperature", 0)));
        var request = read(value.optString("question"), scope);
        var mentioned = new java.util.ArrayList<Integer>();
        var anchors = NAMED_REFERENCE.matcher(clean(raw));
        boolean mentionsPair = false;
        while (anchors.find()) {
            if (anchors.group().matches(TWO)) mentionsPair = true;
            else mentioned.add(pointer(anchors.group(), scope).ordinal());
        }
        var selected = java.util.stream.Stream.of(request == null ? null : request.first, request == null ? null : request.other)
                .filter(java.util.Objects::nonNull).map(AgendaReference::ordinal).collect(java.util.stream.Collectors.toList());
        if (value.length() != 1 || request == null || request.action != Action.REVIEW || request.lastPair != mentionsPair
                || !selected.equals(mentioned) && !(scope && mentioned.isEmpty() && selected.equals(List.of(0)))) {
            throw new IllegalArgumentException(NEED_PAIR);
        }
        return request;
    }

    public Selection resolve(AgendaSelection.Ref scope, AgendaSelection.Opened opened, AgendaSelection previous, long now,
                             Function<AgendaSelection.Ref, DuplicateReview.Target> find) {
        if (lastPair) {
            if (previous == null || previous.refs().size() != 2) throw new IllegalArgumentException(NEED_PAIR);
            var a = find.apply(previous.refs().get(0));
            var b = find.apply(previous.refs().get(1));
            if (a == null || b == null) throw new IllegalArgumentException(STALE);
            return new Selection(action, a.ref(), b.ref());
        }
        var a = first.resolve(scope, opened, previous, now, find, STALE);
        var b = other == null ? List.<AgendaReference.Choice<DuplicateReview.Target>>of()
                : other.resolve(scope, opened, previous, now, find, STALE).choices();
        return new Selection(action, a.choices().get(0).target().ref(), b.isEmpty() ? null : b.get(0).target().ref());
    }
}
