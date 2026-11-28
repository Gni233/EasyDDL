package app.luohui.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public record AgendaReference(boolean query, int ordinal, Intake.Kind kind, boolean current) {
    private static final String OPENED = "(?:(?:刚才|刚刚|刚|上次)(?:我)?(?:打开|查看|看)过?的?|(?:我)?(?:打开|查看|看)(?:过的?|的))"
            + "(?:(?:那|这)(?:一)?[条项]|事项)?"
            + "|(?:刚才|刚刚)的?(?:那|这)(?:一)?[条项]|这(?:一)?[条项]";
    private static final String QUERY = "(?:(?:刚才|刚刚|刚|上次)查(?:到)?的|(?:上次|刚才)查询的|查询结果(?:中|里)的?)";
    private static final String ORDER_NUMBER = "[0-9]{1,3}|[一二两三四五六七八九]|[一二两三四五六七八九]?十[一二三四五六七八九]?";
    private static final String ORDER = "第(?:" + ORDER_NUMBER + ")[条项个]";
    private static final String QUERY_ITEM = "(?:" + ORDER + "|(?:那|这)(?:一)?[条项])";
    private static final String KIND = "(?:事项|作业|报名|资料|日程)?";
    static final String POINTER = "(?:" + QUERY + "\\s*" + QUERY_ITEM + "?|" + ORDER + "|" + OPENED + ")" + KIND;
    static final String SINGLE_POINTER = "(?:" + QUERY + "\\s*" + QUERY_ITEM + "|" + ORDER + "|" + OPENED + ")" + KIND;
    static final String POLITE = "(?:请\\s*)?(?:帮我\\s*)?";
    static final Pattern MULTIPLE = Pattern.compile("[,，。;；、!?？！\\r\\n]");
    static final Pattern EXTRA_ACTION = Pattern.compile("(?:并|同时|顺便|然后|再把|再给|另外)");
    private static final Pattern CURRENT_POINTER = Pattern.compile("它|(?:刚才|刚刚)?[这那](?:一)?[条项]" + KIND);
    private static final String CURRENT_ITEM = "(" + CURRENT_POINTER + ")\\s*的?\\s*";
    private static final Pattern CONTEXT_PREFIX = Pattern.compile("^(?:(?:那么|那就|那(?!一?[条项]))\\s*)?"
            + POLITE + "(?:(?:把|将|给|让)?\\s*" + CURRENT_ITEM + ")?");
    private static final Pattern CONTEXT_OBJECT = Pattern.compile("^(关闭|取消|恢复|使用)\\s*" + CURRENT_ITEM);
    private static final Pattern QUERY_POINTER = Pattern.compile("^(?:" + QUERY + "|第)");
    private static final Pattern ORDINAL = Pattern.compile("第(" + ORDER_NUMBER + ")[条项个]");

    public interface Item {
        AgendaSelection.Ref ref();
        String title();
        Intake.Kind kind();
    }

    public record Choice<T extends Item>(int position, T target) {}
    public record Choices<T extends Item>(List<Choice<T>> choices, boolean choose) {
        public Choices { choices = List.copyOf(choices); }

        public Choices<T> matching(Predicate<T> accepts) {
            return new Choices<>(choices.stream().filter(choice -> accepts.test(choice.target)).collect(java.util.stream.Collectors.toList()), choose);
        }
    }

    record CurrentPhrase(AgendaReference reference, String phrase) {}

    static CurrentPhrase currentPhrase(String text) {
        var prefix = CONTEXT_PREFIX.matcher(text);
        prefix.lookingAt();
        String pointer = prefix.group(1);
        String phrase = text.substring(prefix.end());
        var object = CONTEXT_OBJECT.matcher(phrase);
        if (pointer == null && object.lookingAt()) {
            pointer = object.group(2);
            phrase = object.group(1) + phrase.substring(object.end());
        }
        return new CurrentPhrase(new AgendaReference(false, 0, namedKind(pointer), true), phrase);
    }

    private static Intake.Kind namedKind(String reference) {
        if (reference == null) return null;
        return reference.endsWith("作业") ? Intake.Kind.HOMEWORK : reference.endsWith("报名") ? Intake.Kind.EVENT
                : reference.endsWith("资料") ? Intake.Kind.REFERENCE : reference.endsWith("日程") ? Intake.Kind.SCHEDULE : null;
    }

    static AgendaReference from(String reference) {
        return from(reference, false);
    }

    static AgendaReference from(String reference, boolean inConversation) {
        var order = ORDINAL.matcher(reference);
        var kind = namedKind(reference);
        if (inConversation && CURRENT_POINTER.matcher(reference).matches()) return new AgendaReference(false, 0, kind, true);
        if (!order.find()) return new AgendaReference(QUERY_POINTER.matcher(reference).find(), 0, kind, false);
        int position = Intake.number(order.group(1));
        if (position == 0) throw new IllegalArgumentException("查询序号从第一条开始。");
        return new AgendaReference(true, position, kind, false);
    }

    public <T extends Item> Choices<T> resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
                                              Function<AgendaSelection.Ref, T> find, String unavailable) {
        return resolve(null, opened, previous, now, find, unavailable);
    }

    public <T extends Item> Choices<T> resolve(AgendaSelection.Ref scope, AgendaSelection.Opened opened, AgendaSelection previous,
                                              long now, Function<AgendaSelection.Ref, T> find, String unavailable) {
        if (current) {
            if (scope == null) throw new IllegalArgumentException(unavailable);
            return one(scope, 0, find, unavailable);
        }
        if (!query) {
            if (opened == null || !opened.recent(now)) throw new IllegalArgumentException("请先打开要操作的事项，再回到「汇入」。");
            return one(opened.ref(), 0, find, unavailable);
        }
        if (previous == null || previous.refs().isEmpty()) throw new IllegalArgumentException(AgendaSelection.MISSING);
        var refs = previous.refs();
        if (ordinal != 0) {
            if (ordinal > refs.size()) throw new IllegalArgumentException("上次查询只有 " + refs.size() + " 项，请核对序号。");
            return one(refs.get(ordinal - 1), ordinal, find, unavailable);
        }
        if (refs.size() == 1) return one(refs.get(0), 1, find, unavailable);
        var choices = new ArrayList<Choice<T>>();
        var used = new java.util.HashSet<Long>();
        for (int i = 0; i < refs.size(); i++) {
            var target = find.apply(refs.get(i));
            if (matches(target) && used.add(target.ref().id())) choices.add(new Choice<>(i + 1, target));
        }
        if (choices.isEmpty()) throw new IllegalArgumentException(unavailable);
        return new Choices<>(choices, true);
    }

    private <T extends Item> Choices<T> one(AgendaSelection.Ref ref, int position, Function<AgendaSelection.Ref, T> find,
                                            String unavailable) {
        var target = find.apply(ref);
        if (!matches(target)) throw new IllegalArgumentException(unavailable);
        return new Choices<>(List.of(new Choice<>(position, target)), false);
    }

    private boolean matches(Item target) { return target != null && (kind == null || kind == target.kind()); }
}
