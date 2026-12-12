package app.easyddl.windows;

import app.easyddl.core.ChatNoticeParts;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.Intake;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Set;

public final class ChatHistoryIdentityCases {
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final String WORK = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=269&clazzId=137&workId=38";
    private static final String GROUP = "工程制图讨论群";
    private static final String SIBLING = "工程制图讨论旁听群";

    public static void main(String[] args) throws Exception {
        var today = LocalDate.of(2026, 12, 4);
        require(ChatHistory.homeworkStart(today, null).equals(LocalDate.of(2026, 8, 4)), "first import uses four months");
        require(ChatHistory.homeworkStart(today, today.minusDays(5)).equals(today.minusDays(7)), "completed import keeps two days of overlap");
        require(ChatHistory.homeworkStart(today, today.minusMonths(5)).equals(today.minusMonths(4)), "retained coverage respects the four-month window");
        require(ChatHistory.homeworkStart(today, today.plusDays(1)).equals(today.minusMonths(4)), "future checkpoints are ignored");

        var file = Files.createTempDirectory("chat-window-proof-").resolve("inbox.properties");
        var inbox = new DesktopInbox(file, ZONE);
        var chat = InstructionPlan.local("汇入微信群「" + GROUP + "」的作业", inbox.ruleSnapshot());
        require(inbox.applyPlan(chat, chat.prepare()), "apply the confirmed chat rule");
        var rule = inbox.rule().chatRoutes(Intake.Source.WECHAT).getFirst();
        var search = ChatHistory.buildPlan(rule, "", new DesktopModel.SearchTerms(List.of(), List.of()), false, 0);
        require(search.terms().containsAll(List.of(new ChatHistory.Query("论文", true), new ChatHistory.Query("实验报告", true))),
                "manual homework backfill includes common deliverables without a model");
        String paper = "马克思主义基本原理\n课程论文要求如下。请于11月28日前提交。";
        long assigned = LocalDateTime.of(2026, 10, 17, 14, 0).atZone(ZONE).toInstant().toEpochMilli();
        var match = app.easyddl.core.IntakeProbe.history(rule, Intake.Source.WECHAT, GROUP, paper, assigned, ZONE,
                ChatHistory.homeworkStart(today, null), HomeworkPatterns.Rules.empty());
        var deadline = app.easyddl.core.HomeworkDates.noticeDeadline(paper, assigned, ZONE);
        require(match.included() && match.candidate().kind() == Intake.Kind.HOMEWORK && deadline != null
                        && deadline.day().equals(LocalDate.of(2026, 11, 28)),
                "a course paper without the literal homework keyword is recognized and gets its date-only deadline");
        require(Intake.parse(Intake.Source.WECHAT, GROUP, "转发：学术会议论文投稿截止。", assigned, ZONE, null) == null,
                "a general call for papers is not homework");
        var course = InstructionPlan.local("也汇入国科大在线作业", inbox.ruleSnapshot());
        require(inbox.applyPlan(course, course.prepare()), "add the formal course");

        var time = LocalDateTime.now(ZONE).minusHours(1).withSecond(0).withNano(0);
        long sent = stamp(time);
        long officialTime = stamp(time.plusMinutes(10));
        var lateTime = time.minusMinutes(9);
        String first = "第3次作业已发布\n配套文件 AB C\n" + WORK;
        String second = "第3次作业已发布\n配套文件 A BC\n" + WORK;
        String earlier = "第3次作业已发布\n旧版配套说明\n" + WORK;

        var legacy = legacyOriginal(first, sent).withChatRoute(route(inbox));
        long originalId = inbox.capture(legacy).id();
        var reference = inbox.itemRef(originalId);
        var formal = new DesktopInbox.CourseWork("chaoxing:work:" + WORK, "third", "第3次作业", "待提交", "", WORK);
        var update = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.CHAOXING, "工程制图",
                "【工程制图】第3次作业\n待提交\n" + WORK, officialTime, Intake.Kind.HOMEWORK, false, "course-fixture", formal));
        require(update.id() == originalId && inbox.item(originalId).evidence().size() == 2, "merge the formal source onto the original item");
        var keys = Set.of(CourseLinks.assignmentKey(WORK));
        var scan = new ChaoxingConnect.Scan(List.of(), new CourseSubmission(keys), List.of(), 1, 0, false,
                keys, Set.of(), true, false, List.of(), null);
        inbox.reconcileCourse(scan, CourseLinks.Provider.UCAS, Set.of(), false, officialTime);

        var reopened = new DesktopInbox(file, ZONE);
        var range = route(reopened);
        require(reopened.rememberedItem(reference).submitted(), "keep the receipt and the legacy reference");
        require(!reopened.capture(history(GROUP, first, time, range)).added(), "reread the legacy original as a duplicate");
        var distinct = history(GROUP, second, time, range);
        var added = reopened.capture(distinct);
        require(added.added() && added.id() == originalId, "keep the second original on the same assignment");
        var delayed = reopened.capture(history(GROUP, earlier, lateTime, range));
        require(delayed.added() && delayed.id() == originalId && !reopened.capture(distinct).added(),
                "attach a late original once");
        var neighbor = history(SIBLING, first, time, range);
        require(neighbor == null || reopened.capture(neighbor).id() < 0, "exclude a similarly named group");
        require(history(GROUP, first, time.minusMonths(4).minusDays(1), range) == null, "enforce the homework window");

        var persisted = new DesktopInbox(file, ZONE);
        var item = persisted.rememberedItem(reference);
        long originals = item.evidence().stream().filter(DesktopInbox.Evidence::copiedFromWechat).count();
        require(persisted.items().size() == 1 && item.id() == originalId && item.submitted() && item.done()
                && item.updated() == officialTime && originals == 3 && WORK.equals(item.link()),
                "keep the item, formal link and receipt after restarting");
        require(item.evidence().stream().anyMatch(evidence -> evidence.body().equals(earlier) && evidence.time() == stamp(lateTime)),
                "use the original time for the delayed message");
        legacyMultipart(inbox.rule(), time);
        separateAnswers(inbox.rule(), time);
        System.out.println("PASS chat original identity, legacy replay, delayed messages, group scope and formal receipt");
    }

    private static void separateAnswers(Intake.Rule rule, LocalDateTime time) throws Exception {
        var file = Files.createTempDirectory("chat-answer-links-").resolve("inbox.properties");
        var inbox = new DesktopInbox(file, ZONE);
        inbox.saveRule(rule);
        String broad = WORK + "&answerId=0";
        String first = WORK + "&answerId=41";
        String second = WORK + "&answerId=42";
        long sent = stamp(time);
        String unsplit = "第3次作业：截止明天 20:00\n" + broad + '\n' + first + '\n' + second;
        long notice = inbox.capture(history(GROUP, unsplit, time, route(inbox))).id();
        require(notice > 0 && inbox.item(notice).link() == null && inbox.item(notice).due() == null,
                "the combined notice retains its original without a child cutoff or action");

        String split = "作业安排如下：\n第3次作业：画剖面\n" + broad + '\n' + first
                + "\n第4次作业：画平面\n" + broad + '\n' + second;
        var children = inbox.capture(history(GROUP, split, time.plusMinutes(1), route(inbox))).refs();
        require(children.size() == 2, "independently titled instructions create two answers");
        long firstId = children.get(0).id();
        long secondId = children.get(1).id();
        require(first.equals(inbox.item(firstId).link()) && second.equals(inbox.item(secondId).link()), "each child opens its exact answer");
        var formal = new DesktopInbox.CourseWork("chaoxing:work:" + first, "third", "第3次作业", "待提交", "", first);
        var added = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.CHAOXING, "工程制图",
                "【工程制图】第3次作业\n待提交\n" + first, sent + 120_000, Intake.Kind.HOMEWORK, false, "fixed-answer-41", formal));
        require(added.id() == firstId && inbox.items().size() == 3, "the formal row merges only with the matching child");
        var keys = Set.of(CourseLinks.assignmentKey(first));
        var scan = new ChaoxingConnect.Scan(List.of(), new CourseSubmission(keys), List.of(), 1, 0, false,
                keys, Set.of(), true, false, List.of(), null);
        inbox.reconcileCourse(scan, CourseLinks.Provider.UCAS, Set.of(), false, sent + 180_000);
        var reopened = new DesktopInbox(file, ZONE);
        require(reopened.item(firstId).submitted() && !reopened.item(secondId).done() && !reopened.item(notice).done(),
                "after restart only the exact receipt settles the corresponding answer");
    }

    private static void legacyMultipart(Intake.Rule rule, LocalDateTime time) throws Exception {
        var file = Files.createTempDirectory("legacy-multipart-").resolve("inbox.properties");
        var inbox = new DesktopInbox(file, ZONE);
        inbox.saveRule(Intake.Rule.defaults());
        String body = "第1次作业：截止明天 20:00\n第2次作业：截止后天 21:00";
        long sent = stamp(time);
        require(ChatNoticeParts.split(Intake.Source.WECHAT, GROUP, body, sent, ZONE).size() == 2, "expect two message fragments");
        long original = inbox.capture(legacyOriginal(body, sent)).id();
        require(original > 0 && inbox.items().size() == 1, "simulate a whole message saved before splitting");
        inbox.saveRule(rule);
        var reopened = new DesktopInbox(file, ZONE);
        require(!reopened.capture(history(GROUP, body, time, route(reopened))).added()
                && reopened.items().size() == 1 && reopened.item(original).evidence().size() == 1,
                "keep the whole original when rereading it");
    }

    private static Intake.Rule route(DesktopInbox inbox) {
        return inbox.rule().chatRoutes(Intake.Source.WECHAT, GROUP).getFirst();
    }

    private static DesktopInbox.Input history(String group, String body, LocalDateTime at, Intake.Rule rule) {
        String[] fields = {"WECHAT_MSG", encode(group), encode(at.toString()), encode(body)};
        var message = ChatHistory.message(fields, DesktopInbox.Channel.WECHAT, rule, "", ZONE,
                LocalDate.now(ZONE).minusMonths(4), HomeworkPatterns.Rules.empty());
        return message == null ? null : message.withChatRoute(rule);
    }

    private static DesktopInbox.Input legacyOriginal(String body, long sent) {
        String key = "wechat-copy:" + GROUP + '\n' + sent + '\n' + body.replaceAll("\\s+", "");
        return new DesktopInbox.Input(DesktopInbox.Channel.WECHAT, GROUP, body, sent, Intake.Kind.HOMEWORK, false, key);
    }

    private static long stamp(LocalDateTime time) { return time.atZone(ZONE).toInstant().toEpochMilli(); }

    private static String encode(String value) { return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }

    private static void require(boolean valid, String detail) {
        if (!valid) throw new AssertionError(detail);
    }
}
