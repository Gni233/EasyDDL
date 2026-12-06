package app.easyddl.core;

import java.util.List;
import java.util.Map;
import java.util.EnumSet;
import java.util.Set;

public final class SourceCoverageCases {
    public static void main(String[] args) {
        var phase = GitHubSyncSession.Phase.SIGN_IN;
        require(!SourceCoverage.recoveryAvailable(new GitHubSyncSession.Status(phase, 0, false, false, false))
                        && SourceCoverage.recoveryAvailable(new GitHubSyncSession.Status(phase, 10, true, false, false)),
                "local connection recovery remains available after disconnecting a previously restored workspace");
        require(SourceCoverage.notificationEvidence(0, 0, Long::toString).equals("尚未读到可筛选的通知")
                        && SourceCoverage.notificationEvidence(10, 0, Long::toString).equals(SourceCoverage.READABLE_NOTICE)
                        && SourceCoverage.notificationEvidence(-12, 11, Long::toString).equals("最近通知没有可读正文")
                        && SourceCoverage.notificationEvidence(13, 13, Long::toString).equals("最近收录 13"),
                "permission, observed payload and admitted items are represented by different evidence");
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
        var qqRoutes = SourceCoverage.namedChatRoutes(rule, qq);
        require(qq.kind() == Intake.Kind.EVENT && !qqRoutes.isEmpty() && qqRoutes.stream().allMatch(route -> route.kinds().contains(Intake.Kind.EVENT)),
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
        verifyDeviceRecovery();
        System.out.println("PASS exact source diagnostics and bounded recovery with exact source, category and scope");
    }

    private static void verifyDeviceRecovery() {
        var defaults = Intake.Rule.defaults();
        require(SourceCoverage.recoveryTargets(defaults, provider -> true, (source, route) -> true).isEmpty()
                && SourceCoverage.recoveryTargets(Intake.interpret("提前两小时提醒", defaults),
                provider -> true, (source, route) -> true).isEmpty(), "default sources and reminder edits give no recovery prompts");
        var initial = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var course = InstructionPlan.local("只汇入国科大在线作业", initial).prepare().rule();
        var legacy = course.withCourseProviders(Set.of(CourseLinks.Provider.CHAOXING));
        require(legacy.courseHomework(CourseLinks.Provider.CHAOXING)
                && SourceCoverage.recoveryTargets(legacy, provider -> true, (source, route) -> true).isEmpty()
                && SourceCoverage.restoredCourseProvider(legacy, Set.of(ItemRules.Source.CHAOXING)) == null
                && NotificationReplay.scope(legacy, Intake.Source.CHAOXING).isEmpty(),
                "a saved Chaoxing rule is readable and offers no login, restoration or toast intake while paused");
        require(CourseLinks.ACTIVE_PROVIDERS.equals(List.of(CourseLinks.Provider.UCAS))
                && IntakeConnections.afterConfirmation(defaults, course, "汇入国科大在线作业").course() == IntakeConnections.Course.UCAS,
                "UCAS remains available for course intake");
        var qq = new ChatGroups.Addition(Intake.Source.QQ, List.of("设备协作"),
                new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("维护")));
        var wechat = new ChatGroups.Addition(Intake.Source.WECHAT, List.of("本学期光学", "实验组"),
                new Intake.Scope(EnumSet.of(Intake.Kind.HOMEWORK), List.of("光学")));
        var all = course.withChatAdditions(List.of(qq, wechat));
        var stopped = new ChatGroups.StopTarget(qq, "设备协作").applyTo(all);
        require(SourceCoverage.recoveryTargets(stopped, provider -> true, (source, route) -> true)
                .equals(Set.of(SourceCoverage.Target.UCAS, SourceCoverage.Target.WECHAT)),
                "only the specified course platform and active chat platform prompt, with one count for multiple groups");
        require(SourceCoverage.recoveryTargets(stopped, provider -> false, (source, route) -> true)
                .equals(Set.of(SourceCoverage.Target.WECHAT)), "a local course connection clears that prompt");
        require(SourceCoverage.recoveryTargets(stopped, provider -> false, (source, route) -> false).isEmpty(),
                "already connected sources need no follow-up");
        var notify = SourceCoverage.Named.chatNotifications(Intake.Source.WECHAT);
        var request = NotificationReplay.NamedRequest.begin(notify, stopped, Map.of(), 100);
        require(request != null && request.matches(stopped, Map.of())
                && !request.matches(stopped.withChatAdditions(List.of()), Map.of())
                && !notify.key().equals(new SourceCoverage.Named(Intake.Source.WECHAT, "实验组", "实验组").key()),
                "an authorized platform retry survives device state changes and expires when its rule is stopped");
        require(SourceCoverage.restoredCourseProvider(stopped, Set.of(ItemRules.Source.CHAOXING)) == CourseLinks.Provider.UCAS
                && SourceCoverage.restoredCourseProvider(stopped, Set.of(ItemRules.Source.WECHAT)) == null,
                "only a restored platform receipt plus a known provider offers an in-app course link");
        var unnamedCourse = new Intake.Rule(EnumSet.of(Intake.Source.CHAOXING),
                EnumSet.of(Intake.Kind.HOMEWORK), 24, true, List.of());
        require(SourceCoverage.recoveryTargets(unnamedCourse, provider -> true, (source, route) -> true)
                .equals(Set.of(SourceCoverage.Target.COURSES)), "an unspecified course platform is one choice");
        var currentTerm = Intake.interpret("只汇入本学期 QQ 课程群作业", defaults);
        require(SourceCoverage.recoveryTargets(currentTerm, provider -> true, (source, route) -> true)
                .equals(Set.of(SourceCoverage.Target.QQ, SourceCoverage.Target.UCAS)), "automatic term matching needs the configured catalog");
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
