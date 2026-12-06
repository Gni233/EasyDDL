package app.easyddl.core;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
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
        preservesUnchangedAppOrder();
        matchesOneVerifiedOriginal();
        compilesOriginalTextActions();
        keepsDeadlineRequestsWithTheirApplication();
        System.out.println("PASS app-specific local rules, ambiguous and absent targets, scoped model fallback, protected settings and order");
    }

    private static void preservesUnchangedAppOrder() {
        var initial = snapshot(ItemRules.empty(), APPS);
        var high = InstructionPlan.local("把钉钉的审批放前面", initial).items();
        var order = InstructionPlan.local("把 " + OTHER + " 的审批放后面", snapshot(high, APPS)).items();
        var joined = new ItemRules.Facts(Intake.Kind.OTHER, "合并的审批", "", Set.of(ItemRules.Source.APP), DAY,
                Map.of(AgendaSource.applicationKey(DING), List.of("原应用审批"), AgendaSource.applicationKey(OTHER), List.of("另一应用审批")));
        require(order.apply(joined).priority() == ItemRules.Priority.LOW, "the later application rule has precedence on the merged item");

        var reminded = InstructionPlan.local("把钉钉的审批通知提前半小时提醒", snapshot(order, APPS)).items();
        require(reminded.rules().subList(0, 2).equals(order.rules()) && reminded.apply(joined).priority() == ItemRules.Priority.LOW
                && reminded.reminderMinutes(joined, 60) == 30, "adding a reminder preserves both original priority actions and their sequence");
        String preview = reminded.preview(order, Stream.of(new ItemRules.PreviewItem(joined, joined, null)));
        require(preview.startsWith("新增  钉钉 · 包含「审批」 → 提前 30 分钟提醒") && !preview.contains("执行顺序")
                && !preview.contains("协作样例") && preview.contains("默认提醒 → 提前 30 分钟提醒"), "preview describes only the actual added reminder");
        var restored = InstructionPlan.local("恢复钉钉的审批默认提醒", snapshot(reminded, APPS)).items();
        require(restored.equals(order) && restored.reminderMinutes(joined, 60) == 60, "deletion restores prior actions and fallback");

        var otherReminder = InstructionPlan.local("把协作样例的审批通知提前两小时提醒", snapshot(order, APPS)).items();
        var newReminder = InstructionPlan.local("把钉钉的审批通知提前半小时提醒", snapshot(otherReminder, APPS)).items();
        require(newReminder.rules().subList(0, otherReminder.rules().size()).equals(otherReminder.rules())
                && newReminder.reminderMinutes(joined, 60) == 30, "a new overlapping action keeps its intended later precedence");
        var previousReminder = InstructionPlan.local("恢复钉钉的审批默认提醒", snapshot(newReminder, APPS)).items();
        require(previousReminder.equals(otherReminder) && previousReminder.reminderMinutes(joined, 60) == 120,
                "deletion reveals the preceding independent action again");

        var modified = InstructionPlan.local("把钉钉的审批改为普通排序", snapshot(restored, APPS)).items();
        require(modified.rules().get(1).equals(order.rules().get(1)) && modified.apply(joined).priority() == ItemRules.Priority.LOW
                && modified.apply(item(DING, "审批")).priority() == ItemRules.Priority.NORMAL, "unambiguous existing action is corrected in place");

        var ding = order.rules().get(0).application();
        var other = order.rules().get(1).application();
        var combined = new ItemRules.Rule(null, ItemRules.Source.APP, "审批", null, "本应用 · {title}", ItemRules.Priority.HIGH, "", null, ding);
        var separate = new ItemRules.Rule(null, ItemRules.Source.APP, "审批", null, "另一应用 · {title}", ItemRules.Priority.LOW, "", null, other);
        var old = new ItemRules(List.of(combined, separate));
        var split = InstructionPlan.local("把钉钉的审批放后面", snapshot(old, APPS)).items();
        require(split.apply(joined).title().equals("另一应用 · 合并的审批")
                && split.apply(item(DING, "审批")).title().equals("本应用 · 一条事项") && split.rules().size() == 2,
                "splitting a changed priority from an unchanged title retains the title position and rule budget");

        var general = new ItemRules.Rule(null, ItemRules.Source.APP, "", null, "", ItemRules.Priority.NORMAL, "", null, ding);
        var interleaved = new ItemRules(List.of(combined, separate, general));
        var local = interleaved.forApplication(DING).rules();
        var reordered = interleaved.withApplication(ding, new ItemRules(List.of(local.get(1), local.get(0))));
        require(interleaved.apply(item(DING, "审批")).priority() == ItemRules.Priority.NORMAL
                && reordered.apply(item(DING, "审批")).priority() == ItemRules.Priority.HIGH && reordered.rules().contains(separate),
                "explicit reordered conflicts still apply in the projected application's order");
    }

    private static InstructionPlan.Snapshot snapshot(ItemRules items, Map<String, String> apps) {
        return new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), items,
                InstructionMemory.empty().remember("私有记忆样例", "已设置")).withApplications(apps);
    }

    private static void matchesOneVerifiedOriginal() throws Exception {
        var previous = InstructionPlan.local("把钉钉的审批排后面，把协作样例的审批排后面", snapshot(ItemRules.empty(), APPS)).items();
        var ding = AppAgenda.application(DING, "钉钉");
        var filter = new ItemRules.OriginalText(List.of("校内", "竞赛"), List.of("广告"));
        var compound = new ItemRules.Rule(Intake.Kind.OTHER, null, "审批", null, "核对：{title}", ItemRules.Priority.HIGH, "", 30, null, filter);
        var rules = previous.withApplication(ding, new ItemRules(List.of(previous.forApplication(DING).rules().getFirst(), compound)));
        require(rules.rules().subList(0, 2).equals(previous.rules()) && rules.rules().getLast().originalText().equals(filter),
                "add a compound action without moving existing application actions");
        var allowed = item(DING, "请处理校内竞赛审批");
        var partial = item(DING, "请处理校内审批");
        var blocked = item(DING, "校内竞赛审批中含广告");
        var split = new ItemRules.Facts(Intake.Kind.OTHER, "合并事项", "竞赛", Set.of(ItemRules.Source.APP), DAY,
                Map.of(ding.key(), List.of("校内审批", "竞赛审批")));
        var differentTopic = new ItemRules.Facts(Intake.Kind.OTHER, "审批", "", Set.of(ItemRules.Source.APP), DAY,
                Map.of(ding.key(), List.of("校内竞赛", "审批")));
        var otherApp = new ItemRules.Facts(Intake.Kind.OTHER, "审批", "竞赛", Set.of(ItemRules.Source.APP), DAY,
                Map.of(ding.key(), List.of("校内审批"), AgendaSource.applicationKey(OTHER), List.of("校内竞赛审批")));
        var remoteSummary = new ItemRules.Facts(Intake.Kind.OTHER, "校内竞赛审批", "", Set.of(ItemRules.Source.APP), DAY);
        var positiveAndAd = new ItemRules.Facts(Intake.Kind.OTHER, "审批", "", Set.of(ItemRules.Source.APP), DAY,
                Map.of(ding.key(), List.of("校内竞赛审批", "另一条含广告")));
        for (var rejected : List.of(partial, blocked, split, differentTopic, otherApp, remoteSummary)) {
            require(rules.apply(rejected).equals(previous.apply(rejected)), "other originals and merged item fields cannot supply the condition");
        }
        require(rules.apply(allowed).equals(new ItemRules.Display("核对：一条事项", ItemRules.Priority.HIGH, 30))
                        && rules.apply(positiveAndAd).priority() == ItemRules.Priority.HIGH,
                "the required and excluded words are evaluated within the one original that triggers the actions");
        String preview = rules.preview(previous, Stream.of(new ItemRules.PreviewItem(allowed, allowed, 90),
                new ItemRules.PreviewItem(split, split, null)));
        require(preview.contains("同一条原文同时包含「审批」「校内」「竞赛」，不含「广告」") && preview.contains("待办示例")
                        && preview.contains("核对：一条事项") && !preview.contains("合并事项") && !preview.contains("默认提醒 →"),
                "preview gives the complete predicate and sample while retaining a manual reminder");

        var adjusted = InstructionPlan.local("把钉钉的审批放前面", snapshot(rules, APPS)).items();
        require(adjusted.rules().getLast().originalText().equals(filter) && adjusted.apply(allowed).title().equals("核对：一条事项")
                        && adjusted.rules().get(1).equals(previous.rules().get(1)), "an edit to a single-word scope preserves the compound rule");
        var saved = ItemRules.response(rules.json().toString());
        require(saved.equals(rules), "bound compound rule persists without reinterpretation");
        var projected = rules.forApplication(DING);
        require(ItemRules.applicationResponse(projected.json().toString()).equals(projected)
                        && !projected.rules().getLast().matches(allowed), "application projection alone grants no matching scope");
        rejected("绑定明确", () -> ItemRules.response(projected.json().toString()));
        rejected("绑定明确", () -> ItemRules.applicationResponse(rules.json().toString()));
        rejected("同时要求", () -> new ItemRules.OriginalText(List.of("ＡＰＩ"), List.of("api")));
        rejected("1 至 24", () -> new ItemRules.OriginalText(List.of(" "), List.of("广告")));
        rejected("原文关键词", () -> ItemRules.applicationResponse("{\"rules\":[{\"priority\":\"HIGH\",\"originalText\":{\"all\":[1]}}]}"));
        rejected("保留已确认", () -> InstructionPlan.model("fixture", "把钉钉的审批标题加日期", snapshot(rules, APPS),
                ignored -> "{\"rules\":[{\"contains\":\"审批\",\"title\":\"{date} {title}\"}]}"));
    }

    private static void compilesOriginalTextActions() throws Exception {
        String instruction = "钉钉审批原文同时有“校内”和“竞赛”、且不含“广告”时排前面，其它仍按原规则";
        var previous = InstructionPlan.local("把钉钉的审批排后面，把协作样例的审批提前两小时提醒", snapshot(ItemRules.empty(), APPS)).items();
        var before = snapshot(previous, APPS);
        require(InstructionPlan.applicationItemRule(instruction, before), "both native intake entry points route the full compound phrase");
        require(!InstructionPlan.applicationItemRule("把标题带「原文涉及」的报名排前面", before),
                "a quoted example in a generic heading is not an application-original condition");
        var local = InstructionPlan.local(instruction, before);
        require(local.before().equals(before) && local.intake() == null && local.items().rules().subList(0, 2).equals(previous.rules())
                        && local.items().rules().getLast().originalText().equals(new ItemRules.OriginalText(List.of("校内", "竞赛"), List.of("广告"))),
                "natural command preserves other rules and proposes one app-bound condition before any commit");
        var model = InstructionPlan.model("fixture", instruction, before, ignored -> {
            throw new AssertionError("a recognizable compound priority needs no model");
        });
        require(model.items().equals(local.items()) && model.items().apply(item(DING, "校内竞赛审批")).priority() == ItemRules.Priority.HIGH
                        && model.items().apply(item(DING, "校内竞赛审批广告")).priority() == ItemRules.Priority.LOW,
                "local and model-enabled entry points agree on positive and excluded examples");
        var same = InstructionPlan.local("把应用‘钉钉’的审批原文同时包含 ‘竞赛’ 和 “校内”，且不含「广告」的事项排前面",
                snapshot(local.items(), APPS)).items();
        require(same.equals(local.items()),
                "quote style, app label and set order do not create additional scopes");
        var reminded = InstructionPlan.local("钉钉的审批原文同时有「校内」和「竞赛」、排除‘广告’时提前半小时提醒",
                snapshot(local.items(), APPS)).items();
        require(reminded.reminderMinutes(item(DING, "校内竞赛审批"), 90) == 30 && reminded.reminderMinutes(item(DING, "校内审批"), 90) == 90,
                "fixed reminder consumes the same compound scope");
        var muted = InstructionPlan.local("钉钉审批原文同时有「校内」且有「竞赛」、不含「广告」时不再提醒", snapshot(reminded, APPS)).items();
        require(muted.reminderMinutes(item(DING, "校内竞赛审批"), 90) == 0,
                "an explicitly named fixed mute remains local");
        var reset = InstructionPlan.local("钉钉审批原文同时有「校内」和「竞赛」、不含「广告」时恢复默认提醒", snapshot(muted, APPS)).items();
        require(reset.equals(local.items()), "resetting the exact conditional reminder leaves earlier rules intact");
        var continued = InstructionPlan.local("钉钉的审批原文同时有「校内」和「竞赛」，且不含「广告」，排前面", before).items();
        require(continued.equals(local.items()), "a separate punctuation mark before a recognized action is still part of the same app rule");

        String conditional = "钉钉的审批原文同时有‘校内’和‘竞赛’且不含“广告”时把标题改为突出日期的方式";
        var current = snapshot(reminded, APPS);
        String scope = "\"contains\":\"审批\",\"originalText\":{\"all\":[\"校内\",\"竞赛\"],\"none\":[\"广告\"]}";
        String rule = "{" + scope + ",\"title\":\"{date} · {title}\"}";
        var compiled = InstructionPlan.model("fixture", conditional, current, payload -> {
            String content = payload.getJSONArray("messages").getJSONObject(1).getString("content");
            var user = new JSONObject(content);
            var confirmed = user.getJSONObject("confirmedScope");
            require(user.getString("actionField").equals("title") && confirmed.getString("contains").equals("审批")
                            && confirmed.getJSONObject("originalText").getJSONArray("all").length() == 2
                            && !content.contains(DING) && !content.contains(OTHER) && !content.contains("钉钉") && !content.contains("私有记忆"),
                    "fallback receives only definitive local conditions and requested action");
            return "{\"rules\":[" + rule + "]}";
        }).items();
        var sample = item(DING, "校内竞赛审批");
        require(compiled.apply(sample).equals(new ItemRules.Display(DAY + " · 一条事项", ItemRules.Priority.HIGH, 30))
                        && compiled.apply(item(OTHER, "校内竞赛审批")).equals(reminded.apply(item(OTHER, "校内竞赛审批"))),
                "model inserts only the requested title action and keeps prior priority and reminders");

        for (String invalid : List.of(rule.replace(",\"竞赛\"", ""), rule.replace("\"none\":[\"广告\"]", "\"none\":[]"),
                rule.replace("\"all\":[\"校内\",\"竞赛\"],\"none\":[\"广告\"]", "\"all\":[\"广告\"],\"none\":[\"校内\",\"竞赛\"]"),
                rule.replace("\"contains\":\"审批\",", ""), rule.replace("\"title\":", "\"priority\":\"HIGH\",\"title\":"),
                rule.replace("\"title\":", "\"source\":\"APP\",\"application\":{\"key\":\"" + AgendaSource.applicationKey(OTHER) + "\",\"label\":\"别的应用\"},\"title\":"),
                rule + ",{\"title\":\"{title}\"}", rule + "," + rule)) {
            rejected("", () -> InstructionPlan.model("fixture", conditional, current, ignored -> "{\"rules\":[" + invalid + "]}"));
        }
        rejected("已接入", () -> InstructionPlan.model("fixture", instruction, snapshot(previous, Map.of()), ignored -> {
            throw new AssertionError("unbound application cannot be inferred by the model");
        }));
        rejected("引号", () -> InstructionPlan.model("fixture", instruction.replace("和“竞赛”", "或“竞赛”"), before, ignored -> {
            throw new AssertionError("unclear conditions cannot be simplified by a model");
        }));
    }

    private static ItemRules.Facts item(String id, String original) {
        return new ItemRules.Facts(Intake.Kind.OTHER, "一条事项", "", Set.of(ItemRules.Source.APP), DAY,
                Map.of(AgendaSource.applicationKey(id), List.of(original)));
    }

    private static void keepsDeadlineRequestsWithTheirApplication() throws Exception {
        var other = InstructionPlan.local("把协作样例的审批排前面", snapshot(ItemRules.empty(), APPS)).items();
        var prior = other.withApplication(AppAgenda.application(DING, "钉钉"), ItemRules.response("""
                {"rules":[{"contains":"审批","title":"审批 · {title}","priority":"HIGH","reminderMinutes":30}]}
                """));
        var before = snapshot(prior, APPS);
        String natural = "钉钉的审批通知中『有效期至』后是截止时间";
        String appKey = AgendaSource.applicationKey(DING);
        for (String request : List.of(natural, "事项规则：" + natural, natural + "，其它仍按原规则",
                "钉钉的审批通知中，『有效期至』后是截止时间", "钉钉的审批通知的截止提示语是『有效期至』",
                "钉钉的审批截止时间取自原文的『有效期至』", "钉钉的审批通知里‘有效期至’后面的日期作为截止时间")) {
            require(InstructionPlan.applicationItemRule(request, before), "composer selects the already-bound application path");
            var plan = InstructionPlan.local(request, before);
            var items = plan.items();
            require(plan.changesItems() && plan.intake() == null && plan.query() == null && items.rules().subList(0, prior.rules().size()).equals(prior.rules()),
                    "a new marker leaves existing assignments, titles, priority and reminders in place");
            require(items.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "审批：有效期至 12月3日 16:00")
                            .equals(List.of(new ItemRules.DeadlineMarker(ItemRules.Source.APP, "有效期至")))
                    && items.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "签到：有效期至 12月3日 16:00").isEmpty()
                    && items.applicationDeadlineMarkers(Intake.Kind.OTHER, AgendaSource.applicationKey(OTHER), "审批：有效期至 12月3日 16:00").isEmpty(),
                    "only the selected application and notification topic see the label");
            require(InstructionPlan.model("fixture", request, before, ignored -> {
                throw new AssertionError("a confirmed literal does not use the model");
            }).items().equals(items), "configured and unconfigured model paths yield the same draft");
        }
        var approved = InstructionPlan.local(natural, before).items();
        var next = InstructionPlan.local("钉钉的签到通知，在「确认到期」后提取截止时间", snapshot(approved, APPS)).items();
        require(next.rules().getLast().contains().equals("签到") && next.rules().getLast().deadlineMarker().equals("确认到期"),
                "a comma before the literal extraction keeps the app and topic together");
        require(InstructionPlan.local("钉钉签到通知在『确认到期』后找截止", snapshot(approved, APPS)).items().equals(next),
                "attached app shorthand uses the same scope");
        var overwrite = InstructionPlan.local(natural.replace("有效期至", "截止日为"), snapshot(next, APPS)).items();
        require(overwrite.rules().size() == next.rules().size()
                && overwrite.rules().get(prior.rules().size()).deadlineMarker().equals("截止日为")
                && overwrite.rules().getLast().equals(next.rules().getLast()), "editing the same scope replaces the marker in place");
        var everyNotice = InstructionPlan.local("钉钉的通知中「办结日期」后是截止时间", before).items();
        require(everyNotice.rules().getLast().contains().isEmpty() && everyNotice.rules().getLast().application().key().equals(appKey),
                "an explicit application-wide notification rule still has an exact application");
        var filtered = InstructionPlan.local("钉钉审批原文含『校内』且不含『广告』时从『有效期至』提取截止时间", before).items();
        require(filtered.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "校内审批 有效期至 12月3日 16:00").size() == 1
                && filtered.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "审批 有效期至 12月3日 16:00").isEmpty()
                && filtered.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "校内审批 广告 有效期至 12月3日 16:00").isEmpty(),
                "existing compound original conditions guard the selected literal");
        var direct = AppItemRules.read(natural, APPS);
        require(direct != null && direct.identity().equals(DING), "application compilation keeps the exact identity");
        rejected("同名", () -> InstructionPlan.applicationItemRule(natural, snapshot(prior, Map.of(DING, "钉钉", OTHER, "钉钉"))));
        rejected("还没有确认", () -> InstructionPlan.applicationItemRule(natural, snapshot(prior, Map.of())));
        rejected("还没有确认", () -> InstructionPlan.applicationItemRule("钉钉审批企业版的通知里『有效期至』后是截止时间", before));
        rejected("还没有确认", () -> InstructionPlan.model("fixture", natural, snapshot(prior, Map.of()), ignored -> {
            throw new AssertionError("an unconfirmed app cannot reach model routing");
        }));
        rejected("其他事项", () -> InstructionPlan.local(natural.replace("审批", "作业"), before));
        for (String unclear : List.of("钉钉的审批通知，提取截止时间", "钉钉的审批通知中有效期至后是截止时间",
                "钉钉的审批通知中不要在『有效期至』后提取截止时间",
                "钉钉的审批或签到通知中『有效期至』后是截止时间", "钉钉的审批通知中『有效期至』或『最后办理』后是截止时间",
                "钉钉的审批通知中『期』后是截止时间", "钉钉的审批通知中『有效期至』是截止时间")) {
            rejected("引号", () -> InstructionPlan.model("fixture", unclear, before, ignored -> {
                throw new AssertionError("an unclear application label cannot reach model routing");
            }));
        }
        rejected("引号", () -> InstructionPlan.model("fixture", "把协作样例的审批标题加日期，钉钉的审批通知中有效期至后是截止时间",
                before, ignored -> {
            throw new AssertionError("unclear date action is rejected before any adjacent scoped model edits");
        }));

        String homework = "QQ 作业中『交卷最晚』后是截止时间";
        require(!InstructionPlan.applicationItemRule(homework, before)
                && InstructionPlan.local(homework, before).items().rules().getLast().source() == ItemRules.Source.QQ,
                "a supported generic homework label still works locally");
        var generalCalls = new int[1];
        var general = InstructionPlan.model("fixture", "把作业里的『交卷最晚』后面的日期作为截止时间", before, ignored -> {
            if (generalCalls[0]++ == 0) return "{\"routes\":[\"ITEMS\"]}";
            return "{\"rules\":[{\"kind\":\"HOMEWORK\",\"deadlineMarker\":\"交卷最晚\"}]}";
        });
        require(generalCalls[0] == 2 && general.items().hasDeadlineMarker(Intake.Kind.HOMEWORK)
                && general.items().forApplication(OTHER).equals(prior.forApplication(OTHER)), "generic model keeps supported deadlines and unrelated app rules");
        require(!InstructionPlan.applicationItemRule("查看钉钉已截止的审批", before)
                && InstructionPlan.local("查看逾期作业", before).query() != null, "ordinary deadline queries remain queries");
        var queryCalls = new int[1];
        var query = InstructionPlan.model("fixture", "查看已截止的作业", before, ignored -> {
            if (queryCalls[0]++ == 0) return "{\"routes\":[\"QUERY\"]}";
            return "{\"kinds\":[\"HOMEWORK\"],\"sources\":[],\"keywords\":[],\"status\":\"OPEN\",\"period\":\"OVERDUE\",\"dateBy\":\"DEADLINE\"}";
        });
        require(queryCalls[0] == 2 && query.query() != null && !query.changesItems(), "model deadline questions do not alter rules");
        String title = "把钉钉的审批标题写成『截止时间 · {title}』";
        var titled = InstructionPlan.model("fixture", title, before, ignored ->
                "{\"rules\":[{\"contains\":\"审批\",\"title\":\"截止时间 · {title}\",\"priority\":\"HIGH\",\"reminderMinutes\":30}]}");
        require(titled.items().apply(item(DING, "审批")).title().equals("截止时间 · 一条事项")
                && !titled.items().hasDeadlineMarker(Intake.Kind.OTHER), "a quoted title remains literal text");
        var changedPriority = InstructionPlan.local("把钉钉的审批排后面", snapshot(approved, APPS)).items();
        require(changedPriority.applicationDeadlineMarkers(Intake.Kind.OTHER, appKey, "审批 有效期至").size() == 1
                && changedPriority.apply(item(DING, "审批")).priority() == ItemRules.Priority.LOW
                && changedPriority.reminderMinutes(item(DING, "审批"), 90) == 30, "later application edits retain the existing local marker");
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
