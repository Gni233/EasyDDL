package app.luohui.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AppNoticeIntakeCases {
    public static void main(String[] args) throws Exception {
        var requests = AppNotice.requests("汇入钉钉的审批通知，飞书的会议提醒；再接入应用「设计、研发和评审」的资料通知");
        require(requests.stream().map(AppNotice.Request::name).toList().equals(List.of("钉钉", "飞书", "设计、研发和评审")),
                "source boundaries preserve separators inside an installed app name");
        require(requests.stream().map(AppNotice.Request::filters).toList().equals(List.of("审批通知", "会议提醒", "资料通知"))
                && requests.get(2).explicit(), "each source has a distinct requirement");
        var scoped = AppNotice.requests("汇入钉钉的审批通知，排除转发的审批和飞书的会议提醒");
        require(scoped.get(0).filters().equals("审批通知，排除转发的审批") && scoped.get(1).name().equals("飞书"),
                "keep filter clauses with the owning source and recognize a following source joined by 和");
        require(AppNotice.requests("汇入钉钉的审批通知，排除来自广告的消息").size() == 1,
                "scope qualifiers continue the single-app request");
        var lines = AppNotice.requests("汇入钉钉的审批通知，排除转发的审批\n再接入飞书的会议提醒");
        require(lines.size() == 2 && lines.get(0).filters().equals("审批通知，排除转发的审批"),
                "multi-line input does not turn an exclusion into an application");
        require(AppNotice.requests("今天钉钉有哪些审批？").isEmpty(), "queries keep their existing route");

        var kept = new AppNotice.Binding("kept", "本机事项", new Intake.Scope(java.util.EnumSet.of(Intake.Kind.EVENT), List.of()));
        var work = new AppNotice.Draft("approval", "钉钉", requests.get(0).filters(), null);
        var calendar = new AppNotice.Draft("meetings", "飞书", "将组织者发给我的日程列出来", null);
        var modelPrompts = new ArrayList<String>();
        var changes = AppNotice.preview(List.of(work, calendar), draft -> {
            modelPrompts.add(draft.requirement());
            return AppNotice.localScope("会议提醒", draft.currentScope());
        });
        require(modelPrompts.equals(List.of(calendar.requirement())), "the model receives only the unresolved source requirement");
        var next = AppNotice.apply(Map.of(kept.identity(), kept), changes);
        require(next.size() == 3 && next.get("approval").scope().topicKeywords().equals(List.of("审批"))
                        && next.get("meetings").scope().kinds().equals(java.util.Set.of(Intake.Kind.SCHEDULE)) && next.get("kept").equals(kept),
                "one approval saves distinct application scopes alongside unrelated bindings");
        require(AppNotice.decode(AppNotice.encode(next)).equals(next), "batch is durable in the existing binding format");
        require(AppNotice.apply(Map.of("meetings", next.get("meetings")), changes) == null,
                "changed scope prevents the entire draft from being applied");
        require(AppNotice.apply(Map.of(), List.of(changes.get(0), changes.get(0))) == null, "duplicate identities reject the batch");
        try {
            AppNotice.preview(List.of(work, calendar), null);
            throw new AssertionError("unresolved scope must prevent a partial preview");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("飞书"), "name the unresolved application");
        }
        combinedSources(work);
        System.out.println("PASS multi-app intake, scope segmentation, scoped model input and all-or-nothing updates");
    }

    private static void combinedSources(AppNotice.Draft application) {
        var rule = Intake.interpret("汇入微信的资料", Intake.Rule.defaults());
        var before = new InstructionPlan.Snapshot(rule, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var requests = AppNotice.requests("汇入QQ作业，钉钉的审批通知，并且汇入微信的报名");
        require(requests.stream().filter(request -> !request.dedicated()).map(AppNotice.Request::name).toList().equals(List.of("钉钉")),
                "one app can appear between two dedicated source clauses");
        var combined = AppNotice.localCombined(AppNotice.dedicatedInstruction(requests), before, List.of(application));
        var changed = combined.plan().prepare(true).rule();
        require(changed.forSource(Intake.Source.QQ).kinds().equals(java.util.Set.of(Intake.Kind.HOMEWORK))
                && changed.forSource(Intake.Source.WECHAT).kinds().equals(java.util.Set.of(Intake.Kind.EVENT)),
                "both dedicated sources retain different filters");
        var named = AppNotice.requests("汇入钉钉的审批通知和 QQ 群「算法和实验」的作业，以及学习通作业");
        var prepared = AppNotice.localCombined(AppNotice.dedicatedInstruction(named), before, List.of(application)).plan().prepare(true);
        require(prepared.rule().chatRoutes(Intake.Source.QQ,"算法和实验").getFirst().kinds().equals(java.util.Set.of(Intake.Kind.HOMEWORK))
                && prepared.rule().courseHomework(CourseLinks.Provider.CHAOXING)
                && prepared.connections().course() == IntakeConnections.Course.CHAOXING
                && prepared.rule().forSource(Intake.Source.WECHAT).equals(rule.forSource(Intake.Source.WECHAT)),
                "named groups and course login plan preserve unrelated sources");
        var calendar = "https://calendar.example.org/team.ics";
        var web = "https://feed.example.org/releases.atom";
        var feeds = AppNotice.requests("汇入日历 " + calendar + ", 钉钉的审批通知，网页资料 " + web);
        var feedSetup = AppNotice.localCombined(AppNotice.dedicatedInstruction(feeds), before, List.of(application)).plan().prepare(true);
        require(feedSetup.rule().calendarFeed(calendar) && feedSetup.feeds().contains(web) && feedSetup.connections().web()
                && feedSetup.rule().forSource(Intake.Source.WECHAT).equals(rule.forSource(Intake.Source.WECHAT)),
                "calendar and webpage addresses survive coordination with an app on either side");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
