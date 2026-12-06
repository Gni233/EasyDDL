package app.easyddl.windows;

import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.Intake;
import app.easyddl.core.WorkBrief;
import app.easyddl.windows.ChaoxingConnect.Provider;
import app.easyddl.windows.ChaoxingConnect.Report;
import app.easyddl.windows.ChaoxingConnect.State;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

public final class CourseCoverageCases {
    private static final Provider PROVIDER = Provider.UCAS;
    private static final String ORIGINAL = "original course intake";
    private static final String CHANGED = "new course intake";

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("course-coverage-");
        long start = System.currentTimeMillis() - 10_000;
        var store = new CourseSync(directory);
        var partial = new Report(PROVIDER, "本学期", 1, 8, false, List.of("程序设计"));
        store.record(partial, ORIGINAL, start);
        var initial = store.snapshot(PROVIDER);
        require(initial.completion() == null && !initial.recentlyComplete(ORIGINAL, start)
                && initial.coverage(CourseProgress.hash(ORIGINAL)).contains("本次核对 1 / 8 门"),
                "a first partial check provides progress and no complete-coverage timestamp");

        var full = new Report(PROVIDER, "本学期", 8, 8, false, List.of());
        store.record(full, ORIGINAL, start + 1);
        var complete = store.snapshot(PROVIDER).completion();
        require(complete.at() == start + 1 && complete.total() == 8
                && store.snapshot(PROVIDER).recentlyComplete(ORIGINAL, start + 1)
                && !store.snapshot(PROVIDER).recentlyComplete(CHANGED, start + 1)
                && !store.snapshot(PROVIDER).recentlyComplete(ORIGINAL, start + 30_002),
                "only a recent complete check of the same scope satisfies the manual check shortcut");

        store.record(partial, ORIGINAL, start + 2);
        var same = new CourseSync(directory).snapshot(PROVIDER);
        require(same.completion().equals(complete) && same.lastAttemptAt() == start + 2
                && !same.recentlyComplete(ORIGINAL, start + 2)
                && same.coverage(CourseProgress.hash(ORIGINAL)).contains("上次完整核对 8 / 8 门"),
                "a newer partial check preserves the earlier full result and prevents skipping the check");

        store.record(new Report(PROVIDER, "本学期", 3, 3, false, List.of("实验课")), CHANGED, start + 3);
        store.failed(PROVIDER, State.TIMEOUT, CHANGED, start + 4);
        var other = new CourseSync(directory).snapshot(PROVIDER);
        String changed = other.coverage(CourseProgress.hash(CHANGED));
        require(other.report().partial() && other.completion().equals(complete) && other.lastAttemptAt() == start + 4
                && changed.contains("上次核对 3 / 3 门") && changed.contains("先前范围完整核对 8 / 8 门")
                && changed.contains("待核对 · 实验课"), "listed gaps and scopes survive failures and restarts");

        store.failed(PROVIDER, State.LOGIN, CHANGED, start + 5);
        store.connected(PROVIDER, CHANGED, start + 6);
        var reconnected = new CourseSync(directory).snapshot(PROVIDER);
        require(reconnected.completion().equals(complete) && !reconnected.recentlyComplete(CHANGED, start + 6),
                "reconnecting preserves recorded coverage and does not complete a check");

        verifyLegacy(directory, full, partial, start + 7);
        deadlineGaps(directory, start);
        System.out.println("PASS Windows retains complete scoped coverage across partial, failed, legacy and reconnected course checks");
    }

    private static void deadlineGaps(Path directory, long now) throws Exception {
        var zone = ZoneId.systemDefault();
        var store = new DesktopInbox(directory.resolve("test-inbox.properties"), zone);
        var day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(6);
        var provider = CourseLinks.Provider.UCAS;
        long missing = homework(store, provider, 41, "", now);
        long dateOnly = homework(store, provider, 42, "截止时间 " + day, now);
        long estimated = homework(store, provider, 43, "剩余 2小时20分钟(抓取时)", now);
        long exact = homework(store, provider, 44, "截止时间 " + day + " 20:00", now);
        long other = homework(store, CourseLinks.Provider.CHAOXING, 45, "", now);
        long done = homework(store, provider, 46, "", now);
        store.setDone(done, true);
        long submitted = homework(store, provider, 47, "", now);
        var keys = Set.of(CourseLinks.assignmentKey(store.item(submitted).link()));
        var scan = new ChaoxingConnect.Scan(List.of(), new CourseSubmission(keys), List.of(), 1, 0, false,
                keys, Set.of(), true, false, List.of(), null);
        store.reconcileCourse(scan, provider, Set.of(), false, now + 1);
        homework(store, provider, 48, "", CourseReview.cutoff(now, zone) - 1);

        var gaps = store.courseDeadlineGaps(provider, now + 2);
        var reasons = gaps.stream().collect(Collectors.toMap(gap -> gap.ref().id(), CourseDeadlineReview.Gap::reason));
        require(reasons.equals(java.util.Map.of(missing, CourseDeadlineReview.Reason.MISSING, dateOnly, CourseDeadlineReview.Reason.DATE_ONLY,
                estimated, CourseDeadlineReview.Reason.ESTIMATED)), "deadline health is scoped to uncertain, recent, open assignments: " + reasons);
        require(store.item(exact).due() != null && store.item(submitted).submitted()
                && store.courseDeadlineGaps(CourseLinks.Provider.CHAOXING, now + 2).getFirst().ref().id() == other,
                "confirmed deadlines and submitted assignments stay quiet; each course source has its own list");
        require(priority(store, missing) == CoursePreviews.Priority.DEADLINE && priority(store, dateOnly) == CoursePreviews.Priority.DEADLINE
                && priority(store, estimated) == CoursePreviews.Priority.DEADLINE && priority(store, exact) == CoursePreviews.Priority.DETAILS
                && priority(store, submitted) == null && priority(store, done) == null,
                "preview ordering uses the same deadline evidence as source health and excludes handled work");
        require(store.deadlinePreviewCourses(provider, now + 2, new CoursePreviews.Attempts()).equals(List.of("876/541")),
                "the next catalog uses the exact course with requested deadline previews");
        var target = store.deadlineTarget(missing);
        long corrected = day.atTime(18, 0).atZone(zone).toInstant().toEpochMilli();
        require(store.applyDeadline(target, new DeadlineEdit(day, corrected)), "save the user's exact deadline");
        require(store.courseDeadlineGaps(provider, now + 2).size() == 2, "the gap clears when the item has a confirmed local time");
        require(priority(store, missing) == CoursePreviews.Priority.DETAILS, "a user-confirmed deadline does not compete for a date slot");
        String key = CourseLinks.assignmentKey(store.item(dateOnly).link());
        require(store.saveWorkPreview(dateOnly, key, new CoursePreviews.Detail(new WorkBrief("", "", ""), corrected))
                && store.courseDeadlineGaps(provider, now + 2).getFirst().ref().id() == estimated
                && store.courseDeadlineGaps(provider, now + 2).size() == 1,
                "the next exact preview also clears the appropriate gap without a manual edit");
    }

    private static CoursePreviews.Priority priority(DesktopInbox store, long id) {
        return store.workPreviewPriority(id, CourseLinks.assignmentKey(store.item(id).link()), null);
    }

    private static long homework(DesktopInbox store, CourseLinks.Provider provider, int number, String deadline, long at) throws Exception {
        String host = provider == CourseLinks.Provider.UCAS ? "mooc.mooc.ucas.edu.cn" : "mooc1.chaoxing.com";
        String address = "https://" + host + "/work/task?courseId=876&clazzId=541&workId=" + number;
        String title = "第" + number + "次作业";
        String schedule = deadline.startsWith("截止时间 ") ? deadline.substring("截止时间 ".length()) : "";
        var work = new DesktopInbox.CourseWork("chaoxing:work:" + address, title, title, "待提交", schedule, address);
        long id = store.capture(new DesktopInbox.Input(DesktopInbox.Channel.CHAOXING, "合成课程", title + "\n待提交\n" + address + '\n' + deadline,
                at, Intake.Kind.HOMEWORK, false, "coverage-test-" + number, work)).id();
        require(id > 0, "capture the official fixture row " + number);
        return id;
    }

    private static void verifyLegacy(Path directory, Report full, Report partial, long now) throws Exception {
        var path = directory.resolve("course-sync-ucas.properties");
        new CourseSync(directory).record(full, ORIGINAL, now);
        removeNewFields(path);
        var legacyFull = new CourseSync(directory).snapshot(PROVIDER);
        require(legacyFull.completion().at() == now && legacyFull.completion().total() == full.total(),
                "explicit complete legacy counts can be recovered");

        new CourseSync(directory).record(partial, ORIGINAL, now + 1);
        removeNewFields(path);
        var legacyPartial = new CourseSync(directory).snapshot(PROVIDER);
        require(legacyPartial.lastCheckedAt() > 0 && legacyPartial.completion() == null,
                "the old timestamp alone cannot prove complete coverage after a partial report");
    }

    private static void removeNewFields(Path path) throws Exception {
        var properties = new Properties();
        try (var input = Files.newBufferedReader(path)) { properties.load(input); }
        properties.keySet().removeIf(key -> key.toString().startsWith("complete"));
        try (var output = Files.newBufferedWriter(path)) { properties.store(output, null); }
    }

    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
