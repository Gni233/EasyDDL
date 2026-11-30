package app.luohui.core;

import java.util.List;
import java.util.Map;
import java.util.EnumSet;

public final class SourceCoverageCases {
    public static void main(String[] args) {
        var rule = Intake.interpret("汇入 QQ 的报名，微信的报名", Intake.Rule.defaults());
        var before = new InstructionPlan.Snapshot(rule, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var input = ApplicationIntake.input("QQ 群「学校活动」和微信群「学校活动」的报名都收，排除广告", List.of());
        rule = AppNotice.localCombined(input.local(), before, List.of()).plan().prepare().rule();
        var apps = Map.of("fixture.office", "钉钉", "fixture.enter", "钉钉企业版", "fixture.other", "活动事务");
        var feeds = List.of("https://example.org/lab", "https://example.org/news");
        var qq = SourceCoverage.named("QQ 群「学校活动」最近怎么没收到报名？", apps, feeds, rule);
        var wx = SourceCoverage.named("微信群『学校活动』最近一次什么时候收到通知？", apps, feeds, rule);
        require(qq != null && qq.source() == Intake.Source.QQ && qq.key().equals(AgendaSource.groupKey(Intake.Source.QQ, "学校活动")), "exact QQ group");
        require(wx != null && wx.source() == Intake.Source.WECHAT && !wx.key().equals(qq.key()), "similarly named WeChat group stays separate");
        var unquoted = SourceCoverage.named("QQ学校活动最近怎么变少了？", apps, feeds, rule);
        require(unquoted.key().equals(qq.key()) && unquoted.kind() == null, "a configured unquoted name identifies the group without adding an item type");
        require(qq.kind() == Intake.Kind.EVENT && SourceCoverage.namedChatRoutes(rule, qq).stream().allMatch(route -> route.kinds().contains(Intake.Kind.EVENT)),
                "a question about registration focuses on registration routes");
        expectAmbiguous("学校活动最近怎么少了？", apps, feeds, rule);
        expectAmbiguous("钉钉和活动事务最近怎么没收到消息？", apps, feeds, rule);
        var app = SourceCoverage.named("为什么没收到钉钉企业版的报名？", apps, feeds, rule);
        require(app != null && app.identity().equals("fixture.enter") && app.key().equals(AgendaSource.applicationKey("fixture.enter")),
                "the longest overlapping label is resolved");
        var explicit = SourceCoverage.named("应用「fixture.office」上次什么时候读到通知？", apps, feeds, rule);
        require(explicit != null && explicit.label().equals("钉钉"), "the literal application ID works");
        expectAmbiguous("应用「钉钉」为什么没收到通知？", Map.of("fixture.one", "钉钉", "fixture.two", "钉钉"), feeds, rule);
        var site = SourceCoverage.named("网页「example.org/lab」汇入状态", apps, feeds, rule);
        require(site != null && site.identity().equals(feeds.getFirst()) && site.key().equals(AgendaSource.websiteKey(feeds.getFirst())), "a site's exact source receipt");
        var byAddress = SourceCoverage.named("https://example.org/news 最近怎么没收到通知？", apps, feeds, rule);
        require(byAddress != null && byAddress.identity().equals(feeds.getLast()), "the explicit URL resolves to its own feed");
        var newApp = SourceCoverage.named("应用「新应用」汇入状态", apps, feeds, rule);
        require(newApp != null && newApp.identity().isEmpty() && newApp.key().isEmpty(), "an explicit unknown app does not inherit another binding");
        require(SourceCoverage.named("看看最近钉钉收到的资料", apps, feeds, rule) == null
                && SourceCoverage.named("汇入钉钉的报名", apps, feeds, rule) == null
                && SourceCoverage.named("QQ 群「学校活动」怎么没收到报名，顺便关闭汇入", apps, feeds, rule) == null
                && SourceCoverage.read("QQ汇入状态") != null, "agenda, writes and platform-wide status retain their own entry points");
        require(SourceCoverage.retained(12, value -> "发送样例").contains("发送时间") && SourceCoverage.retained(0, Long::toString).contains("暂无"),
                "stored originals do not imply that the client has read every message");
        var binding = new AppNotice.Binding(app.identity(), app.label(), new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("学校")));
        var bound = Map.of(app.identity(), binding);
        long then = 500L;
        var request = NotificationReplay.NamedRequest.begin(app, rule, bound, then);
        require(request != null && request.matches(rule, bound) && !request.matches(rule, Map.of()), "app continuation needs its own active binding");
        var changed = new AppNotice.Binding(binding.identity(), binding.label(), new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("实习")));
        require(!request.matches(rule, Map.of(changed.identity(), changed)), "changing a keyword invalidates the waiting request");
        require(NotificationReplay.NamedRequest.begin(new SourceCoverage.Named(Intake.Source.APP, app.identity(), app.label(), Intake.Kind.REFERENCE),
                rule, bound, then) == null, "a missing category cannot open a permission request");
        require(request.remaining(then - 1) == 0 && request.remaining(then + NotificationReplay.REQUEST_LIFETIME - 1) == 1
                && request.remaining(then + NotificationReplay.REQUEST_LIFETIME) == 0, "permission continuation expires without a grace race");
        var groupRequest = NotificationReplay.NamedRequest.begin(qq, rule, bound, then);
        require(groupRequest != null && groupRequest.matches(rule, Map.of()), "an unrelated application change cannot cancel the selected QQ group");
        require(!groupRequest.scope().equals(NotificationReplay.NamedRequest.begin(wx, rule, bound, then).scope()),
                "authorization of another platform's identically named group cannot resume the current scope");
        var original = new AgendaSelection.Ref(1, "first receipt");
        var removed = new AgendaSelection.Ref(2, "removed receipt");
        var merged = new AgendaSelection.Ref(3, "second receipt");
        var recovery = new AgendaSelection(List.of(original, removed, merged));
        require(recovery.targets(ref -> ref.equals(removed) ? null : ref.at(3), AgendaSelection.Ref::id)
                        .equals(List.of(original.at(3))),
                "a recovery view omits a deleted receipt and deduplicates by its current item ID");
        System.out.println("PASS exact source diagnostics and bounded recovery with exact source, category and scope");
    }

    private static void expectAmbiguous(String input, Map<String, String> apps, List<String> feeds, Intake.Rule rule) {
        try { SourceCoverage.named(input, apps, feeds, rule); }
        catch (IllegalArgumentException ambiguous) { return; }
        throw new AssertionError("ambiguous diagnosis must be resolved explicitly: " + input);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
