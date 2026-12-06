package app.easyddl.core;

import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

public record DeadlineFollowUp(AgendaReference reference, String phrase) {
    private static final Pattern SET = Pattern.compile("^" + AgendaReference.POLITE + "(?:把|将|给)?\\s*(" + AgendaReference.POINTER + ")\\s*(?:的)?\\s*"
            + "((?:截止(?:时间|日期)?\\s*)?" + DeadlineEdit.CHANGE
            + "|(?:恢复|使用)(?=\\s*(?:来源|原来的?|原始|原)(?:截止)?(?:时间|日期)))\\s*(.*)$");
    private static final Pattern RESTORE = Pattern.compile("^" + AgendaReference.POLITE + "(?:恢复|使用)\\s*(" + AgendaReference.POINTER
            + ")\\s*的?(?:来源|原来的?|原始|原)(?:截止)?(?:时间|日期)\\s*[。！!]?$");
    private static final Pattern END = Pattern.compile("[。！!]$");
    private static final Pattern CONTEXT_SET = Pattern.compile("^(?:(?:把|将)?\\s*截止(?:时间|日期)?\\s*)?("
            + DeadlineEdit.CHANGE + ")\\s*(.*)$");
    private static final Pattern CONTEXT_RESTORE = Pattern.compile("^(?:恢复|使用)\\s*(?:来源|原来的?|原始|原)(?:截止)?(?:时间|日期)$");

    public static final String CHOOSE = "选择要校正的事项";

    public static AgendaReference.Choices<DeadlineEdit.Target> bound(DeadlineEdit.Target target) {
        return new AgendaReference.Choices<>(List.of(new AgendaReference.Choice<>(0, target)), false);
    }

    public static DeadlineFollowUp read(String instruction) {
        return read(instruction, false);
    }

    public static DeadlineFollowUp read(String instruction, boolean inConversation) {
        String text = END.matcher(Intake.normalize(instruction)).replaceFirst("").stripTrailing();
        var restore = RESTORE.matcher(text);
        if (restore.matches()) return new DeadlineFollowUp(AgendaReference.from(restore.group(1), inConversation), "恢复来源时间");
        var set = SET.matcher(text);
        if (set.matches()) return request(AgendaReference.from(set.group(1), inConversation), set.group(2), set.group(3));
        if (inConversation) {
            var current = AgendaReference.currentPhrase(text);
            if (CONTEXT_RESTORE.matcher(current.phrase()).matches()) return new DeadlineFollowUp(current.reference(), "恢复来源时间");
            var change = CONTEXT_SET.matcher(current.phrase());
            if (change.matches()) return request(current.reference(), change.group(1), change.group(2));
        }
        return null;
    }

    private static DeadlineFollowUp request(AgendaReference reference, String operation, String value) {
        if (value.isBlank()) throw new IllegalArgumentException("请输入新的截止日期或说「恢复来源时间」。");
        if (AgendaReference.MULTIPLE.matcher(value).find() || AgendaReference.EXTRA_ACTION.matcher(value).find()) {
            throw new IllegalArgumentException("请一次校正一条事项的截止时间。");
        }
        return new DeadlineFollowUp(reference, operation + value);
    }

    public AgendaReference.Choices<DeadlineEdit.Target> resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
                           Function<AgendaSelection.Ref, DeadlineEdit.Target> find) {
        return resolve(null, opened, previous, now, find);
    }

    public AgendaReference.Choices<DeadlineEdit.Target> resolve(AgendaSelection.Ref scope, AgendaSelection.Opened opened,
            AgendaSelection previous, long now, Function<AgendaSelection.Ref, DeadlineEdit.Target> find) {
        return reference.resolve(scope, opened, previous, now, find, "记住的事项已变化或无法校正，请重新打开事项或查询后再试。");
    }
}
