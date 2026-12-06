package app.easyddl.core;

import java.util.List;
import java.util.Set;

public final class PausedAgendaQueryCases {
    private static final InstructionPlan.Snapshot BEFORE = new InstructionPlan.Snapshot(
            Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());

    public static void main(String[] args) throws Exception {
        for (String input : List.of("今天作业，还有多少？", "查看今天的作业，有哪些？", "看看本周作业。还有多少？",
                "查看已处理的作业，看看还有多少？", "日程，今天还有多少？", "学习通的作业，明天有几项？")) {
            var plan = InstructionPlan.model("fixture-model", input, BEFORE, request -> {
                throw new AssertionError("dispatched a local question: " + input);
            });
            require(plan.query().equals(InstructionPlan.local(input, BEFORE).query()) && !plan.changesItems() && plan.prepare() == null,
                    "returns the same complete local query: " + input);
        }

        for (String input : List.of("查看今天和明天的作业，有多少？", "查看今天的作业，不包含实验报告",
                "查看今天的作业，顺便把资料排到最后", "取消今天的事项，有多少？", "把报名放前面，有多少？")) {
            int[] calls = {0};
            try {
                InstructionPlan.model("fixture-model", input, BEFORE, request -> {
                    calls[0]++;
                    throw new StopAfterFirstRequest();
                });
            } catch (StopAfterFirstRequest expected) {}
            require(calls[0] == 1, "leaves more complex or incomplete instructions to the existing planner: " + input);
        }

        var previous = new AgendaQuery(Set.of(Intake.Kind.EVENT), Set.of(ItemRules.Source.WECHAT), List.of("乐团"),
                AgendaQuery.Status.OPEN, AgendaQuery.Period.THIS_WEEK, AgendaQuery.DateBy.DEADLINE, null, null);
        var fresh = InstructionPlan.model("fixture-model", "日程，今天还有多少？", BEFORE, previous, request -> {
            throw new AssertionError("a full new question must not need previous filters");
        }).query();
        require(fresh.kinds().equals(Set.of(Intake.Kind.SCHEDULE)) && fresh.sources().isEmpty() && fresh.keywords().isEmpty()
                && fresh.period() == AgendaQuery.Period.TODAY, "a standalone question cannot inherit unrelated earlier results");
        System.out.println("PASS paused local questions preserve full filters without model calls");
    }

    private static final class StopAfterFirstRequest extends Exception {}

    private static void require(boolean result, String detail) {
        if (!result) throw new AssertionError(detail);
    }
}
