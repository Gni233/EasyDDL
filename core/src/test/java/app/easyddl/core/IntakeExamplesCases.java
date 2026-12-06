package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class IntakeExamplesCases {
    public static void main(String[] args) {
        var now = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli();
        var zone = ZoneId.of("Asia/Shanghai");
        var qq = Intake.Source.QQ;
        var wx = Intake.Source.WECHAT;
        var app = Intake.Source.APP;
        String group = "活动组";
        var base = Intake.interpret("汇入 QQ 的报名和资料，微信的报名和资料", Intake.Rule.defaults());
        var snapshot = new InstructionPlan.Snapshot(base, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var input = ApplicationIntake.input("钉钉、QQ 群「活动组」和微信群「活动组」的报名和资料都收，同时包含校内和竞赛，排除广告",
                List.of("钉钉"));
        var requests = input.local();
        var oldApp = new AppNotice.Binding("office", "钉钉", new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of()));
        var drafts = List.of(new AppNotice.Draft("office", "钉钉", requests.getFirst().filters(), oldApp));
        var combined = AppNotice.localCombined(requests, snapshot, drafts);
        var next = combined.plan().prepare(true).rule();
        var absent = new AppNotice.Change(null, new AppNotice.Binding("absent", "待观察应用", oldApp.scope()));
        var preview = new IntakeExamples(base, List.of(), next, List.of(), List.of(combined.apps().getFirst(), absent));
        require(preview.available() && preview.appIdentities().equals(Set.of("office", "absent")), "the preview sees only its changed app bindings");
        var items = List.of(
                sample(qq, group, "校内讲座", "qq-partial", now - 1, AgendaSource.groupKey(qq, group)),
                sample(qq, group, "校内竞赛讲座", "qq-full", now - 2, AgendaSource.groupKey(qq, group)),
                sample(wx, group, "校内竞赛广告展览", "wx-blocked", now - 3, AgendaSource.groupKey(wx, group)),
                sample(app, "钉钉", "校内工作坊", "app-partial", now - 4, AgendaSource.applicationKey("office")),
                sample(app, "钉钉", "其他应用原文", "other-app", now - 5, AgendaSource.applicationKey("other")),
                sample(qq, group, "未核实群名", "unconfirmed", now - 6, AgendaSource.groupKey(qq, "隔壁群")),
                sample(qq, group, "过期样例", "old", IntakeExamples.since(now, zone) - 1, AgendaSource.groupKey(qq, group)));
        String text = preview.inspect(items, HomeworkPatterns.Rules.empty(), now, zone);
        require(text.contains("QQ群「活动组」") && text.contains("微信群「活动组」") && text.contains("校内讲座")
                        && text.contains("校内竞赛讲座") && text.contains("目前可汇入 → 应用后可汇入")
                        && text.contains("缺少关键词「竞赛」") && text.contains("命中排除词「广告」") && text.contains("校内工作坊"), text);
        require(!text.contains("https://") && !text.contains("其他应用原文") && !text.contains("未核实群名") && !text.contains("过期样例")
                        && text.contains("待观察应用\n暂无可核对的近期原文，待观察。"), text);
        var rows = preview.inspectRows(items, HomeworkPatterns.Rules.empty(), now, zone).rows();
        require(rows.stream().anyMatch(row -> row.included() && row.source().contains("QQ"))
                && rows.stream().anyMatch(row -> !row.included() && row.explanation().contains("广告"))
                && rows.stream().noneMatch(row -> row.excerpt().contains("https://")), "structured filters use the actual local verdicts");
        var changes = preview.chatChanges();
        require(changes.stream().anyMatch(change -> change.source().equals("QQ群「活动组」") && !change.before().equals(change.after()))
                && changes.stream().anyMatch(change -> change.source().equals("微信群「活动组」") && change.after().contains("广告")),
                "named sources retain separate before and after scopes");
        var reminders = base.editCommon(base.sources(), base.kinds(), 8, base.notifyChanges(), base.keywords());
        require(!new IntakeExamples(base, List.of(), reminders, List.of(), List.of()).available(), "reminder changes do not add samples");

        String site = "https://example.org/feed";
        var web = Intake.interpret("汇入网页的报名", base);
        var restricted = web.withWebScopes(java.util.Map.of(site, new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("校内", "竞赛"),
                List.of(), List.of(), false, true)));
        var website = new IntakeExamples(web, List.of(site), restricted, List.of(site), List.of());
        var sourced = sample(Intake.Source.IMPORT, "活动网站", "网页校内讲座", "site", now - 1, AgendaSource.websiteKey(site));
        require(website.inspect(List.of(sourced), HomeworkPatterns.Rules.empty(), now, zone).contains("缺少关键词「竞赛」"),
                "website-specific rules use the original feed receipt");
        System.out.println("PASS recent intake samples, conjunctive filtering, verified group/app/feed identities and no reminder-only preview");
    }

    private static IntakeExamples.Original sample(Intake.Source source, String group, String title, String key, long time, String receipt) {
        return new IntakeExamples.Original(source, group, "报名：" + title + "\n报名截止：明天 20:00\n报名入口：https://example.org/forms/" + key,
                time, Set.of(receipt));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
