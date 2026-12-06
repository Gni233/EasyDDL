package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

public final class CourseSubmissionCases {
    private static final String LIST = "https://mooc.mooc.ucas.edu.cn/work/";

    public static void main(String[] args) {
        verify();
        System.out.println("PASS exact submission evidence under noisy and incomplete course coverage");
    }

    public static void verify() {
        String target = key("task?courseId=543&clazzId=7&workId=102");
        String same = key("detail?classId=7&workId=102&courseId=543");
        String alias = key("detail?classId=7&workId=102&answerId=991&courseId=543");
        String otherClass = key("task?courseId=543&clazzId=8&workId=102");
        String noClass = key("task?courseId=543&workRelationId=44");
        var explicit = Set.of(target, noClass);
        var noisy = CourseSubmission.from(explicit, explicit, Set.of(otherClass), false, true);
        require(noisy.matches(target) && noisy.matches(same) && !noisy.matches(alias) && !noisy.matches(noClass),
                "skip unrelated row issues but use only complete semantic assignment identity");
        require(CourseSubmission.from(Set.of(target), Set.of(), Set.of(), false, true).isEmpty(),
                "a generic completion label is not explicit proof for a partial report");
        require(CourseSubmission.from(Set.of(), Set.of(target), Set.of(), false, true).isEmpty(),
                "explicit evidence must corroborate a parsed completed row");
        require(CourseSubmission.from(explicit, explicit, Set.of(), false, false).isEmpty()
                && CourseSubmission.from(explicit, explicit, Set.of(), true, false).isEmpty(),
                "missing coverage always blocks auto-completion");
        require(CourseSubmission.from(explicit, explicit, Set.of(alias), false, true).isEmpty(),
                "a compatible pending row defeats simultaneous explicit completion");
        var generic = CourseSubmission.from(Set.of(target), Set.of(), Set.of(), true, true);
        require(!generic.matches(target) && !generic.matches(alias)
                        && generic.status(target, Set.of(target), Set.of(), Set.of(), true, true) == CourseSubmission.Status.UNKNOWN,
                "a general completed label cannot write back or produce a direct receipt even with full coverage");
        require(CourseSubmission.from(Set.of(target), Set.of(target), Set.of(), true, true).matches(alias),
                "a complete scan still matches compatible link variants for an explicit receipt");
        var completion = Set.of(target);
        var complete = CourseSubmission.from(completion, completion, Set.of(), true, true);
        require(complete.status(target, completion, Set.of(), Set.of(), true, true) == CourseSubmission.Status.SUBMITTED
                && complete.status(target, completion, Set.of(alias), Set.of(alias), true, true) == CourseSubmission.Status.UNKNOWN
                && complete.status(target, completion, Set.of(), Set.of(), false, false) == CourseSubmission.Status.UNKNOWN,
                "a direct receipt requires coverage and no opposing status, including a reopen on a later page");
        var none = new CourseSubmission(Set.of());
        require(none.status(target, Set.of(), completion, completion, false, true) == CourseSubmission.Status.REOPENED
                && none.status(target, Set.of(), Set.of(alias), Set.of(alias), false, true) == CourseSubmission.Status.PENDING
                && none.status(target, Set.of(), completion, Set.of(), true, true) == CourseSubmission.Status.PENDING,
                "only a verified reopen changes the local status; ordinary pending leaves it alone");
        verifyAssignedAnswerId();
        verifyReviewTargets();
    }

    private static void verifyAssignedAnswerId() {
        String before = key("task?courseId=543&classId=7&workId=102&answerId=0");
        String after = key("task?courseId=543&classId=7&workId=102&answerId=101");
        String otherAnswer = key("task?courseId=543&classId=7&workId=102&answerId=102");
        String otherClass = after.replace("classid=7", "classid=8");
        String otherWork = after.replace("workid=102", "workid=200");
        String anotherHost = after.replace("mooc.mooc.ucas.edu.cn", "mooc.ucas.edu.cn");
        require(CourseLinks.assignmentMatch(before, after) == 1 && CourseLinks.assignmentMatch(after, before) == 1,
                "submission adds an answer ID without changing the assignment identity");
        require(CourseLinks.assignmentMatch(after, otherAnswer) == 0 && CourseLinks.assignmentMatch(before, otherClass) == 0
                && CourseLinks.assignmentMatch(before, otherWork) == 0 && CourseLinks.assignmentMatch(before, anotherHost) == 0,
                "different issued answers, courses, assignments, and hosts stay separate");
        require(CourseLinks.issuedAnswerOf(before, after) && !CourseLinks.issuedAnswerOf(after, before)
                && !CourseLinks.issuedAnswerOf(before, otherClass) && !CourseLinks.issuedAnswerOf(before, anotherHost)
                && !CourseLinks.issuedAnswerOf(after, otherAnswer), "opening an issued answer is directional and requires identity");
        String list = LIST + "worklist?courseId=543&clazzId=7";
        require(CourseLinks.assignmentListFor(after, list) && !CourseLinks.assignmentListFor(after, list.replace("clazzId=7", "clazzId=8"))
                && !CourseLinks.assignmentListFor(after, list.replace("mooc.mooc.ucas.edu.cn", "mooc.ucas.edu.cn")),
                "an updated answer can return only to its own official class list");
        String link = LIST + "task?courseId=543&clazzId=7&workId=102";
        require(ItemActions.label(Intake.Kind.HOMEWORK, link, true).equals("查看提交详情")
                && ItemActions.label(Intake.Kind.HOMEWORK, link).equals("作业详情与提交"), "submission controls reflect the item state");
        var submitted = Set.of(after);
        require(CourseSubmission.from(submitted, submitted, Set.of(), true, true).matches(before)
                && !CourseSubmission.from(submitted, submitted, Set.of(), false, true).matches(before)
                && CourseSubmission.from(submitted, submitted, Set.of(before), true, true).isEmpty(),
                "only completed coverage confirms a changed answer ID and a conflicting row defeats it");
        var differentAttempts = CourseSubmission.from(submitted, submitted, Set.of(otherAnswer), true, true);
        require(differentAttempts.matches(after) && !differentAttempts.matches(before)
                && !differentAttempts.canReopen(before, Set.of(otherAnswer))
                && differentAttempts.canReopen(otherAnswer, Set.of(otherAnswer)),
                "an old link with no issued answer waits when two issued answers disagree");
        var both = Set.of(after, otherAnswer);
        var sameStatus = CourseSubmission.from(both, both, Set.of(), true, true);
        require(sameStatus.matches(after) && sameStatus.matches(otherAnswer) && !sameStatus.matches(before)
                && sameStatus.status(before, both, Set.of(), Set.of(), true, true) == CourseSubmission.Status.UNKNOWN,
                "identical results for two formal answers do not identify the old link");
        var genericSibling = CourseSubmission.from(both, submitted, Set.of(), true, true);
        require(genericSibling.matches(after) && !genericSibling.matches(otherAnswer) && !genericSibling.matches(before),
                "an observed sibling still makes the placeholder ambiguous when its status is unconfirmed");
        var mixed = CourseSubmission.from(both, both, Set.of(before), true, true);
        require(mixed.matches(after) && mixed.matches(otherAnswer) && !mixed.matches(before),
                "a pending row with no exact answer does not veto two independent explicit receipts");
        var closedSibling = new CourseBackfill.Work("工程制图", "第二份答卷",
                LIST + "task?courseId=543&classId=7&workId=102&answerId=102", "已截止", "", 1);
        var withArchive = CourseSubmission.from(submitted, submitted, Set.of(), true, true, List.of(closedSibling));
        require(withArchive.matches(after) && !withArchive.matches(before),
                "the archive supplies identity even when it provides no submission evidence");
    }

    private static void verifyReviewTargets() {
        var provider = CourseLinks.Provider.UCAS;
        long now = Instant.parse("2026-11-28T12:00:00Z").toEpochMilli();
        long cutoff = CourseReview.cutoff(now, ZoneOffset.UTC);
        String link = LIST + "task?courseId=543&clazzId=7&workId=102";
        String target = CourseReview.target(provider, link, now, null, cutoff);
        require("543/7".equals(target) && target.equals(CourseReview.target(provider, link.replace("clazzId", "classId"), now, null, cutoff)),
                "the two official class field names identify the same reviewed target");
        require("543".equals(CourseReview.target(provider, link.replace("&clazzId=7", ""), now, null, cutoff)),
                "older links without a class still provide a useful course identifier");
        require(CourseReview.target(provider, link + "&classId=8", now, null, cutoff) == null
                && CourseReview.target(provider, link, cutoff - 1, null, cutoff) == null
                && CourseReview.target(CourseLinks.Provider.CHAOXING, link, now, null, cutoff) == null,
                "ambiguous classes, another provider and assignments outside the review window are excluded");
        var targets = Set.of(target);
        require(CourseReview.includes(targets, "543/7") && !CourseReview.includes(targets, "543/8")
                && !CourseReview.includes(targets, "5430/7") && CourseReview.includes(targets, "543")
                && CourseReview.includes(Set.of("543"), "543/7") && !CourseReview.includes(targets, null),
                "known classes rule out collisions while older links without a class stay eligible");
    }

    private static String key(String route) { return CourseLinks.assignmentKey(LIST + route); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
