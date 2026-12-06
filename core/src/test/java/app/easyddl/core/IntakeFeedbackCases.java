package app.easyddl.core;

import java.nio.file.Files;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

public final class IntakeFeedbackCases {
    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("intake-feedback-case-");
        try {
            verify(directory);
        } finally {
            Files.deleteIfExists(directory.resolve("intake-feedback.txt"));
            Files.delete(directory);
        }
        System.out.println("PASS live intake feedback, distinct-item threshold, selective rule preview, deduplication and stale scope protection");
    }

    private static void verify(java.nio.file.Path directory) throws Exception {
        long now = System.currentTimeMillis();
        var zone = ZoneId.of("Asia/Shanghai");
        var types = EnumSet.of(Intake.Kind.EVENT);
        var learned = List.of("校内", "竞赛");
        var scope = new Intake.Scope(types, learned, List.of("广告"), List.of(), false, true);
        var binding = new AppNotice.Binding("fixture.app", "验证应用", scope);
        var apps = Map.of(binding.identity(), binding);
        var start = Intake.interpret("汇入QQ本学期课程群的作业和报名，微信的报名", Intake.Rule.defaults());
        var before = new InstructionPlan.Snapshot(start, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var input = ApplicationIntake.input("QQ 群「活动组」和微信群「活动组」的报名都收，同时包含校内和竞赛，排除广告", List.of());
        var rules = AppNotice.localCombined(input.local(), before, List.of()).plan().prepare().rule();
        for (int index = 0; index < 10; index++) {
            observeApp(directory, binding, rules, notice("校内讲座", "one"), now - 100 + index, now, zone);
        }
        observeApp(directory, binding, rules, notice("校内广告", "excluded"), now - 50, now, zone);
        observeApp(directory, binding, rules, notice("校内招聘", "two"), now - 40, now, zone);
        require(IntakeFeedback.suggestion(directory, rules, apps, now) == null, "duplicates and exclusions do not count");
        observeApp(directory, binding, rules, notice("校内分享", "three"), now - 30, now, zone);
        var appSuggestion = IntakeFeedback.suggestion(directory, rules, apps, now);
        require(appSuggestion != null && appSuggestion.application() && appSuggestion.message().contains("近期三条报名都缺少「竞赛」"),
                "three distinct actual admission decisions surface a precise reason");
        var change = appSuggestion.applicationChange(apps, rules);
        require(change != null && !change.after().scope().requireAllKeywords() && change.after().scope().keywords().equals(learned)
                && change.after().scope().excludedKeywords().equals(List.of("广告")), "preview preserves words and exclusions");
        require(appSuggestion.applicationChange(Map.of(binding.identity(), change.after()), rules) == null
                && IntakeFeedback.suggestion(directory, rules, Map.of(binding.identity(), change.after()), now) == null,
                "an already changed binding cannot use the old suggestion");
        require(!IntakeFeedback.keep(directory.resolve("absent"), appSuggestion, now - 29), "a storage failure does not confirm the choice");
        require(IntakeFeedback.keep(directory, appSuggestion, now - 29)
                && IntakeFeedback.suggestion(directory, rules, apps, now) == null,
                "keeping the rule hides the old suggestion after rereading the persisted state");
        observeApp(directory, binding, rules, notice("校内讲座", "one"), now - 28, now, zone);
        observeApp(directory, binding, rules, notice("校内延迟历史", "held-history"), now - 35, now, zone);
        observeApp(directory, binding, rules, notice("校内会议", "new-one"), now - 26, now, zone);
        observeApp(directory, binding, rules, notice("校内演示", "new-two"), now - 25, now, zone);
        require(IntakeFeedback.suggestion(directory, rules, apps, now) == null,
                "old evidence, replays and duplicates cannot combine with two fresh observations");
        observeApp(directory, binding, rules, notice("校内报名", "new-three"), now - 24, now, zone);
        require(IntakeFeedback.suggestion(directory, rules, apps, now) != null, "three fresh observations can raise the same review again");
        observeApp(directory, binding, rules, notice("校内竞赛演示", "matched"), now - 20, now, zone);
        require(IntakeFeedback.suggestion(directory, rules, apps, now) == null, "a current success resets the streak");

        var qq = Intake.Source.QQ;
        var wx = Intake.Source.WECHAT;
        for (int index = 0; index < 3; index++) {
            String text = notice("竞赛讲座" + index, "group" + index);
            long at = now - 12 + index;
            var candidate = Intake.parse(qq, "活动组", text, at, zone, null);
            IntakeFeedback.observe(directory, IntakeFeedback.chat(rules, qq, "活动组", candidate, "活动组", text, false, at), now);
            if (index < 2) IntakeFeedback.observe(directory,
                    IntakeFeedback.chat(rules, wx, "活动组", candidate, "活动组", text, false, at), now);
            IntakeFeedback.observe(directory, IntakeFeedback.chat(rules, qq, "无关群", candidate, "无关群", text, false, at), now);
        }
        var groupSuggestion = IntakeFeedback.suggestion(directory, rules, apps, now);
        require(groupSuggestion != null && !groupSuggestion.application() && groupSuggestion.message().contains("QQ群「活动组」")
                && groupSuggestion.message().contains("缺少「校内」"), "only the exact QQ group has sufficient feedback");
        require(IntakeFeedback.suggestion(directory, rules, apps, new SourceCoverage.Named(wx, "活动组", "活动组"), now) == null
                && IntakeFeedback.suggestion(directory, rules, apps, new SourceCoverage.Named(qq, "活动组", "活动组"), now) != null,
                "exact diagnoses never borrow feedback from the same name on another platform");
        var existing = new InstructionPlan.Snapshot(rules, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var plan = groupSuggestion.groupPlan(existing);
        require(plan != null && plan.before().equals(existing), "feedback uses the regular preview and apply path");
        var revised = plan.prepare().rule();
        require(revised.chatRoutes(qq, "活动组").stream().anyMatch(route -> route.accepts(qq, Intake.Kind.EVENT, "活动组", "竞赛报名"))
                && revised.chatRoutes(qq, "活动组").stream().anyMatch(Intake.Rule::currentQqCourses)
                && revised.chatRoutes(wx, "活动组").equals(rules.chatRoutes(wx, "活动组")), "only the desired group/category is revised");
        require(IntakeFeedback.keep(directory, groupSuggestion, now - 9)
                && IntakeFeedback.suggestion(directory, rules, apps, now) == null, "retaining the QQ rule settles only this group suggestion");
        String wxText = notice("竞赛分享", "new-wx");
        var wxCandidate = Intake.parse(wx, "活动组", wxText, now - 8, zone, null);
        IntakeFeedback.observe(directory, IntakeFeedback.chat(rules, wx, "活动组", wxCandidate, "活动组", wxText, false, now - 8), now);
        var nextGroup = IntakeFeedback.suggestion(directory, rules, apps, now);
        require(nextGroup != null && nextGroup.message().contains("微信群「活动组」"), "retaining the QQ scope still leaves WeChat evidence actionable");
        require(IntakeFeedback.suggestion(directory, rules, apps, now + java.time.Duration.ofDays(8).toMillis()) == null,
                "observations expire after one week");
        String saved = Files.readString(directory.resolve("intake-feedback.txt"));
        require(saved.contains("keep\t") && !saved.contains("讲座") && !saved.contains("活动组") && !saved.contains("fixture.app") && !saved.contains("https://"),
                "the evidence file only retains digests and timestamps");
    }

    private static void observeApp(java.nio.file.Path directory, AppNotice.Binding binding, Intake.Rule rule, String text,
                                   long at, long now, ZoneId zone) {
        var match = binding.probe(binding.label(), text, at, zone, rule.excludedKeywords());
        IntakeFeedback.observe(directory, IntakeFeedback.application(binding, rule, match, binding.label(), text, at), now);
    }

    private static String notice(String title, String key) {
        return "报名：" + title + "\n报名截止：明天 20:00\n报名入口：https://example.org/forms/" + key;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
