package app.easyddl.core;

import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CourseChecksCases {
    private static final CourseLinks.Provider PROVIDER = CourseLinks.Provider.UCAS;
    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8);
    private static final String WORK = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=543&clazzId=7&workId=102";
    private static final String SIGNED = WORK + "&enc=private-session-signature";
    private static final String OTHER_CLASS = WORK.replace("clazzId=7", "clazzId=8");

    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory("course-checks-");
        long first = Instant.parse("2026-11-29T01:04:00Z").toEpochMilli();
        long later = first + 60_000;
        var known = Set.of(CourseLinks.assignmentKey(WORK));

        CourseChecks.record(data, PROVIDER, known, List.of(row(SIGNED, "待提交", first), row(OTHER_CLASS, "已提交", first)), first, ZONE);
        var check = CourseChecks.detail(data, PROVIDER, WORK.replace("clazzId", "classId"), later, ZONE, CourseChecks.Condition.UNAVAILABLE);
        require(check.receipt().equals(new CourseChecks.Receipt(CourseChecks.Status.PENDING, first)), "pending receipt from the same class");
        require(check.describe(false, true, ZONE).contains("本机已处理")
                && check.describe(false, true, ZONE).contains("2026-11-29 09:04")
                && check.describe(false, true, ZONE).contains("上次未能完整读取"), "readable local state, evidence time, and retry reason");
        require(CourseChecks.detail(data, PROVIDER, OTHER_CLASS, first, ZONE, CourseChecks.Condition.WAITING).receipt() == null,
                "omit unrelated assignments even if a platform row exists");

        var conflicting = CourseBackfill.confirmed(List.of(row(WORK, "已提交", later), row(WORK, "待提交", later)),
                new CourseSubmission(Set.of()), known);
        CourseChecks.record(data, PROVIDER, known, conflicting, later, ZONE);
        require(CourseChecks.detail(data, PROVIDER, WORK, later, ZONE, CourseChecks.Condition.UNAVAILABLE).receipt().equals(check.receipt()),
                "contradictory rows preserve the last verified receipt");

        var verified = CourseBackfill.confirmed(List.of(row(SIGNED, "已提交", later)), new CourseSubmission(known), Set.of());
        CourseChecks.record(data, PROVIDER, known, verified, later, ZONE);
        CourseChecks.record(data, PROVIDER, known, List.of(row(WORK, "待提交", first)), later, ZONE);
        var confirmed = CourseChecks.detail(data, PROVIDER, WORK, later, ZONE, CourseChecks.Condition.WAITING);
        require(confirmed.receipt().equals(new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, later)), "new confirmed receipt survives stale replay");
        require(!Files.readString(data.resolve("course-checks-ucas.properties")).contains("private-session-signature"), "store only canonical identifiers");
        require(CourseChecks.detail(data, PROVIDER, WORK, Instant.parse("2027-05-01T00:00:00Z").toEpochMilli(), ZONE,
                CourseChecks.Condition.OUTSIDE).receipt() == null, "do not surface expired verification");

        var query = AgendaItemQuery.followUp("提交后更新了吗");
        require(query != null && query.fields().equals(List.of(AgendaItemQuery.Field.SUBMISSION)), "natural-language follow-up resolves locally");
        var facts = new AgendaItemQuery.Facts(null, "第二次作业", Intake.Kind.HOMEWORK, null, null, false, false,
                false, true, true, GeneralItems.Status.OPEN, WORK, List.of(), null);
        require(query.answer(facts, ZONE, null, confirmed).getFirst().text().contains("已由课程平台确认\n国科大在线核对 · 2026-11-29 09:05"),
                "answer includes both persisted item status and the exact receipt time");
        require(check.action() == CourseChecks.Action.REVIEW && confirmed.action().label(PROVIDER).equals("重新核对"), "known provider can be checked again");
        require(new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.CONNECT).action().label(PROVIDER).equals("连接国科大在线")
                && new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.LOGIN).action().label(PROVIDER).equals("登录国科大在线"), "connection and sign-in use the answer's provider");
        var reading = new CourseChecks.Detail(PROVIDER, confirmed.receipt(), CourseChecks.Condition.CHECKING);
        require(reading.action() == null && reading.describe(true, true, ZONE).contains("正在核对国科大在线")
                && new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.OUTSIDE).action() == null, "show active reads, omit duplicate or out-of-scope requests");
        targeted(data, later);
        targetedSubmissionTime(later);
        exactDetail(data, later);
        conflictingIssuedAnswers(Files.createDirectory(data.resolve("issued-answers")), later);
        newlyObservedAnswers(Files.createDirectory(data.resolve("observed-answers")), later);
        unconfirmed(data, later);
        openActions(Files.createDirectory(data.resolve("open-actions")), later);
        noticeCoverage(data, later);
        pendingReturns(data, later);
        pendingSubmissions(data, later);
        resumedListEvidence(later);
        System.out.println("PASS assignment verification history, conflicts, status answers, and retention");
    }

    private static void pendingReturns(java.nio.file.Path directory, long now) throws Exception {
        var source = new AgendaSelection.Ref(1, "a".repeat(64));
        var otherSource = new AgendaSelection.Ref(2, "b".repeat(64));
        String first = CourseLinks.assignmentKey(SIGNED);
        String other = CourseLinks.assignmentKey(OTHER_CLASS);
        var queue = new PendingCourseReceipts(directory);
        queue.add(source, first, now, true);
        queue.add(otherSource, other, now + 1, false);
        var old = new PendingCourseReceipts(directory).ordered();
        require(old.size() == 2 && old.get(0).work().ref().equals(source) && !old.get(1).retry(),
                "the stored queue retains once-only and retryable requests on reopening");
        require(!Files.readString(directory.resolve("course-return-checks.properties")).contains("private-session-signature"),
                "queue contains canonical identifiers without signed URLs");
        queue.finish(old.get(0), false, now + 2);
        var retry = new PendingCourseReceipts(directory).ordered();
        require(retry.get(0).key().equals(other) && retry.get(1).earliest() > now + 2,
                "an incomplete receipt keeps the exact assignment pending without delaying another class");
        queue.add(source, first, now + 3, true);
        queue.finish(retry.get(1), true, now + 4);
        require(queue.ordered().size() == 2, "a late answer from an older request preserves a newer visit");
        queue.finish(queue.ordered().get(0), false, now + 5);
        queue.finish(queue.ordered().get(0), true, now + 6);
        require(new PendingCourseReceipts(directory).ordered().isEmpty(), "the exact request is removed after settlement");
    }

    private static void pendingSubmissions(java.nio.file.Path directory, long now) throws Exception {
        String exact = WORK + "&answerId=41";
        String key = CourseLinks.assignmentKey(exact);
        var ref = new AgendaSelection.Ref(1, "a".repeat(64));
        var queue = new PendingCourseReceipts(directory);
        queue.addSubmission(ref, key, now);
        queue = new PendingCourseReceipts(directory);
        var first = queue.ordered().getFirst();
        require(first.submittedOnly() && first.earliest() > now, "a restarted app keeps the pending submission after the grace period");
        require(!first.accepts(new CourseChecks.Receipt(CourseChecks.Status.PENDING, now + 1))
                        && !first.accepts(new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, now - 1)),
                "a pending row and an older submission cannot settle the request");
        require(CourseChecks.submittedRowReceipt(PROVIDER, key, List.of(row(WORK, "已提交", now + 1))) == null
                        && CourseChecks.submittedRowReceipt(PROVIDER, key, List.of(row(exact, "已提交", now + 1),
                        row(exact, "待提交", now + 2))) == null,
                "the resuming scanner requires exact, unopposed evidence");
        var receipt = CourseChecks.submittedRowReceipt(PROVIDER, key, List.of(row(exact, "已提交", now + 1)));
        require(first.accepts(receipt), "the same explicit answer settles remote submission status");
        var oldDirectory = Files.createDirectory(directory.resolve("unassigned-receipt"));
        require(CourseChecks.recordReceipt(oldDirectory, PROVIDER, CourseLinks.assignmentKey(WORK), receipt, now + 1, ZONE)
                        && CourseChecks.detail(oldDirectory, PROVIDER, exact, now + 1, ZONE, null).receipt() != null
                        && CourseChecks.exactReceipt(oldDirectory, PROVIDER, key, now + 1, ZONE) == null,
                "a resumed request cannot be settled from a previously saved, compatible placeholder");
        queue.add(ref, key, now + 2, false);
        require(queue.current(first), "an ordinary return notification cannot replace the stronger request");
        queue.finish(first, false, now + 3);
        var retry = new PendingCourseReceipts(directory).ordered().getFirst();
        require(retry.submittedOnly() && retry.earliest() > now + 3, "failed reads preserve the submission restriction on retry");
        queue.addSubmission(ref, key, now + 4);
        queue.finish(retry, true, now + 5);
        require(queue.ordered().getFirst().work().at() == now + 4, "an earlier read cannot remove a newer submission");
        var neverRun = queue.ordered().getFirst();
        long late = now + 31 * 60_000;
        require(!neverRun.expired(late) && retry.expired(late), "a delayed initial check can run once after system suspension");
        queue.finish(neverRun, false, late);
        require(new PendingCourseReceipts(directory).ordered().isEmpty(), "an unconfirmed click does not cause permanent retry");
        String provisional = CourseLinks.assignmentKey(WORK + "&answerId=0");
        queue.add(ref, provisional, late, true);
        queue.addSubmission(ref, key, late + 1);
        queue.add(ref, provisional, late + 2, true);
        require(queue.ordered().size() == 1 && queue.ordered().getFirst().key().equals(key),
                "an exact issued answer replaces and protects its earlier placeholder review");
    }

    private static void resumedListEvidence(long now) {
        String submitted = WORK + "&answerId=41";
        String key = CourseLinks.assignmentKey(submitted);
        String list = WORK.replace("/task?", "/worklist?").replace("&workId=102", "");
        var row = statusRow(submitted, "已提交").put("title", "作业");
        var page = new JSONObject().put("page", list).put("course", "课程").put("capturedAt", now)
                .put("inspected", 1).put("rows", new JSONArray()).put("closedRows", new JSONArray().put(row))
                .put("completed", new JSONArray().put(submitted)).put("explicitCompleted", new JSONArray().put(submitted))
                .put("pendingConflicts", new JSONArray());
        require(CourseChecks.submittedAfterReview(PROVIDER, key, List.of(page), now - 60_000, now) != null,
                "a later exact course row can settle a queued submission after reopening");
        require(CourseChecks.submittedAfterReview(PROVIDER, key, List.of(page), now + 1, now + 2) == null
                        && CourseChecks.submittedAfterReview(PROVIDER, CourseLinks.assignmentKey(WORK), List.of(page), now - 60_000, now) == null,
                "a stale page or a loosely compatible link cannot settle a queued submission");
        var conflict = new JSONObject(page.toString()).put("closedRows", new JSONArray()).put("completed", new JSONArray())
                .put("explicitCompleted", new JSONArray()).put("rows", new JSONArray().put(statusRow(submitted, "待提交").put("title", "作业")));
        require(CourseChecks.submittedAfterReview(PROVIDER, key, List.of(conflict, page), now - 60_000, now) == null,
                "a pending row on another observed page prevents a completion");
    }

    private static void newlyObservedAnswers(java.nio.file.Path directory, long now) throws Exception {
        String placeholder = WORK + "&answerId=0";
        String firstAnswer = WORK + "&answerId=41";
        String secondAnswer = WORK + "&answerId=42";
        String key = CourseLinks.assignmentKey(placeholder);
        String firstKey = CourseLinks.assignmentKey(firstAnswer);
        String secondKey = CourseLinks.assignmentKey(secondAnswer);
        var first = row(firstAnswer, "已提交", now);
        var second = row(secondAnswer, "已提交", now);
        require(CourseChecks.rowReceipt(PROVIDER, key, List.of(first)) != null,
                "one newly issued formal answer still confirms its matching old link");
        require(CourseChecks.rowReceipt(PROVIDER, key, List.of(first, second)) == null,
                "two newly observed formal answers cannot confirm one placeholder even with the same status");
        var unresolved = row(placeholder, "待提交", now);
        var rework = row(secondAnswer, "待重做", now);
        var rows = List.of(unresolved, first, rework);
        require(new CourseChecks.Receipt(CourseChecks.Status.RETRY, now).equals(CourseChecks.reopenReceipt(PROVIDER, secondKey, rows))
                        && new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, now).equals(CourseChecks.rowReceipt(PROVIDER, firstKey, rows)),
                "an ambiguous placeholder row cannot overrule an independent exact answer");
        CourseChecks.record(directory, PROVIDER, Set.of(key, firstKey, secondKey), rows, now, ZONE);
        require(CourseChecks.detail(directory, PROVIDER, placeholder, now, ZONE, null).receipt() == null
                        && CourseChecks.openActions(directory, now, ZONE).equals(java.util.Map.of(secondKey, "待重做")),
                "the first bulk check keeps the placeholder unresolved and publishes only the exact rework");
    }

    private static void conflictingIssuedAnswers(java.nio.file.Path directory, long first) throws Exception {
        String placeholder = WORK + "&answerId=0";
        String firstAnswer = placeholder.replace("answerId=0", "answerId=41");
        String otherAnswer = placeholder.replace("answerId=0", "answerId=42");
        String initial = CourseLinks.assignmentKey(placeholder);
        String firstKey = CourseLinks.assignmentKey(firstAnswer);
        String otherKey = CourseLinks.assignmentKey(otherAnswer);
        var pending = new CourseChecks.Receipt(CourseChecks.Status.PENDING, first);
        var submitted = new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, first + 1);
        var other = new CourseChecks.Receipt(CourseChecks.Status.MAKEUP, first + 2);
        var ambiguousRework = new CourseChecks.Receipt(CourseChecks.Status.RETRY, first + 3);
        require(CourseChecks.recordReceipt(directory, PROVIDER, initial, pending, first + 3, ZONE)
                        && CourseChecks.recordReceipt(directory, PROVIDER, firstKey, submitted, first + 3, ZONE)
                        && CourseChecks.recordReceipt(directory, PROVIDER, otherKey, other, first + 3, ZONE),
                "independent assigned answer IDs can each store their own status");
        require(!CourseChecks.recordReceipt(directory, PROVIDER, initial, ambiguousRework, first + 3, ZONE),
                "one placeholder cannot apply rework to two different issued answers");
        require(!CourseChecks.record(directory, PROVIDER, Set.of(initial), List.of(row(placeholder, "待重做", first + 3)),
                first + 3, ZONE), "the routine list check also leaves the shared placeholder unresolved");
        require(CourseChecks.detail(directory, PROVIDER, placeholder, first + 3, ZONE, CourseChecks.Condition.WAITING).receipt() == null
                        && CourseChecks.detail(directory, PROVIDER, firstAnswer, first + 3, ZONE, CourseChecks.Condition.WAITING).receipt().equals(submitted)
                        && CourseChecks.detail(directory, PROVIDER, otherAnswer, first + 3, ZONE, CourseChecks.Condition.WAITING).receipt().equals(other),
                "read each exact answer and leave the ambiguous placeholder awaiting confirmation");
        require(CourseChecks.recordReceipt(directory, PROVIDER, firstKey, ambiguousRework, first + 3, ZONE),
                "an exact rework can still affect its own issued answer");
        require(CourseChecks.openActions(directory, first + 3, ZONE).equals(java.util.Map.of(firstKey, "待重做", otherKey, "可补交")),
                "rework and makeup labels stay on the exact answer IDs");
    }

    private static void openActions(java.nio.file.Path directory, long now) throws Exception {
        String key = CourseLinks.assignmentKey(WORK);
        String other = CourseLinks.assignmentKey(OTHER_CLASS);
        var assignments = Set.of(key, other);
        require(CourseChecks.record(directory, PROVIDER, assignments,
                List.of(row(WORK, "可补交", now), row(OTHER_CLASS, "待提交", now)), now, ZONE), "new makeup action becomes visible");
        require(CourseChecks.openActions(directory, now, ZONE).equals(java.util.Map.of(key, "可补交")),
                "only the exact class with an actionable receipt gets a label");
        require(CourseChecks.openActions(directory, now + 86_400_001, ZONE).get(key).equals("上次核对可补交"),
                "older observations are identified as historical");

        long checked = now + 60_000;
        require(CourseChecks.recordUnconfirmed(directory, PROVIDER, key, checked, checked, ZONE)
                && CourseChecks.openActions(directory, checked, ZONE).isEmpty(), "a newer ambiguous check suppresses the claim");
        long rework = checked + 60_000;
        require(CourseChecks.record(directory, PROVIDER, assignments, List.of(row(WORK, "待重做", rework)), rework, ZONE)
                && CourseChecks.openActions(directory, rework, ZONE).get(key).equals("待重做"), "new exact rework replaces the old action");
        long closed = rework + 60_000;
        require(CourseChecks.record(directory, PROVIDER, assignments, List.of(row(WORK, "已截止", closed)), closed, ZONE)
                && CourseChecks.openActions(directory, closed, ZONE).isEmpty(), "closing the original assignment removes the action");
    }

    private static void exactDetail(java.nio.file.Path directory, long previous) throws Exception {
        long now = previous + 120_000;
        String task = WORK.replace("workId=102", "workId=148") + "&answerId=0";
        String key = CourseLinks.assignmentKey(task);
        String view = task.replace("/task?", "/view?").replace("clazzId", "classId").replace("answerId=0", "answerId=13");
        var packet = new JSONObject().put("prompts", "第三题写出‘提交成功’的英文翻译。");
        require(CourseChecks.detailReceipt(PROVIDER, key, packet, now) == null, "assignment instructions cannot confirm submission");
        var label = new JSONObject().put("page", view).put("status", "已提交");
        packet.put("receipt", label);
        var proof = CourseChecks.detailReceipt(PROVIDER, key, packet, now);
        require(proof != null && proof.status() == CourseChecks.Status.SUBMITTED
                && CourseChecks.recordReceipt(directory, PROVIDER, key, proof, now, ZONE), "the exact issued answer provides a receipt for the original task");
        require(CourseChecks.detail(directory, PROVIDER, task, now, ZONE, CourseChecks.Condition.WAITING).receipt().equals(proof),
                "reopening reads the receipt on the original task");
        require(CourseChecks.detailReceipt(PROVIDER, key, packet, now + 1).status() == CourseChecks.Status.SUBMITTED, "matching official view");
        label.put("status", "待重做");
        var retry = CourseChecks.detailReceipt(PROVIDER, key, packet, now + 2);
        require(retry != null && retry.reopens() && CourseChecks.recordReceipt(directory, PROVIDER, key, retry, now + 2, ZONE)
                && !CourseChecks.recordReceipt(directory, PROVIDER, key, proof, now + 2, ZONE), "a later official retry wins over stale success");
        for (String wrong : List.of(view.replace("classId=7", "classId=8"), view.replace("workId=148", "workId=149"),
                view.replace("/view?", "/task?"), view.replace("mooc.mooc.ucas.edu.cn", "chaoxing.com"))) {
            label.put("page", wrong);
            require(CourseChecks.detailReceipt(PROVIDER, key, packet, now) == null, "reject unrelated page, class or provider");
        }
        label.put("page", view.replace("answerId=13", "answerId=12"));
        require(CourseChecks.detailReceipt(PROVIDER, CourseLinks.assignmentKey(view), packet, now) == null, "reject another already assigned answer");
        label.put("page", view).put("status", "已完成");
        require(CourseChecks.detailReceipt(PROVIDER, key, packet, now) == null, "generic completion remains unconfirmed");
    }

    private static void unconfirmed(java.nio.file.Path directory, long previous) throws Exception {
        long observed = previous + 120_000;
        String address = WORK.replace("workId=102", "workId=103");
        String key = CourseLinks.assignmentKey(address);
        String list = "https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=543&clazzId=7";
        var ambiguous = row(address, "已完成", observed);
        require(CourseChecks.rowReceipt(PROVIDER, key, List.of(ambiguous)) == null
                && CourseChecks.unconfirmedAt(PROVIDER, key, List.of(ambiguous)) == observed,
                "only the exact row establishes a complete check without a receipt");
        require(CourseChecks.unconfirmedAt(PROVIDER, key, List.of(row(OTHER_CLASS, "已完成", observed))) == 0
                && CourseChecks.unconfirmedAt(PROVIDER, key, List.of(ambiguous, row(address, "待提交", observed))) == 0,
                "unrelated and contradictory rows do not establish an observation");
        var page = new JSONObject().put("page", list).put("capturedAt", observed).put("rows", new JSONArray())
                .put("closedRows", new JSONArray().put(statusRow(address, "已完成").put("title", "作业")));
        require(CourseChecks.targetedUnconfirmedAt(PROVIDER, key, List.of(page), observed) == observed,
                "targeted read accepts complete rows from the exact list");
        require(CourseChecks.targetedUnconfirmedAt(PROVIDER, key, List.of(page.put("unresolvedClosed", true)), observed) == 0,
                "targeted read rejects incomplete closed rows");
        page.put("unresolvedClosed", false).put("page", list.replace("clazzId=7", "clazzId=8"));
        require(CourseChecks.targetedUnconfirmedAt(PROVIDER, key, List.of(page), observed) == 0,
                "targeted read rejects a different list even when a row has the matching link");

        require(CourseChecks.recordUnconfirmed(directory, PROVIDER, key, observed, observed, ZONE)
                && !CourseChecks.recordUnconfirmed(directory, PROVIDER, key, observed - 1, observed, ZONE),
                "save the latest complete check");
        var initial = CourseChecks.detail(directory, PROVIDER, address, observed, ZONE, CourseChecks.Condition.WAITING);
        var description = initial.describe(false, false, ZONE);
        require(initial.receipt() == null && initial.unconfirmedAt() == observed
                && description.contains("平台未提供明确的提交回执") && description.contains("2026-11-29 09:07")
                && !description.contains("状态仍待核对"), "after reopening show the actual check and its time");
        require(CourseChecks.recordReceipt(directory, PROVIDER, key, new CourseChecks.Receipt(CourseChecks.Status.PENDING, observed - 1), observed, ZONE)
                && CourseChecks.detail(directory, PROVIDER, address, observed, ZONE, null).unconfirmedAt() == observed,
                "a late receipt with an earlier observation preserves the newer check");
        var receipt = new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, observed + 1);
        require(CourseChecks.recordReceipt(directory, PROVIDER, key, receipt, observed + 1, ZONE), "store a later explicit receipt");
        var confirmed = CourseChecks.detail(directory, PROVIDER, address, observed + 1, ZONE, CourseChecks.Condition.WAITING);
        require(confirmed.receipt().equals(receipt) && confirmed.unconfirmedAt() == 0, "later explicit receipt supersedes the ambiguous check");
        require(CourseChecks.recordUnconfirmed(directory, PROVIDER, key, observed + 2, observed + 2, ZONE), "store another complete check");
        var reopened = CourseChecks.detail(directory, PROVIDER, address, observed + 2, ZONE, CourseChecks.Condition.WAITING);
        require(reopened.receipt().equals(receipt) && reopened.unconfirmedAt() == observed + 2,
                "later generic status preserves the last confirmed receipt");
        require(CourseChecks.detail(directory, PROVIDER, address, Instant.parse("2027-05-01T00:00:00Z").toEpochMilli(), ZONE,
                CourseChecks.Condition.OUTSIDE).unconfirmedAt() == 0, "observations expire with the four-month course window");
    }

    private static void noticeCoverage(java.nio.file.Path directory, long now) throws Exception {
        String key = CourseProgress.hash("notice and class");
        String changed = CourseProgress.hash("notice with new evidence");
        var checks = new CourseNoticeChecks(directory, ZONE);
        checks.record(List.of(key), CourseNoticeChecks.Result.NO_UNIQUE_MATCH, now);
        var restored = new CourseNoticeChecks(directory, ZONE);
        var result = restored.get(key, now);
        require(result != null && restored.get(changed, now) == null, "class coverage persists only for the same evidence");
        require(restored.get(key, Instant.parse("2027-05-01T00:00:00Z").toEpochMilli()) == null,
                "expired notice coverage is omitted");
        var facts = new AgendaItemQuery.Facts(null, "第二次作业", Intake.Kind.HOMEWORK, null, null, false, false,
                false, false, false, GeneralItems.Status.OPEN, null, List.of(), null);
        var question = AgendaItemQuery.followUp("截止时间");
        var check = new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.WAITING, true, result);
        var answer = question.answer(facts, ZONE, null, check);
        require(answer.size() == 2 && answer.get(1).text().contains("暂无法唯一对应"), "deadline answer can explain an exact class check");
        restored.record(List.of(key), CourseNoticeChecks.Result.INCOMPLETE, now + 1);
        var partial = new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.WAITING, true, restored.get(key, now + 1));
        require(partial.describeNotice(ZONE).contains("未能完整核对") && !partial.describeNotice(ZONE).contains("无法唯一"),
                "a cut-off read cannot answer that the verified class has no unique match");
    }

    private static void targeted(java.nio.file.Path directory, long previous) throws Exception {
        long now = previous + 60_000;
        var variant = WORK.replace("clazzId", "classId");
        var key = CourseLinks.assignmentKey(variant);
        var retry = statusRow(WORK, "待重做");
        String list = "https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=543&clazzId=7";
        var page = new JSONObject().put("page", list).put("capturedAt", now - 100).put("rows", new JSONArray()
                .put(retry).put(statusRow(OTHER_CLASS, "待提交")));
        var receipt = CourseChecks.targetedReceipt(PROVIDER, key, CourseSubmission.Status.REOPENED, List.of(page), now);
        require(receipt != null && receipt.reopens() && receipt.status() == CourseChecks.Status.RETRY && receipt.checkedAt() == now - 100,
                "store the matching page status and check time");
        require(CourseChecks.recordReceipt(directory, PROVIDER, key, receipt, now, ZONE)
                && CourseChecks.detail(directory, PROVIDER, WORK, now, ZONE, CourseChecks.Condition.WAITING).receipt().equals(receipt),
                "a newer receipt also updates a saved equivalent link");
        require(!CourseChecks.recordReceipt(directory, PROVIDER, CourseLinks.assignmentKey(WORK),
                new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, previous), now, ZONE),
                "late receipt cannot change a newer rework status");
        require(CourseChecks.targetedReceipt(PROVIDER, key, CourseSubmission.Status.REOPENED, List.of(page,
                new JSONObject().put("page", list + "&page=2").put("rows", new JSONArray().put(statusRow(WORK, "可补交")))), now) == null,
                "conflicting rework statuses leave prior proof in place");
        var laterPage = new JSONObject().put("page", list + "&page=2").put("capturedAt", now)
                .put("rows", new JSONArray().put(statusRow(WORK.replace("workId=102", "workId=103"), "待提交")));
        require(receipt.equals(CourseChecks.targetedReceipt(PROVIDER, key, CourseSubmission.Status.REOPENED, List.of(page, laterPage), now)),
                "a later page without this assignment cannot replace its observed time");
        laterPage.put("page", list.replace("clazzId=7", "clazzId=8"));
        require(CourseChecks.targetedReceipt(PROVIDER, key, CourseSubmission.Status.REOPENED, List.of(page, laterPage), now) == null,
                "the same host and path do not prove a different class list");
        var compatiblePage = new JSONObject().put("page", list).put("capturedAt", now)
                .put("rows", new JSONArray().put(statusRow(WORK + "&answerId=19", "待重做")));
        require(CourseChecks.targetedReceipt(PROVIDER, key, CourseSubmission.Status.REOPENED, List.of(compatiblePage), now) == null,
                "a merely compatible row cannot reopen a submitted assignment");
        var exact = row(WORK, "待重做", now);
        var variantWithAnswer = row(WORK + "&answerId=19", "待重做", now + 1);
        require(CourseChecks.reopenReceipt(PROVIDER, key, List.of(exact, variantWithAnswer)).equals(new CourseChecks.Receipt(CourseChecks.Status.RETRY, now)),
                "an exact class observation supplies the rework receipt time");
        require(CourseChecks.reopenReceipt(PROVIDER, key, List.of(variantWithAnswer)) == null
                && CourseChecks.reopenReceipt(PROVIDER, key, List.of(exact, row(WORK, "待提交", now))) == null
                && CourseChecks.reopenReceipt(PROVIDER, key, List.of(row(OTHER_CLASS, "待重做", now))) == null,
                "an incomplete match, conflicting pending row, or different class cannot reopen the assignment");
    }

    private static JSONObject statusRow(String address, String status) {
        return new JSONObject().put("url", address).put("status", status);
    }

    private static void targetedSubmissionTime(long now) {
        String key = CourseLinks.assignmentKey(WORK);
        var exact = new JSONObject().put("capturedAt", now - 2_000).put("explicitCompleted", new JSONArray().put(WORK));
        var another = new JSONObject().put("capturedAt", now).put("explicitCompleted", new JSONArray().put(OTHER_CLASS));
        var variant = new JSONObject().put("capturedAt", now - 1_000)
                .put("explicitCompleted", new JSONArray().put(WORK + "&answerId=19"));
        var generic = new JSONObject().put("capturedAt", now).put("completed", new JSONArray().put(WORK));
        var submitted = CourseSubmission.Status.SUBMITTED;
        var original = new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, now - 2_000);
        require(original.equals(CourseChecks.targetedReceipt(PROVIDER, key, submitted, List.of(exact, another, generic), now)),
                "unrelated or generic completion pages cannot advance the explicit submission observation");
        require(original.equals(CourseChecks.targetedReceipt(PROVIDER, key, submitted, List.of(exact, variant), now)),
                "only the exact row could have confirmed a partial submission check");
        require(new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, now - 1_000)
                .equals(CourseChecks.targetedReceipt(PROVIDER, key, submitted, List.of(variant, another), now)),
                "an already confirmed compatible submission uses its own observation");
        require(CourseChecks.targetedReceipt(PROVIDER, key, submitted, List.of(another, generic), now) == null
                && CourseChecks.targetedReceipt(CourseLinks.Provider.CHAOXING, key, submitted, List.of(exact), now) == null,
                "no receipt without explicit matching evidence from the accepted provider");
        var closedSibling = new JSONObject().put("closedRows", new JSONArray().put(statusRow(WORK + "&answerId=20", "已截止")));
        require(CourseChecks.targetedReceipt(PROVIDER, key, submitted, List.of(variant, closedSibling), now) == null,
                "an archived formal sibling makes the old link ambiguous during a targeted read");
    }

    private static CourseBackfill.Work row(String address, String status, long time) {
        return new CourseBackfill.Work("程序设计", "第二次作业", address, status, "", time);
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
