package app.luohui.core;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

public final class AppItemRulesCases {
    private static final String DING = "fixture.ding";
    private static final String OTHER = "fixture.other";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);
    private static final Map<String, String> APPS = Map.of(DING, "钉钉", OTHER, "协作样例");

    public static void main(String[] args) throws Exception {
        var initial = ItemRules.response("{\"rules\":[{\"kind\":\"HOMEWORK\",\"title\":\"{course}：{title}\"}]}");
        var before = snapshot(initial, APPS);
        String order = "把钉钉的审批放前面";
        require(InstructionPlan.applicationItemRule(order, before), "native intake path recognizes the application rule");
        require(!InstructionPlan.applicationItemRule("汇入钉钉的审批通知", before)
                && !InstructionPlan.applicationItemRule("查看钉钉的审批提醒", before)
                && !InstructionPlan.applicationItemRule("把有日期的报名标题加上日期", before)
                && !InstructionPlan.applicationItemRule("把微信的报名排前面", before), "preserve intake, queries, and conventional scopes");
        var ordered = InstructionPlan.model("test", order, before, unused -> { throw new AssertionError("local priority requires no model"); });
        var appRule = ordered.items().rules().getLast();
        require(ordered.intake() == null && appRule.application().key().equals(AgendaSource.applicationKey(DING))
                && appRule.contains().equals("审批") && appRule.priority() == ItemRules.Priority.HIGH
                && ordered.items().rules().getFirst().equals(initial.rules().getFirst()), "compile local literal priority without disturbing generic rule");
        require(ordered.items().apply(item(DING, "正文含审批")).priority() == ItemRules.Priority.HIGH
                && ordered.items().apply(item(OTHER, "正文含审批")).priority() == ItemRules.Priority.NORMAL, "same keyword can never enable the other application");
        var learned = InstructionPlan.local("事项规则把钉钉的审批通知提前半小时提醒", snapshot(ordered.items(), APPS)).items();
        require(learned.reminderMinutes(item(DING, "请处理审批"), 90) == 30
                && learned.reminderMinutes(item(OTHER, "请处理审批"), 90) == 90, "local natural reminder and no-colon heading");
        var mute = InstructionPlan.local("以后钉钉的审批通知不用提醒", snapshot(learned, APPS)).items();
        require(mute.reminderMinutes(item(DING, "审批"), 90) == 0, "local natural mute");
        var restored = InstructionPlan.local("恢复钉钉的审批默认提醒", snapshot(mute, APPS)).items();
        require(restored.reminderMinutes(item(DING, "审批"), 90) == 90 && restored.apply(item(DING, "审批")).priority() == ItemRules.Priority.HIGH,
                "restore scoped reminder only");
        require(InstructionPlan.local("把钉钉审批放前面", before).items().equals(ordered.items()), "attached shorthand targets known exact scope");

        var ambiguous = snapshot(initial, Map.of(DING, "钉钉", OTHER, "钉钉"));
        rejected("同名", () -> InstructionPlan.applicationItemRule(order, ambiguous));
        require(InstructionPlan.local("把 " + OTHER + " 的审批放前面", ambiguous).items().rules().getLast().application().key()
                .equals(AgendaSource.applicationKey(OTHER)), "full app identifier disambiguates same label");
        rejected("还没有确认", () -> InstructionPlan.model("test", order, snapshot(initial, Map.of()), unused -> {
            throw new AssertionError("a missing app never goes to the model");
        }));
        rejected("还没有确认", () -> InstructionPlan.local("把钉钉企业的审批排前面", before));
        rejected("应用全名", () -> InstructionPlan.local("把钉钉企业审批排前面", before));
        require(InstructionPlan.local("把钉钉放前面", before).items().apply(item(DING, "一条普通通知")).priority()
                == ItemRules.Priority.HIGH, "the exact application can explicitly scope all its notices");
        var combined = InstructionPlan.model("test", order + "，把协作样例的审批排后面", before,
                unused -> { throw new AssertionError("both explicit app actions are local"); }).items();
        require(combined.apply(item(DING, "审批")).priority() == ItemRules.Priority.HIGH
                && combined.apply(item(OTHER, "审批")).priority() == ItemRules.Priority.LOW,
                "each explicit application retains its own scope in one preview");
        rejected("与其他要求分开", () -> InstructionPlan.local(order + "，把标题带采购的报名排前面", before));
        rejected("还没有确认", () -> InstructionPlan.model("test", order + "，把未接入应用的报销标题加日期", before, unused -> {
            throw new AssertionError("all targets are validated before any request");
        }));

        var both = InstructionPlan.local("把协作样例的报销放后面", snapshot(mute, APPS)).items();
        String title = "把钉钉的审批标题前面加日期";
        var plan = InstructionPlan.model("example", title, snapshot(both, APPS), payload -> {
            var user = payload.getJSONArray("messages").getJSONObject(1).getString("content");
            var scopedPrompt = new JSONObject(user);
            require(scopedPrompt.getJSONObject("current").getJSONArray("rules").length() == 2
                    && !user.contains(DING) && !user.contains(OTHER) && !user.contains("协作样例")
                    && !user.contains("私有记忆样例") && !user.contains("HOMEWORK") && !user.contains("钉钉"),
                    "model gets only the selected app's projected rules");
            return "{\"rules\":[{\"contains\":\"审批\",\"priority\":\"HIGH\"},{\"contains\":\"审批\",\"reminderMinutes\":0},"
                    + "{\"contains\":\"审批\",\"title\":\"{date} · {title}\"}]}";
        });
        require(plan.items().apply(item(DING, "审批")).title().equals(DAY + " · 一条事项")
                && plan.items().apply(item(OTHER, "报销")).priority() == ItemRules.Priority.LOW
                && plan.items().rules().stream().anyMatch(initial.rules().getFirst()::equals), "model action stays bound to designated application");
        rejected("只能调整", () -> InstructionPlan.model("example", title, snapshot(both, APPS), payload ->
                "{\"rules\":[{\"contains\":\"审批\",\"source\":\"QQ\",\"priority\":\"HIGH\"}]}"));
        rejected("核对这条规则", () -> InstructionPlan.model("example", title, snapshot(both, APPS), payload ->
                "{\"rules\":[{\"title\":\"{date} · {title}\"}]}"));
        var requests = new int[1];
        var generic = InstructionPlan.model("example", "把有日期的报名标题加上日期", snapshot(both, APPS), payload -> {
            if (requests[0]++ == 0) return "{\"routes\":[\"ITEMS\"]}";
            var prompt = new JSONObject(payload.getJSONArray("messages").getJSONObject(1).getString("content"));
            require(prompt.getJSONObject("current").getJSONArray("rules").length() == 1,
                    "generic compilation receives only generic item rules");
            return "{\"rules\":[{\"kind\":\"EVENT\",\"timing\":\"DATED\",\"title\":\"{date} · {title}\"}]}";
        }).items();
        require(requests[0] == 2 && generic.apply(item(DING, "审批")).priority() == ItemRules.Priority.HIGH
                && generic.apply(item(OTHER, "报销")).priority() == ItemRules.Priority.LOW,
                "generic compilation retains both unrelated app rules");
        for (String descriptive : List.of("把标题带采购的报名排前面", "把原始标题中含 C 的资料放前面", "把有提交入口的作业排后面")) {
            require(!InstructionPlan.applicationItemRule(descriptive, before), "descriptive qualifiers reach general rules");
        }
        var describedCalls = new int[1];
        var described = InstructionPlan.model("example", "把标题带采购的报名排前面", snapshot(both, APPS), payload -> {
            if (describedCalls[0]++ == 0) return "{\"routes\":[\"ITEMS\"]}";
            return "{\"rules\":[{\"kind\":\"EVENT\",\"contains\":\"采购\",\"priority\":\"HIGH\"}]}";
        }).items();
        require(describedCalls[0] == 2 && described.withoutApplications().rules().getFirst().contains().equals("采购")
                && described.apply(item(OTHER, "报销")).priority() == ItemRules.Priority.LOW, "descriptive request stays general");
        var separateRequests = new int[1];
        var newTitles = InstructionPlan.model("example", title + "，把协作样例的报销标题加上日期", snapshot(both, APPS), payload -> {
            var input = payload.getJSONArray("messages").getJSONObject(1).getString("content");
            String topic = separateRequests[0]++ == 0 ? "审批" : "报销";
            require(input.contains(topic) && !input.contains(topic.equals("审批") ? "报销" : "审批")
                    && !input.contains("钉钉") && !input.contains("协作样例") && !input.contains(DING) && !input.contains(OTHER),
                    "each scoped model call sees only its own app topic and no local app catalog");
            String action = topic.equals("审批") ? ",{\"contains\":\"审批\",\"reminderMinutes\":0}" : "";
            String priority = topic.equals("审批") ? "HIGH" : "LOW";
            return "{\"rules\":[{\"contains\":\"" + topic + "\",\"priority\":\"" + priority + "\"}" + action
                    + ",{\"contains\":\"" + topic + "\",\"title\":\"{date} · {title}\"}]}";
        }).items();
        require(separateRequests[0] == 2 && newTitles.apply(item(DING, "审批")).title().startsWith(DAY.toString())
                && newTitles.apply(item(OTHER, "报销")).title().startsWith(DAY.toString()), "combine two private model results in one preview");
        System.out.println("PASS app-specific local rules, ambiguous and absent targets, scoped model fallback, protected settings");
    }

    private static InstructionPlan.Snapshot snapshot(ItemRules items, Map<String, String> apps) {
        return new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), items,
                InstructionMemory.empty().remember("私有记忆样例", "已设置")).withApplications(apps);
    }

    private static ItemRules.Facts item(String id, String original) {
        return new ItemRules.Facts(Intake.Kind.OTHER, "一条事项", "", Set.of(ItemRules.Source.APP), DAY,
                Map.of(AgendaSource.applicationKey(id), List.of(original)));
    }

    private static void rejected(String text, Throwing action) throws Exception {
        try {
            action.run();
            throw new AssertionError("missing rejection: " + text);
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains(text), "unexpected error: " + expected.getMessage());
        }
    }

    @FunctionalInterface private interface Throwing { void run() throws Exception; }
    private static void require(boolean valid, String detail) { if (!valid) throw new AssertionError(detail); }
}
