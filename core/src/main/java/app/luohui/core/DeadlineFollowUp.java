package app.luohui.core;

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

    public static final String CHOOSE = "选择要校正的事项";

    public static AgendaReference.Choices<DeadlineEdit.Target> bound(DeadlineEdit.Target target) {
        return new AgendaReference.Choices<>(List.of(new AgendaReference.Choice<>(0, target)), false);
    }

    public static DeadlineFollowUp read(String instruction) {
        String text = END.matcher(Intake.normalize(instruction)).replaceFirst("").stripTrailing();
        var restore = RESTORE.matcher(text);
        if (restore.matches()) return new DeadlineFollowUp(AgendaReference.from(restore.group(1)), "恢复来源时间");
        var set = SET.matcher(text);
        if (!set.matches()) return null;
        if (set.group(3).isBlank()) throw new IllegalArgumentException("请输入新的截止日期或说「恢复来源时间」。");
        String value = set.group(2) + set.group(3);
        if (AgendaReference.MULTIPLE.matcher(value).find()) throw new IllegalArgumentException("请一次校正一条事项的截止时间。");
        return new DeadlineFollowUp(AgendaReference.from(set.group(1)), value);
    }

    public AgendaReference.Choices<DeadlineEdit.Target> resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
                           Function<AgendaSelection.Ref, DeadlineEdit.Target> find) {
        return reference.resolve(opened, previous, now, find, "记住的事项已变化或无法校正，请重新打开事项或查询后再试。");
    }
}
