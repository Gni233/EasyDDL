package app.easyddl.android;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseNoticeChecks;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.Intake;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class CourseSync {
    enum State { READY, PARTIAL, LOGIN, UNAVAILABLE }

    record Report(State state, String term, int checked, int total, int added, List<AgendaSelection.Ref> refs) {
        Report(State state, String term, int checked, int total, int added) {
            this(state, term, checked, total, added, List.of());
        }
        boolean verified() { return state == State.READY || checked > 0; }
    }

    record NoticeReview(CourseBackfill.Target target, String scope, Map<Long, String> keys) {}
    record FirstImport(Provider provider, String action, String detail) {}

    record SourceHealth(boolean active, boolean connected, String state, Coverage attempt, Coverage complete, String scope) {}
    record Coverage(long at, String term, int checked, int total, String scope) {
        boolean matches(String current) { return current.equals(scope); }
        boolean hasCounts() { return checked >= 0 && total >= checked; }
    }

    private static final long INTERVAL = 15 * 60_000L;
    private static final long RETRY = 5 * 60_000L;
    private static final java.util.concurrent.Executor WRITER = Executors.newSingleThreadExecutor();
    private final SharedPreferences values;
    private final Context context;
    private final CoursePreviews.Attempts previewAttempts;

    CourseSync(Context context) {
        this.context = context.getApplicationContext();
        values = context.getSharedPreferences("course-sync", Context.MODE_PRIVATE);
        previewAttempts = CoursePreviews.Attempts.forDirectory(this.context.getFilesDir().toPath());
    }

    void observe(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        values.registerOnSharedPreferenceChangeListener(listener);
    }

    void unobserve(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        values.unregisterOnSharedPreferenceChangeListener(listener);
    }

    long nextCheck(Provider provider, long now, String scope) {
        String key = provider.name();
        if (state(provider).equals(State.LOGIN.name()) || !hasSession(provider) && progress(provider).read(scope, now) == null) return -1;
        return CourseProgress.hash(scope).equals(values.getString(key + ".scope", "")) ? values.getLong(key + ".next", 0) : 0;
    }

    CourseProgress progress(Provider provider) { return new CourseProgress(context.getFilesDir().toPath(), provider.name()); }

    boolean hasSession(Provider provider) {
        return (values.getLong(provider.name() + ".success", 0) > 0 || values.getLong(provider.name() + ".catalog", 0) > 0
                || values.getBoolean(provider.name() + ".verifiedAssignment", false))
                && !state(provider).equals(State.LOGIN.name());
    }

    void assignmentReached(Provider provider) {
        String key = provider.name();
        if (hasSession(provider)) return;
        var edit = values.edit().putBoolean(key + ".verifiedAssignment", true);
        if (state(provider).equals(State.LOGIN.name())) edit.remove(key + ".state");
        edit.apply();
    }

    void verifiedCourseSession(Provider provider) {
        String key = provider.name();
        var edit = values.edit().putLong(key + ".catalog", System.currentTimeMillis());
        if (state(provider).equals(State.LOGIN.name())) edit.remove(key + ".state").putLong(key + ".next", 0);
        edit.apply();
    }

    void checkSoon(Provider provider) {
        values.edit().putLong(provider.name() + ".next", 0).apply();
        CourseSyncJob.schedule(context);
    }

    private String state(Provider provider) { return values.getString(provider.name() + ".state", ""); }

    SourceHealth sourceHealth(Provider provider, Intake.Rule rule) {
        String key = provider.name();
        var reviewed = reviewCourses(rule, provider);
        String scope = CourseReview.scope(rule, provider, reviewed);
        String state = state(provider);
        var attempt = new Coverage(values.getLong(key + ".attemptAt", 0), values.getString(key + ".attemptTerm", ""),
                values.getInt(key + ".attemptChecked", -1), values.getInt(key + ".attemptTotal", -1), values.getString(key + ".scope", ""));
        var complete = lastComplete(key, state);
        if (!state.equals(State.LOGIN.name()) && !attempt.matches(CourseProgress.hash(scope))) state = "";
        return new SourceHealth(needed(rule, provider, reviewed), hasSession(provider), state, attempt, complete, scope);
    }

    private Coverage lastComplete(String key, String state) {
        long at = values.getLong(key + ".completeAt", 0);
        if (at > 0) return new Coverage(at, values.getString(key + ".completeTerm", ""), values.getInt(key + ".completeTotal", 0),
                values.getInt(key + ".completeTotal", 0), values.getString(key + ".completeScope", ""));
        if (!state.equals(State.READY.name())) return null;
        long previous = values.getLong(key + ".success", 0);
        int checked = values.getInt(key + ".checked", -1);
        int total = values.getInt(key + ".total", -1);
        String scope = values.getString(key + ".scope", "");
        if (previous <= 0 || total < 0 || checked != total || scope.isEmpty()
                || !scope.equals(values.getString(key + ".successScope", scope))) return null;
        return new Coverage(previous, values.getString(key + ".term", ""), checked, total, scope);
    }

    String openLabel(Provider provider) {
        if (state(provider).equals(State.LOGIN.name())) return "重新登录";
        return hasSession(provider) ? "打开" : "连接";
    }

    static Provider selectedImportProvider(Intake.Rule rule) {
        return rule.courseHomework() && rule.courseProviders().size() == 1
                ? rule.courseProviders().stream().filter(Provider::active).findFirst().orElse(null) : null;
    }

    FirstImport firstImport(Intake.Rule rule) {
        var provider = selectedImportProvider(rule);
        if (provider == null) return null;
        String key = provider.name();
        String state = state(provider);
        String scope = CourseProgress.hash(CourseReview.scope(rule, provider, Set.of()));
        if (state.equals(State.LOGIN.name())) return new FirstImport(provider, "登录" + provider.label, "");
        if (!scope.equals(values.getString(key + ".scope", ""))) return continueImport(provider);

        if (state.equals(State.UNAVAILABLE.name())) {
            return new FirstImport(provider, "重试" + provider.label, "课程页暂不可用");
        }
        if (state.equals(State.PARTIAL.name())) {
            return new FirstImport(provider, "重新检查" + provider.label, incompleteImport(
                    values.getInt(key + ".attemptChecked", -1), values.getInt(key + ".attemptTotal", -1)));
        }
        if (!state.equals(State.READY.name()) || values.getLong(key + ".success", 0) <= 0
                || !scope.equals(values.getString(key + ".successScope", scope))) return continueImport(provider);
        int checked = values.getInt(key + ".checked", -1);
        int total = values.getInt(key + ".total", -1);
        String detail = checked != total || total < 0 ? incompleteImport(checked, total)
                : total > 0 ? "上次检查了 " + checked + " 门课，当前没有待处理作业" : "当前学期没有读到课程";
        return new FirstImport(provider, "重新检查" + provider.label, detail);
    }

    private static FirstImport continueImport(Provider provider) {
        return new FirstImport(provider, "继续连接" + provider.label, "");
    }

    private static String incompleteImport(int checked, int total) {
        return checked >= 0 && total >= checked && total > 0
                ? "已检查 " + checked + " / " + total + " 门课，仍有课程待核对" : "还有课程待核对";
    }

    CourseChecks.Detail checkDetail(InboxStore.Entry item, Intake.Rule rule, Provider checking, long now) {
        if (item == null || item.demo() || item.kind() != Intake.Kind.HOMEWORK) return null;
        boolean pendingLink = CourseLinks.assignmentKey(item.link()) == null;
        if (pendingLink) return noticeDetail(item, rule, checking, now);
        var provider = provider(item.link());
        if (provider == null) return null;
        var zone = ZoneId.systemDefault();
        String state = state(provider);
        CourseChecks.Condition condition;
        if (!rule.courseHomework(provider)
                && CourseReview.target(provider, item.link(), item.updated(), item.due(), CourseReview.cutoff(now, zone)) == null) {
            condition = CourseChecks.Condition.OUTSIDE;
        } else if (checking == provider || CourseSyncJob.checking(provider)) condition = CourseChecks.Condition.CHECKING;
        else if (state.equals(State.LOGIN.name())) condition = CourseChecks.Condition.LOGIN;
        else if (state.equals(State.UNAVAILABLE.name()) || state.equals(State.PARTIAL.name())) condition = CourseChecks.Condition.UNAVAILABLE;
        else if (!hasSession(provider)) condition = CourseChecks.Condition.CONNECT;
        else condition = CourseChecks.Condition.WAITING;
        return CourseChecks.detail(context.getFilesDir().toPath(), provider, item.link(), now, zone, condition);
    }

    private CourseChecks.Detail noticeDetail(InboxStore.Entry item, Intake.Rule rule, Provider checking, long now) {
        var review = noticeReview(item, rule, now);
        if (review == null) return null;
        var provider = review.target().provider();
        var outcome = noticeChecks().get(review.keys().get(item.id()), now);
        CourseChecks.Condition condition;
        if (checking == provider || CourseSyncJob.checking(review.target())) condition = CourseChecks.Condition.CHECKING;
        else if (state(provider).equals(State.LOGIN.name())) condition = CourseChecks.Condition.LOGIN;
        else if (!hasSession(provider)) condition = CourseChecks.Condition.CONNECT;
        else condition = CourseChecks.Condition.WAITING;
        return new CourseChecks.Detail(provider, null, condition, true, outcome);
    }

    NoticeReview noticeReview(InboxStore.Entry item, Intake.Rule rule, long now) {
        if (item == null || item.demo() || item.kind() != Intake.Kind.HOMEWORK || CourseLinks.assignmentKey(item.link()) != null
                || item.updated() < CourseReview.cutoff(now, ZoneId.systemDefault())) return null;
        var checkedGroups = CourseChatGroups.verifiedTargets(context, rule, CourseChatGroups.roster(context));
        try (var inbox = new InboxStore(context)) {
            var target = inbox.courseBackfillTarget(item.id(), checkedGroups, now);
            if (target == null || !CourseReview.exactClass(target.course())) return null;
            var reviewed = reviewCourses(rule, target.provider());
            if (!noticeAllowed(rule, target, reviewed)) return null;
            String scope = CourseReview.scope(rule, target.provider(), reviewed);
            var keys = inbox.courseNoticeKeys(checkedGroups, scope, now).get(target);
            return keys == null || !keys.containsKey(item.id()) ? null : new NoticeReview(target, scope, Map.copyOf(keys));
        }
    }

    List<NoticeReview> noticeReviews(Intake.Rule rule, Provider provider, Set<String> reviewed, long now) {
        String scope = CourseReview.scope(rule, provider, reviewed);
        var groups = CourseChatGroups.verifiedTargets(context, rule, CourseChatGroups.roster(context));
        try (var inbox = new InboxStore(context)) {
            var plans = new ArrayList<NoticeReview>();
            inbox.courseNoticeKeys(groups, scope, now).forEach((target, keys) -> {
                if (target.provider() == provider && noticeAllowed(rule, target, reviewed)) {
                    plans.add(new NoticeReview(target, scope, Map.copyOf(keys)));
                }
            });
            return plans;
        }
    }

    static boolean noticeAllowed(Intake.Rule rule, CourseBackfill.Target target, Set<String> reviewed) {
        return rule.courseHomework(target.provider()) || CourseReview.includes(reviewed, target.course());
    }

    CourseNoticeChecks noticeChecks() { return new CourseNoticeChecks(context.getFilesDir().toPath(), ZoneId.systemDefault()); }

    long noticeDue(NoticeReview review, CourseNoticeChecks checks, long now) {
        long earliest = Long.MAX_VALUE;
        for (String key : review.keys().values()) {
            var last = checks.get(key, now);
            if (last == null) return now;
            if (last.result() == CourseNoticeChecks.Result.INCOMPLETE) earliest = Math.min(earliest, last.at() + RETRY);
        }
        return earliest;
    }

    void noticeSession(NoticeReview review, State state) {
        String key = review.target().provider().name();
        if (state == State.LOGIN) {
            loginRequired(review.target().provider());
        } else if (state == State.READY) {
            var edit = values.edit().putLong(key + ".catalog", System.currentTimeMillis());
            if (this.state(review.target().provider()).equals(State.LOGIN.name())) edit.remove(key + ".state");
            if (!values.contains(key + ".scope")) edit.putString(key + ".scope", CourseProgress.hash(review.scope()))
                    .putLong(key + ".next", System.currentTimeMillis() + INTERVAL);
            edit.apply();
        }
    }

    void loginRequired(Provider provider) {
        String key = provider.name();
        var edit = values.edit().putString(key + ".state", State.LOGIN.name());
        if (!values.contains(key + ".completeAt")) {
            var previous = lastComplete(key, state(provider));
            if (previous != null) saveComplete(edit, key, previous);
        }
        edit.apply();
    }

    String summary(Provider provider, Intake.Rule rule, boolean checking) {
        String key = provider.name();
        var reviewed = reviewCourses(rule, provider);
        String scope = CourseReview.scope(rule, provider, reviewed);
        String scopeHash = CourseProgress.hash(scope);
        long success = values.getLong(key + ".success", 0);
        String state = state(provider);
        String lastScope = values.getString(key + ".scope", "");
        String successScope = values.getString(key + ".successScope", state.equals(State.READY.name()) ? lastScope : "");
        String details = success == 0 ? "" : " · 上次检查 " + Reminders.date(success)
                + " · " + values.getInt(key + ".checked", 0) + "/" + values.getInt(key + ".total", 0) + " 门"
                + (scopeHash.equals(successScope) ? "" : "（先前的检查）");
        String term = values.getString(key + ".term", "");
        if (!term.isEmpty()) details = " · " + term + details;
        if (!needed(rule, provider, reviewed)) return "课程作业未纳入当前汇入规则" + details;
        if (checking) return "正在检查课程" + details;
        boolean awaitingScope = !lastScope.isEmpty() && !scopeHash.equals(lastScope);
        String activity = switch (state) {
            case "READY" -> (awaitingScope ? "汇入范围已更新 · 等待核对"
                    : !reviewed.isEmpty() ? "自动核对提交" : rosterOnly(rule, provider) ? "课程目录已核对" : "自动同步") + details;
            case "PARTIAL" -> (awaitingScope ? "汇入范围已更新 · 等待核对"
                    : rosterOnly(rule, provider) && reviewed.isEmpty() ? "学期目录待核对" : "部分课程待核对") + details;
            case "LOGIN" -> "需要在应用内登录" + details;
            case "UNAVAILABLE" -> "课程页暂不可用" + details;
            default -> hasSession(provider) ? "已连接 · 等待首次课程核对" : "等待连接";
        };
        long now = System.currentTimeMillis();
        long planned = nextCheck(provider, now, scope);
        if (planned >= 0) {
            activity += planned > now ? "\n最早 " + Reminders.date(planned) + " · 由 Android 安排检查"
                    : "\n等待 Android 安排检查";
        }
        return activity;
    }

    void record(Provider provider, Report report, String scope) {
        long now = System.currentTimeMillis();
        String key = provider.name();
        String hash = CourseProgress.hash(scope);
        var edit = values.edit().putString(key + ".state", report.state().name())
                .putString(key + ".scope", hash)
                .putLong(key + ".attemptAt", now).putString(key + ".attemptTerm", report.term())
                .putInt(key + ".attemptChecked", report.checked()).putInt(key + ".attemptTotal", report.total())
                .putLong(key + ".next", now + (report.state() == State.READY ? INTERVAL : RETRY));
        if (report.state() == State.READY && report.checked() == report.total() && report.total() >= 0) {
            saveComplete(edit, key, new Coverage(now, report.term(), report.checked(), report.total(), hash));
        } else if (!values.contains(key + ".completeAt")) {
            var previous = lastComplete(key, state(provider));
            if (previous != null) saveComplete(edit, key, previous);
        }
        if (report.verified()) edit.putLong(key + ".success", now).putString(key + ".term", report.term()).putString(key + ".successScope", hash)
                .putInt(key + ".checked", report.checked()).putInt(key + ".total", report.total());
        else if (!values.contains(key + ".successScope") && state(provider).equals(State.READY.name())) {
            edit.putString(key + ".successScope", values.getString(key + ".scope", ""));
        }
        edit.apply();
        CourseSyncJob.schedule(context);
    }

    private static void saveComplete(SharedPreferences.Editor editor, String key, Coverage report) {
        editor.putLong(key + ".completeAt", report.at()).putString(key + ".completeTerm", report.term())
                .putInt(key + ".completeTotal", report.total()).putString(key + ".completeScope", report.scope());
    }

    Set<String> reviewCourses(Intake.Rule rule, Provider provider) {
        if (rule.courseHomework(provider)) return Set.of();
        long now = System.currentTimeMillis();
        try (var inbox = new InboxStore(context)) {
            var courses = new java.util.HashSet<>(inbox.reviewCourses(provider, now));
            if (provider == Provider.UCAS && rule.courseCatalogOnly(provider)) {
                CourseReview.addCurrentTargets(courses,
                        inbox.reviewChatCourseNotices(CourseChatGroups.verifiedTargets(context, rule, CourseChatGroups.roster(context)), rule, now));
            }
            return Set.copyOf(courses);
        }
    }

    Set<String> trackedCourses(Provider provider) {
        try (var inbox = new InboxStore(context)) {
            return inbox.reviewCourses(provider, System.currentTimeMillis());
        }
    }

    void readDeadlinePreviewCourses(Provider provider, Consumer<List<String>> done) {
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            List<String> priority;
            try (var inbox = new InboxStore(context)) {
                priority = inbox.deadlinePreviewCourses(provider, System.currentTimeMillis(), previewAttempts);
            } catch (RuntimeException unavailable) { priority = List.of(); }
            var result = priority;
            main.post(() -> done.accept(result));
        });
    }

    List<CoursePreviews.Request> selectPreviews(List<CoursePreviews.Request> offered, int remaining) {
        return previewAttempts.select(offered, remaining, System.currentTimeMillis());
    }

    void previewsDispatched(List<CoursePreviews.Request> requests) {
        var references = requests.stream().map(request -> request.candidate().reference()).collect(java.util.stream.Collectors.toList());
        WRITER.execute(() -> previewAttempts.dispatched(references, System.currentTimeMillis()));
    }

    boolean tracksAssignments(Intake.Rule rule, Provider provider) {
        return provider.active() && (rule.courseHomework(provider) || !reviewCourses(rule, provider).isEmpty());
    }

    static boolean needed(Intake.Rule rule, Provider provider, Set<String> reviewed) {
        return provider.active() && (!reviewed.isEmpty() || needed(rule, provider));
    }

    static boolean needed(Intake.Rule rule, Provider provider) {
        return provider.active() && (rule.courseHomework(provider) || rosterOnly(rule, provider));
    }

    static boolean rosterOnly(Intake.Rule rule, Provider provider) {
        return rule.courseCatalogOnly(provider);
    }

    static Provider provider(String address) {
        for (Provider provider : Provider.values()) if (provider.accepts(address)) return provider;
        return null;
    }

    static void resolveTarget(Context context, String address, Consumer<CourseTargetStore.Target> done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            Provider provider = provider(address);
            CourseTargetStore.Target resolved = null;
            if (provider != null) {
                try { resolved = CourseTargetStore.resolve(application, provider, address, System.currentTimeMillis()); }
                catch (RuntimeException unavailable) { }
            }
            var target = resolved == null ? new CourseTargetStore.Target(address, null) : resolved;
            main.post(() -> done.accept(target));
        });
    }

    static String asset(Context context, String name) throws IOException {
        try (var source = context.getAssets().open(name); var buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            for (int count; (count = source.read(chunk)) >= 0; ) buffer.write(chunk, 0, count);
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean recognizable(JSONObject page) {
        return page != null && page.optJSONArray("rows") != null
                && (page.optInt("inspected") > 0 || page.optBoolean("empty"));
    }

    record Imported(int added, boolean partial, boolean unresolved, Set<String> completed, Set<String> explicit,
                    Set<String> pending, Set<String> reopened,
                    List<CoursePreviews.Request> previews, Map<Long, String> verified, List<CourseBackfill.Work> backfill, List<AgendaSelection.Ref> refs) {}

    static void readAssignments(Context context, Provider provider, JSONObject page, String courseName,
                                boolean includeOpen, boolean respectRule, boolean reconcile, Consumer<Imported> done) {
        readAssignments(context, provider, page, courseName, includeOpen, respectRule, reconcile, null, done);
    }

    static void readAssignments(Context context, Provider provider, JSONObject page, String courseName,
                                boolean includeOpen, boolean respectRule, boolean reconcile, String scope, Consumer<Imported> done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            Imported imported;
            try { imported = importAssignments(application, provider, page, courseName, includeOpen, respectRule, reconcile, scope); }
            catch (RuntimeException unavailable) { imported = null; }
            Imported result = imported;
            main.post(() -> done.accept(result));
        });
    }

    static void saveAssignmentCheck(Context context, Provider provider, String key, CourseChecks.Receipt receipt,
                                    long unconfirmedAt, Consumer<Boolean> done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            boolean saved;
            try (var inbox = new InboxStore(application)) {
                saved = receipt != null ? inbox.saveAssignmentReceipt(provider, key, receipt)
                        : inbox.saveUnconfirmedAssignment(provider, key, unconfirmedAt);
            } catch (IOException | RuntimeException unavailable) { saved = false; }
            boolean result = saved;
            main.post(() -> done.accept(result));
        });
    }

    static void saveReturnedSubmission(Context context, CourseReturnReviews.Work work, CourseChecks.Receipt receipt, Consumer<Boolean> done) {
        var app = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            boolean saved = CourseReturnReviews.saveSubmissionReceipt(app, work, receipt);
            main.post(() -> done.accept(saved));
        });
    }

    static void reconcile(Context context, CourseSubmission completed, Set<String> reportedCompleted, Provider provider,
                          String scope, Set<String> reviewed, boolean reviewOnly, List<CourseBackfill.Work> rows, Consumer<Boolean> done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            boolean saved;
            try (var inbox = new InboxStore(application)) {
                var preferences = new Preferences(application);
                java.util.function.Supplier<Boolean> write = () -> {
                    try {
                        long now = System.currentTimeMillis();
                        inbox.reconcileCourse(completed, reportedCompleted, provider, reviewed, rows, now);
                        inbox.recordCourseChecks(provider, rows, now);
                        return true;
                    } catch (IOException unavailable) { return false; }
                };
                saved = scope == null ? write.get() : reviewOnly ? preferences.withCurrentCourseReview(provider, scope, reviewed, write, false)
                        : preferences.withCurrentCourseScope(provider, scope, write, false);
            }
            catch (RuntimeException unavailable) { saved = false; }
            boolean result = saved;
            main.post(() -> done.accept(result));
        });
    }

    static void reconcileHomework(Context context, Provider provider, Report report, String scope, Map<Long, String> verified) {
        if (report.state() != State.READY || report.total() == 0 || report.checked() != report.total() || verified.isEmpty()) return;
        var application = context.getApplicationContext();
        WRITER.execute(() -> {
            try (var inbox = new InboxStore(application)) {
                inbox.reconcileHomework(provider, scope, verified, System.currentTimeMillis());
            } catch (RuntimeException unavailable) {
                System.err.println("Course merge unavailable: " + unavailable.getClass().getSimpleName());
            }
        });
    }

    static void bindCourseBackfill(Context context, Provider provider, String scope, Set<String> reviewed, List<CourseBackfill.Work> rows,
                                   CourseRoster roster, boolean completeRun, Set<CourseBackfill.Work> exactClassRows,
                                   Consumer<List<AgendaSelection.Ref>> done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            List<AgendaSelection.Ref> saved = null;
            try (var inbox = new InboxStore(application)) {
                var preferences = new Preferences(application);
                java.util.function.Supplier<List<AgendaSelection.Ref>> bind = () -> {
                    var refs = inbox.bindCourseBackfillRefs(rows, provider == Provider.UCAS
                            ? CourseChatGroups.verifiedTargets(application, preferences.rule(), roster) : Map.of(), completeRun, exactClassRows);
                    if (!refs.isEmpty()) {
                        try { inbox.recordCourseChecks(provider, rows, System.currentTimeMillis()); }
                        catch (IOException unavailable) { return null; }
                    }
                    return refs;
                };
                saved = reviewed.isEmpty() ? preferences.withCurrentCourseScope(provider, scope, bind, null)
                        : preferences.withCurrentCourseReview(provider, scope, reviewed, bind, null);
            } catch (RuntimeException unavailable) {
                System.err.println("Course assignment binding unavailable: " + unavailable.getClass().getSimpleName());
            }
            var result = saved;
            main.post(() -> done.accept(result));
        });
    }

    static void saveNoticeAssessments(Context context, List<NoticeReview> plans, CourseBackfill.Coverage coverage,
                                      boolean focused, Consumer<List<AgendaSelection.Ref>> done) {
        if (plans.isEmpty()) { done.accept(List.of()); return; }
        var app = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            var refs = new ArrayList<AgendaSelection.Ref>();
            var sync = new CourseSync(app);
            var preferences = new Preferences(app);
            long now = System.currentTimeMillis();
            try (var inbox = new InboxStore(app)) {
                for (var plan : plans) {
                    var target = plan.target();
                    boolean complete = coverage.complete(target);
                    if (!focused && !complete) continue;
                    var rule = preferences.rule();
                    var reviewed = sync.reviewCourses(rule, target.provider());
                    if (!noticeAllowed(rule, target, reviewed)) continue;
                    java.util.function.Supplier<List<AgendaSelection.Ref>> save = () ->
                            sync.saveNoticeAssessment(inbox, plan, preferences.rule(), coverage, complete, now);
                    var saved = reviewed.isEmpty()
                            ? preferences.withCurrentCourseScope(target.provider(), plan.scope(), save, List.of())
                            : preferences.withCurrentCourseReview(target.provider(), plan.scope(), reviewed, save, List.of());
                    refs.addAll(saved);
                }
            } catch (RuntimeException unavailable) {
                System.err.println("Class assignment check unavailable: " + unavailable.getClass().getSimpleName());
            }
            main.post(() -> { InboxStore.changed(); done.accept(List.copyOf(refs)); });
        });
    }

    private List<AgendaSelection.Ref> saveNoticeAssessment(InboxStore inbox, NoticeReview plan, Intake.Rule rule,
                                                           CourseBackfill.Coverage coverage, boolean complete, long now) {
        var target = plan.target();
        var groups = CourseChatGroups.verifiedTargets(context, rule, CourseChatGroups.roster(context));
        var current = inbox.courseNoticeKeys(groups, plan.scope(), now).get(target);
        if (current == null) return List.of();
        current.entrySet().removeIf(entry -> !entry.getValue().equals(plan.keys().get(entry.getKey())));
        if (current.isEmpty()) return List.of();
        try {
            var checks = noticeChecks();
            if (!complete) {
                checks.record(current.values(), CourseNoticeChecks.Result.INCOMPLETE, now);
                return List.of();
            }
            var rows = coverage.rows(target);
            var result = inbox.reviewCourseNotices(rows, groups, current.keySet());
            if (!result.refs().isEmpty()) {
                inbox.recordCourseChecks(target.provider(), rows, now);
                var waiting = inbox.courseNoticeKeys(groups, plan.scope(), now).getOrDefault(target, Map.of());
                current.keySet().retainAll(waiting.keySet());
            }
            var outcomes = new LinkedHashMap<String, CourseNoticeChecks.Result>();
            current.forEach((id, key) -> outcomes.put(key, result.unconfirmed().contains(id)
                    ? CourseNoticeChecks.Result.STATUS_UNCONFIRMED : CourseNoticeChecks.Result.NO_UNIQUE_MATCH));
            checks.record(outcomes, now);
            return result.refs();
        } catch (IOException unavailable) {
            return List.of();
        }
    }
    static void saveAssignmentContent(Context context, long id, String reference, CoursePreviews.Detail detail, Runnable done) {
        var application = context.getApplicationContext();
        var main = new Handler(Looper.getMainLooper());
        WRITER.execute(() -> {
            try (var inbox = new InboxStore(application)) {
                inbox.saveAssignmentContent(id, CourseLinks.assignmentKey(reference), detail.work(), detail.deadline());
            } catch (RuntimeException unavailable) {
                System.err.println("Assignment content could not be cached: " + unavailable.getClass().getSimpleName());
            }
            main.post(done);
        });
    }

    static void saveWorkDetail(Context context, Provider provider, String key, String url, String raw) {
        int activePage = provider.accepts(url) ? CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(url)) : 0;
        if (activePage == 0) return;
        var detail = CourseDiscovery.object(raw);
        if (detail == null) return;
        var parsed = CoursePreviews.readDetail(detail, key, ZoneId.systemDefault());
        var receipt = CourseChecks.detailReceipt(provider, key, detail, System.currentTimeMillis());
        var application = context.getApplicationContext();
        WRITER.execute(() -> {
            try (var inbox = new InboxStore(application)) {
                inbox.saveWorkDetail(key, parsed.work(), activePage == 2 ? parsed.deadline() : null);
                if (receipt != null) inbox.saveAssignmentReceipt(provider, key, receipt);
            } catch (IOException | RuntimeException unavailable) {
                System.err.println("Course detail unavailable: " + unavailable.getClass().getSimpleName());
            }
        });
    }

    static void savePreviews(Context context, Provider provider, String scope, List<CoursePreviews.Request> approved, JSONObject result) {
        var responses = result.optJSONArray("results");
        if (scope == null || responses == null || responses.length() > CoursePreviews.LIMIT) return;
        var application = context.getApplicationContext();
        WRITER.execute(() -> new Preferences(application).withCurrentCourseScope(provider, scope, () -> {
            try (var inbox = new InboxStore(application)) {
                for (int i = 0; i < responses.length(); i++) {
                    var row = responses.optJSONObject(i);
                    if (row == null) continue;
                    String reference = row.optString("reference", "");
                    String key = provider.accepts(reference) ? CourseLinks.assignmentKey(reference) : null;
                    if (key == null) continue;
                    for (var preview : approved) if (reference.equals(preview.candidate().reference())) {
                        var detail = CoursePreviews.read(row, key, ZoneId.systemDefault());
                        if (detail != null) {
                            inbox.saveWorkPreview(preview.id(), key, detail.work(), detail.deadline());
                        }
                        break;
                    }
                }
            } catch (RuntimeException unavailable) {
                System.err.println("Course preview unavailable: " + unavailable.getClass().getSimpleName());
            }
            return null;
        }, null));
    }

    static Imported importAssignments(Context context, Provider provider, JSONObject page, String courseName,
                                      boolean includeOpen, boolean respectRule, boolean reconcile) {
        return importAssignments(context, provider, page, courseName, includeOpen, respectRule, reconcile, null);
    }

    private static Imported importAssignments(Context context, Provider provider, JSONObject page, String courseName,
                                              boolean includeOpen, boolean respectRule, boolean reconcile, String scope) {
        if (includeOpen && respectRule) {
            return new Preferences(context).withCurrentCourseScope(provider, scope,
                    () -> importAllowedAssignments(context, provider, page, courseName, true, true, reconcile, true), emptyImport());
        }
        return importAllowedAssignments(context, provider, page, courseName, includeOpen, respectRule, reconcile,
                includeOpen || scope == null);
    }

    private static Imported emptyImport() {
        return new Imported(0, true, true, Set.of(), Set.of(), Set.of(), Set.of(), List.of(), Map.of(), null, List.of());
    }

    private static Imported importAllowedAssignments(Context context, Provider provider, JSONObject page, String courseName,
                                                     boolean includeOpen, boolean respectRule, boolean reconcile, boolean cacheTargets) {
        if (!recognizable(page) || !provider.accepts(page.optString("page")) || !CourseLinks.studyPage(page.optString("page"))) {
            return emptyImport();
        }
        String course = page.optString("course").trim();
        if (course.isEmpty()) course = courseName;
        final var completed = new HashSet<String>();
        final var explicit = new HashSet<String>();
        final var pending = new HashSet<String>();
        final var reopened = new HashSet<String>();
        final var previews = new ArrayList<CoursePreviews.Request>();
        final var verified = new LinkedHashMap<Long, String>();
        boolean intact = readAssignmentKeys(page, provider, "completed", completed);
        intact &= readAssignmentKeys(page, provider, "explicitCompleted", explicit);
        intact &= readAssignmentKeys(page, provider, "pendingConflicts", pending);
        var rows = page.optJSONArray("rows");
        String list = page.optString("listUrl");
        if (!CourseLinks.sameAssignmentList(page.optString("page"), list)) list = null;
        long now = System.currentTimeMillis();
        long observed = HomeworkDates.observedAt(page.optLong("capturedAt"), now);
        var backfill = CourseBackfill.page(provider, page, course, observed);
        int added = 0;
        var refs = new ArrayList<AgendaSelection.Ref>();
        boolean unresolved = !intact || rows.length() > 300 || page.optBoolean("unresolvedPending")
                || page.optBoolean("more") && page.optString("next").isEmpty();
        boolean partial = page.optInt("skipped") > 0;
        var targets = new LinkedHashMap<String, CourseTargetStore.Target>();
        var closedRows = page.optJSONArray("closedRows");
        if (closedRows != null && closedRows.length() <= 300) {
            for (int i = 0; i < closedRows.length(); i++) {
                var row = closedRows.optJSONObject(i);
                var work = CourseBackfill.read(provider, row, course, observed);
                if (work == null || !(CourseBackfill.closedStatus(work.status())
                        || work.identityOnly() && CourseLinks.assignmentListFor(work.key(), list))) continue;
                targets.put(work.key(), new CourseTargetStore.Target(row.optString("launchUrl"), list));
            }
        }
        try (var inbox = new InboxStore(context)) {
            var preferences = new Preferences(context);
            var rule = preferences.rule();
            var itemRules = preferences.itemRules();
            var roster = !includeOpen || itemRules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
            for (int i = 0; i < Math.min(300, rows.length()); i++) {
                var row = rows.optJSONObject(i);
                if (row == null) { unresolved = true; continue; }
                String title = row.optString("title").trim();
                String status = row.optString("status").trim();
                String address = row.optString("url");
                String key = provider.accepts(address) ? CourseLinks.assignmentKey(address) : null;
                if (!CourseBackfill.openStatus(status)) { unresolved = true; continue; }
                if (key != null) pending.add(key);
                else unresolved = true;
                if (title.isEmpty()) { partial = true; continue; }
                if (key != null) {
                    if (status.equals("可补交") || status.equals("补交") || status.equals("待重做")) reopened.add(key);
                    String launch = row.optString("launchUrl");
                    if (!provider.accepts(launch) || !key.equals(CourseLinks.assignmentKey(launch))) launch = null;
                    if (cacheTargets || backfill != null) targets.put(key, new CourseTargetStore.Target(launch, list));
                } else if (course.isEmpty()) continue;
                if (!includeOpen) continue;
                String deadline = row.optString("deadline").trim().replace('T', ' ').replace('：', ':');
                String body = (course.isEmpty() ? "" : "【" + course + "】") + title + '\n' + status
                        + (deadline.isEmpty() ? "" : "\n截止时间 " + deadline) + (key == null ? "" : "\n" + address);
                if (respectRule && !rule.accepts(Intake.Source.CHAOXING, Intake.Kind.HOMEWORK, course, body)) continue;
                Long due = HomeworkDates.listTime(body, observed, ZoneId.systemDefault());
                if (due != null && due <= now
                        && !status.equals("可补交") && !status.equals("待重做")) continue;
                String clock = row.optString("timeText").trim();
                String evidence = HomeworkDates.hasCountdown(clock) ? body + "\n" + clock + "（抓取时）" : body;
                var captured = inbox.captureCourse(course, evidence, observed);
                if (captured.added()) added++;
                refs.addAll(captured.refs());
                if (key != null && captured.id() > 0) verified.put(captured.id(), key);
                var preview = CoursePreviews.candidate(address, row.optString("previewUrl"));
                if (preview != null && captured.id() > 0) {
                    var priority = inbox.workPreviewPriority(captured.id(), key, itemRules, roster);
                    if (priority != null) previews.add(new CoursePreviews.Request(captured.id(), preview, priority));
                }
            }
            partial |= unresolved;
            if (reconcile) {
                boolean completePage = !partial && !page.optBoolean("more") && !page.optBoolean("earlier")
                        && page.optString("next").isEmpty();
                var proof = CourseSubmission.from(completed, explicit, pending, !partial, !unresolved && !page.optBoolean("more"),
                        backfill == null ? List.of() : backfill);
                var verifiedRows = completePage && backfill != null
                        && backfill.stream().allMatch(work -> CourseLinks.assignmentListFor(work.key(), page.optString("page")))
                        ? CourseBackfill.confirmed(backfill, proof, pending) : List.<CourseBackfill.Work>of();
                inbox.reconcileCourse(proof, completed, provider, Set.of(), verifiedRows, now);
                inbox.recordCourseChecks(provider, verifiedRows, now);
            }
        } catch (IOException unavailable) {
            return emptyImport();
        }
        CourseTargetStore.remember(context, provider, targets, now);
        return new Imported(added, partial, unresolved, completed, explicit, pending, reopened, List.copyOf(previews), Map.copyOf(verified),
                backfill, List.copyOf(refs));
    }

    private static boolean readAssignmentKeys(JSONObject page, Provider provider, String field, Set<String> target) {
        var rows = page.optJSONArray(field);
        if (rows == null) return !page.has(field);
        boolean intact = rows.length() <= 300;
        for (int i = 0; i < Math.min(300, rows.length()); i++) {
            String address = rows.optString(i);
            String key = CourseLinks.assignmentKey(address);
            if (key != null && provider.accepts(address)) target.add(key);
            else intact = false;
        }
        return intact;
    }
}
