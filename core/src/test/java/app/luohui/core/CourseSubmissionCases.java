package app.luohui.core;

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
        require(CourseSubmission.from(Set.of(target), Set.of(), Set.of(), true, true).matches(alias),
                "complete scans still match compatible assignment link variants");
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
    }

    private static String key(String route) { return CourseLinks.assignmentKey(LIST + route); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
