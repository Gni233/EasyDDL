package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.json.JSONObject;

/** Keeps the last verified receipt and complete list observation for collected assignments. */
public final class CourseChecks {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private static final String UNCONFIRMED = "unconfirmed:";
    private static final long DAY_MILLIS = 24 * 60 * 60_000L;

    public enum Status {
        SUBMITTED("已提交"), PENDING("待提交"), MAKEUP("可补交"), RETRY("待重做"), CLOSED("已截止");
        final String label;
        Status(String label) { this.label = label; }

        static Status of(CourseBackfill.Work row) {
            if (!row.canBind()) return null;
            if (row.submitted()) return SUBMITTED;
            if (CourseBackfill.closedStatus(row.status())) return CLOSED;
            return open(row.status());
        }

        private static Status open(String status) {
            if (!CourseBackfill.openStatus(status)) return null;
            return switch (status) {
                case "待重做" -> RETRY;
                case "可补交", "补交" -> MAKEUP;
                default -> PENDING;
            };
        }
    }

    public enum Condition { WAITING, CONNECT, LOGIN, CHECKING, UNAVAILABLE, OUTSIDE, PAUSED }
    public record Receipt(Status status, long checkedAt) {
        public boolean reopens() { return status == Status.MAKEUP || status == Status.RETRY; }
    }

    public enum Action {
        REVIEW, CONNECT, SIGN_IN;

        public String label(CourseLinks.Provider provider) {
            return switch (this) {
                case REVIEW -> "重新核对";
                case CONNECT -> "连接" + provider.label;
                case SIGN_IN -> "登录" + provider.label;
            };
        }
    }

    public record Detail(CourseLinks.Provider provider, Receipt receipt, Condition condition, boolean pendingLink,
                         CourseNoticeChecks.Check noticeCheck, long unconfirmedAt) {
        public Detail(CourseLinks.Provider provider, Receipt receipt, Condition condition) {
            this(provider, receipt, condition, false);
        }

        public Detail(CourseLinks.Provider provider, Receipt receipt, Condition condition, boolean pendingLink) {
            this(provider, receipt, condition, pendingLink, null);
        }

        public Detail(CourseLinks.Provider provider, Receipt receipt, Condition condition, boolean pendingLink,
                      CourseNoticeChecks.Check noticeCheck) {
            this(provider, receipt, condition, pendingLink, noticeCheck, 0);
        }

        public Action action() {
            if (condition == null) return null;
            return switch (condition) {
                case WAITING, UNAVAILABLE -> Action.REVIEW;
                case CONNECT -> Action.CONNECT;
                case LOGIN, PAUSED -> Action.SIGN_IN;
                case CHECKING, OUTSIDE -> null;
            };
        }

        public String actionLabel() {
            var action = action();
            return action == null ? "" : pendingLink && action == Action.REVIEW ? "核对正式作业" : action.label(provider);
        }

        public String describeNotice(ZoneId zone) {
            if (condition == Condition.CHECKING) return "正在核对" + provider.label + "的对应班级。";
            if (condition == Condition.LOGIN) return provider.label + "需要重新登录。";
            if (condition == Condition.CONNECT) return "等待连接" + provider.label + "。";
            if (condition == Condition.PAUSED) return "记住登录已关闭，自动核对已暂停。";
            if (noticeCheck != null) {
                String time = TIME.format(Instant.ofEpochMilli(noticeCheck.at()).atZone(zone));
                return switch (noticeCheck.result()) {
                    case NO_UNIQUE_MATCH -> provider.label + "已核对该班作业，暂无法唯一对应。\n核对时间 · " + time;
                    case INCOMPLETE -> "上次未能完整核对" + provider.label + "的该班作业。\n尝试时间 · " + time;
                    case STATUS_UNCONFIRMED -> provider.label + "有可能对应的作业，平台状态仍待确认。\n核对时间 · " + time;
                };
            }
            return "已定位课程班级，正式作业入口待关联。";
        }

        public String describe(boolean submitted, boolean done, ZoneId zone) {
            var lines = new ArrayList<String>();
            boolean differs = submitted && receipt != null && receipt.status != Status.SUBMITTED;
            if (differs) lines.add("提交状态 · 曾由课程平台确认已提交");
            else if (submitted) lines.add("提交状态 · 已由课程平台确认");
            else if (receipt != null && receipt.status == Status.SUBMITTED) lines.add("提交状态 · 平台曾显示已提交，事项待写回");
            else if (receipt != null) lines.add("提交状态 · 上次核对时平台显示" + receipt.status.label);
            else lines.add("提交状态 · 暂未核对到已提交记录");
            if (done && !submitted) lines.set(0, lines.get(0) + " · 本机已处理");
            if (pendingLink) {
                lines.add(describeNotice(zone));
                return String.join("\n", lines);
            }
            if (receipt != null) {
                String label = differs ? "上次显示" + receipt.status.label : "核对";
                lines.add(provider.label + label + " · " + TIME.format(Instant.ofEpochMilli(receipt.checkedAt).atZone(zone)));
            }
            if (unconfirmedAt > 0) {
                lines.add("已核对正式作业列表，平台未提供明确的提交回执。");
                lines.add("核对时间 · " + TIME.format(Instant.ofEpochMilli(unconfirmedAt).atZone(zone)));
            }
            if (!submitted || differs || condition == Condition.CHECKING) {
                String note = condition == null ? "" : switch (condition) {
                    case WAITING -> receipt == null && unconfirmedAt == 0 ? "这份作业的状态仍待核对。" : "";
                    case CONNECT -> "等待连接" + provider.label + "。";
                    case LOGIN -> provider.label + "需要重新登录。";
                    case CHECKING -> "正在核对" + provider.label + "。";
                    case UNAVAILABLE -> "上次未能完整读取" + provider.label + "。";
                    case OUTSIDE -> "这份作业当前不在自动核对范围。";
                    case PAUSED -> "记住登录已关闭，自动核对已暂停。";
                };
                if (!note.isEmpty()) lines.add(note);
            }
            return String.join("\n", lines);
        }
    }

    private CourseChecks() {}

    public static Detail detail(Path directory, CourseLinks.Provider provider, String address, long now, ZoneId zone, Condition condition) {
        String key = provider.accepts(address) ? CourseLinks.assignmentKey(address) : null;
        var saved = read(file(directory, provider));
        var known = saved.recentKeys(now, zone);
        if (CourseLinks.ambiguousAssignment(key, known)) return new Detail(provider, null, condition);
        var exact = saved.receipts.get(key);
        if (exact != null && !recent(exact, now, zone)) exact = null;
        if (exact == null && key != null) {
            for (var record : saved.receipts.entrySet()) {
                if (!recent(record.getValue(), now, zone) || !CourseLinks.unambiguousVariant(key, record.getKey(), known)) continue;
                if (exact != null && exact.status != record.getValue().status) return new Detail(provider, null, condition);
                if (exact == null || exact.checkedAt < record.getValue().checkedAt) exact = record.getValue();
            }
        }
        long unconfirmedAt = saved.unconfirmed.getOrDefault(key, 0L);
        if (!recent(unconfirmedAt, now, zone) || exact != null && exact.checkedAt >= unconfirmedAt) unconfirmedAt = 0;
        return new Detail(provider, exact, condition, false, null, unconfirmedAt);
    }

    public static Receipt exactReceipt(Path directory, CourseLinks.Provider provider, String key, long now, ZoneId zone) {
        var saved = read(file(directory, provider));
        var receipt = saved.receipts.get(key);
        if (receipt == null || !recent(receipt, now, zone)) return null;
        long ambiguousAt = saved.unconfirmed.getOrDefault(key, 0L);
        return ambiguousAt > receipt.checkedAt() && recent(ambiguousAt, now, zone) ? null : receipt;
    }

    public static Map<String, String> openActions(Path directory, long now, ZoneId zone) {
        var actions = new HashMap<String, String>();
        for (var provider : CourseLinks.Provider.values()) {
            var saved = read(file(directory, provider));
            var known = saved.recentKeys(now, zone);
            for (var entry : saved.receipts.entrySet()) {
                var key = entry.getKey();
                String action = openAction(key, entry.getValue(), saved.unconfirmed.getOrDefault(key, 0L), now, zone);
                if (!action.isEmpty() && !CourseLinks.ambiguousAssignment(key, known)) actions.put(key, action);
            }
        }
        return Map.copyOf(actions);
    }

    private static String openAction(String key, Receipt receipt, long unconfirmedAt, long now, ZoneId zone) {
        if (receipt == null || !receipt.reopens() || !recent(receipt, now, zone) || !CourseLinks.fullAssignmentIdentity(key)
                || unconfirmedAt > receipt.checkedAt && recent(unconfirmedAt, now, zone)) return "";
        return (now - receipt.checkedAt > DAY_MILLIS ? "上次核对" : "") + receipt.status.label;
    }

    public static Receipt detailReceipt(CourseLinks.Provider provider, String assignment, JSONObject work, long now) {
        var proof = work.optJSONObject("receipt");
        if (proof == null || !CourseLinks.fullAssignmentIdentity(assignment)) return null;
        String page = proof.optString("page");
        if (!provider.accepts(page) || !CourseLinks.studyPage(page) || !java.net.URI.create(page).getPath()
                .matches("(?i).*/(?:work|homework)/(?:detail|read|view)/?")) return null;
        String observed = CourseLinks.assignmentKey(page);
        if (!CourseLinks.fullAssignmentIdentity(observed) || CourseLinks.assignmentMatch(assignment, observed) != 2
                && !CourseLinks.issuedAnswerOf(assignment, observed)) return null;
        var status = receiptStatus(proof.optString("status"));
        return status == null || status == Status.CLOSED ? null : new Receipt(status, now);
    }

    private static Status receiptStatus(String label) {
        return switch (label) {
            case "已提交" -> Status.SUBMITTED;
            case "待提交" -> Status.PENDING;
            case "可补交" -> Status.MAKEUP;
            case "待重做" -> Status.RETRY;
            case "已截止" -> Status.CLOSED;
            default -> null;
        };
    }

    public record SubmissionStart(long sentAt, String document, JSONObject priorStatus) {}

    /** Checks the first course document reached by an explicit submission. */
    public static Receipt submittedAfterNavigation(CourseLinks.Provider provider, String assignment, Receipt prior,
                                                   JSONObject proof, boolean detail, SubmissionStart started, long now) {
        if (proof == null) return null;
        if (!detail) return submittedAfterPagination(provider, assignment, prior, List.of(proof), started, now);
        long sentAt = started.sentAt();
        if (!recentSubmission(provider, assignment, started, now)) return null;
        var atClick = started.priorStatus();
        if (matchesSubmissionDocument(provider, assignment, started.document(), atClick)) {
            if (atClick.optBoolean("conflicting")) return null;
            var status = receiptStatus(atClick.optString("status"));
            if (status != null) prior = new Receipt(status, sentAt);
        }
        var status = proof.optJSONObject("receipt");
        boolean explicit = status != null && status.optBoolean("explicitSubmit")
                && (prior == null || prior.status() != Status.SUBMITTED && prior.status() != Status.CLOSED);
        if (!recentlyOpen(prior, sentAt) && !explicit) return null;
        var returned = detailReceipt(provider, assignment, proof, now);
        return returned != null && returned.status() == Status.SUBMITTED ? returned : null;
    }

    public static boolean canReviewReturnedList(CourseLinks.Provider provider, String assignment, Receipt prior,
                                               SubmissionStart started, long now) {
        if (!recentSubmission(provider, assignment, started, now)) return false;
        var atClick = started.priorStatus();
        if (matchesSubmissionDocument(provider, assignment, started.document(), atClick)) {
            if (atClick.optBoolean("conflicting")) return false;
            var status = receiptStatus(atClick.optString("status"));
            if (status != null) return status == Status.PENDING || status == Status.MAKEUP || status == Status.RETRY;
        }
        return recentlyOpen(prior, started.sentAt());
    }

    private static boolean recentSubmission(CourseLinks.Provider provider, String assignment, SubmissionStart started, long now) {
        long sentAt = started.sentAt();
        return provider != null && assignment != null && sentAt > 0 && sentAt <= now && now - sentAt < 20_000;
    }

    private static boolean recentlyOpen(Receipt receipt, long sentAt) {
        return receipt != null && receipt.checkedAt() <= sentAt && sentAt - receipt.checkedAt() <= 300_000
                && (receipt.status() == Status.PENDING || receipt.reopens());
    }

    private static boolean matchesSubmissionDocument(CourseLinks.Provider provider, String assignment, String document, JSONObject sample) {
        if (sample == null || !provider.accepts(document) || !CourseLinks.studyPage(document)) return false;
        String page = sample.optString("page");
        if (!provider.accepts(page) || !CourseLinks.studyPage(page)) return false;
        String current = CourseLinks.assignmentKey(document);
        String observed = CourseLinks.assignmentKey(page);
        return CourseLinks.fullAssignmentIdentity(current) && CourseLinks.fullAssignmentIdentity(observed)
                && CourseLinks.assignmentMatch(current, observed) == 2
                && (CourseLinks.assignmentMatch(assignment, current) == 2 || CourseLinks.issuedAnswerOf(assignment, current))
                && java.net.URI.create(document).getPath().equals(java.net.URI.create(page).getPath());
    }

    /** Additional pages can confirm an exact answer while retaining conflicting states seen earlier in the same list. */
    public static Receipt submittedAfterPagination(CourseLinks.Provider provider, String assignment, Receipt prior,
                                                   List<JSONObject> pages, SubmissionStart started, long now) {
        if (!canReviewReturnedList(provider, assignment, prior, started, now)) return null;
        return submittedFromListPages(provider, assignment, pages, started.sentAt(), now, false);
    }

    public static Receipt submittedAfterReview(CourseLinks.Provider provider, String assignment,
                                                List<JSONObject> pages, long earliest, long now) {
        if (provider == null || !CourseLinks.fullAssignmentIdentity(assignment) || earliest <= 0 || earliest > now) return null;
        return submittedFromListPages(provider, assignment, pages, earliest, now, true);
    }

    private static Receipt submittedFromListPages(CourseLinks.Provider provider, String assignment, List<JSONObject> pages,
                                                   long earliest, long now, boolean exactOnly) {
        if (pages.isEmpty() || pages.size() > 10) return null;
        var firstPage = pages.get(0);
        String first = firstPage.optString("page");
        var rows = new ArrayList<CourseBackfill.Work>();
        var completed = new HashSet<String>();
        var explicit = new HashSet<String>();
        var pending = new HashSet<String>();
        var submitted = new HashSet<String>();
        for (var page : pages) {
            String list = page.optString("page");
            long capturedAt = page.optLong("capturedAt");
            if (capturedAt < earliest || capturedAt > now || !provider.accepts(list)
                    || !CourseLinks.assignmentListFor(assignment, list) || !CourseLinks.sameAssignmentList(first, list)
                    || page.optBoolean("unresolvedPending")) return null;
            var work = CourseBackfill.page(provider, page, page.optString("course"), capturedAt);
            if (work == null || work.isEmpty() && !page.optBoolean("empty") || !work.isEmpty() && page.optInt("inspected") <= 0
                    || !submissionKeys(provider, page, "completed", completed)
                    || !submissionKeys(provider, page, "explicitCompleted", explicit)
                    || !submissionKeys(provider, page, "pendingConflicts", pending)) return null;
            for (var row : work) {
                if (!CourseLinks.assignmentListFor(row.key(), list)) return null;
                if (row.submitted()) submitted.add(row.key());
                if (CourseBackfill.openStatus(row.status())) pending.add(row.key());
            }
            rows.addAll(work);
        }
        explicit.retainAll(submitted);
        if (exactOnly) {
            explicit.removeIf(key -> CourseLinks.assignmentMatch(assignment, key) != 2 && !CourseLinks.issuedAnswerOf(assignment, key));
            var observed = CourseSubmission.from(completed, explicit, pending, true, true, rows);
            return observed.matches(assignment) ? submittedRowReceipt(provider, assignment, rows) : null;
        }
        boolean complete = pages.size() == 1 && firstPage.optInt("inspected") > 0 && !firstPage.optBoolean("more")
                && !firstPage.optBoolean("earlier") && firstPage.optInt("skipped") == 0 && firstPage.optString("next").isEmpty();
        // An incomplete list can only prove a visible, exact answer identity.
        var observed = CourseSubmission.from(completed, explicit, pending, complete, true, rows);
        if (!observed.matches(assignment)) return null;
        return targetedReceipt(provider, assignment, CourseSubmission.Status.SUBMITTED, pages, now);
    }

    private static boolean submissionKeys(CourseLinks.Provider provider, JSONObject page, String field, Set<String> keys) {
        var values = page.optJSONArray(field);
        if (values == null || values.length() > 300) return false;
        for (int index = 0; index < values.length(); index++) {
            String address = values.optString(index);
            String key = provider.accepts(address) ? CourseLinks.assignmentKey(address) : null;
            if (key == null) return false;
            keys.add(key);
        }
        return true;
    }

    public static Receipt targetedReceipt(CourseLinks.Provider provider, String key, CourseSubmission.Status verified,
                                          List<JSONObject> pages, long now) {
        if (key == null || pages.isEmpty() || verified == CourseSubmission.Status.UNKNOWN) return null;
        var known = targetedAssignments(provider, pages);
        if (CourseLinks.ambiguousAssignment(key, known)) return null;
        if (verified == CourseSubmission.Status.SUBMITTED) return targetedSubmission(provider, key, pages, known, now);
        boolean reopening = verified == CourseSubmission.Status.REOPENED;
        long checkedAt = reopening ? 0 : pages.stream()
                .mapToLong(page -> HomeworkDates.observedAt(page.optLong("capturedAt"), now)).max().orElse(now);
        Status status = null;
        for (var page : pages) {
            String list = page.optString("page");
            if (reopening && (!provider.accepts(list) || !CourseLinks.assignmentListFor(key, list))) return null;
            var rows = page.optJSONArray("rows");
            if (rows == null) return null;
            for (int i = 0; i < rows.length(); i++) {
                var row = rows.optJSONObject(i);
                if (row == null) continue;
                var address = row.optString("url");
                if (!provider.accepts(address)) continue;
                String reference = CourseLinks.assignmentKey(address);
                if (!CourseLinks.unambiguousVariant(key, reference, known)) continue;
                var observed = Status.open(row.optString("status").strip());
                if (observed == null || status != null && status != observed) return null;
                status = observed;
                if (reopening && CourseLinks.assignmentMatch(key, reference) == 2) {
                    checkedAt = Math.max(checkedAt, HomeworkDates.observedAt(page.optLong("capturedAt"), now));
                }
            }
        }
        if (status == null || checkedAt == 0) return null;
        var receipt = new Receipt(status, checkedAt);
        return receipt.reopens() == reopening ? receipt : null;
    }

    private static Set<String> targetedAssignments(CourseLinks.Provider provider, List<JSONObject> pages) {
        var keys = new HashSet<String>();
        for (var page : pages) {
            for (String field : List.of("rows", "closedRows", "completed", "explicitCompleted", "pendingConflicts")) {
                var values = page.optJSONArray(field);
                if (values == null || values.length() > 300) continue;
                for (int index = 0; index < values.length(); index++) {
                    var row = values.optJSONObject(index);
                    String address = row == null ? values.optString(index) : row.optString("url");
                    String key = provider.accepts(address) ? CourseLinks.assignmentKey(address) : null;
                    if (key != null) keys.add(key);
                }
            }
        }
        return keys;
    }

    private static Receipt targetedSubmission(CourseLinks.Provider provider, String key, List<JSONObject> pages,
                                              Set<String> known, long now) {
        long exactAt = 0;
        long compatibleAt = 0;
        for (var page : pages) {
            var explicit = page.optJSONArray("explicitCompleted");
            if (explicit == null || explicit.length() > 300) continue;
            long observed = HomeworkDates.observedAt(page.optLong("capturedAt"), now);
            for (int index = 0; index < explicit.length(); index++) {
                String address = explicit.optString(index);
                if (!provider.accepts(address)) continue;
                String reference = CourseLinks.assignmentKey(address);
                int match = CourseLinks.assignmentMatch(key, reference);
                if (match == 2) exactAt = Math.max(exactAt, observed);
                else if (match == 1 && CourseLinks.unambiguousVariant(key, reference, known)) compatibleAt = Math.max(compatibleAt, observed);
            }
        }
        // A partial scan can only have confirmed the exact match.
        long observed = exactAt == 0 ? compatibleAt : exactAt;
        return observed > 0 ? new Receipt(Status.SUBMITTED, observed) : null;
    }

    public static synchronized boolean recordReceipt(Path directory, CourseLinks.Provider provider, String assignment,
                                                     Receipt receipt, long now, ZoneId zone) throws IOException {
        if (assignment == null || !recent(receipt, now, zone)) return false;
        Path file = file(directory, provider);
        var saved = read(file);
        saved.prune(now, zone);
        var known = new HashSet<>(saved.receipts.keySet());
        known.add(assignment);
        if (CourseLinks.ambiguousAssignment(assignment, known)) return false;
        for (var entry : saved.receipts.entrySet()) {
            if (!CourseLinks.unambiguousVariant(assignment, entry.getKey(), known)) continue;
            var prior = entry.getValue();
            if (prior.checkedAt > receipt.checkedAt || prior.checkedAt == receipt.checkedAt && prior.status != receipt.status) return false;
        }
        saved.receipts.replaceAll((key, prior) -> CourseLinks.unambiguousVariant(assignment, key, known) ? receipt : prior);
        saved.receipts.put(assignment, receipt);
        write(file, saved);
        return true;
    }

    public static synchronized boolean recordUnconfirmed(Path directory, CourseLinks.Provider provider, String assignment,
                                                         long checkedAt, long now, ZoneId zone) throws IOException {
        if (!CourseLinks.fullAssignmentIdentity(assignment) || !recent(checkedAt, now, zone)) return false;
        Path file = file(directory, provider);
        var saved = read(file);
        saved.prune(now, zone);
        if (saved.unconfirmed.getOrDefault(assignment, 0L) >= checkedAt) return false;
        saved.unconfirmed.put(assignment, checkedAt);
        write(file, saved);
        return true;
    }

    /** Requires an exact assignment in a complete, verified class. */
    public static long unconfirmedAt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows) {
        if (!CourseLinks.fullAssignmentIdentity(assignment)) return 0;
        long latest = 0;
        for (var row : rows) {
            if (!provider.accepts(row.address())) continue;
            int match = CourseLinks.assignmentMatch(assignment, row.key());
            if (match == 0) continue;
            if (!row.identityOnly()) return 0;
            if (match == 2) latest = Math.max(latest, row.observedAt());
        }
        return latest;
    }

    /** For a targeted read whose pages were traversed from start to finish. */
    public static long targetedUnconfirmedAt(CourseLinks.Provider provider, String assignment, List<JSONObject> pages, long now) {
        var rows = new ArrayList<CourseBackfill.Work>();
        for (var page : pages) {
            String list = page.optString("page");
            if (!provider.accepts(list) || !CourseLinks.assignmentListFor(assignment, list)) return 0;
            var verified = CourseBackfill.page(provider, page, provider.label, HomeworkDates.observedAt(page.optLong("capturedAt"), now));
            if (verified == null) return 0;
            rows.addAll(verified);
        }
        return unconfirmedAt(provider, assignment, rows);
    }

    /** Returns whether a visible makeup or rework label changed. */
    public static synchronized boolean record(Path directory, CourseLinks.Provider provider, Set<String> assignments,
                                              List<CourseBackfill.Work> rows, long now, ZoneId zone) throws IOException {
        if (assignments.isEmpty() || rows == null || rows.isEmpty()) return false;
        Path file = file(directory, provider);
        var saved = read(file);
        boolean changed = saved.prune(now, zone);
        var known = new HashSet<>(saved.receipts.keySet());
        known.addAll(assignments);
        known.addAll(CourseBackfill.assignmentKeys(rows));
        boolean actionsChanged = false;
        for (String assignment : assignments) {
            var proof = rowReceipt(provider, assignment, rows, known);
            if (proof != null && proof.reopens()) proof = exactReopenReceipt(provider, assignment, rows, proof);
            if (proof == null) continue;
            var prior = saved.receipts.get(assignment);
            if (!recent(proof, now, zone) || prior != null && prior.checkedAt >= proof.checkedAt) continue;
            long unconfirmedAt = saved.unconfirmed.getOrDefault(assignment, 0L);
            actionsChanged |= !openAction(assignment, prior, unconfirmedAt, now, zone)
                    .equals(openAction(assignment, proof, unconfirmedAt, now, zone));
            saved.receipts.put(assignment, proof);
            changed = true;
        }
        if (changed) write(file, saved);
        return actionsChanged;
    }

    /** Reads an assignment from rows of a verified class. */
    public static Receipt rowReceipt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows) {
        return rowReceipt(provider, assignment, rows, CourseBackfill.assignmentKeys(rows));
    }

    public static Receipt submittedRowReceipt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows) {
        var proof = rowReceipt(provider, assignment, rows);
        if (proof == null || proof.status() != Status.SUBMITTED) return null;
        long exactAt = rows.stream().filter(row -> row.submitted() && provider.accepts(row.address())
                        && (CourseLinks.assignmentMatch(assignment, row.key()) == 2 || CourseLinks.issuedAnswerOf(assignment, row.key())))
                .mapToLong(CourseBackfill.Work::observedAt).max().orElse(0);
        return exactAt == 0 ? null : new Receipt(Status.SUBMITTED, exactAt);
    }

    private static Receipt rowReceipt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows, Set<String> known) {
        if (CourseLinks.ambiguousAssignment(assignment, known)) return null;
        Status status = null;
        long latest = 0;
        for (var row : rows) {
            if (!provider.accepts(row.address()) || !CourseLinks.unambiguousVariant(assignment, row.key(), known)) continue;
            Status observed = Status.of(row);
            if (observed == null || status != null && observed != status) return null;
            status = observed;
            latest = Math.max(latest, row.observedAt());
        }
        return status == null ? null : new Receipt(status, latest);
    }

    /** A complete class can reopen an assignment only with an unopposed, exact rework row. */
    public static Receipt reopenReceipt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows) {
        return exactReopenReceipt(provider, assignment, rows, rowReceipt(provider, assignment, rows));
    }

    private static Receipt exactReopenReceipt(CourseLinks.Provider provider, String assignment, List<CourseBackfill.Work> rows,
                                              Receipt proof) {
        if (proof == null || !proof.reopens()) return null;
        if (!CourseLinks.fullAssignmentIdentity(assignment)) return null;
        long exactAt = rows.stream()
                .filter(row -> provider.accepts(row.address()) && CourseLinks.assignmentMatch(assignment, row.key()) == 2)
                .mapToLong(CourseBackfill.Work::observedAt).max().orElse(0);
        return exactAt > 0 ? new Receipt(proof.status(), exactAt) : null;
    }

    private static void write(Path file, Saved saved) throws IOException {
        var values = new Properties();
        saved.receipts.forEach((key, receipt) -> values.setProperty(key, receipt.status.name() + "\t" + receipt.checkedAt));
        saved.unconfirmed.forEach((key, at) -> values.setProperty(UNCONFIRMED + key, Long.toString(at)));
        Path temporary = Files.createTempFile(file.getParent(), "course-checks-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private static boolean recent(Receipt receipt, long now, ZoneId zone) {
        return recent(receipt.checkedAt, now, zone);
    }

    private static boolean recent(long at, long now, ZoneId zone) {
        return at > 0 && at >= CourseReview.cutoff(now, zone) && at <= now;
    }

    private static Path file(Path directory, CourseLinks.Provider provider) {
        return directory.resolve("course-checks-" + provider.name().toLowerCase(Locale.ROOT) + ".properties");
    }

    private static Saved read(Path path) {
        var results = new Saved(new HashMap<>(), new HashMap<>());
        try (var input = Files.newInputStream(path)) {
            var values = new Properties();
            values.load(input);
            for (String property : values.stringPropertyNames()) {
                boolean unconfirmed = property.startsWith(UNCONFIRMED);
                String key = unconfirmed ? property.substring(UNCONFIRMED.length()) : property;
                if (!key.contains("|") || key.length() > 1024) continue;
                String value = values.getProperty(property);
                try {
                    if (unconfirmed) {
                        if (CourseLinks.fullAssignmentIdentity(key)) results.unconfirmed.put(key, Long.parseLong(value));
                    } else {
                        String[] fields = value.split("\t", 2);
                        if (fields.length == 2) results.receipts.put(key, new Receipt(Status.valueOf(fields[0]), Long.parseLong(fields[1])));
                    }
                } catch (IllegalArgumentException ignored) { }
            }
        } catch (IOException | IllegalArgumentException unavailable) { }
        return results;
    }

    private record Saved(Map<String, Receipt> receipts, Map<String, Long> unconfirmed) {
        List<String> recentKeys(long now, ZoneId zone) {
            var keys = new ArrayList<String>();
            receipts.forEach((key, receipt) -> { if (recent(receipt, now, zone)) keys.add(key); });
            return keys;
        }

        boolean prune(long now, ZoneId zone) {
            boolean removed = receipts.values().removeIf(receipt -> !recent(receipt, now, zone));
            return unconfirmed.values().removeIf(at -> !recent(at, now, zone)) || removed;
        }
    }
}
