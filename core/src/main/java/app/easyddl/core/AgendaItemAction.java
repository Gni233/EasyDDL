package app.easyddl.core;

import java.util.function.Function;
import java.util.regex.Pattern;

public record AgendaItemAction(AgendaReference reference, Type type, String phrase) {
    public enum Type { REMINDER, STATUS }

    private static final String SUBJECT = "(" + AgendaReference.SINGLE_POINTER + ")\\s*的?\\s*";
    private static final Pattern AFTER = Pattern.compile("^" + AgendaReference.POLITE + "(?:把|将|给|让)?\\s*" + SUBJECT + "(.+)$");
    private static final Pattern BEFORE = Pattern.compile("^" + AgendaReference.POLITE + "(关闭|取消|恢复)\\s*" + SUBJECT + "(.+)$");
    private static final Pattern END = Pattern.compile("[。！!？?]+$");
    private static final Pattern UNSCOPED_OBJECT = Pattern.compile("^(?:(?:关闭|取消)(?!\\s*(?:截止)?提醒)"
            + "|恢复(?!\\s*(?:默认|原来的?)提醒|\\s*(?:(?:为|成|回|到)?(?:待办|待处理))))");

    public static final String CHOOSE = "选择要操作的事项";
    public static final String NO_CHANGE = "这次要求与选定事项的当前设置一致。";

    public static AgendaItemAction read(String raw) {
        return read(raw, false);
    }

    public static AgendaItemAction read(String raw, boolean inConversation) {
        var text = END.matcher(Intake.normalize(raw)).replaceFirst("").stripTrailing();
        var after = AFTER.matcher(text);
        if (after.matches()) return request(after.group(2), () -> AgendaReference.from(after.group(1), inConversation));
        var before = BEFORE.matcher(text);
        if (before.matches()) return request(before.group(1) + before.group(3), () -> AgendaReference.from(before.group(2), inConversation));
        if (!inConversation) return null;
        var current = AgendaReference.currentPhrase(text);
        return UNSCOPED_OBJECT.matcher(current.phrase()).find() ? null : request(current.phrase(), current::reference);
    }

    private static AgendaItemAction request(String phrase, java.util.function.Supplier<AgendaReference> reference) {
        boolean reminder = AgendaReminder.itemCue(phrase);
        boolean status = AgendaStatus.itemCue(phrase);
        if (!reminder && !status) return null;
        if (reminder && status || AgendaReference.MULTIPLE.matcher(phrase).find() || AgendaReference.EXTRA_ACTION.matcher(phrase).find()) {
            throw new IllegalArgumentException("请一次为一条事项提出一种操作。");
        }
        return new AgendaItemAction(reference.get(), reminder ? Type.REMINDER : Type.STATUS, phrase);
    }

    public AgendaAction local() {
        return type == Type.REMINDER ? AgendaReminder.requireItem(phrase, reference.kind())
                : AgendaStatus.requireItem(phrase, reference.kind());
    }

    public AgendaAction model(String name, InstructionPlan.Complete complete) throws Exception {
        if (type == Type.REMINDER) {
            var local = AgendaReminder.localItem(phrase, reference.kind());
            return local == null ? AgendaReminder.modelItem(name, phrase, reference.kind(), complete) : local;
        }
        var local = AgendaStatus.localItem(phrase, reference.kind());
        return local == null ? AgendaStatus.modelItem(name, phrase, reference.kind(), complete) : local;
    }

    public AgendaReference.Choices<AgendaReference.Item> resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
            Function<AgendaSelection.Ref, AgendaReminder.Target> reminder, Function<AgendaSelection.Ref, AgendaStatus.Target> status) {
        return resolve(null, opened, previous, now, reminder, status);
    }

    public AgendaReference.Choices<AgendaReference.Item> resolve(AgendaSelection.Ref scope, AgendaSelection.Opened opened,
            AgendaSelection previous, long now, Function<AgendaSelection.Ref, AgendaReminder.Target> reminder,
            Function<AgendaSelection.Ref, AgendaStatus.Target> status) {
        String unavailable = type == Type.REMINDER ? "这条事项已变化，或暂无可用于提醒的未来时刻。请重新打开后核对。"
                : "这条事项已变化，或其状态由来源确定。请重新打开后核对。";
        return reference.resolve(scope, opened, previous, now, ref -> type == Type.REMINDER ? reminder.apply(ref) : status.apply(ref), unavailable);
    }

    public static boolean applies(AgendaAction edit, AgendaReference.Item item) {
        return edit instanceof AgendaReminder reminder && item instanceof AgendaReminder.Target reminderTarget && reminder.applies(reminderTarget)
                || edit instanceof AgendaStatus status && item instanceof AgendaStatus.Target statusTarget && status.applies(statusTarget);
    }
}
