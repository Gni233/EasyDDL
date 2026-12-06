package app.easyddl.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public final class ItemRulesPreviewCases {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);
    private static final AgendaSource DING = new AgendaSource(ItemRules.Source.APP,
            AgendaSource.applicationKey("fixture.ding"), "钉钉");
    private static final AgendaSource FEISHU = new AgendaSource(ItemRules.Source.APP,
            AgendaSource.applicationKey("fixture.feishu"), "飞书");
    private static final String FUTURE = "后续事项按确认后的规则处理。";

    public static void main(String[] args) {
        scopeChanges();
        orderChanges();
        sampleChanges();
        System.out.println("PASS compact item-rule changes, precedence, sample projections and lazy limit");
    }

    private static void scopeChanges() {
        var kept = new ArrayList<ItemRules.Rule>();
        for (int index = 0; index < 8; index++) kept.add(app(FEISHU, "保留规则" + index, "", ItemRules.Priority.HIGH, null));
        var old = new ArrayList<>(kept);
        old.add(app(DING, "审批", "审批单 · {title}", ItemRules.Priority.HIGH, null));
        old.add(app(FEISHU, "会议", "", null, 60));
        var next = new ArrayList<>(kept);
        next.add(app(DING, "审批", "审批单 · {title}", null, null));
        next.add(app(DING, "审批", "", ItemRules.Priority.LOW, null));
        next.add(app(FEISHU, "资料", "", ItemRules.Priority.HIGH, null));
        String preview = new ItemRules(next).preview(new ItemRules(old), Stream.empty());
        require(preview.contains("修改  钉钉 · 包含「审批」 · 排序优先 → 排序靠后"), "same app scope and actual operation change");
        require(preview.contains("新增  飞书 · 包含「资料」 → 排序优先") && preview.contains("移除  飞书 · 包含「会议」"),
                "new and removed action scope clearly separated");
        require(!preview.contains("保留规则") && !preview.contains("标题用") && preview.endsWith(FUTURE),
                "unchanged rules and unchanged title stay out even when storage splits an old combined rule");
    }

    private static void orderChanges() {
        var all = new ItemRules.Rule(null, null, "", null, "", ItemRules.Priority.LOW, "", null);
        var homework = new ItemRules.Rule(Intake.Kind.HOMEWORK, null, "", null, "", ItemRules.Priority.HIGH, "", null);
        var unrelated = new ItemRules.Rule(Intake.Kind.REFERENCE, null, "", null, "", null, "", 45);
        var old = new ItemRules(List.of(all, unrelated, homework));
        var next = new ItemRules(List.of(homework, unrelated, all));
        var task = new ItemRules.Facts(Intake.Kind.HOMEWORK, "样例作业", "", Set.of(), DAY);
        String preview = next.preview(old, Stream.of(new ItemRules.PreviewItem(task, task, null)));
        require(preview.startsWith("执行顺序（从上到下）\n作业 → 排序优先\n所有事项 → 排序靠后")
                && !preview.contains("资料") && preview.contains("样例作业 · 优先 → 靠后"), "only the precedence reversal is shown in effective order");
        var redundant = new ItemRules(List.of(all, homework, all));
        require(old.preview(redundant, Stream.empty()).startsWith("新增  资料")
                && old.preview(redundant, Stream.empty()).contains("所有事项 → 排序靠后\n作业 → 排序优先"),
                "a repeated action uses its last effective position in order comparison");
    }

    private static void sampleChanges() {
        var old = new ItemRules(List.of(app(DING, "审批", "原 · {title}", null, 0)));
        var next = new ItemRules(List.of(app(DING, "审批", "新 · {title}", null, 120)));
        var projected = new AtomicInteger();
        String preview = next.preview(old, Stream.iterate(0, index -> index + 1).limit(30).map(index -> {
            projected.incrementAndGet();
            var before = item(index, DAY, index < 2 ? FEISHU : DING);
            var after = index == 2 ? item(index, DAY.plusDays(1), DING) : before;
            return new ItemRules.PreviewItem(before, after, index == 3 ? 45 : null);
        }));
        require(projected.get() == 6 && !preview.contains("事项6"), "stop deriving dates and evidence after four actual changes");
        require(preview.contains("原 · 事项2 → 新 · 事项2") && preview.contains("2026-12-02 → 2026-12-03")
                && preview.contains(ReminderSchedule.describe(0) + " → " + ReminderSchedule.describe(120)), "sample shows before and after for each changed field");
        require(preview.lines().filter(line -> line.contains("事项3")).noneMatch(line -> line.contains("提醒")),
                "a personal reminder override remains authoritative");
        var other = item(0, DAY, FEISHU);
        require(next.preview(old, Stream.of(new ItemRules.PreviewItem(other, other, null))).endsWith(FUTURE),
                "an unrelated same-topic app does not get a sample");
    }

    private static ItemRules.Rule app(AgendaSource app, String topic, String title, ItemRules.Priority priority, Integer reminder) {
        return new ItemRules.Rule(null, ItemRules.Source.APP, topic, null, title, priority, "", reminder, app);
    }

    private static ItemRules.Facts item(int index, LocalDate day, AgendaSource app) {
        return new ItemRules.Facts(Intake.Kind.OTHER, "事项" + index, "", Set.of(ItemRules.Source.APP), day,
                Map.of(app.key(), List.of("采购审批")));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
