package app.luohui.core;

import java.nio.file.Files;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class HomeworkIntakeExampleCases {
    public static void main(String[] args) throws Exception {
        var previous = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var local = InstructionPlan.local(InstructionPlan.INTAKE_EXAMPLE, previous);
        var remote = InstructionPlan.model("unused", InstructionPlan.INTAKE_EXAMPLE, previous, request -> {
            throw new AssertionError("The built-in sample must not require a model connection.");
        });
        require(local.equals(remote), "the built-in sample works in both intake modes");
        var rule = local.prepare().rule();
        require(rule.sources().equals(EnumSet.of(Intake.Source.QQ, Intake.Source.WECHAT))
                && rule.kinds().equals(EnumSet.of(Intake.Kind.HOMEWORK))
                && rule.keywords().isEmpty(), "read homework from both selected platforms without a semester keyword");
        var items = local.items();
        var chapter = homework("离散数学第8章 关系与函数");
        var noChapter = homework("关系与函数");
        require(items.apply(chapter).title().equals("离散数学:第8章\\关系与函数")
                && items.apply(noChapter).title().equals("离散数学:关系与函数"), "format chapter only when supplied by the title");
        require(items.reminderLeads(chapter, 60).equals(List.of(1440, 120)), "retain both distinct reminder leads");
        require(ItemRules.response(items.json().toString()).equals(items), "item rules survive storage");
        var sync = SyncState.empty().edit(UUID.randomUUID(), Map.of(), Set.of(), new SyncRules(rule, items));
        var wire = sync.encode();
        require(wire.getInt("format") == 18 && SyncState.decode(wire).rules().items().equals(items),
                "extended rules require a compatible sync format and survive a round trip");
        var disabled = ItemRules.local("所有作业取消提醒", items);
        require(disabled.reminderLeads(chapter, 60).equals(List.of(0)), "a later mute still replaces the reminder schedule");

        long deadline = 1_800_000_000_000L;
        long first = ReminderSchedule.at(deadline, 1440);
        long second = ReminderSchedule.at(deadline, 120);
        var directory = Files.createTempDirectory("homework-example-reminders-");
        var leads = items.reminderLeads(chapter, 60);
        require(ReminderSchedule.pending(deadline, leads, 0, first) == first, "the first threshold alerts on time");
        var progress = ReminderProgress.read(directory, first);
        progress.record(1, deadline, first);
        progress.save(first);
        progress = ReminderProgress.read(directory, second);
        require(ReminderSchedule.pending(deadline, leads, progress.through(1, deadline), second) == second,
                "the later threshold remains after reopening");
        progress.record(1, deadline, second);
        progress.save(second);
        progress = ReminderProgress.read(directory, second);
        require(ReminderSchedule.pending(deadline, leads, progress.through(1, deadline), second + 5000) == null
                && progress.through(1, deadline + 60_000) == 0
                && ReminderSchedule.pending(deadline, leads, 0, second + 5000) == second,
                "no duplicate alerts, reset for a new deadline, and one catch-up for missed thresholds");
        System.out.println("PASS comprehensive homework intake sample, chapter formatting and durable two-stage reminders");
    }

    private static ItemRules.Facts homework(String title) {
        return new ItemRules.Facts(Intake.Kind.HOMEWORK, title, "离散数学", EnumSet.of(ItemRules.Source.QQ), LocalDate.of(2026, 12, 6));
    }

    private static void require(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
