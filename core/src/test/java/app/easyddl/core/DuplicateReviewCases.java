package app.easyddl.core;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static app.easyddl.core.DuplicateReview.Reason.*;
import static app.easyddl.core.Intake.Kind.*;
import static app.easyddl.core.ItemRules.Source.*;

public final class DuplicateReviewCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long NOW = at(TODAY, 12);
    private static final long DUE = at(TODAY.plusDays(3), 20);
    private static final String TASK = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=82&clazzId=15&workId=7";
    private static final String SIGNUP_TITLE = "校园显微摄影讲座报名";
    private static final String FORM = "https://example.test/forms/photo-17";
    private static final String ARTICLE = "https://science.example.test/news/photo-17";
    private static final String DOCUMENT_TITLE = "秋季开放实验室选题说明";
    private static final String DOCUMENT_TEXT = "各组参加开放实验时请先登记项目名称。学院会为每个小组安排单独的仪器时间并在周末公布配对情况。"
            + "请准备项目简介、设备清单和小组成员信息。";

    public static void main(String[] args) throws Exception {
        homework();
        signup();
        notifications();
        referencesAndLimits();
        decisions();
        System.out.println("PASS duplicate review for formal homework identity, signup evidence, native application sources, conflicts and bounded results");
    }

    private static void homework() {
        var course = item(1, HOMEWORK, "第七次作业", TASK, NOW, DUE,
                original(CHAOXING, "光学", "第七次作业\n待提交", TASK, NOW));
        var chat = item(2, HOMEWORK, "作业7", null, NOW, DUE,
                original(QQ, "光学课程群", "作业7\n请完成教材习题。", null, NOW));
        var pair = compare(course, chat);
        check(pair.supported() && pair.crossSource() && pair.agreements().containsAll(List.of(COURSE, NUMBER)), "verified class subject and ordinal");
        check(HomeworkMatch.score(homeworkProof(course), homeworkProof(chat)) > 0, "the same evidence is available to automatic intake");
        var missing = item(3, HOMEWORK, "第七次作业", null, NOW, DUE,
                original(WECHAT, "教务提醒", "第七次作业\n请提交。", null, NOW));
        check(!compare(course, missing).supported() && compare(course, missing).differences().contains(COURSE_UNCERTAIN),
                "generic source does not prove the course");
        check(find(course, List.of(missing)).matches().size() == 1, "a specific matching title can be checked");
        var subpart = item(4, HOMEWORK, "光学作业7（2）", null, NOW, DUE,
                original(QQ, "光学课程群", "作业7（2）\n提交所需实验数据。", null, NOW));
        check(compare(course, subpart).conflicts().contains(NUMBER_MISMATCH) && find(course, List.of(subpart)).matches().isEmpty(),
                "a different subpart cannot be suggested on the course name alone");
        var anotherClass = item(5, HOMEWORK, "第七次作业", TASK.replace("clazzId=15", "clazzId=16"), NOW, DUE,
                original(CHAOXING, "光学 2班", "第七次作业\n待提交", TASK.replace("clazzId=15", "clazzId=16"), NOW));
        var firstClass = item(6, HOMEWORK, "第七次作业", TASK, NOW, DUE,
                original(QQ, "光学 1班", "第七次作业\n截止前提交。", TASK, NOW));
        check(compare(firstClass, anotherClass).conflicts().containsAll(List.of(CLASS_MISMATCH, ASSIGNMENT_LINKS)),
                "same assignment label in different classes cannot override formal identifiers");
        var registeredLink = TASK.replace("/task?", "/detail?") + "&answerId=42";
        var linked = item(7, HOMEWORK, "作业通知", registeredLink, NOW, DUE,
                original(WECHAT, "光学作业群", "请在平台完成作业", registeredLink, NOW));
        check(compare(course, linked).supported() && compare(course, linked).agreements().contains(ASSIGNMENT),
                "a formal detail link can match the submission URL");
    }

    private static void signup() {
        String cutoff = "报名截止：" + TODAY.plusDays(3) + " 20:00";
        String forward = SIGNUP_TITLE + "\n" + cutoff + "\n请阅读学院公告后报名。";
        String published = SIGNUP_TITLE + "\n" + ARTICLE + "\n报名入口 " + FORM + "\n" + cutoff;
        var web = item(1, EVENT, SIGNUP_TITLE, FORM, NOW, DUE,
                new DuplicateReview.Original(WEB, "学院" + AnnouncementDetails.ARTICLE_SUFFIX, published, ARTICLE, NOW, "", false, true));
        web = withState(web, new GeneralItems.State("science:17", "https://science.example.test", NOW, GeneralItems.Status.OPEN));
        var same = item(2, EVENT, SIGNUP_TITLE, null, NOW, DUE, original(WECHAT, "摄影部", forward, null, NOW));
        check(compare(web, same).supported(), "verified publication and linkless forwarding share title and time");
        var different = item(3, EVENT, SIGNUP_TITLE, "https://example.test/forms/photo-18", NOW, DUE,
                original(APP, "活动通知", forward + "\n报名入口：https://example.test/forms/photo-18", "https://example.test/forms/photo-18", NOW));
        var pair = compare(web, different);
        check(pair.agreements().contains(TITLE) && pair.conflicts().contains(FORM_MISMATCH) && !pair.supported(),
                "same title and time cannot override different sign-up forms");
        var pending = item(4, EVENT, SIGNUP_TITLE, null, NOW, DUE + DAY, original(QQ, "社团群", forward, null, NOW));
        check(compare(web, pending).differences().contains(SOURCE_TIME) && !compare(web, pending).supported(),
                "conflicting source cutoffs remain a review difference");
        check(find(web, List.of(pending, different, same)).matches().get(0).other().ref().id() == same.target().ref().id(),
                "source-supported candidate comes before weaker matches");
    }

    private static void notifications() {
        String text = DOCUMENT_TITLE + "\n" + DOCUMENT_TEXT;
        var appOne = item(1, OTHER, DOCUMENT_TITLE, null, NOW, null, notification(text, NOW, "app.one"));
        var appTwo = item(2, OTHER, DOCUMENT_TITLE, null, NOW, null, notification(text, NOW, "app.two"));
        var stamped = compare(appOne, appTwo);
        check(stamped.crossSource() && stamped.agreements().contains(CONTENT) && find(appOne, List.of(appTwo)).matches().size() == 1,
                "two confirmed application identities are separate sources");
        var sameApp = item(3, OTHER, DOCUMENT_TITLE, null, NOW, null, notification(text, NOW, "app.one"));
        check(!compare(appOne, sameApp).crossSource() && find(appOne, List.of(sameApp)).matches().isEmpty(),
                "the same app is not reported as another source");
        var relative = text + " 明天公布结果。";
        var first = item(4, OTHER, DOCUMENT_TITLE, null, NOW, null, notification(relative, NOW, "app.one"));
        var next = item(5, OTHER, DOCUMENT_TITLE, null, NOW + DAY, null, original(WECHAT, "实验群", relative, null, NOW + DAY));
        check(compare(first, next).conflicts().contains(RELATIVE_DATE) && !compare(first, next).supported(),
                "same words on different days can refer to different events");
        var firstMeeting = item(6, SCHEDULE, "光学组会", "https://example.test/meet/weekly", NOW, DUE,
                original(APP, "会议", "开始时间 11月28日 20:00", null, NOW));
        var nextMeeting = item(7, SCHEDULE, "光学组会", "https://example.test/meet/weekly", NOW + DAY, DUE + DAY,
                original(WECHAT, "组会群", "开始时间 11月29日 20:00", null, NOW + DAY));
        check(compare(firstMeeting, nextMeeting).conflicts().contains(OCCURRENCE), "a recurring meeting URL does not identify the occurrence");
    }

    private static void referencesAndLimits() {
        var one = item(1, EVENT, SIGNUP_TITLE, null, NOW, DUE,
                original(QQ, "社团群", SIGNUP_TITLE + "\n报名截止：11月28日 20:00", null, NOW));
        var file = item(2, REFERENCE, SIGNUP_TITLE, null, NOW, DUE, original(APP, "资料", SIGNUP_TITLE, null, NOW));
        check(compare(one, file).conflicts().contains(KIND), "different item types stay distinct");
        var copied = item(1, EVENT, SIGNUP_TITLE, null, NOW, DUE, original(WEB, "公告", SIGNUP_TITLE, null, NOW));
        check(compare(one, copied).agreements().equals(List.of(ALREADY_ONE)), "two references already resolve to the same item");
        var stale = item(3, EVENT, SIGNUP_TITLE, null, NOW - 90 * DAY, DUE - 90 * DAY,
                original(WECHAT, "摄影部", SIGNUP_TITLE, null, NOW - 90 * DAY));
        check(compare(one, stale).differences().contains(DISTANT) && find(one, List.of(stale)).matches().isEmpty(),
                "a recurring title outside the search interval can only be checked explicitly");
        var records = new ArrayList<DuplicateReview.Item>();
        for (int id = 10; id < 20; id++) records.add(item(id, EVENT, SIGNUP_TITLE, null, NOW, DUE, original(WEB, "公告", SIGNUP_TITLE, null, NOW)));
        check(find(one, records).matches().size() == 5 && find(one, records).limited(), "only a bounded candidate list is returned");
        var local = new DuplicateReview.Item(one.target(), NOW, new GeneralItems.Item(DUE, null, true, false, NOW, GeneralItems.State.EMPTY),
                one.sourceDate(), HomeworkDates.fromTime(DUE + DAY, false, ZONE), false, 45, one.originals());
        var other = records.get(0);
        var remote = new DuplicateReview.Item(other.target(), NOW, other.saved(), other.sourceDate(),
                HomeworkDates.fromTime(DUE + 2 * DAY, false, ZONE), false, 15, List.of());
        check(compare(local, remote).differences().containsAll(List.of(CORRECTION, COMPLETION, REMINDER, ORIGINAL_MISSING))
                && find(local, List.of(remote)).matches().isEmpty(), "data differences are exposed without suggesting records lacking originals");
    }

    private static void decisions() throws Exception {
        var a = item(60, HOMEWORK, "第七次作业", TASK, NOW, DUE, original(CHAOXING, "光学", "第七次作业", TASK, NOW));
        var b = item(61, HOMEWORK, "第七次作业", null, NOW + 1, DUE + DAY, original(WECHAT, "教务提醒", "请提交第七次作业", null, NOW));
        var c = item(62, HOMEWORK, "第七次作业", TASK.replace("workId=7", "workId=8"), NOW, DUE,
                original(CHAOXING, "光学", "第七次作业", TASK.replace("workId=7", "workId=8"), NOW));
        var correction = new DeadlineEdit(TODAY.plusDays(4), DUE + DAY).confirm(null, NOW);
        var manual = new DuplicateReview.Item(b.target(), b.updated(), new GeneralItems.Item(DUE + DAY, null, true, false, NOW, GeneralItems.State.EMPTY),
                b.sourceDate(), DeadlineEdit.corrected(correction), false, 30, b.originals());
        var plan = DuplicateResolution.preview(compare(a, manual), a, manual, null, correction, true);
        check(plan.canMerge() && plan.choose() && plan.firstAuthority() && plan.separate(), "the formal assignment and manual preferences are separate choices");
        var merge = DuplicateResolution.merge(plan, 2, NOW + 20);
        check(merge.item().link().equals(TASK) && merge.item().done() && merge.item().completedAt() == NOW
                && merge.reminder() == 30 && merge.correction().equals(correction), "selected reminders and completion survive while the official action stays");
        var firstSettings = DuplicateResolution.merge(plan, 1, NOW + 20);
        check(!firstSettings.item().done() && DeadlineEdit.corrected(firstSettings.correction()).time() == DUE,
                "choosing the first record over a conflicting manually corrected second date retains the displayed first time");
        check(!DuplicateResolution.preview(compare(a, c), a, c, null, null, false).canMerge(), "different formal identifiers cannot be merged");
        var pair = DuplicateResolution.Pair.of(61, 60);
        check(DuplicateResolution.Pair.blocks(List.of(pair), 65, 61, id -> id == 60 ? 65 : id), "a confirmed separation survives later aliasing");

        var references = List.of(a.target().ref(), b.target().ref(), c.target().ref());
        var scope = new AgendaSelection(references);
        java.util.function.Function<AgendaSelection.Ref, DuplicateReview.Target> find = ref -> List.of(a, b, c).stream()
                .map(DuplicateReview.Item::target).filter(target -> target.ref().equals(ref)).findFirst().orElse(null);
        var request = DuplicateQuestion.read("第一条和第三条是同一份作业吗？", false);
        check(request != null && request.resolve(null, null, scope, NOW, find).other().equals(c.target().ref()), "use the literal query positions");
        var two = DuplicateQuestion.read("这两条是同一个报名吗？", false);
        check(two != null && two.resolve(null, null, new AgendaSelection(references.subList(0, 2)), NOW, find).first().equals(a.target().ref()),
                "two results can be compared without restating their numbers");
        try {
            two.resolve(null, null, scope, NOW, find);
            throw new AssertionError("three records cannot stand in for two");
        } catch (IllegalArgumentException expected) { check(expected.getMessage().equals(DuplicateQuestion.NEED_PAIR), "ask for specific ordinals"); }
        var near = DuplicateQuestion.read("刚才那条还有重复的吗？", false);
        check(near.resolve(null, new AgendaSelection.Opened(b.target().ref(), NOW), scope, NOW, find).first().equals(b.target().ref()),
                "recently opened records are addressable");
        check(DuplicateQuestion.pairReply("那就分别保留") == DuplicateQuestion.Action.KEEP
                && DuplicateQuestion.read("把第一条和第二条归并", false).action() == DuplicateQuestion.Action.MERGE,
                "local language can request an action with a preview");
        var natural = DuplicateQuestion.model("fixture", "第一条和第三条看着挺重合，能帮我核对吗", false,
                body -> "{\"question\":\"第一条和第三条是否重复\"}");
        check(natural.action() == DuplicateQuestion.Action.REVIEW && natural.other().ordinal() == 3, "free wording is normalized without mutation");
        try {
            DuplicateQuestion.model("fixture", "第一条和第三条看着挺重合，能帮我核对吗", false,
                    body -> "{\"question\":\"第一条和第二条是否重复\"}");
            throw new AssertionError("model supplied an unmentioned ordinal");
        } catch (IllegalArgumentException expected) { check(expected.getMessage().equals(DuplicateQuestion.NEED_PAIR), "reject invented references"); }
    }

    private static DuplicateReview.Original original(ItemRules.Source source, String context, String body, String link, long at) {
        return new DuplicateReview.Original(source, context, body, link, at, "", source == CHAOXING, false);
    }

    private static DuplicateReview.Original notification(String body, long at, String identity) {
        return new DuplicateReview.Original(APP, "应用通知", body, null, at, AgendaSource.applicationKey(identity), false, false);
    }

    private static DuplicateReview.Item item(long id, Intake.Kind kind, String title, String link, long updated, Long due,
                                             DuplicateReview.Original original) {
        var date = due == null ? null : HomeworkDates.fromTime(due, false, ZONE);
        var target = new DuplicateReview.Target(new AgendaSelection.Ref(id, "key-" + id), title, kind, date, Set.of(original.source()));
        return new DuplicateReview.Item(target, updated, new GeneralItems.Item(due, link, false, false, null, GeneralItems.State.EMPTY),
                date, null, false, null, List.of(original));
    }

    private static DuplicateReview.Item withState(DuplicateReview.Item item, GeneralItems.State state) {
        var saved = item.saved();
        return new DuplicateReview.Item(item.target(), item.updated(), new GeneralItems.Item(saved.due(), saved.link(), false, false, null, state),
                item.sourceDate(), null, false, null, item.originals());
    }

    private static HomeworkMatch.Proof homeworkProof(DuplicateReview.Item item) {
        var source = item.originals().get(0);
        return HomeworkMatch.describe(item.target().title(), item.saved().link(), item.updated(),
                List.of(new HomeworkMatch.Original(source.context(), source.body(), source.link(), source.course(), false)), HomeworkPatterns.Rules.empty());
    }

    private static DuplicateReview.Comparison compare(DuplicateReview.Item left, DuplicateReview.Item right) {
        return DuplicateReview.compare(left, right, HomeworkPatterns.Rules.empty(), ZONE);
    }

    private static DuplicateReview.Results find(DuplicateReview.Item target, List<DuplicateReview.Item> peers) {
        return DuplicateReview.find(target, peers, false, HomeworkPatterns.Rules.empty(), ZONE);
    }

    private static long at(LocalDate date, int hour) { return date.atTime(hour, 0).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
