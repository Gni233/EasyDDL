package app.luohui.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

public record DeadlineFollowUp(boolean query, int ordinal, Intake.Kind kind, String phrase) {
    private static final String OPENED = "(?:刚才|刚刚|上次)?(?:打开|查看|看)过?的?(?:那(?:一)?[条项]|这(?:一)?[条项]|事项)?"
            + "|(?:刚才|刚刚)(?:的)?(?:那(?:一)?[条项]|这(?:一)?[条项])|这(?:一)?[条项]";
    private static final String QUERY = "(?:(?:刚才|刚刚|上次)查(?:到)?的|(?:上次|刚才)查询的|查询结果(?:中|里)的?)";
    private static final String ORDER_NUMBER = "[0-9]{1,3}|[一二两三四五六七八九]|[一二两三四五六七八九]?十[一二三四五六七八九]?";
    private static final String ORDER = "第(?:" + ORDER_NUMBER + ")[条项个]";
    private static final String POINTER = "(?:" + QUERY + "\\s*(?:" + ORDER + "|(?:那|这)(?:一)?[条项])?|"
            + ORDER + "|" + OPENED + ")(?:事项|作业|报名)?";
    private static final String POLITE = "(?:请\\s*)?(?:帮我\\s*)?";
    private static final Pattern SET = Pattern.compile("^" + POLITE + "(?:把|将|给)?\\s*(" + POINTER + ")\\s*(?:的)?\\s*"
            + "((?:截止(?:时间|日期)?\\s*)?" + DeadlineEdit.CHANGE + "|恢复|使用)\\s*(.*)$");
    private static final Pattern RESTORE = Pattern.compile("^" + POLITE + "(?:恢复|使用)\\s*(" + POINTER
            + ")\\s*的?(?:来源|原来|原始|原)(?:截止)?(?:时间|日期)\\s*[。！!]?$");
    private static final Pattern QUERY_POINTER = Pattern.compile("^(?:" + QUERY + "|第)");
    private static final Pattern ORDINAL = Pattern.compile("第(" + ORDER_NUMBER + ")[条项个]");
    private static final Pattern MULTIPLE = Pattern.compile("[,，。;；、!?？！\\r\\n]");
    private static final Pattern END = Pattern.compile("[。！!]$");

    public static final String HINT = "也可以说「把刚才那条改到明晚十点」。";
    public static final String CHOOSE = "选择要校正的事项";

    public record Choice(int position, DeadlineEdit.Target target) {}
    public record Targets(List<Choice> choices, boolean choose) {
        public Targets { choices = List.copyOf(choices); }

        public static Targets bound(DeadlineEdit.Target target) { return new Targets(List.of(new Choice(0, target)), false); }
    }

    public static DeadlineFollowUp read(String instruction) {
        String text = END.matcher(Intake.normalize(instruction)).replaceFirst("").stripTrailing();
        var restore = RESTORE.matcher(text);
        if (restore.matches()) return from(restore.group(1), "恢复来源时间");
        var set = SET.matcher(text);
        if (!set.matches()) return null;
        if (set.group(3).isBlank()) throw new IllegalArgumentException("请输入新的截止日期或说「恢复来源时间」。");
        String value = set.group(2) + set.group(3);
        if (MULTIPLE.matcher(value).find()) throw new IllegalArgumentException("请一次校正一条事项的截止时间。");
        return from(set.group(1), value);
    }

    private static DeadlineFollowUp from(String reference, String phrase) {
        var order = ORDINAL.matcher(reference);
        Intake.Kind kind = reference.endsWith("作业") ? Intake.Kind.HOMEWORK : reference.endsWith("报名") ? Intake.Kind.EVENT : null;
        if (!order.find()) return new DeadlineFollowUp(QUERY_POINTER.matcher(reference).find(), 0, kind, phrase);
        int position = Intake.number(order.group(1));
        if (position == 0) throw new IllegalArgumentException("查询序号从第一条开始。");
        return new DeadlineFollowUp(true, position, kind, phrase);
    }

    public Targets resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
                           Function<AgendaSelection.Ref, DeadlineEdit.Target> find) {
        if (!query) {
            if (opened == null || !opened.recent(now)) throw new IllegalArgumentException("请先打开要校正的事项，再回到「汇入」。");
            return one(opened.ref(), 0, find);
        }
        if (previous == null || previous.refs().isEmpty()) throw new IllegalArgumentException(AgendaSelection.MISSING);
        var refs = previous.refs();
        if (ordinal != 0) {
            if (ordinal > refs.size()) throw new IllegalArgumentException("上次查询只有 " + refs.size() + " 项，请核对序号。");
            return one(refs.get(ordinal - 1), ordinal, find);
        }
        if (refs.size() == 1) return one(refs.get(0), 1, find);
        var choices = new ArrayList<Choice>();
        for (int i = 0; i < refs.size(); i++) {
            var target = find.apply(refs.get(i));
            if (matches(target)) choices.add(new Choice(i + 1, target));
        }
        if (choices.isEmpty()) throw unavailable();
        return new Targets(choices, true);
    }

    private Targets one(AgendaSelection.Ref ref, int position, Function<AgendaSelection.Ref, DeadlineEdit.Target> find) {
        var target = find.apply(ref);
        if (!matches(target)) throw unavailable();
        return new Targets(List.of(new Choice(position, target)), false);
    }

    private boolean matches(DeadlineEdit.Target target) { return target != null && (kind == null || kind == target.kind()); }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("记住的事项已变化或无法校正，请重新打开事项或查询后再试。");
    }
}
