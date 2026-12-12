package app.easyddl.core;

import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class HomeworkIntakeExampleCases {
    public static void main(String[] args) throws Exception {
        textbookSectionsAreNotDates();
        var previous = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var local = InstructionPlan.local(InstructionPlan.INTAKE_EXAMPLE, previous);
        var remote = InstructionPlan.model("unused", InstructionPlan.INTAKE_EXAMPLE, previous, request -> {
            throw new AssertionError("The built-in sample must not require a model connection.");
        });
        require(local.equals(remote), "the built-in sample works in both intake modes");
        var rule = local.prepare().rule();
        require(rule.sources().equals(EnumSet.of(Intake.Source.QQ, Intake.Source.WECHAT, Intake.Source.CHAOXING))
                && rule.kinds().equals(EnumSet.of(Intake.Kind.HOMEWORK))
                && rule.keywords().isEmpty() && rule.currentQqCourses() && rule.courseHomework(CourseLinks.Provider.UCAS)
                && rule.courseProviders().contains(CourseLinks.Provider.UCAS)
                && local.prepare().connections().course() == IntakeConnections.Course.UCAS
                && local.prepare().connections().notifications()
                && !IntakeConnections.homeworkMergeSummary(rule).isEmpty(),
                "prepare UCAS and both chat sources together, including connection actions and automatic deduplication");
        var items = local.items();
        var preview = IntakeOverview.of(local, local.prepare());
        require(preview != null && preview.fields().equals(List.of(
                new IntakeOverview.Field("范围", "国科大在线、微信、QQ 的作业"),
                new IntakeOverview.Field("标题", "学科:章次/内容"),
                new IntakeOverview.Field("提醒", "提前 24 小时、2 小时各提醒一次"))),
                "review names the enabled course provider, final title and both reminders");
        require(!preview.details(rule).contains("默认提前") && preview.note().contains("合并"),
                "review cannot contradict the effective item reminder plan");
        var conversation = new IntakeConversation();
        conversation.send("已处理的请求");
        conversation.reply("已处理");
        conversation.send(InstructionPlan.INTAKE_EXAMPLE);
        conversation.reply("已生成规则预览。");
        conversation.withdrawPreview("已生成规则预览。");
        conversation.withdrawPreview("已生成规则预览。");
        require(conversation.turns().size() == 1 && conversation.latestMessage().equals("已处理的请求"),
                "adjusting removes only the withdrawn preview and preserves previous turns");
        var chapter = homework("离散数学第8章 关系与函数");
        var noChapter = homework("关系与函数");
        require(items.apply(chapter).title().equals("离散数学:第8章/关系与函数")
                && items.apply(noChapter).title().equals("离散数学:关系与函数"), "format chapter only when supplied by the title");
        require(ItemRules.local("作业标题采用“学科:章次\\内容”", ItemRules.empty()).apply(chapter)
                .title().equals("离散数学:第8章\\关系与函数"), "stored and explicitly requested backslash formats still work");
        require(items.apply(homework("第8章")).title().equals("离散数学:第8章"), "no trailing slash for a chapter-only title");
        titleFacts(items);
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

    private static void textbookSectionsAreNotDates() {
        var zone = ZoneId.of("Asia/Shanghai");
        var day = LocalDate.of(2026, 7, 28);
        long now = day.atTime(8, 0).atZone(zone).toInstant().toEpochMilli();
        long expected = day.plusDays(2).atTime(23, 0).atZone(zone).toInstant().toEpochMilli();
        for (String exercise : List.of("习题 8.2 第 2、4 题", "第 8.2 节", "第2.3.1题")) {
            var item = Intake.parse(Intake.Source.IMPORT, "", "离散数学作业，7月30日 23:00 截止。\n完成"
                    + exercise, now, zone, null);
            require(item != null && item.due() != null && item.due() == expected,
                    "a textbook section cannot cancel an explicit deadline");
        }
        var date = Intake.parse(Intake.Source.IMPORT, "", "交作业，8.2 23:00 截止", now, zone, null);
        require(date.due() != null && date.due() == day.plusDays(5).atTime(23, 0).atZone(zone).toInstant().toEpochMilli(),
                "a dotted date without a chapter label remains a date");
        var ambiguous = Intake.parse(Intake.Source.IMPORT, "", "作业 8.2 23:00 截止，或 8.3 23:00 截止", now, zone, null);
        require(ambiguous.due() == null, "competing calendar deadlines still require confirmation");
    }

    private static ItemRules.Facts homework(String title) {
        return new ItemRules.Facts(Intake.Kind.HOMEWORK, title, "离散数学", EnumSet.of(ItemRules.Source.QQ), LocalDate.of(2026, 12, 6));
    }

    private static void titleFacts(ItemRules rules) {
        var wechat = Intake.Source.WECHAT;
        String notice = "课程：离散数学\n章节：第八章\n作业标题：关系与函数，证明题\n提交截止时间：2026-12-06 20:00";
        var captured = Intake.parse(wechat, "通知群", notice, 1_796_169_600_000L, java.time.ZoneId.of("Asia/Shanghai"), null);
        require(captured != null && captured.kind() == Intake.Kind.HOMEWORK && captured.title().equals("关系与函数，证明题"),
                "capture the labelled subject rather than a metadata line");
        var original = new HomeworkTitle.Original(wechat, "通知群", notice);
        var facts = HomeworkTitle.resolve("课程:离散数学", null, List.of(original));
        var item = new ItemRules.Facts(Intake.Kind.HOMEWORK, facts.title(), facts.course(),
                Set.of(ItemRules.Source.WECHAT), null, Map.of(), facts.chapter());
        require(rules.apply(item).title().equals("离散数学:第八章/关系与函数，证明题")
                && rules.reminderLeads(item, 60).equals(List.of(1440, 120)), "previously captured chat item uses explicit fields and both saved reminders");
        var conflicting = new HomeworkTitle.Original(Intake.Source.QQ, "通知群", "学科：计算机组成原理\n章次：第二章");
        var rejected = HomeworkTitle.resolve(captured.title(), null, List.of(original, conflicting));
        require(rejected.course().isEmpty() && rejected.chapter().isEmpty(), "competing chat declarations do not select the first course or chapter");
        var official = new HomeworkTitle.Original(Intake.Source.CHAOXING, "离散数学", "关系与函数，证明题");
        var merged = HomeworkTitle.resolve(captured.title(), null, List.of(original, conflicting, official));
        require(merged.course().equals("离散数学") && merged.chapter().isEmpty(), "authoritative course survives merging with chat disagreements");
        var roster = CourseRoster.verified("2026-2027秋季学期", List.of("C语言"), 1_796_169_600_000L);
        require(HomeworkTitle.resolve("提交实验报告", roster,
                List.of(new HomeworkTitle.Original(wechat, "C语言课程群", "提交实验报告"))).course().equals("C语言"),
                "a verified course name can resolve a WeChat group too");
        require(rules.apply(homework("第8章与第9章综合作业")).title().equals("离散数学:第8章与第9章综合作业"),
                "keep a title containing several chapters intact");
    }

    private static void require(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
