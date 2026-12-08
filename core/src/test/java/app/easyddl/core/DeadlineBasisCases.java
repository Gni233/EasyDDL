package app.easyddl.core;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static app.easyddl.core.DeadlineBasis.Kind.*;
import static app.easyddl.core.ItemRules.Source.*;

public final class DeadlineBasisCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long FIRST = time("2026-11-25T12:00");
    private static final long NEXT = time("2026-11-26T12:00");
    private static final long LATER = time("2026-11-27T12:00");
    private static final String TITLE = "第八次作业";

    public static void main(String[] args) throws Exception {
        prioritizeDeadlinePreviews();
        rotateCoursesWithUnresolvedDeadlines();
        attachmentCards();
        persistDispatchedCoursePreviews();
        readSelectedAssignmentContent();
        var course = original(TITLE + "\n截止时间 2026-12-01", FIRST, CHAOXING, "course-date");
        var group = original(TITLE + "\n截止时间：12月1日 20:00", NEXT, QQ, "group-clock");
        var merged = explain(course, group);
        check(merged.date().exactTime().equals(time("2026-12-01T20:00"))
                && merged.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"), proof(NOTICE, QQ, "group-clock"))),
                "same-day date and clock point to separate originals");
        var differentDay = explain(course, original(TITLE + "\n截止时间：12月2日 20:00", NEXT, QQ, "other-day"));
        check(differentDay.date().time() == null && differentDay.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"))),
                "an unrelated day cannot supply a time");

        var later = original(TITLE + "\n截止时间由12月1日 20:00调整到12月2日 21:00", NEXT, WECHAT, "extension");
        var same = original(TITLE + "\n截止时间 2026-12-01", LATER, CHAOXING, "unchanged-list");
        var revised = explain(course, later, same);
        check(revised.date().exactTime().equals(time("2026-12-02T21:00")) &&
                revised.proofs().equals(List.of(proof(REVISION, WECHAT, "extension"))),
                "the old platform time reappearing does not replace the amendment");
        var official = original(TITLE + "\n截止时间 2026-12-03 22:00", LATER, CHAOXING, "new-list");
        check(explain(course, later, official).proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "new-list"))),
                "an actual later platform change supersedes the amendment");
        var competing = original(TITLE + "\n延期到12月3日 21:00", NEXT, QQ, "competing-extension");
        check(explain(group, later, competing).date() == null &&
                explain(group, later, competing).proofs().equals(List.of(proof(CONFLICT, null, null))),
                "competing revisions have no supported clock or source link");

        var clock = original(TITLE + "\n剩余 2小时20分钟(抓取时)", FIRST, CHAOXING, "countdown");
        var estimate = explain(clock);
        check(estimate.date().time().equals(time("2026-11-25T14:20")) && estimate.date().exactTime() == null
                && estimate.proofs().equals(List.of(proof(COUNTDOWN, CHAOXING, "countdown"))), "countdown stays an estimate");
        var atAGlance = estimate.date().point(ZONE);
        check(atAGlance.axisCaption(Intake.Kind.HOMEWORK, false, false).equals("约 14:20 截止")
                && atAGlance.scanTime(Intake.Kind.HOMEWORK, atAGlance.day(), true).equals("今天 约 14:20 截止")
                && atAGlance.recoveredCaption(Intake.Kind.HOMEWORK).equals("2026-11-25 约 14:20 截止"),
                "the agenda marks an estimated clock instead of presenting it as exact");
        long afternoon = time("2026-11-25T13:00");
        var evening = HomeworkDates.fromTime(time("2026-11-25T20:00"), false, ZONE);
        var dateOnly = new HomeworkDates.Date(evening.day(), null, false);
        var elapsed = HomeworkDates.fromTime(time("2026-11-25T11:00"), false, ZONE);
        check(DeadlinePresentation.nearest(java.util.stream.Stream.of(dateOnly, evening, elapsed), afternoon, ZONE)
                        .equals("最近的截止时间是今晚 20:00。")
                && DeadlinePresentation.nearest(java.util.stream.Stream.of(dateOnly), afternoon, ZONE).equals("最近的截止日期是今天。")
                && DeadlinePresentation.nearest(java.util.stream.Stream.of(elapsed), afternoon, ZONE).isEmpty(),
                "nearest upcoming cutoff uses the local day and a known time before a date-only value on the same day");
        check(DeadlinePresentation.card(evening, afternoon, ZONE, true).equals(new DeadlinePresentation.Card("今天 20:00", "剩余 7 小时"))
                && DeadlinePresentation.row(evening, afternoon, ZONE, true).equals(new DeadlinePresentation.Row("20:00", "剩余 7 小时"))
                && DeadlinePresentation.card(estimate.date(), afternoon, ZONE, true).equals(new DeadlinePresentation.Card("今天约 14:20", ""))
                && DeadlinePresentation.row(estimate.date(), afternoon, ZONE, true).equals(new DeadlinePresentation.Row("约 14:20", "今天")),
                "the concise row and urgent card separate verified clocks from estimates");
        var dayGuess = explain(original(TITLE + "\n剩余 2天(抓取时)", FIRST, CHAOXING, "day-guess"));
        check(dayGuess.date().approximate() && dayGuess.date().time() == null, "rough countdown may only establish a day");
        var details = HomeworkDates.explain(List.of(course), "截止时间 2026-12-02 18:00", FIRST, ZONE, List.of(), Set.of());
        check(details.date().exactTime().equals(time("2026-12-02T18:00")) &&
                details.proofs().equals(List.of(proof(COURSE_DETAIL, CHAOXING, null))), "detail is distinct from the list");
        structuredCourseDetail(course, clock, later, official);
        verifiedDetailsTeachOneScopedRule();

        var saved = DeadlineBasis.explain(null, revised.date().time(), ZONE, false, () -> revised);
        check(saved.equals(revised), "persistent numeric value can still point at its original");
        var fallback = DeadlineBasis.explain(null, revised.date().time(), ZONE, false, () -> differentDay);
        check(fallback.date().equals(revised.date()) && fallback.proofs().equals(List.of(proof(STORED, null, null))),
                "stale evidence cannot explain the stored value");
        var restored = DeadlineBasis.explain(null, revised.date().time(), ZONE, true, DeadlineBasis::empty);
        check(restored.date().equals(revised.date()) && restored.proofs().equals(List.of(proof(SYNCED, null, null))),
                "an imported summary carries time without local evidence");
        var newSource = DeadlineBasis.explain(null, restored.date().time(), ZONE, false, () -> revised);
        check(newSource.equals(revised), "reconnecting exact evidence replaces the sync-only explanation");

        var manual = new DeadlineEdit(LocalDate.parse("2026-12-04"), null).confirm(null, LATER);
        var corrected = DeadlineBasis.explain(DeadlineEdit.corrected(manual), revised.date().time(), ZONE, false, () -> {
            throw new AssertionError("a manual choice does not need to read originals");
        });
        check(corrected.date().time() == null && corrected.date().day().equals(LocalDate.parse("2026-12-04"))
                && corrected.proofs().equals(List.of(proof(MANUAL, null, null))), "date-only correction also overrides an exact source");
        var reset = new DeadlineEdit(null, null).confirm(manual, LATER + 1);
        check(DeadlineBasis.explain(DeadlineEdit.corrected(reset), revised.date().time(), ZONE, false, () -> revised).equals(revised),
                "restoring uses the newest available source");

        String verifiedGroup = "a".repeat(64);
        var rule = new HomeworkTiming.Rule(verifiedGroup, "作答关门时间");
        var learned = new HomeworkDates.Evidence(TITLE + "\n作答关门时间：12月1日 21:00", NEXT, QQ, verifiedGroup, "learned");
        var learnedBasis = HomeworkDates.explain(List.of(course, learned), null, FIRST, ZONE, List.of(), Set.of(rule));
        check(learnedBasis.date().exactTime().equals(time("2026-12-01T21:00"))
                && learnedBasis.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"), proof(LEARNED_NOTICE, QQ, "learned"))),
                "learned label cites the group post that supplied the time");
        homeworkReplay(verifiedGroup, rule);
        var marker = HomeworkDates.explainMarked(List.of(original("本校实验室预约\n预约关门：12月1日 19:00", NEXT, WECHAT, "rule")),
                ZONE, List.of(new ItemRules.DeadlineMarker(WECHAT, "预约关门")));
        check(marker.date().exactTime().equals(time("2026-12-01T19:00")) && marker.proofs().equals(List.of(proof(RULE, WECHAT, "rule"))),
                "a non-homework deadline can point to a configured notice field");
        signupLearning(verifiedGroup, rule);
        questions(merged, revised, corrected, restored, estimate, details);
        System.out.println("PASS deadline basis for source priority, amendments, estimates, manual corrections, sync-only dates and learned rules");
    }

    private static void readSelectedAssignmentContent() throws Exception {
        var placeholder = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=8&answerId=0";
        var observed = "https://mooc.mooc.ucas.edu.cn/mooc-ans/mooc2/work/dowork?courseId=17&classId=21&workId=8&answerId=31";
        var details = new org.json.JSONObject().put("overview", "题量: 1 满分: 100\n作答时间: 11-24 21:06 至 12-06 23:00")
                .put("prompts", "判断以下关系是否为等价关系。").put("deadline", "2026-12-06 23:00").put("deadlinePage", observed);
        var issued = CoursePreviews.readAssignmentContent(details, placeholder, observed, ZONE);
        check(issued != null && issued.work().hasAssignmentContent(TITLE) && issued.deadline() == null,
                "the issued answer can show its question without overriding the older item's deadline");
        var exact = CoursePreviews.readAssignmentContent(details, placeholder.replace("answerId=0", "answerId=31"), observed, ZONE);
        check(exact != null && exact.deadline().equals(time("2026-12-06T23:00")), "the exact answer may also fill its confirmed deadline");
        check(CoursePreviews.readAssignmentContent(details, placeholder.replace("answerId=0", "answerId=30"), observed, ZONE) == null
                        && CoursePreviews.readAssignmentContent(details, placeholder, observed.replace("classId=21", "classId=22"), ZONE) == null,
                "other answers and classes cannot populate the opened item");
        check(!new WorkBrief(details.getString("overview"), "", "").hasAssignmentContent(TITLE)
                        && new WorkBrief("请写出证明。", "", "").hasAssignmentContent(TITLE),
                "metadata-only legacy caches need a read but an assignment with instructions alone is complete");
        var redundant = new WorkBrief(TITLE + "\n题量: 1 满分: 100\n作答时间:12-02 20:33至12-06 17:00\n请写出证明。",
                "第 1 题\n请写出证明。", "");
        check(redundant.displayOverview(TITLE).isEmpty(), "omit platform metadata and instructions already shown with the question");
        var questions = new WorkBrief("", "作业题目\n1. (简答题)\n写出推导过程。\n\n2. （计算题，10分）给出结果。", "");
        check(questions.displayPrompts().equals("写出推导过程。\n\n2. 给出结果。"), "omit standalone labels and preserve the actual problems");
        check(!new WorkBrief("", "1. (简答题)", "").hasAssignmentContent(TITLE), "a bare question label does not count as the body");
        String teacherNote = "满分: 100，请附源代码。\n  作答时间：请以老师发的通知为准。";
        var withNotes = new WorkBrief("题量:1 满分:100\n" + teacherNote, "第 1 题", "");
        check(withNotes.displayOverview(TITLE).equals(teacherNote), "keep teacher instructions even on lines beginning with platform field labels");
    }

    private static void prioritizeDeadlinePreviews() {
        var attempts = new CoursePreviews.Attempts();
        var details = preview(41, CoursePreviews.Priority.DETAILS);
        var missing = preview(42, CoursePreviews.Priority.DEADLINE);
        var next = preview(43, CoursePreviews.Priority.DEADLINE);
        var later = preview(44, CoursePreviews.Priority.DEADLINE);
        var offered = List.of(details, missing, missing, next);
        check(attempts.select(offered, 0, FIRST).isEmpty()
                && attempts.select(offered, 1, FIRST).equals(List.of(missing)), "a later deadline gap needs the last preview slot");
        attempts.dispatched(List.of(missing.candidate().reference()), FIRST);
        check(attempts.select(offered, 2, FIRST + 1).equals(List.of(next, details)),
                "a candidate beyond the real budget is still eligible on the next offer");
        attempts.dispatched(List.of(next.candidate().reference(), details.candidate().reference()), FIRST + 1);
        long afterCooldown = FIRST + Duration.ofHours(3).toMillis() + 1;
        check(attempts.select(List.of(missing, later), 1, afterCooldown).equals(List.of(later)),
                "an untried date gap gets a slot before an older failed attempt");
        var duplicates = new CoursePreviews.Attempts();
        var alias = new CoursePreviews.Request(missing.id(),
                CoursePreviews.candidate(missing.candidate().reference().replace("clazzId", "classId"),
                        missing.candidate().url().replace("clazzId", "classId")), CoursePreviews.Priority.DEADLINE);
        check(duplicates.select(List.of(missing, alias, next, later, details), 5, FIRST).equals(List.of(missing, next, later)),
                "one assignment consumes one slot and the maximum stays three");
    }

    private static CoursePreviews.Request preview(int id, CoursePreviews.Priority priority) {
        String reference = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=" + id;
        return new CoursePreviews.Request(id, CoursePreviews.candidate(reference, reference.replace("/task", "/detail")), priority);
    }

    private static void rotateCoursesWithUnresolvedDeadlines() {
        var attempts = new CoursePreviews.Attempts();
        var provider = CourseLinks.Provider.UCAS;
        var first = preview(51, CoursePreviews.Priority.DEADLINE);
        String again = preview(52, CoursePreviews.Priority.DEADLINE).candidate().reference();
        String other = preview(53, CoursePreviews.Priority.DEADLINE).candidate().reference().replace("courseId=17", "courseId=18");
        String incomplete = other.replace("&clazzId=21", "").replace("courseId=18", "courseId=19");
        String external = other.replace("mooc.mooc.ucas.edu.cn", "mooc1.chaoxing.com").replace("courseId=18", "courseId=20");
        var gaps = List.of(gap(first.candidate().reference()), gap(again), gap(other), gap(incomplete), gap(external));
        check(CourseDeadlineReview.previewCourses(provider, gaps, attempts, FIRST, gap -> true).equals(List.of("17/21", "18/21")),
                "catalog ordering uses only exact targets on the selected platform");
        attempts.select(List.of(first), 1, FIRST);
        attempts.dispatched(List.of(first.candidate().reference()), FIRST);
        check(CourseDeadlineReview.previewCourses(provider, gaps, attempts, FIRST + 1, gap -> true).equals(List.of("18/21", "17/21")),
                "the course without a prior attempt goes ahead even if the first course has another untried gap");
        check(CourseDeadlineReview.previewCourses(provider, gaps, attempts, FIRST + 1, gap -> !again.equals(gap.assignment())).equals(List.of("18/21")),
                "a course whose only eligible assignment is cooling down waits for another run");
    }

    private static void attachmentCards() throws Exception {
        String url = "https://mooc.mooc.ucas.edu.cn/resource/lab.zip";
        var raw = new org.json.JSONObject().put("attachments", "lab.zip").put("files", new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "lab.zip").put("size", "840 KB").put("href", url))
                .put(new org.json.JSONObject().put("name", "lab.zip").put("href", "https://elsewhere.example/bad.zip"))
                .put(new org.json.JSONObject().put("name", "manual.pdf").put("size", "unknown").put("href", "javascript:alert(1)")));
        var work = CoursePreviews.readDetail(raw, "", ZONE).work();
        check(work.files().size() == 2 && work.files().get(0).href().equals(url)
                        && work.files().get(0).metadata().equals("ZIP · 840 KB")
                        && work.files().get(1).href().isEmpty() && work.files().get(1).metadata().equals("PDF"),
                "attachment cards retain names and official links without accepting script or unrelated addresses");
        check(work.excerpt(WorkBrief.Section.ATTACHMENTS, TITLE).equals("lab.zip\nmanual.pdf"),
                "attachment excerpts contain filenames only");
        var legacy = new WorkBrief("", "", "old.docx\nmanual.pdf");
        check(legacy.files().getFirst().metadata().equals("DOCX") && legacy.files().getFirst().href().isEmpty()
                        && WorkAttachments.prefer(legacy.attachments(), work.attachments()).equals(work.attachments()),
                "cached filename-only attachments still display and can be enriched");
        String embedId = "example123";
        var embedded = new org.json.JSONObject().put("attachmentsScanned", true).put("files", new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "课件.docx").put("size", "23.06 KB").put("embedId", embedId))
                .put(new org.json.JSONObject().put("name", "fake.pdf").put("embedId", embedId + "?extra=1")));
        var inspected = CoursePreviews.readDetail(embedded, "", ZONE).work();
        check(WorkAttachments.scanned(inspected.attachments()) && inspected.files().getFirst().embedId().equals(embedId)
                        && inspected.files().getLast().embedId().isEmpty(),
                "record the official iframe file and reject malformed file identities");
        check(!WorkAttachments.scanned(work.attachments()) && !WorkAttachments.scanned("")
                        && WorkAttachments.prefer(work.attachments(), inspected.attachments()).equals(inspected.attachments()),
                "upgrade cached links and empty attachment fields after a full scan");
        var empty = CoursePreviews.readDetail(new org.json.JSONObject().put("attachmentsScanned", true)
                .put("files", new org.json.JSONArray()), "", ZONE).work();
        check(WorkAttachments.scanned(empty.attachments()) && !CoursePreviews.available(empty, TITLE)
                        && WorkAttachments.read(WorkAttachments.prefer(legacy.attachments(), empty.attachments())).size() == 2,
                "remember a verified empty scan and retain filenames cached earlier");
        var graphics = new org.json.JSONObject().put("attachmentsScanned", true).put("files", new org.json.JSONArray())
                .put("images", new org.json.JSONArray()
                        .put(new org.json.JSONObject().put("image", "https://pu.ananas.chaoxing.com/photo.png").put("caption", "示意图"))
                        .put(new org.json.JSONObject().put("image", "https://unrelated.example/photo.png")));
        var illustrated = CoursePreviews.readDetail(graphics, "", ZONE).work();
        check(illustrated.images().size() == 1 && illustrated.images().getFirst().caption().equals("示意图")
                        && illustrated.hasAssignmentContent(TITLE)
                        && WorkAttachments.read(WorkAttachments.prefer(legacy.attachments(), illustrated.attachments())).size() == 2,
                "keep official illustrations with their captions and upgrade cached filenames");
        var teacherFile = new WorkAttachments.File("作业 格式.docx", "23 KB", "", embedId);
        String preview = CourseMedia.preview(url, teacherFile);
        check(preview.startsWith("https://mooc.mooc.ucas.edu.cn/mooc-ans/ueditorupload/read?objectId=example123")
                        && preview.contains("%20") && CourseMedia.downloadable(teacherFile) && CourseMedia.previewable(teacherFile)
                        && CourseMedia.address("http://cs.mooc.ucas.edu.cn/download/example123").startsWith("https://"),
                "official preview paths are derived from the validated assignment and selected file");
    }

    private static void persistDispatchedCoursePreviews() throws Exception {
        var directory = Files.createTempDirectory("course-preview-journal-");
        var current = CoursePreviews.Attempts.forDirectory(directory);
        check(current == CoursePreviews.Attempts.forDirectory(directory.resolve(".")), "course runners share one journal per workspace");
        var first = preview(61, CoursePreviews.Priority.DEADLINE);
        var unissued = preview(62, CoursePreviews.Priority.DEADLINE);
        var requested = List.of(first, unissued);
        check(current.select(requested, 2, FIRST).equals(requested), "two provisional reservations");
        check(current.select(requested, 2, FIRST + 1).isEmpty(), "parallel offers do not duplicate reserved requests");
        var file = directory.resolve("course-preview-attempts.tsv");
        check(!Files.exists(file), "reserving does not create an attempt record");
        String issued = first.candidate().reference();
        current.dispatched(List.of(issued, preview(99, CoursePreviews.Priority.DEADLINE).candidate().reference()), FIRST + 2);
        String row = Files.readString(file);
        check(row.matches("[0-9a-f]{64}\\t[0-9]+\\t[0-9a-f]{64}\\R"), "one dispatched row without a URL or course identifier");
        Files.writeString(file, "invalid\trow\n", StandardOpenOption.APPEND);
        var reopened = new CoursePreviews.Attempts(directory);
        String alias = issued.replace("/task", "/detail").replace("clazzId", "classId");
        check(!reopened.ready(alias, FIRST + 3) && reopened.ready(unissued.candidate().reference(), FIRST + 3),
                "restart respects the issued alias and drops an unsent reservation");
        String sibling = issued.replace("courseId=17", "courseId=18");
        check(CourseDeadlineReview.previewCourses(CourseLinks.Provider.UCAS, List.of(gap(unissued.candidate().reference()), gap(sibling)),
                        reopened, FIRST + 3, gap -> true).equals(List.of("18/21", "17/21")), "restart keeps the per-course rotation");
        check(current.ready(unissued.candidate().reference(), FIRST + Duration.ofSeconds(31).toMillis()), "an undispatched reservation expires promptly");
        check(reopened.ready(alias, FIRST + Duration.ofDays(8).toMillis()) && Files.size(file) == 0,
                "old rows are physically pruned when the journal is next used");
    }

    private static CourseDeadlineReview.Gap gap(String address) {
        return new CourseDeadlineReview.Gap(new AgendaSelection.Ref(1, address), TITLE, CourseDeadlineReview.Reason.MISSING, address);
    }

    private static void structuredCourseDetail(HomeworkDates.Evidence dateOnly, HomeworkDates.Evidence countdown,
                                               HomeworkDates.Evidence revision, HomeworkDates.Evidence laterList) throws Exception {
        long exact = time("2026-12-01T23:59");
        String page = "https://mooc.mooc.ucas.edu.cn/work/detail?courseId=52&clazzId=21&workId=8";
        String key = CourseLinks.assignmentKey(page);
        var work = new org.json.JSONObject().put("deadline", "2026-12-01 23:59").put("deadlinePage", page)
                .put("prompts", "题干包含示例日期。");
        var live = CoursePreviews.readDetail(work, key, ZONE);
        var preview = new org.json.JSONObject().put("work", work).put("reference", page.replace("/detail", "/task"));
        check(live.deadline().equals(exact) && CoursePreviews.read(preview, key, ZONE).equals(live),
                "both qualified detail paths pass the same original text and exact clock");
        check(CoursePreviews.readDetail(work, CourseLinks.assignmentKey(page.replace("clazzId=21", "clazzId=22")), ZONE).deadline() == null
                        && CoursePreviews.read(preview, CourseLinks.assignmentKey(page.replace("workId=8", "workId=9")), ZONE) == null,
                "a wrong class or assignment cannot move a deadline");
        check(CoursePreviews.readDetail(work.put("deadline", "2026-02-29 23:59"), key, ZONE).deadline() == null,
                "calendar validation rejects invalid day fields");
        check(CoursePreviews.readDetail(work.put("deadline", "2026-11-01 01:30"), key,
                ZoneId.of("America/New_York")).deadline() == null, "an ambiguous local clock is not an exact instant");
        check(CoursePreviews.readDetail(work.put("deadline", "2026-12-01"), key, ZONE).deadline() == null,
                "date only is not converted to midnight");

        var expected = List.of(proof(COURSE_DETAIL, CHAOXING, null));
        long exactNearCountdown = time("2026-11-25T14:21");
        var lifted = HomeworkDates.explain(List.of(countdown), null, exactNearCountdown, FIRST, ZONE, List.of(), Set.of());
        check(lifted.date().exactTime().equals(exactNearCountdown) && lifted.proofs().equals(expected),
                "structured workspace deadline supersedes the corresponding list countdown");
        var refined = HomeworkDates.explain(List.of(dateOnly), null, exact, FIRST, ZONE, List.of(), Set.of());
        check(refined.date().exactTime().equals(exact) && refined.proofs().equals(expected),
                "a verified detail fills the clock of the same formal date");
        check(HomeworkDates.courseDetailTime(List.of(dateOnly), exact, ZONE).equals(exact), "matching calendar evidence clears attention");
        check(HomeworkDates.courseDetailTime(List.of(laterList), exact, ZONE) == null, "an earlier detail cannot overwrite a different formal date");
        var corrected = HomeworkDates.explain(List.of(dateOnly, laterList), "截止时间 2026-12-01 23:59", exact, LATER,
                ZONE, List.of(), Set.of());
        check(corrected.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "new-list"))), "no legacy fallback for contradicted structured detail");
        var amended = HomeworkDates.explain(List.of(dateOnly, revision), null, exact, LATER, ZONE, List.of(), Set.of());
        check(amended.proofs().equals(List.of(proof(REVISION, WECHAT, "extension")))
                        && HomeworkDates.courseDetailTime(List.of(dateOnly, revision), exact, ZONE) == null,
                "an active group revision still controls the effective deadline");
    }

    private static void verifiedDetailsTeachOneScopedRule() throws Exception {
        String group = "e".repeat(64);
        String marker = "作答关门时间";
        String page = "https://mooc.mooc.ucas.edu.cn/work/detail?courseId=438&clazzId=39&workId=";
        long firstClock = time("2026-12-01T21:00");
        long secondClock = time("2026-12-04T22:00");
        var firstNotice = new HomeworkDates.Evidence("私有课程第一份作业\n" + marker + "：12月1日 21:00", FIRST, QQ, group);
        var secondNotice = new HomeworkDates.Evidence("私有课程第二份作业\n" + marker + "：12月4日 22:00", NEXT, QQ, group);
        var clockOnly = original("第一份作业\n剩余 5天9小时(抓取时)", FIRST, CHAOXING, "course-a");
        var dayOnly = original("第二份作业\n截止时间 2026-12-04", NEXT, CHAOXING, "course-b");
        var firstKey = CourseLinks.assignmentKey(page + "11");
        var secondKey = CourseLinks.assignmentKey(page + "12");
        var firstOriginals = List.of(firstNotice, clockOnly);
        var secondOriginals = List.of(secondNotice, dayOnly);
        check(HomeworkTiming.samples(firstKey, firstOriginals, FIRST, ZONE).isEmpty(), "a relative countdown alone cannot teach timing");
        check(HomeworkTiming.samples(firstKey, List.of(firstNotice), firstClock, FIRST, ZONE).isEmpty(),
                "a detail clock requires local formal course evidence and a verified group");
        check(HomeworkTiming.samples(firstKey, List.of(firstNotice, original("旧同步摘要", 0, CHAOXING, "snapshot")),
                firstClock, FIRST, ZONE).isEmpty(), "an untimed cached summary is not a local course reading");
        check(HomeworkTiming.samples(secondKey, secondOriginals, firstClock, FIRST, ZONE).isEmpty(),
                "a structured clock disagreeing with a formal date stays out of learning");
        check(HomeworkTiming.samples(firstKey, firstOriginals, firstClock, FIRST + 1, ZONE).isEmpty(),
                "new detail evidence does not bring an old group post into the learning period");
        var revision = original("第一份作业延期到12月2日21:00", NEXT, WECHAT, "later-correction");
        check(HomeworkTiming.samples(firstKey, List.of(firstNotice, clockOnly, revision), firstClock, FIRST, ZONE).isEmpty(),
                "a stale detail clock and a confirmed revision do not teach a contradictory time");

        var samples = new java.util.ArrayList<>(HomeworkTiming.samples(firstKey, firstOriginals, firstClock, FIRST, ZONE));
        check(samples.size() == 1 && HomeworkTiming.candidates(samples, ZONE).isEmpty(), "a single verified assignment remains local");
        var alias = CourseLinks.assignmentKey((page + "11").replace("clazzId", "classId").replace("/detail", "/task"));
        var duplicated = new java.util.ArrayList<>(samples);
        duplicated.addAll(HomeworkTiming.samples(alias, secondOriginals, secondClock, FIRST, ZONE));
        check(HomeworkTiming.candidates(duplicated, ZONE).isEmpty(), "course aliases cannot provide a second independent assignment");
        samples.addAll(HomeworkTiming.samples(secondKey, secondOriginals, secondClock, FIRST, ZONE));
        var corpus = HomeworkPatterns.corpus(List.of(), List.of(), List.of(), samples, ZONE);
        var field = new HomeworkTiming.Rule(group, marker);
        check(corpus.timing().equals(List.of(field)), "two verified clocks teach one group-specific field");
        var training = HomeworkPatterns.Rules.empty().training(corpus, Set.of());
        var prompt = HomeworkPatterns.request("fixture", training.request()).toString();
        check(prompt.contains(marker) && !prompt.contains(group) && !prompt.contains("私有课程")
                        && !prompt.contains("courseId") && !prompt.contains("2026-12-"),
                "official evidence stays local while the model receives the field label");
        var learned = HomeworkPatterns.response("{\"rules\":[],\"deadlineLabels\":[\"作答关门时间\",\"无关标签\"]}", training.request());
        var saved = training.finish(learned);
        check(saved.timing().equals(Set.of(field)) && !saved.training(corpus, Set.of()).request().usable(),
                "only corroborated labels survive and the unchanged corpus needs no new model call");
        var next = new HomeworkDates.Evidence("第三份作业\n" + marker + "：12月5日 20:30", LATER, QQ, group, "next");
        var sameGroup = HomeworkDates.explain(List.of(next), null, LATER, ZONE, List.of(), saved.timing());
        check(sameGroup.date().exactTime().equals(time("2026-12-05T20:30"))
                        && sameGroup.proofs().equals(List.of(proof(LEARNED_NOTICE, QQ, "next"))),
                "subsequent messages use the approved rule without asking the model again");
        var other = new HomeworkDates.Evidence(next.body(), LATER, QQ, "b".repeat(64));
        check(HomeworkDates.explain(List.of(other), null, LATER, ZONE, List.of(), saved.timing()).date() == null,
                "a different group cannot inherit the rule merely by using the same label");
    }

    private static void homeworkReplay(String group, HomeworkTiming.Rule rule) {
        String body = TITLE + "\n作答关门时间：明晚八点";
        long firstPost = time("2026-11-27T08:00");
        long secondPost = time("2026-11-28T08:00");
        long due = time("2026-11-28T20:00");
        var original = new HomeworkDates.Evidence(body, firstPost, QQ, group, "first-homework");
        var copy = new HomeworkDates.Evidence(body, secondPost, QQ, group, "copy-homework");
        var learned = Set.of(rule);
        var initial = HomeworkDates.explain(List.of(original), null, firstPost, ZONE, List.of(), learned);
        check(initial.date() != null && initial.date().exactTime().equals(due), "initial learned homework time is valid");
        var replayed = HomeworkDates.explain(List.of(copy, original), null, secondPost, ZONE, List.of(), learned);
        check(replayed.equals(initial) && replayed.proofs().equals(List.of(proof(LEARNED_NOTICE, QQ, "first-homework"))),
                "an exact replay of homework in the same verified group keeps the date and the earliest original");

        var official = original(TITLE + "\n截止时间 2026-11-28 20:00", firstPost, CHAOXING, "official-homework");
        var examples = HomeworkTiming.samples("work1", List.of(copy, official, original), firstPost, ZONE);
        check(examples.size() == 1 && examples.get(0).reported().exactTime().equals(due)
                && HomeworkTiming.conflicts(examples, ZONE).isEmpty(), "the replay does not invalidate the learned field during training");
        check(HomeworkTiming.samples("work1", List.of(copy, official, original), firstPost + 1, ZONE).isEmpty(),
                "a replay cannot bring an old sample into the learning window");

        var changed = new HomeworkDates.Evidence(body.replace("八点", "九点"), secondPost, QQ, group, "changed-homework");
        var disputed = HomeworkDates.explain(List.of(copy, original, changed), null, secondPost, ZONE, List.of(), learned);
        check(disputed.date() == null && disputed.proofs().equals(List.of(proof(CONFLICT, QQ, "first-homework"),
                proof(CONFLICT, QQ, "changed-homework"))), "a different deadline still reports both conflicting originals");
        var officialBasis = HomeworkDates.explain(List.of(changed, official, copy, original), null, secondPost, ZONE, List.of(), learned);
        check(officialBasis.date().exactTime().equals(due) && officialBasis.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "official-homework"))),
                "an exact course date takes priority over group disagreement");
        var late = new HomeworkDates.Evidence(body, firstPost + NoticeCopies.WINDOW + 1, QQ, group, "late-homework");
        var other = new HomeworkDates.Evidence(body, secondPost, QQ, "b".repeat(64), "different-group");
        check(HomeworkDates.explain(List.of(late, original), null, late.observedAt(), ZONE, List.of(), learned).date() == null,
                "copy recognition is limited to closely spaced posts");
        check(HomeworkDates.explain(List.of(other, original), null, secondPost, ZONE, List.of(),
                Set.of(rule, new HomeworkTiming.Rule(other.group(), rule.marker()))).date() == null,
                "identical words from another verified group do not inherit this group's post time");
    }

    private static void signupLearning(String group, HomeworkTiming.Rule homework) throws Exception {
        String marker = "报名窗口关闭";
        var signup = new HomeworkTiming.Rule(Intake.Kind.EVENT, group, marker);
        String formOne = "https://wj.qq.com/s2/11111/abcd/";
        String formTwo = "https://wj.qq.com/s2/22222/efgh/";
        String titleOne = "公共数据实践工作坊";
        String titleTwo = "声音设计体验工作坊";
        String page = "https://www.example.org/notice/1.htm";
        var state = new GeneralItems.State("page1", "https://www.example.org", FIRST, GeneralItems.Status.OPEN);
        long firstDate = time("2026-12-01T19:00");
        long secondDate = time("2026-12-02T20:00");
        var published = SignupMatch.learningPublication("官网" + AnnouncementDetails.ARTICLE_SUFFIX,
                titleOne + "报名通知\n" + page + "\n报名入口 " + formOne + "\n报名截止时间：2026年12月1日19:00", page,
                firstDate, FIRST, ZONE, state, formOne);
        check(published != null && published.key().deadline() == firstDate, "only inspected publication with the same signup form sets the reference");
        var second = new SignupMatch.Published(new SignupMatch.Key(titleTwo, secondDate), GeneralItems.signupKey(formTwo));
        var firstCopy = new HomeworkDates.Evidence(titleOne + "报名通知\n" + marker + "：12月1日19:00\n报名入口：" + formOne, FIRST, WECHAT, group, "copy1");
        var secondCopy = new HomeworkDates.Evidence(titleTwo + "报名通知\n" + marker + "：12月2日20:00\n报名入口：" + formTwo, NEXT, WECHAT, group, "copy2");
        var samples = new java.util.ArrayList<>(HomeworkTiming.signupSamples(published, List.of(firstCopy), FIRST, ZONE));
        check(samples.size() == 1 && HomeworkTiming.candidates(samples, ZONE).isEmpty(), "one pair cannot teach the field");
        samples.addAll(HomeworkTiming.signupSamples(second, List.of(new HomeworkDates.Evidence(secondCopy.body().replace(formTwo, formOne),
                NEXT, WECHAT, group, "wrong"), secondCopy), FIRST, ZONE));
        check(samples.size() == 2 && HomeworkTiming.candidates(samples, ZONE).equals(List.of(signup)), "only independent matching forms from the same group teach");
        var corpus = new HomeworkPatterns.Corpus(List.of(), List.of(), List.of(), List.of(homework, signup));
        String message = HomeworkPatterns.request("fixture", corpus).getJSONArray("messages").getJSONObject(1).getString("content");
        check(message.contains(marker) && !message.contains(group) && !message.contains(titleOne) && !message.contains(formOne),
                "learning sends only candidate labels, no group, times or links");
        var learned = HomeworkPatterns.response("{\"rules\":[],\"deadlineLabels\":[\"作答关门时间\"],\"signupDeadlineLabels\":[\"报名窗口关闭\",\"开场时间\"]}", corpus);
        check(HomeworkPatterns.Rules.read(learned.json().toString()).equals(learned) && learned.timing().equals(Set.of(homework, signup)),
                "kind survives old rule format and an unproven label is excluded");
        var later = new HomeworkDates.Evidence("项目交流晚会报名通知\n" + marker + "：明晚八点", NEXT, WECHAT, group, "new");
        var result = HomeworkTiming.signupDeadline(List.of(later), ZONE, learned.timing());
        check(result.date().exactTime().equals(time("2026-11-27T20:00")) && result.proofs().equals(List.of(proof(LEARNED_NOTICE, WECHAT, "new"))),
                "new original uses its own post time and points to the original");
        var otherGroup = new HomeworkDates.Evidence(later.body(), NEXT, WECHAT, "b".repeat(64), "other");
        var question = new HomeworkDates.Evidence(later.body() + "？", NEXT, WECHAT, group, "question");
        var conflict = new HomeworkDates.Evidence(later.body().replace("八点", "九点"), NEXT, WECHAT, group, "conflict");
        var replay = new HomeworkDates.Evidence(later.body(), LATER, WECHAT, group, "forwarded");
        check(HomeworkTiming.signupDeadline(List.of(replay, later), ZONE, learned.timing()).equals(result),
                "a later exact forward retains the date anchored to the earlier original");
        var disputed = HomeworkTiming.signupDeadline(List.of(later, conflict), ZONE, learned.timing());
        check(HomeworkTiming.signupDeadline(List.of(otherGroup, question), ZONE, learned.timing()).date() == null
                        && disputed.date() == null && disputed.proofs().stream().map(DeadlineBasis.Proof::evidenceKey).toList().equals(List.of("new", "conflict")),
                "other groups, questions and conflicting notices do not provide a clock");
        var questionTime = AgendaItemQuery.read("刚才那条为什么是周五截止？");
        var answers = questionTime.answer(facts(new AgendaSelection.Ref(1, group), disputed), ZONE);
        check(answers.stream().filter(answer -> answer.evidence() != null).map(answer -> answer.evidence().proof().evidenceKey()).toList()
                .equals(List.of("new", "conflict")), "both conflicting originals are directly openable from the explanation");
        String label = "同名活动群";
        String named = AgendaSource.groupKey(Intake.Source.WECHAT, label);
        String receipts = AgendaSource.withReceipt(named, NEXT, group, NEXT);
        check(HomeworkTiming.verifiedGroup(WECHAT, receipts, NEXT, label).equals(group)
                        && HomeworkTiming.verifiedGroup(WECHAT, receipts, NEXT, "其他群").isEmpty()
                        && HomeworkTiming.verifiedGroup(WECHAT, AgendaSource.withReceipt(receipts, NEXT, "b".repeat(64), NEXT), NEXT, label).isEmpty(),
                "use the one verified conversation alongside the visible group, with no match when two are possible");
    }

    private static void questions(DeadlineBasis merged, DeadlineBasis revised, DeadlineBasis corrected, DeadlineBasis restored,
                                  DeadlineBasis estimate, DeadlineBasis details) throws Exception {
        var question = AgendaItemQuery.read("刚才那条为什么是周五截止？");
        check(question != null && !question.reference().query() && question.asksTimeBasis(), "why phrasing uses the recent record");
        var second = AgendaItemQuery.read("为什么第二条作业是周五晚上八点截止？");
        check(second != null && second.reference().query() && second.reference().ordinal() == 2 && second.asksTimeBasis(),
                "why-first phrasing can target the second result");
        var combined = AgendaItemQuery.read("第二条什么时候截止以及截止依据");
        check(combined.fields().equals(List.of(AgendaItemQuery.Field.TIME, AgendaItemQuery.Field.TIME_BASIS)), "combined read-only intent");
        check(AgendaItemQuery.discussionQuestion("那截止时间是怎么定的？") != null
                && AgendaItemQuery.followUp("那这条作业的日期从哪来的？").asksTimeBasis(), "current conversation understands source wording");
        check(AgendaItemQuery.read("刚才那条截止时间改到周五") == null
                && AgendaItemQuery.followUp("为什么有人没交？") == null, "mutations and unrelated why questions stay outside time basis");
        var prior = List.of(AgendaItemQuery.Field.TIME);
        var inferred = AgendaItemQuery.modelFollowUp("fixture", "我想知道它使用这天的理由", prior, request -> {
            var message = request.getJSONArray("messages").getJSONObject(1).getString("content");
            var inputs = new org.json.JSONObject(message);
            check(inputs.length() == 2 && inputs.getJSONArray("lastAnswered").getString(0).equals("TIME")
                    && inputs.getString("question").equals("我想知道它使用这天的理由"), "model receives a question and field names");
            return "{\"fields\":[\"TIME_BASIS\"]}";
        });
        check(inferred.asksTimeBasis(), "model path can choose time basis");

        var ref = new AgendaSelection.Ref(8, "a".repeat(64));
        var discussion = new AgendaItemQuery.Discussion(new AgendaSelection.Opened(ref, FIRST), inferred.fields());
        var recalled = AgendaItemQuery.Discussion.stored(discussion.encoded());
        check(discussion.equals(recalled) && AgendaItemQuery.followUp("再说一遍", recalled.fields()).asksTimeBasis(),
                "continuing after restart retains the type of question");
        var answers = combined.answer(facts(ref, merged), ZONE);
        check(answers.size() == 3 && answers.get(0).text().contains("2026-12-01 20:00")
                && answers.get(1).text().contains("国科大在线的作业列表") && answers.get(1).evidence().label().equals("查看日期原文")
                && answers.get(2).text().contains("QQ") && answers.get(2).evidence().proof().evidenceKey().equals("group-clock"),
                "time appears once, with separately addressable proof for date and clock");
        var amendments = question.answer(facts(ref, revised), ZONE);
        check(amendments.get(1).text().contains("微信") && amendments.get(1).evidence().proof().evidenceKey().equals("extension"),
                "latest amendment has its own evidence");
        check(question.answer(facts(ref, corrected), ZONE).get(0).text().contains("时刻待确认")
                && question.answer(facts(ref, corrected), ZONE).get(1).evidence() == null, "manual date-only correction does not invent an original");
        check(question.answer(facts(ref, restored), ZONE).get(1).text().contains("本机尚无可核对的原文")
                && question.answer(facts(ref, restored), ZONE).get(1).evidence() == null, "sync-only time only claims portable metadata");
        check(question.answer(facts(ref, estimate), ZONE).get(0).text().contains("约 ")
                && question.answer(facts(ref, estimate), ZONE).get(1).text().contains("剩余时间估算"), "approximate time is explained");
        check(question.answer(facts(ref, details), ZONE).get(1).evidence().label().equals("查看作业说明"),
                "deadline parsed from the official detail opens that section");
    }

    private static AgendaItemQuery.Facts facts(AgendaSelection.Ref ref, DeadlineBasis basis) {
        boolean corrected = basis.proofs().get(0).kind() == MANUAL;
        return new AgendaItemQuery.Facts(ref, TITLE, Intake.Kind.HOMEWORK, basis.date(), null, corrected, false,
                false, false, false, GeneralItems.Status.OPEN, "https://mooc.mooc.ucas.edu.cn/work/task?courseId=42&clazzId=1&workId=8",
                List.of(), WorkBrief.EMPTY, null, basis);
    }

    private static HomeworkDates.Evidence original(String body, long at, ItemRules.Source source, String key) {
        return new HomeworkDates.Evidence(body, at, source, "", key);
    }

    private static DeadlineBasis explain(HomeworkDates.Evidence... originals) {
        return HomeworkDates.explain(List.of(originals), null, FIRST, ZONE, List.of(), Set.of());
    }

    private static DeadlineBasis.Proof proof(DeadlineBasis.Kind kind, ItemRules.Source source, String key) {
        return new DeadlineBasis.Proof(kind, source, key);
    }

    private static long time(String value) { return LocalDateTime.parse(value).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
