package app.easyddl.windows;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.Intake.Kind;
import app.easyddl.windows.DesktopInbox.Channel;
import app.easyddl.windows.DesktopInbox.CourseWork;
import app.easyddl.windows.DesktopInbox.Input;
import app.easyddl.windows.DesktopInbox.WorkDetail;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongPredicate;

final class ChaoxingConnect {
    static final String HOME = "https://i.chaoxing.com/";
    static final String UCAS_COURSES = "https://mooc.ucas.edu.cn/courselist/mycourse";
    private static final List<String> COURSE_FIELDS = List.of("courseId", "clazzId", "classId");
    private static final List<String> WORK_FIELDS = List.of("workId", "answerId", "workAnswerId", "workRelationId", "homeworkId");

    enum Provider {
        UCAS("国科大在线", UCAS_COURSES), CHAOXING("学习通", HOME);

        final String label;
        final String url;

        Provider(String label, String url) { this.label = label; this.url = url; }

        CourseLinks.Provider core() { return CourseLinks.Provider.valueOf(name()); }

        static List<Provider> activeProviders() {
            return CourseLinks.ACTIVE_PROVIDERS.stream().map(provider -> valueOf(provider.name())).toList();
        }

        static Provider forAssignment(String address) {
            Route route = address == null ? null : route(address, true);
            if (route == null) return null;
            return route.host.equals("mooc.ucas.edu.cn") || route.host.equals("mooc.mooc.ucas.edu.cn") ? UCAS : CHAOXING;
        }
    }

    record Report(Provider provider, String term, int scanned, int total, boolean partial, List<String> unverified) {
        Report {
            if (scanned < 0 || total < scanned || total > 120) throw new IllegalArgumentException("课程覆盖记录无效。");
            unverified = List.copyOf(unverified);
            partial |= scanned < total || !unverified.isEmpty();
        }

        boolean confirmsCoverage() { return scanned > 0 || total == 0 && !partial; }
    }

    enum State { SCANNING, LOGIN, LOAD_FAILED, CATALOG_UNKNOWN, ERROR, TIMEOUT }
    record Scan(List<Input> inputs, CourseSubmission completed, List<String> courses, int inspected, int skipped, boolean partial,
                Set<String> reportedCompleted, Set<String> pending, boolean covered, boolean statusOnly,
                List<CourseBackfill.Work> backfill, CourseBackfill.ClassRead classRead) {}

    interface Observer {
        void scan(Scan scan);
        void report(Report report);
        default void handoff() {}
        default void catalog(String term, List<CourseRoster.Card> cards) {}
        default void checkpoint(Provider provider, String catalog, String course) {}
        default void preview(List<CoursePreviews.Candidate> candidates, int remaining, Consumer<List<String>> reply) { reply.accept(List.of()); }
        default void previewStarted(List<String> references) {}
        default void previewResult(String reference, CoursePreviews.Detail work) {}
        void state(State state);
        void closed();
    }

    private final ZoneId zone;
    private Process process;
    private boolean background;
    private final Map<String, Process> workWindows = new LinkedHashMap<>();
    private final Set<Process> unsavedWorkWindows = new java.util.HashSet<>();

    synchronized boolean hasUnsavedAssignment() { return !unsavedWorkWindows.isEmpty(); }
    synchronized boolean canStandby() { return process == null && workWindows.isEmpty() && unsavedWorkWindows.isEmpty(); }

    ChaoxingConnect(ZoneId zone) { this.zone = zone; }

    synchronized boolean running() { return process != null; }

    synchronized boolean assignmentOpen(Provider provider) {
        return workWindows.keySet().stream().anyMatch(link -> Provider.forAssignment(link) == provider);
    }

    synchronized boolean open(Path directory, Provider provider, boolean background, boolean catalogOnly, boolean reviewOnly,
                              Set<String> trackedCourses, CourseProgress.Checkpoint checkpoint,
                              List<String> deadlinePriority, Observer observer) throws IOException {
        if (running()) return false;
        String resume = checkpoint == null ? "" : Base64.getEncoder().encodeToString(checkpoint.wire().getBytes(StandardCharsets.UTF_8));
        String targets = String.join(",", trackedCourses.stream().sorted().limit(120).toList());
        // Leave room for both the bridge command and the profile path on Windows.
        if (resume.length() + targets.length() > 26_000) resume = "";
        String preferred = String.join(",", deadlinePriority.stream().filter(CourseReview::exactClass).distinct().limit(120).toList());
        int remaining = 26_000 - resume.length() - targets.length();
        if (preferred.length() > remaining) {
            int divider = preferred.lastIndexOf(',', remaining);
            preferred = divider < 0 ? "" : preferred.substring(0, divider);
        }
        var arguments = new ArrayList<>(List.of("chaoxing", Long.toString(ProcessHandle.current().pid()),
                directory.resolve("chaoxing-webview").toString(), provider.url, background ? "background" : "interactive",
                resume, reviewOnly ? "review" : catalogOnly ? "catalog" : "homework"));
        if (!targets.isEmpty() || !preferred.isEmpty()) arguments.add(targets);
        if (!preferred.isEmpty()) arguments.add(preferred);
        Process current = WindowsBridge.start(arguments.toArray(String[]::new));
        process = current;
        this.background = background;
        Thread.ofVirtual().name("easyddl-chaoxing").start(() -> read(current, provider, observer));
        return true;
    }

    synchronized boolean interruptBackground() {
        if (process == null || !background) return false;
        closeInput(process);
        return true;
    }

    synchronized void stop() {
        if (process != null) closeInput(process);
        process = null;
        workWindows.values().forEach(ChaoxingConnect::closeInput);
        workWindows.clear();
        unsavedWorkWindows.clear();
    }

    synchronized boolean openAssignment(Path directory, String link, String attachment, Consumer<WorkDetail> details,
                                        Consumer<CourseChecks.Receipt> receipt, Consumer<String> status, LongPredicate submitted,
                                        Runnable pending) throws IOException {
        Route route = route(link, true);
        if (route == null) throw new IOException("作业入口无法识别。");
        String windowKey = attachment.isEmpty() ? route.href : route.href + "#" + attachment;
        Process existing = workWindows.get(windowKey);
        if (existing != null && existing.isAlive()) return false;
        Process workWindow = WindowsBridge.start("assignment", directory.resolve("chaoxing-webview").toString(), route.href,
                java.util.Objects.toString(CourseLinks.assignmentKey(link), ""), attachment);
        workWindows.put(windowKey, workWindow);
        Thread.ofVirtual().name("easyddl-assignment").start(() -> readAssignment(directory, route.href, windowKey, workWindow, details, receipt,
                status, submitted, pending));
        return true;
    }

    private void readAssignment(Path directory, String link, String windowKey, Process workWindow, Consumer<WorkDetail> details,
                                Consumer<CourseChecks.Receipt> receipt, Consumer<String> status, LongPredicate submitted, Runnable pending) {
        boolean needsReceipt = false;
        try {
            needsReceipt = readAssignmentOutput(directory, link, zone, workWindow, details, receipt, submitted, event -> {
                switch (event) {
                    case "WORK_READY" -> status.accept("已在EasyDDL内打开作答窗口。");
                    case "WORK_STALE" -> status.accept("作业入口需要更新。");
                    case "WORK_ERROR" -> status.accept("作答窗口启动失败，可以重新打开。");
                    case "WORK_INTERRUPTED" -> status.accept("作业详情读取中断，可以重新打开。");
                    case "WORK_DRAFT_DIRTY", "WORK_DRAFT_CLEAN" -> {
                        synchronized (this) {
                            if (workWindows.get(windowKey) != workWindow) return;
                            if (event.equals("WORK_DRAFT_DIRTY")) unsavedWorkWindows.add(workWindow);
                            else unsavedWorkWindows.remove(workWindow);
                        }
                    }
                }
            });
        } finally {
            closeInput(workWindow);
            boolean owned;
            synchronized (this) {
                owned = workWindows.remove(windowKey, workWindow);
                unsavedWorkWindows.remove(workWindow);
            }
            if (owned && needsReceipt) pending.run();
        }
    }

    static Process openInlineAssignment(Path directory, String link, long window) throws IOException {
        Route route = route(link, true);
        if (route == null || window == 0) throw new IOException("无法嵌入作答页。");
        return WindowsBridge.start("assignment-inline", directory.resolve("chaoxing-webview").toString(), route.href,
                Long.toString(window), Long.toString(ProcessHandle.current().pid()),
                java.util.Objects.toString(CourseLinks.assignmentKey(link), ""));
    }

    static Process openAssignmentContent(Path directory, String link) throws IOException {
        Route route = route(link, true);
        if (route == null) throw new IOException("作业入口无法识别。");
        return WindowsBridge.start("assignment-content", directory.resolve("chaoxing-webview").toString(), route.href);
    }

    static CoursePreviews.Detail readAssignmentContent(Process process, String link, ZoneId zone) throws IOException {
        try (var output = process.getInputStream()) {
            byte[] value = output.readNBytes(150_001);
            if (value.length == 0 || value.length > 150_000) return null;
            JSONObject result = new JSONObject(decode(new String(value, StandardCharsets.US_ASCII).strip()));
            return CoursePreviews.readAssignmentContent(result.optJSONObject("work"), link, result.optString("page"), zone);
        } catch (IllegalArgumentException | org.json.JSONException invalid) {
            return null;
        }
    }

    static boolean readAssignmentOutput(Path directory, String link, ZoneId zone, Process workWindow, Consumer<WorkDetail> details,
                                        Consumer<CourseChecks.Receipt> receipt, LongPredicate submitted, Consumer<String> event) {
        boolean needsReceipt = false;
        var assignment = CourseLinks.assignmentKey(link);
        var provider = Provider.forAssignment(link);
        var prior = provider == null ? null : CourseChecks.detail(directory, provider.core(), link, System.currentTimeMillis(), zone,
                CourseChecks.Condition.WAITING);
        CourseChecks.Receipt baseline = prior == null || prior.unconfirmedAt() > 0 ? null : prior.receipt();
        final String submissionStartPrefix = "WORK_SUBMIT_STARTED\t";
        final String submissionEvidencePrefix = "WORK_SUBMISSION_EVIDENCE\t";
        try (var reader = new BufferedReader(new InputStreamReader(workWindow.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith(submissionStartPrefix) && line.length() < 80) {
                    var fields = line.substring(submissionStartPrefix.length()).split("\t", -1);
                    if (provider != null && assignment != null && fields.length == 2
                            && fields[0].matches("[0-9a-f]{32}") && fields[1].matches("[0-9]{13}")) {
                        long sentAt = Long.parseLong(fields[1]);
                        long now = System.currentTimeMillis();
                        if (sentAt <= now && now - sentAt < 20_000 && submitted.test(sentAt)) {
                            sendAssignmentCommand(workWindow, "recorded-submission " + fields[0]);
                        }
                    }
                } else if (line.startsWith(submissionEvidencePrefix) && line.length() < 500_000) {
                    var packet = new JSONObject(decode(line.substring(submissionEvidencePrefix.length())));
                    long now = System.currentTimeMillis();
                    var confirmed = confirmedRedirect(link, baseline, packet, now);
                    if (confirmed != null) {
                        sendAssignmentCommand(workWindow, "confirm-submission " + confirmed.id());
                        needsReceipt = false;
                        baseline = confirmed.receipt();
                        receipt.accept(baseline);
                    } else {
                        String next = submissionContinuation(link, baseline, packet, now);
                        if (next != null) sendAssignmentCommand(workWindow, "continue-submission " + next);
                    }
                } else if (line.startsWith("WORK_STATUS\t") && line.length() < 500_000) {
                    var result = assignmentReceipt(link, new JSONObject(decode(line.substring(12))), System.currentTimeMillis());
                    if (result != null) {
                        needsReceipt = false;
                        if (!result.equals(baseline)) receipt.accept(result);
                        baseline = result;
                    }
                }
                else if (line.startsWith("WORK_DETAIL\t") && line.length() < 150_000) {
                    JSONObject detail = new JSONObject(decode(line.substring(12)));
                    var contents = CoursePreviews.readDetail(detail, assignment, zone);
                    if (contents != null) details.accept(new WorkDetail(contents));
                    var result = provider == null ? null : CourseChecks.detailReceipt(provider.core(), assignment,
                            detail, System.currentTimeMillis());
                    if (result != null) {
                        baseline = result;
                        receipt.accept(result);
                    }
                } else {
                    if (line.equals("WORK_RETURN") || line.equals("WORK_STALE")) needsReceipt = true;
                    event.accept(line);
                }
            }
        } catch (IOException | IllegalArgumentException | org.json.JSONException unavailable) { event.accept("WORK_INTERRUPTED"); }
        return needsReceipt;
    }

    static void sendAssignmentCommand(Process window, String command) throws IOException {
        var input = window.getOutputStream();
        synchronized (input) {
            input.write((command + '\n').getBytes(StandardCharsets.US_ASCII));
            input.flush();
        }
    }

    record RedirectedReceipt(String id, CourseChecks.Receipt receipt) {}

    static RedirectedReceipt confirmedRedirect(String link, CourseChecks.Receipt prior, JSONObject attempt, long now) {
        String id = attempt.optString("id");
        if (!id.matches("[0-9a-f]{32}")) return null;
        var provider = Provider.forAssignment(link);
        if (provider == null) return null;
        String kind = attempt.optString("kind");
        String assignment = CourseLinks.assignmentKey(link);
        var started = submissionStart(attempt);
        var proof = attempt.optJSONObject("proof");
        var returned = switch (kind) {
            case "detail", "list" -> CourseChecks.submittedAfterNavigation(provider.core(), assignment, prior, proof,
                    kind.equals("detail"), started, now);
            case "pages" -> CourseChecks.submittedAfterPagination(provider.core(), assignment, prior,
                    submissionPages(proof), started, now);
            default -> null;
        };
        return returned == null ? null : new RedirectedReceipt(id, returned);
    }

    static String submissionContinuation(String link, CourseChecks.Receipt prior, JSONObject attempt, long now) {
        String id = attempt.optString("id");
        if (!id.matches("[0-9a-f]{32}")) return null;
        var provider = Provider.forAssignment(link);
        String assignment = CourseLinks.assignmentKey(link);
        var started = submissionStart(attempt);
        if (provider == null || !CourseChecks.canReviewReturnedList(provider.core(), assignment, prior, started, now)) return null;
        var proof = attempt.optJSONObject("proof");
        return switch (attempt.optString("kind")) {
            case "list" -> {
                if (!currentSubmissionPage(assignment, proof, started.sentAt(), now)) yield null;
                String page = proof.optString("page");
                String next = proof.optString("next");
                String previous = proof.optBoolean("earlier") ? proof.optString("previous") : "";
                boolean scoped = CourseLinks.sameAssignmentList(page, next) && CourseLinks.assignmentListFor(assignment, next)
                        || CourseLinks.sameAssignmentList(page, previous) && CourseLinks.assignmentListFor(assignment, previous);
                yield scoped ? id : null;
            }
            case "pages" -> {
                var pages = submissionPages(proof);
                yield !pages.isEmpty() && pages.size() < 10 && pages.stream().allMatch(page -> currentSubmissionPage(assignment, page,
                        started.sentAt(), now)) ? id : null;
            }
            default -> null;
        };
    }

    private static boolean currentSubmissionPage(String assignment, JSONObject proof, long sentAt, long now) {
        if (proof == null || proof.optBoolean("unresolvedPending")) return false;
        long captured = proof.optLong("capturedAt");
        return captured >= sentAt && captured <= now && CourseLinks.assignmentListFor(assignment, proof.optString("page"));
    }

    private static CourseChecks.SubmissionStart submissionStart(JSONObject attempt) {
        return new CourseChecks.SubmissionStart(attempt.optLong("sentAt"), attempt.optString("document"), attempt.optJSONObject("before"));
    }

    private static List<JSONObject> submissionPages(JSONObject proof) {
        var pages = proof == null ? null : proof.optJSONArray("pages");
        if (pages == null || pages.length() < 2 || pages.length() > 10) return List.of();
        var result = new ArrayList<JSONObject>();
        for (int index = 0; index < pages.length(); index++) {
            var page = pages.optJSONObject(index);
            if (page == null) return List.of();
            result.add(page);
        }
        return result;
    }

    static CourseChecks.Receipt assignmentReceipt(String link, JSONObject page, long now) {
        String key = CourseLinks.assignmentKey(link);
        var provider = Provider.forAssignment(link);
        if (key == null || provider == null) return null;
        var pages = new ArrayList<JSONObject>();
        if (page.has("pages")) {
            var series = page.optJSONArray("pages");
            if (series == null || series.length() == 0 || series.length() > 10) return null;
            for (int i = 0; i < series.length(); i++) {
                var next = series.optJSONObject(i);
                if (next == null) return null;
                pages.add(next);
            }
        } else {
            pages.add(page);
        }
        var first = pages.getFirst();
        String address = first.optString("page");
        if (first.optBoolean("earlier") || !provider.core().accepts(address) || pages.stream().anyMatch(
                row -> !CourseLinks.sameAssignmentList(address, row.optString("page")))) return null;
        var observed = scan(pages, false, false, now);
        var reopened = new LinkedHashSet<String>();
        for (var input : observed.inputs) {
            var work = input.courseWork();
            if (work.status().equals("可补交") || work.status().equals("补交") || work.status().equals("待重做")) {
                String reference = CourseLinks.assignmentKey(work.link());
                if (reference != null) reopened.add(reference);
            }
        }
        var status = observed.completed.status(key, observed.reportedCompleted, observed.pending, reopened,
                !observed.partial, observed.covered);
        if (observed.partial && status != CourseSubmission.Status.SUBMITTED) return null;
        return CourseChecks.targetedReceipt(provider.core(), key, status, pages, now);
    }

    private void read(Process current, Provider provider, Observer observer) {
        ArrayList<JSONObject> pages = new ArrayList<>();
        boolean unmatchedPage = false;
        try (var reader = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                State state = switch (line) {
                    case "CHAO_SCANNING" -> State.SCANNING;
                    case "CHAO_LOGIN" -> State.LOGIN;
                    case "CHAO_NAVIGATION_ERROR" -> State.LOAD_FAILED;
                    case "CHAO_CATALOG_UNKNOWN" -> State.CATALOG_UNKNOWN;
                    case "CHAO_ERROR" -> State.ERROR;
                    case "CHAO_TIMEOUT" -> State.TIMEOUT;
                    default -> null;
                };
                if (state != null) observer.state(state);
                else if (line.equals("CHAO_HANDOFF") && provider == Provider.UCAS) {
                    synchronized (this) {
                        if (process == current) background = true;
                    }
                    observer.handoff();
                } else if (line.startsWith("CHAO_CATALOG\t") && line.length() < 90_000) {
                    var value = new JSONObject(decode(line.substring(13)));
                    var rows = value.getJSONArray("titles");
                    if (rows.length() <= 120) {
                        var targets = value.optJSONArray("targets");
                        var cards = new ArrayList<CourseRoster.Card>();
                        for (int i = 0; i < rows.length(); i++) {
                            String target = targets != null && targets.length() == rows.length() ? targets.optString(i) : "";
                            cards.add(new CourseRoster.Card(rows.getString(i), target));
                        }
                        observer.catalog(field(value, "term", 80), cards);
                    }
                } else if (line.startsWith("CHAO_REPORT\t") && line.length() < 5_000) {
                    var value = new JSONObject(decode(line.substring(12)));
                    var names = new ArrayList<String>();
                    var unverified = value.optJSONArray("unverified");
                    if (unverified != null) for (int i = 0; i < Math.min(12, unverified.length()); i++) {
                        String name = unverified.optString(i).replaceAll("\\s+", " ").strip();
                        if (!name.isEmpty() && name.length() <= 48) names.add(name);
                    }
                    if (provider.name().equals(value.getString("provider"))) {
                        observer.report(new Report(provider, field(value, "term", 80), value.getInt("scanned"),
                                value.getInt("total"), value.getBoolean("partial"), names));
                    } else observer.state(State.CATALOG_UNKNOWN);
                } else if (line.startsWith("CHAO_PAGE\t")) {
                    if (pages.size() >= 25 || line.length() >= 1_000_000) unmatchedPage = true;
                    else {
                        var page = new JSONObject(decode(line.substring(10)));
                        if (provider.core().accepts(page.optString("page"))) pages.add(page);
                        else unmatchedPage = true;
                    }
                } else if (line.startsWith("CHAO_DONE\t")) {
                    String[] fields = line.split("\t");
                    boolean partial = unmatchedPage || fields.length < 2 || !"0".equals(fields[1]);
                    boolean pagesMissing = unmatchedPage || (fields.length < 3 ? partial : !"0".equals(fields[2]));
                    observer.scan(scan(pages, partial, pagesMissing, fields.length > 3 && "review".equals(fields[3]),
                            provider, fields.length > 4 ? fields[4] : null, System.currentTimeMillis()));
                    pages.clear();
                    unmatchedPage = false;
                } else if (line.startsWith("CHAO_PREVIEW_SELECT\t") && line.length() < 410_000) {
                    try { previewOffer(current, observer, line); }
                    catch (IllegalArgumentException | org.json.JSONException ignored) { }
                } else if (line.startsWith("CHAO_PREVIEW_STARTED\t") && line.length() < 18_000) {
                    try {
                        var values = new org.json.JSONArray(decode(line.substring("CHAO_PREVIEW_STARTED\t".length())));
                        var references = new ArrayList<String>();
                        if (values.length() <= CoursePreviews.LIMIT) for (int i = 0; i < values.length(); i++) {
                            String reference = values.optString(i);
                            if (provider.core().accepts(reference) && CourseLinks.assignmentKey(reference) != null) references.add(reference);
                        }
                        if (!references.isEmpty()) observer.previewStarted(references);
                    } catch (IllegalArgumentException | org.json.JSONException ignored) { }
                } else if (line.startsWith("CHAO_PREVIEW_RESULT\t") && line.length() < 350_000) {
                    try {
                        var values = new org.json.JSONArray(decode(line.substring("CHAO_PREVIEW_RESULT\t".length())));
                        if (values.length() <= CoursePreviews.LIMIT) for (int i = 0; i < values.length(); i++) {
                            var row = values.optJSONObject(i);
                            if (row == null) continue;
                            var reference = row.optString("reference");
                            var work = CoursePreviews.read(row, CourseLinks.assignmentKey(reference), zone);
                            if (work != null) observer.previewResult(reference, work);
                        }
                    } catch (IllegalArgumentException | org.json.JSONException ignored) { }
                } else if (line.startsWith("CHAO_COURSE\t") && line.length() < 190) {
                    var fields = line.split("\t");
                    if (fields.length == 4 && CourseProgress.validKey(fields[2]) && CourseProgress.validKey(fields[3])) {
                        observer.checkpoint(Provider.valueOf(fields[1]), fields[2], fields[3]);
                    }
                }
            }
        } catch (IOException | IllegalArgumentException | org.json.JSONException problem) {
            observer.state(State.ERROR);
        } finally {
            closeInput(current);
            try {
                if (!current.waitFor(8, TimeUnit.SECONDS)) {
                    current.destroyForcibly();
                    current.waitFor();
                }
            }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            boolean owned;
            synchronized (this) {
                owned = process == current;
                if (owned) process = null;
            }
            if (owned) observer.closed();
        }
    }

    private static void previewOffer(Process current, Observer observer, String line) {
        var fields = line.split("\t", 4);
        if (fields.length < 3 || !fields[1].matches("[0-9]{1,9}")) return;
        // An older bridge only makes an offer when it has at least one slot.
        int remaining = fields.length == 3 ? 1 : Integer.parseInt(fields[2]);
        if (remaining < 1 || remaining > CoursePreviews.LIMIT) return;
        var offered = new org.json.JSONArray(decode(fields[fields.length - 1]));
        if (offered.length() > 300) return;
        var candidates = new ArrayList<CoursePreviews.Candidate>();
        for (int i = 0; i < offered.length(); i++) {
            var row = offered.optJSONObject(i);
            if (row == null) continue;
            var checked = CoursePreviews.candidate(row.optString("reference"), row.optString("url"));
            if (checked != null) candidates.add(checked);
        }
        observer.preview(candidates, remaining, allowed -> {
            var selected = new org.json.JSONArray(allowed);
            String encoded = Base64.getEncoder().encodeToString(selected.toString().getBytes(StandardCharsets.UTF_8));
            try {
                var pipe = current.getOutputStream();
                pipe.write(("CHAO_PREVIEW_ALLOW\t" + fields[1] + "\t" + encoded + "\n").getBytes(StandardCharsets.UTF_8));
                pipe.flush();
            } catch (IOException ignored) { }
        });
    }

    private static void closeInput(Process current) {
        try {
            current.getOutputStream().close();
        } catch (IOException ignored) {
            // The companion also closes its window if the parent process exits.
        }
    }

    static Scan scan(List<JSONObject> pages, boolean partial, long now) {
        return scan(pages, partial, partial, now);
    }

    static Scan scan(List<JSONObject> pages, boolean partial, boolean pagesMissing, long now) {
        return scan(pages, partial, pagesMissing, false, null, null, now);
    }

    private static Scan scan(List<JSONObject> pages, boolean partial, boolean pagesMissing, boolean statusOnly,
                             Provider selected, String catalogClass, long now) {
        Map<String, Input> inputs = new LinkedHashMap<>();
        Set<String> completed = new LinkedHashSet<>();
        Set<String> explicit = new LinkedHashSet<>();
        Set<String> pending = new LinkedHashSet<>();
        List<String> courses = new ArrayList<>();
        var backfill = new ArrayList<CourseBackfill.Work>();
        boolean backfillCovered = !pages.isEmpty() && !pages.getFirst().optBoolean("earlier");
        int inspected = 0;
        int skipped = 0;
        for (JSONObject page : pages) {
            long observed = HomeworkDates.observedAt(page.optLong("capturedAt"), now);
            Route list = route(page.optString("page"), false);
            if (list == null) { partial = pagesMissing = true; continue; }
            String course = field(page, "course", 160);
            String scope = list.courseScope();
            if (course.isEmpty() && !scope.isEmpty()) course = "课程 " + scope.replace('/', '·');
            var provider = CourseLinks.Provider.UCAS.accepts(list.href) ? CourseLinks.Provider.UCAS : CourseLinks.Provider.CHAOXING;
            var inspectedWork = CourseBackfill.page(provider, page, course, observed);
            if (inspectedWork == null) backfillCovered = false;
            else backfill.addAll(inspectedWork);
            if (!course.isEmpty() && !courses.contains(course)) courses.add(course);
            inspected += Math.clamp(page.optInt("inspected"), 0, 2_000);
            skipped += Math.clamp(page.optInt("skipped"), 0, 2_000);
            pagesMissing |= page.optBoolean("more") || page.optInt("inspected") == 0 && !page.optBoolean("empty")
                    || page.optBoolean("unresolvedPending");
            boolean intact = readAssignmentKeys(page, "completed", completed);
            intact &= readAssignmentKeys(page, "explicitCompleted", explicit);
            intact &= readAssignmentKeys(page, "pendingConflicts", pending);
            pagesMissing |= !intact;
            var rows = page.optJSONArray("rows");
            if (rows == null) { partial = pagesMissing = true; continue; }
            pagesMissing |= rows.length() > 300;
            for (int i = 0; i < Math.min(300, rows.length()); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) { skipped++; pagesMissing = true; continue; }
                String title = field(row, "title", 160);
                String state = field(row, "status", 20);
                Route work = route(row.optString("url"), true);
                String key = work == null ? null : CourseLinks.assignmentKey(work.href);
                if (key == null || !CourseBackfill.openStatus(state)) pagesMissing = true;
                else pending.add(key);
                if (title.isEmpty() || !CourseBackfill.openStatus(state) || work == null && scope.isEmpty() && course.isEmpty()) {
                    skipped++;
                    continue;
                }
                String oldIdentity = "chaoxing:course:" + list.host + '\n' + (scope.isEmpty() ? course : scope) + '\n' + title;
                String identity = work == null ? oldIdentity : "chaoxing:work:" + work.href;
                String date = field(row, "deadline", 45).replace('T', ' ').replace('：', ':');
                String origin = course.isEmpty() ? "学习通作业页" : course;
                String timeText = field(row, "timeText", 80);
                String body = (course.isEmpty() ? "" : "【" + course + "】") + title + '\n' + state
                        + (date.isEmpty() ? "" : "\n截止时间 " + date) + (work == null ? "" : "\n" + work.href);
                var detail = new CourseWork(identity, oldIdentity, title, state, date, work == null ? null : work.href);
                boolean countdown = HomeworkDates.hasCountdown(timeText);
                String evidence = countdown ? body + "\n" + timeText + "（抓取时）" : body;
                inputs.put(identity, new Input(Channel.CHAOXING, origin, evidence, observed, Kind.HOMEWORK, false,
                        identity + '\n' + body + (countdown ? "\n倒计时" : ""), detail));
            }
        }
        partial |= pagesMissing || skipped > 0;
        var submitted = CourseSubmission.from(completed, explicit, pending, !partial, !pagesMissing, backfill);
        var verified = backfillCovered && !partial ? CourseBackfill.confirmed(backfill, submitted, pending) : null;
        var classRead = selected == null ? null : CourseBackfill.classRead(selected.core(), catalogClass,
                pages.stream().map(page -> page.optString("page")).toList(), verified == null ? backfill : verified, verified != null);
        boolean conflicting = classRead != null && classRead.conflicting();
        if (conflicting) return new Scan(List.of(), new CourseSubmission(Set.of()), List.copyOf(courses), inspected, skipped, true,
                Set.of(), Set.of(), false, statusOnly, null, classRead);
        return new Scan(List.copyOf(inputs.values()), submitted, List.copyOf(courses), inspected, skipped, partial,
                Set.copyOf(completed), Set.copyOf(pending), !pagesMissing, statusOnly,
                verified, classRead);
    }

    private static boolean readAssignmentKeys(JSONObject page, String field, Set<String> target) {
        var list = page.optJSONArray(field);
        if (list == null) return !page.has(field);
        boolean intact = list.length() <= 300;
        for (int i = 0; i < Math.min(300, list.length()); i++) {
            String key = CourseLinks.assignmentKey(assignmentAddress(list.optString(i)));
            if (key != null) target.add(key);
            else intact = false;
        }
        return intact;
    }

    static boolean assignmentLink(String input) { return input != null && route(input, true) != null; }

    static String assignmentAddress(String input) {
        Route assignment = input == null ? null : route(input, true);
        return assignment == null ? null : assignment.href;
    }

    private static Route route(String input, boolean assignment) {
        if (input.length() > 2048) return null;
        try {
            URI uri = URI.create(input);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals("chaoxing.com") && !host.endsWith(".chaoxing.com") && !host.equals("mooc.ucas.edu.cn")
                    && !host.equals("mooc.mooc.ucas.edu.cn")
                    || host.startsWith("passport") || host.startsWith("sso.") || host.startsWith("cas.")) return null;
            String path = uri.getRawPath();
            String lowerPath = path.toLowerCase(Locale.ROOT);
            if (lowerPath.matches(".*(?:login|signin|captcha|passport).*")) return null;
            if (assignment && CourseLinks.assignmentKey(input) == null) return null;
            Map<String, String> identifiers = new LinkedHashMap<>();
            String query = uri.getRawQuery();
            if (query != null) {
                for (String entry : query.split("&")) {
                    String[] parameter = entry.split("=", 2);
                    if (parameter.length == 2 && parameter[1].matches("[A-Za-z0-9_-]{1,100}")) {
                        identifiers.putIfAbsent(parameter[0], parameter[1]);
                    }
                }
            }
            if (assignment && WORK_FIELDS.stream().noneMatch(identifiers::containsKey)) return null;
            var values = new ArrayList<String>();
            var identifiersForCourse = new ArrayList<String>();
            for (String name : COURSE_FIELDS) {
                if (!identifiers.containsKey(name)) continue;
                values.add(name + "=" + identifiers.get(name));
                identifiersForCourse.add(identifiers.get(name));
            }
            if (assignment && identifiers.containsKey("cpi")) values.add("cpi=" + identifiers.get("cpi"));
            if (assignment) for (String name : WORK_FIELDS) {
                if (identifiers.containsKey(name)) values.add(name + "=" + identifiers.get(name));
            }
            return new Route(host, "https://" + host + path + (values.isEmpty() ? "" : "?" + String.join("&", values)),
                    String.join("/", identifiersForCourse));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record Route(String host, String href, String courseScope) {}

    private static String decode(String field) {
        return new String(Base64.getDecoder().decode(field), StandardCharsets.UTF_8);
    }

    private static String field(JSONObject source, String key, int limit) {
        String value = source.optString(key).replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ").strip();
        return value.length() > limit ? value.substring(0, limit) : value;
    }

}
