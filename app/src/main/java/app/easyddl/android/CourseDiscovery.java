package app.easyddl.android;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.Intake;
import app.easyddl.android.CourseSync.Report;
import app.easyddl.android.CourseSync.State;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.function.Consumer;

final class CourseDiscovery {
    private static final int SUBMISSION_PAGE_LIMIT = 10;
    private enum Step { CATALOG, COURSE, ASSIGNMENTS }
    private record Course(String url, String title, String key, String target) {}
    private record SubmittedList(CourseChecks.Receipt prior, CourseChecks.SubmissionStart started) {}

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Provider provider;
    private final Consumer<Report> result;
    private final FrameLayout parent;
    private final WebView view;
    private final String catalogScript;
    private final String allTermsScript;
    private final String workTabScript;
    private final String assignmentsScript;
    private final String previewScript;
    private final CourseProgress journal;
    private final CourseSync sync;
    private final String scope;
    private final String retryScope;
    private final boolean resume;
    private final boolean rosterOnly;
    private final Set<String> reviewedCourses;
    private final Set<String> trackedCourses;
    private final CourseSync.NoticeReview focusedNotice;
    private final List<CourseSync.NoticeReview> noticePlans;
    private boolean orderingCourses;
    private final LinkedHashMap<String, Course> found = new LinkedHashMap<>();
    private final Set<String> missingCourses = new HashSet<>();
    private final Set<String> supplementalCourses = new HashSet<>();
    private final HashSet<String> catalogPages = new HashSet<>();
    private final HashSet<String> assignmentPages = new HashSet<>();
    private final List<JSONObject> receiptPages = new ArrayList<>();
    private final ArrayDeque<String> pendingSubmissionPages = new ArrayDeque<>();
    private final Set<String> inspectedSubmissionPages = new HashSet<>();
    private final HashSet<String> alreadyChecked = new HashSet<>();
    private final HashSet<String> submitted = new HashSet<>();
    private final HashSet<String> explicitSubmitted = new HashSet<>();
    private final HashSet<String> pending = new HashSet<>();
    private final HashSet<String> reopened = new HashSet<>();
    private final List<CourseBackfill.Work> courseRows = new ArrayList<>();
    private final List<CourseBackfill.Work> backfill = new ArrayList<>();
    private final List<String> courseLists = new ArrayList<>();
    private final CourseBackfill.Coverage classCoverage = new CourseBackfill.Coverage();
    private final Map<String, CourseBackfill.Target> finishedClasses = new LinkedHashMap<>();
    private final Map<Long, String> verifiedAssignments = new LinkedHashMap<>();
    private final Map<Long, AgendaSelection.Ref> recovered = new LinkedHashMap<>();
    private final Runnable check = this::check;
    private final long started = SystemClock.elapsedRealtime();
    private List<Course> courses = new ArrayList<>();
    private Step step;
    private String term = "";
    private String catalogHash;
    private String assignmentKey;
    private String entryCourse;
    private SubmittedList submittedList;
    private CourseReturnReviews.Work resumedSubmission;
    private String submissionListOrigin;
    private CourseChecks.Receipt submittedListReceipt;
    private boolean refreshingEntry;
    private final Set<String> entryMatches = new HashSet<>();
    private long since;
    private int courseIndex = -1;
    private int checked;
    private int added;
    private int navigation;
    private int remainingSubmissionRequests = SUBMISSION_PAGE_LIMIT - 1;
    private int remainingPreviews = CoursePreviews.LIMIT;
    private boolean loading;
    private boolean pageFailed;
    private boolean partial;
    private boolean currentTerm = true;
    private boolean verifiedPrimary;
    private boolean seekingTrackedCourses;
    private boolean closed;
    private boolean coursePartial;
    private boolean courseUnresolved;
    private boolean courseRead;
    private boolean receiptFromFirstPage;
    private boolean backfillIncomplete;
    private boolean courseBackfillIncomplete;
    private CourseRoster roster;

    CourseDiscovery(Activity owner, Provider provider, Consumer<Report> result) throws IOException {
        this(owner, provider, null, result);
    }

    CourseDiscovery(Activity owner, Provider provider, CourseSync.NoticeReview notice, Consumer<Report> result) throws IOException {
        this(owner, owner.findViewById(android.R.id.content), provider, false, notice, result);
    }

    CourseDiscovery(Context service, Provider provider, Consumer<Report> result) throws IOException {
        this(service, provider, null, result);
    }

    CourseDiscovery(Context service, Provider provider, CourseSync.NoticeReview notice, Consumer<Report> result) throws IOException {
        this(service.getApplicationContext(), null, provider, true, notice, result);
    }

    private CourseDiscovery(Context owner, FrameLayout parent, Provider provider, boolean resume,
                            CourseSync.NoticeReview notice, Consumer<Report> result) throws IOException {
        this.context = owner.getApplicationContext();
        this.parent = parent;
        this.provider = provider;
        this.result = result;
        this.resume = resume;
        focusedNotice = notice;
        sync = new CourseSync(owner);
        journal = sync.progress(provider);
        var rule = new Preferences(owner).rule();
        reviewedCourses = sync.reviewCourses(rule, provider);
        trackedCourses = provider == Provider.UCAS && rule.courseHomework(provider) ? sync.trackedCourses(provider) : reviewedCourses;
        scope = notice == null ? CourseReview.scope(rule, provider, reviewedCourses) : notice.scope();
        retryScope = CourseReview.retryScope(rule, provider, reviewedCourses);
        rosterOnly = notice == null && reviewedCourses.isEmpty() && CourseSync.rosterOnly(rule, provider);
        noticePlans = notice == null && !rosterOnly
                ? sync.noticeReviews(rule, provider, reviewedCourses, System.currentTimeMillis()) : List.of();
        String raw = CourseSync.asset(owner, "chaoxing-courses.js");
        catalogScript = frames(raw.replace("__EASYDDL_ACTION__", "list"), true);
        allTermsScript = frames(raw.replace("__EASYDDL_ACTION__", "review-all"), true);
        workTabScript = frames(raw.replace("__EASYDDL_ACTION__", "work"), false);
        assignmentsScript = frames(CourseSync.asset(owner, "chaoxing-assignments.js"), true);
        previewScript = CourseSync.asset(owner, "chaoxing-work-previews.js")
                .replace("__EASYDDL_PREVIEW_DETAIL__", CourseSync.asset(owner, "chaoxing-work-detail.js"));
        view = new WebView(owner);
        view.setAlpha(0f);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        view.setFocusable(false);
        configure(view);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String address = request.getUrl().toString();
                String target = CourseLinks.secureCourseTarget(address);
                if (CourseLinks.authenticationPage(target)) { finish(State.LOGIN); return true; }
                if (!provider.accepts(target) || !withinSubmittedList(target)) { failedPage(); return true; }
                if (target.equals(address)) return false;
                main.post(() -> { if (!closed) navigate(target, step); });
                return true;
            }

            @Override public void onPageStarted(WebView web, String url, Bitmap favicon) {
                if (closed) return;
                if (CourseLinks.authenticationPage(url)) { finish(State.LOGIN); return; }
                if (!withinSubmittedList(url)) { failedPage(); return; }
                navigation++;
                loading = true;
            }

            @Override public void onPageFinished(WebView web, String url) {
                if (!closed && !pageFailed && url.equals(view.getUrl())) { loading = false; again(350); }
            }

            @Override public void onReceivedError(WebView web, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) failedPage();
            }

            @Override public void onReceivedHttpError(WebView web, WebResourceRequest request, WebResourceResponse error) {
                if (!request.isForMainFrame()) return;
                if (error.getStatusCode() == 401) finish(State.LOGIN);
                else failedPage();
            }

            @Override public boolean onRenderProcessGone(WebView web, RenderProcessGoneDetail detail) {
                finish(checked > 0 ? State.PARTIAL : State.UNAVAILABLE);
                return true;
            }
        });
        if (parent != null) parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    void start() { navigate(provider.catalog, Step.CATALOG); }

    void startAssignmentList(String address, String key) {
        assignmentKey = key;
        assignmentPages.add(address);
        view.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        navigate(address, Step.ASSIGNMENTS);
    }

    void refreshAssignmentEntry(String reference, String list) {
        refreshingEntry = true;
        startTargetedCourse(reference, list);
    }

    void reviewReturnedAssignment(CourseReturnReviews.Work work, String list) {
        if (work.request().submittedOnly()) resumedSubmission = work;
        startTargetedCourse(work.address(), list);
    }

    boolean continueSubmittedList(String reference, String address, JSONObject visible, CourseChecks.Receipt prior,
                                  CourseChecks.SubmissionStart submission) {
        String key = CourseLinks.assignmentKey(reference);
        String observed = visible.optString("page");
        if (!provider.accepts(address) || !CourseLinks.assignmentListFor(key, address)
                || !CourseLinks.sameAssignmentList(address, observed) || !CourseLinks.assignmentListFor(key, observed)
                || visible.optBoolean("unresolvedPending")
                || !CourseChecks.canReviewReturnedList(provider, key, prior, submission, System.currentTimeMillis())) return false;
        assignmentKey = key;
        submittedList = new SubmittedList(prior, submission);
        submissionListOrigin = address;
        String visibleAddress = submissionPageAddress(address);
        assignmentPages.add(visibleAddress);
        inspectedSubmissionPages.add(visibleAddress);
        receiptPages.add(visible);
        queueSubmissionPages(visible);
        view.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        return nextSubmissionPage();
    }

    CourseChecks.Receipt submittedListReceipt() { return submittedListReceipt; }

    private boolean withinSubmittedList(String address) {
        return submissionListOrigin == null || CourseLinks.sameAssignmentList(submissionListOrigin, address)
                && CourseLinks.assignmentListFor(assignmentKey, address);
    }

    private void startTargetedCourse(String reference, String list) {
        String key = resumedSubmission == null ? CourseLinks.assignmentKey(reference) : resumedSubmission.request().key();
        if (CourseLinks.assignmentListFor(key, list)) {
            if (resumedSubmission != null) submissionListOrigin = list;
            startAssignmentList(list, key);
            return;
        }
        assignmentKey = key;
        entryCourse = CourseLinks.assignmentCourseTarget(reference);
        if (entryCourse == null || !entryCourse.contains("/")) {
            finish(State.UNAVAILABLE);
            return;
        }
        view.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        start();
    }

    static void configure(WebView browser) {
        var settings = browser.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, true);
    }

    private void navigate(String address, Step next) {
        if (closed) return;
        orderingCourses = false;
        step = next;
        pageFailed = false;
        if (!provider.accepts(address) || !CourseLinks.studyPage(address) || !withinSubmittedList(address)) { failedPage(); return; }
        since = SystemClock.elapsedRealtime();
        loading = true;
        navigation++;
        view.loadUrl(address);
        again(800);
    }

    private void again(long delay) {
        main.removeCallbacks(check);
        if (!closed && !pageFailed && !orderingCourses) main.postDelayed(check, delay);
    }

    private void check() {
        if (closed || pageFailed || orderingCourses) return;
        if (assignmentKey == null && !currentScope()) { finish(State.UNAVAILABLE); return; }
        if (submittedList != null && !CourseChecks.canReviewReturnedList(provider, assignmentKey, submittedList.prior(),
                submittedList.started(), System.currentTimeMillis())) { finish(State.UNAVAILABLE); return; }
        long now = SystemClock.elapsedRealtime();
        if (now - started > (assignmentKey == null ? 240_000L : 20_000L)) {
            finish(checked > 0 ? State.PARTIAL : State.UNAVAILABLE);
            return;
        }
        if (now - since > 12_000L) { failedPage(); return; }
        String address = view.getUrl();
        if (loading || !provider.accepts(address)) { again(500); return; }
        int page = navigation;
        Step expected = step;
        String script = switch (step) {
            case CATALOG -> seekingTrackedCourses ? allTermsScript : catalogScript;
            case COURSE -> workTabScript;
            case ASSIGNMENTS -> assignmentsScript;
        };
        view.evaluateJavascript(script, raw -> {
            if (closed || pageFailed || page != navigation || expected != step) return;
            if (assignmentKey == null && !currentScope()) { finish(State.UNAVAILABLE); return; }
            JSONObject data = object(raw);
            if (data == null) { again(550); return; }
            switch (step) {
                case CATALOG -> catalog(data);
                case COURSE -> workTab(data);
                case ASSIGNMENTS -> assignments(data);
            }
        });
        again(1_500);
    }

    private boolean currentScope() {
        var rule = new Preferences(context).rule();
        var currentReview = sync.reviewCourses(rule, provider);
        return CourseSync.needed(rule, provider, currentReview) && scope.equals(CourseReview.scope(rule, provider, currentReview));
    }

    private void catalog(JSONObject data) {
        String state = data.optString("state");
        String frame = data.optString("frame");
        if (provider.accepts(frame) && CourseLinks.catalogPage(frame) && catalogPages.add(frame)) {
            navigate(frame, Step.CATALOG);
            return;
        }
        if (state.equals("portal") && provider == Provider.UCAS && catalogPages.add(provider.catalog)) {
            navigate(provider.catalog, Step.CATALOG);
            return;
        }
        var rows = data.optJSONArray("courses");
        if (!state.equals("list") || rows == null || rows.length() == 0 && !data.optBoolean("empty")) { again(550); return; }
        if (seekingTrackedCourses && !data.optBoolean("allTerms")) { again(550); return; }
        partial |= data.optBoolean("partial");
        if (!seekingTrackedCourses) {
            if (term.isEmpty()) term = data.optString("term");
            currentTerm &= data.optBoolean("currentTerm") && term.equals(data.optString("term"));
        }
        int i = 0;
        for (; i < rows.length() && found.size() < 120; i++) {
            var row = rows.optJSONObject(i);
            if (row == null) { partial = true; continue; }
            String url = row.optString("url");
            String key = row.optString("key");
            if (provider.accepts(url) && CourseLinks.studyPage(url) && !key.isEmpty() && key.length() <= 400) {
                String id = CourseProgress.hash(key);
                String target = row.optString("scope", null);
                if (!seekingTrackedCourses || CourseReview.includes(missingCourses, target)) {
                    found.putIfAbsent(id, new Course(url, row.optString("title"), id, target));
                }
            }
            else partial = true;
        }
        if (i < rows.length()) partial = true;
        String next = data.optString("next");
        if (!next.isEmpty()) {
            if (catalogPages.size() < 10 && found.size() < 120 && provider.accepts(next) && catalogPages.add(next)) {
                navigate(next, Step.CATALOG);
                return;
            }
            partial = true;
        }
        if (entryCourse != null) {
            var matches = found.values().stream().filter(course -> entryCourse.equals(course.target()))
                    .collect(java.util.stream.Collectors.toList());
            if (matches.size() == 1) navigate(matches.get(0).url(), Step.COURSE);
            else finish(State.UNAVAILABLE);
            return;
        }
        if (seekingTrackedCourses) {
            finishCatalog();
            return;
        }
        finishPrimaryCatalog();
    }

    private void finishPrimaryCatalog() {
        courses.addAll(found.values());
        verifiedPrimary = !partial && currentTerm && courses.stream().noneMatch(course -> course.title().isBlank());
        if (focusedNotice != null) {
            sync.noticeSession(focusedNotice, State.READY);
            courses.removeIf(course -> !verifiedPrimary || !focusedNotice.target().course().equals(course.target()));
            if (courses.size() != 1) { finish(State.PARTIAL); return; }
            advance();
            return;
        }
        sync.verifiedCourseSession(provider);
        if (provider == Provider.UCAS && verifiedPrimary) {
            roster = CourseRoster.fromCatalog(term, courses.stream().map(course -> new CourseRoster.Card(course.title(), course.target()))
                    .collect(java.util.stream.Collectors.toList()), System.currentTimeMillis());
        }
        if (rosterOnly) {
            checked = roster != null ? courses.size() : 0;
            finish(roster != null ? State.READY : State.PARTIAL);
            return;
        }
        if (!reviewedCourses.isEmpty()) courses.removeIf(course -> reviewedCourses.stream().noneMatch(target ->
                (!CourseReview.currentOnly(target) || roster != null && roster.targets().containsValue(course.target()))
                        && CourseReview.matches(target, course.target())));
        missingCourses.addAll(trackedCourses);
        for (var course : courses) missingCourses.removeIf(target -> CourseReview.matches(target, course.target()));
        missingCourses.removeIf(CourseReview::currentOnly);
        if (provider == Provider.UCAS && !missingCourses.isEmpty() && courses.size() < 120) {
            seekingTrackedCourses = true;
            found.clear();
            catalogPages.clear();
            catalogPages.add(provider.catalog);
            navigate(provider.catalog, Step.CATALOG);
        } else {
            finishCatalog();
        }
    }

    private void finishCatalog() {
        if (seekingTrackedCourses) {
            for (var course : found.values()) {
                if (courses.size() >= 120) { partial = true; break; }
                courses.add(course);
                supplementalCourses.add(course.key());
                missingCourses.removeIf(target -> CourseReview.matches(target, course.target()));
            }
        }
        partial |= !missingCourses.isEmpty();
        if (!courses.isEmpty()) {
            var keys = courses.stream().map(Course::key).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            Collections.sort(keys);
            if (verifiedPrimary) catalogHash = CourseReview.retryCatalog(provider, term, reviewedCourses);
            if (catalogHash == null && !partial) {
                catalogHash = CourseProgress.hash(provider.name() + '\n' + term + '\n' + String.join("\n", keys));
            }
            if (!resume) clearJournal();
            else if (catalogHash != null) {
                var saved = journal.read(retryScope, System.currentTimeMillis());
                if (saved != null && saved.catalog().equals(catalogHash)) {
                    alreadyChecked.addAll(saved.checked());
                    alreadyChecked.retainAll(keys);
                    checked = alreadyChecked.size();
                }
            }
        }
        if (pageFailed || courses.size() < 2 || !reviewedCourses.isEmpty()) {
            advance();
            return;
        }
        orderingCourses = true;
        main.removeCallbacks(check);
        navigation++;
        sync.readDeadlinePreviewCourses(provider, priority -> {
            if (closed || pageFailed || !orderingCourses) return;
            orderingCourses = false;
            if (!currentScope()) { finish(State.UNAVAILABLE); return; }
            if (!priority.isEmpty()) courses.sort(Comparator.comparingInt(course -> {
                int index = course.target() == null || supplementalCourses.contains(course.key()) ? -1 : priority.indexOf(course.target());
                return index < 0 ? Integer.MAX_VALUE : index;
            }));
            advance();
        });
    }

    private boolean saveRoster() {
        if (roster == null) return false;
        var before = CourseChatGroups.roster(context);
        try { roster.save(context.getFilesDir().toPath()); }
        catch (IOException unavailable) { return false; }
        if (before == null || !before.scope().equals(roster.scope()) || !before.targets().equals(roster.targets())) {
            NotificationCapture.refreshActive(List.of(Intake.Source.QQ, Intake.Source.WECHAT));
            CourseSyncJob.schedule(context);
            InboxStore.changed();
        }
        return true;
    }

    private void workTab(JSONObject data) {
        if (!data.optString("state").equals("work")) { again(550); return; }
        String next = data.optString("next");
        if (!next.isEmpty()) navigate(next, Step.ASSIGNMENTS);
        else {
            step = Step.ASSIGNMENTS;
            since = SystemClock.elapsedRealtime();
            again(550);
        }
    }

    private void assignments(JSONObject data) {
        String frame = data.optString("frame");
        if (provider.accepts(frame) && CourseLinks.assignmentList(frame) && !frame.equals(view.getUrl())) {
            navigate(frame, Step.ASSIGNMENTS);
            return;
        }
        if (!CourseSync.recognizable(data)) { again(550); return; }
        main.removeCallbacks(check);
        boolean targeted = assignmentKey != null;
        if (targeted && (refreshingEntry || entryCourse != null
                ? !CourseLinks.assignmentListFor(assignmentKey, data.optString("page"))
                : !CourseLinks.sameAssignmentList(view.getUrl(), data.optString("page")))) {
            finish(State.UNAVAILABLE);
            return;
        }
        if (submittedList != null || resumedSubmission != null) {
            readSubmissionPage(data);
            return;
        }
        if (!targeted) {
            String list = data.optString("page");
            courseLists.add(list);
            var read = CourseBackfill.classRead(provider, courses.get(courseIndex).target(), List.of(list), List.of(), false);
            if (read != null && read.conflicting()) { finishCourse(false, false); return; }
        }
        if (targeted && !refreshingEntry && !receiptFromFirstPage) {
            String previous = data.optString("previous");
            if (!previous.isEmpty() || data.optBoolean("earlier")) {
                if (!receiptPage(view.getUrl(), previous)) finish(State.UNAVAILABLE);
                return;
            }
            receiptFromFirstPage = true;
            assignmentPages.clear();
            assignmentPages.add(view.getUrl());
        }
        boolean includeOpen = !targeted && !courseStatusOnly();
        CourseSync.readAssignments(context, provider, data, targeted ? "" : courses.get(courseIndex).title(),
                includeOpen, true, false, targeted ? null : scope, imported -> {
            if (closed) return;
            if (!targeted && !currentScope()) { finish(State.UNAVAILABLE); return; }
            if (imported == null) {
                if (targeted) finish(State.UNAVAILABLE);
                else finishCourse(false, false);
                return;
            }
            added += imported.added();
            for (var ref : imported.refs()) recovered.put(ref.id(), ref);
            if (refreshingEntry) {
                assignmentPages.add(view.getUrl());
                rememberEntryMatches(data.optJSONArray("rows"));
                rememberEntryMatches(data.optJSONArray("closedRows"));
            }
            else if (targeted) receiptPages.add(data);
            else {
                if (imported.backfill() == null || !courseRead && data.optBoolean("earlier")) {
                    courseBackfillIncomplete = true;
                    backfillIncomplete = true;
                }
                else courseRows.addAll(imported.backfill());
            }
            courseRead = true;
            coursePartial |= imported.partial();
            courseUnresolved |= imported.unresolved();
            submitted.addAll(imported.completed());
            explicitSubmitted.addAll(imported.explicit());
            pending.addAll(imported.pending());
            reopened.addAll(imported.reopened());
            verifiedAssignments.putAll(imported.verified());
            String next = data.optString("next");
            if (!includeOpen) finishAssignmentPage(next);
            else collectPreviews(imported.previews(), () -> finishAssignmentPage(next));
        });
    }

    private void finishAssignmentPage(String next) {
        if (assignmentKey != null) {
            if (next.isEmpty() && refreshingEntry) finish(entryMatches.stream().anyMatch(key ->
                    CourseLinks.assignmentMatch(assignmentKey, key) == 2)
                    || entryMatches.size() == 1 ? State.READY : State.UNAVAILABLE);
            else if (next.isEmpty()) finishReceipt();
            else if (!receiptPage(view.getUrl(), next)) finish(State.UNAVAILABLE);
            return;
        }
        if (!next.isEmpty()) {
            if (assignmentPages.size() < 9 && provider.accepts(next) && CourseLinks.assignmentList(next)
                    && !next.equals(view.getUrl()) && assignmentPages.add(next)) {
                navigate(next, Step.ASSIGNMENTS);
                return;
            }
            coursePartial = true;
            courseUnresolved = true;
        }
        finishCourse(!coursePartial, !courseUnresolved);
    }

    private void rememberEntryMatches(org.json.JSONArray rows) {
        if (rows == null || rows.length() > 300) return;
        for (int index = 0; index < rows.length(); index++) {
            var row = rows.optJSONObject(index);
            if (row == null) continue;
            String launch = row.optString("launchUrl");
            if (!provider.accepts(launch)) continue;
            String key = CourseLinks.assignmentKey(launch);
            if (CourseLinks.assignmentMatch(assignmentKey, key) == 2 || CourseLinks.issuedAnswerOf(assignmentKey, key)) entryMatches.add(key);
        }
    }

    private boolean receiptPage(String current, String address) {
        if (assignmentPages.size() >= 10 || !CourseLinks.sameAssignmentList(current, address)
                || !provider.accepts(address) || !assignmentPages.add(address)) return false;
        navigate(address, Step.ASSIGNMENTS);
        return true;
    }

    private void readSubmissionPage(JSONObject page) {
        String observed = page.optString("page");
        if (!CourseLinks.assignmentListFor(assignmentKey, observed) || !withinSubmittedList(observed)
                || page.optBoolean("unresolvedPending")) { finish(State.UNAVAILABLE); return; }
        // The proof's course URL omits pagination parameters. Track each actual page separately.
        String address = submissionPageAddress(view.getUrl());
        if (!CourseLinks.sameAssignmentList(observed, address) || !CourseLinks.assignmentListFor(assignmentKey, address)) {
            finish(State.UNAVAILABLE);
            return;
        }
        if (submissionListOrigin == null) submissionListOrigin = address;
        assignmentPages.add(address);
        if (inspectedSubmissionPages.add(address)) {
            receiptPages.add(page);
            long now = System.currentTimeMillis();
            if (resumedSubmission == null) {
                submittedListReceipt = CourseChecks.submittedAfterPagination(provider, assignmentKey, submittedList.prior(),
                        receiptPages, submittedList.started(), now);
                if (submittedListReceipt != null) { finish(State.READY); return; }
            } else {
                var receipt = CourseChecks.submittedAfterReview(provider, assignmentKey, receiptPages,
                        resumedSubmission.request().work().at(), now);
                if (receipt != null) {
                    CourseSync.saveReturnedSubmission(context, resumedSubmission, receipt, saved -> {
                        if (!closed) finish(saved ? State.READY : State.UNAVAILABLE);
                    });
                    return;
                }
            }
            queueSubmissionPages(page);
        }
        if (!nextSubmissionPage()) finish(State.UNAVAILABLE);
    }

    private void queueSubmissionPages(JSONObject page) {
        for (String direction : List.of("previous", "next")) {
            String address = page.optString(direction);
            if (!provider.accepts(address) || !withinSubmittedList(address)) continue;
            String target = submissionPageAddress(address);
            if (assignmentPages.add(target)) pendingSubmissionPages.addLast(target);
        }
    }

    private static String submissionPageAddress(String address) {
        return Uri.parse(address).buildUpon().fragment(null).build().toString();
    }

    private boolean nextSubmissionPage() {
        while (!pendingSubmissionPages.isEmpty() && remainingSubmissionRequests > 0) {
            String address = pendingSubmissionPages.removeFirst();
            if (inspectedSubmissionPages.contains(address)) continue;
            remainingSubmissionRequests--;
            navigate(address, Step.ASSIGNMENTS);
            return true;
        }
        return false;
    }

    private void collectPreviews(List<CoursePreviews.Request> candidates, Runnable next) {
        if (!currentScope()) { next.run(); return; }
        var approved = sync.selectPreviews(candidates, remainingPreviews);
        if (approved.isEmpty()) { next.run(); return; }
        var requests = new org.json.JSONArray();
        try {
            for (var preview : approved) requests.put(preview.candidate().json());
        } catch (org.json.JSONException invalid) { next.run(); return; }
        remainingPreviews -= approved.size();
        var script = frames(previewScript.replace("__EASYDDL_PREVIEW_REQUESTS__", requests.toString()), false);
        int page = navigation;
        main.postDelayed(() -> { if (!closed && navigation == page) next.run(); }, 8_000);
        pollPreviews(script, approved, page, SystemClock.elapsedRealtime() + 8_000, next);
        sync.previewsDispatched(approved);
    }

    private void pollPreviews(String script, List<CoursePreviews.Request> approved, int page, long until, Runnable next) {
        if (closed || navigation != page) return;
        if (SystemClock.elapsedRealtime() >= until) { next.run(); return; }
        view.evaluateJavascript(script, raw -> {
            if (closed || navigation != page) return;
            var result = object(raw);
            if (result != null && result.optJSONArray("results") != null) {
                CourseSync.savePreviews(context, provider, scope, approved, result);
                next.run();
            } else if (result != null && result.optBoolean("pending")) {
                main.postDelayed(() -> pollPreviews(script, approved, page, until, next), 350);
            } else next.run();
        });
    }

    private void finishReceipt() {
        var confirmed = CourseSubmission.from(submitted, explicitSubmitted, pending, !coursePartial, !courseUnresolved);
        var status = confirmed.status(assignmentKey, submitted, pending, reopened, !coursePartial, !courseUnresolved);
        if (coursePartial && (status == CourseSubmission.Status.PENDING || status == CourseSubmission.Status.REOPENED)) {
            status = CourseSubmission.Status.UNKNOWN;
        }
        long now = System.currentTimeMillis();
        var receipt = CourseChecks.targetedReceipt(provider, assignmentKey, status, receiptPages, now);
        long unconfirmedAt = receipt == null && !coursePartial && !courseUnresolved && status == CourseSubmission.Status.UNKNOWN
                ? CourseChecks.targetedUnconfirmedAt(provider, assignmentKey, receiptPages, now) : 0;
        if (receipt == null && unconfirmedAt == 0) {
            finish(State.UNAVAILABLE);
            return;
        }
        CourseSync.saveAssignmentCheck(context, provider, assignmentKey, receipt, unconfirmedAt, saved -> {
            if (!closed) finish(saved ? State.READY : State.UNAVAILABLE);
        });
    }

    private void finishCourse(boolean complete, boolean covered) {
        main.removeCallbacks(check);
        navigation++;
        var confirmed = CourseSubmission.from(submitted, explicitSubmitted, pending, complete, covered, courseRows);
        boolean completeClass = complete && covered && !courseBackfillIncomplete;
        var verifiedRows = completeClass ? CourseBackfill.confirmed(courseRows, confirmed, pending) : List.<CourseBackfill.Work>of();
        var classRead = CourseBackfill.classRead(provider, courses.get(courseIndex).target(), courseLists,
                completeClass ? verifiedRows : courseRows, completeClass);
        classCoverage.add(classRead);
        if (focusedNotice != null) {
            settleCourse(classCoverage.complete(focusedNotice.target()), null);
            return;
        }
        if (classRead != null && classRead.conflicting()) {
            backfillIncomplete = true;
            settleCourse(false, null);
            return;
        }
        backfill.addAll(verifiedRows);
        var limited = !reviewedCourses.isEmpty() ? reviewedCourses : courseStatusOnly() ? trackedCourses : Set.<String>of();
        var exactRows = classRead != null && classRead.rows() != null ? classRead.rows() : List.<CourseBackfill.Work>of();
        var checkpoint = classRead != null && classRead.rows() != null ? classRead.target() : null;
        if (confirmed.isEmpty() && exactRows.isEmpty()) settleCourse(complete, checkpoint);
        else CourseSync.reconcile(context, confirmed, Set.copyOf(submitted), provider, scope, limited, !reviewedCourses.isEmpty(), exactRows, saved -> {
            if (!closed) settleCourse(complete && saved, checkpoint);
        });
    }

    private boolean courseStatusOnly() {
        return focusedNotice != null || !reviewedCourses.isEmpty() || supplementalCourses.contains(courses.get(courseIndex).key());
    }

    private void settleCourse(boolean complete, CourseBackfill.Target checkpoint) {
        if (courseRead) checked++;
        if (!complete) partial = true;
        if (complete && courseRead && catalogHash != null && checkpoint != null) {
            finishedClasses.put(courses.get(courseIndex).key(), checkpoint);
        }
        advance();
    }

    private void failedPage() {
        if (closed || pageFailed || orderingCourses) return;
        // An HTTP error can be followed by a page-finished callback for its body.
        pageFailed = true;
        main.removeCallbacks(check);
        if (assignmentKey != null) { finish(State.UNAVAILABLE); return; }
        if (step == Step.CATALOG && !seekingTrackedCourses && found.isEmpty()) { finish(State.UNAVAILABLE); return; }
        partial = true;
        main.post(() -> {
            if (closed || !pageFailed) return;
            if (step == Step.CATALOG && seekingTrackedCourses) finishCatalog();
            else if (step == Step.CATALOG) finishPrimaryCatalog();
            else finishCourse(false, false);
        });
    }

    private void advance() {
        do { courseIndex++; }
        while (courseIndex < courses.size() && alreadyChecked.contains(courses.get(courseIndex).key()));
        if (courseIndex >= courses.size()) { finish(partial ? State.PARTIAL : State.READY); return; }
        assignmentPages.clear();
        submitted.clear();
        explicitSubmitted.clear();
        pending.clear();
        reopened.clear();
        courseRows.clear();
        courseLists.clear();
        courseBackfillIncomplete = false;
        coursePartial = false;
        courseUnresolved = false;
        courseRead = false;
        navigate(courses.get(courseIndex).url(), Step.COURSE);
    }

    private void finish(State state) {
        if (closed) return;
        if (assignmentKey != null) {
            close();
            result.accept(new Report(state, "", state == State.READY ? 1 : 0, 1, 0));
            return;
        }
        boolean current = currentScope();
        if (focusedNotice != null) {
            if (state != State.READY) classCoverage.clear();
            close();
            var focusedReport = new Report(state, term, checked, 1, 0);
            if (!current) { result.accept(focusedReport); return; }
            if (state == State.LOGIN) sync.noticeSession(focusedNotice, state);
            CourseSync.saveNoticeAssessments(context, List.of(focusedNotice), classCoverage, true,
                    refs -> result.accept(new Report(focusedReport.state(), focusedReport.term(), focusedReport.checked(), 1, 0, refs)));
            return;
        }
        if (current && rosterOnly && state == State.READY && !saveRoster()) {
            state = State.PARTIAL;
            checked = 0;
        }
        var report = new Report(state, term, checked, courses.size(), added, current ? List.copyOf(recovered.values()) : List.of());
        if (current && ((!rosterOnly && state == State.READY) || state == State.LOGIN)) clearJournal();
        close();
        if (current) {
            sync.record(provider, report, scope);
            if (!rosterOnly && reviewedCourses.isEmpty()) CourseSync.reconcileHomework(context, provider, report, scope, Map.copyOf(verifiedAssignments));
            boolean completeRun = state == State.READY && checked == courses.size() && alreadyChecked.isEmpty() && !backfillIncomplete;
            var rows = completeRun ? List.copyOf(backfill) : classCoverage.rows();
            var exactClassRows = Set.copyOf(classCoverage.rows());
            if (!rosterOnly && (rows.stream().anyMatch(CourseBackfill.Work::canBind)
                    || exactClassRows.stream().anyMatch(CourseBackfill.Work::identityOnly))) {
                CourseSync.bindCourseBackfill(context, provider, scope, reviewedCourses, rows, roster, completeRun, exactClassRows,
                        refs -> {
                            if (refs != null) for (var ref : refs) recovered.put(ref.id(), ref);
                            finishBackfill(new Report(report.state(), report.term(), report.checked(), report.total(), report.added(),
                                    List.copyOf(recovered.values())), refs != null);
                        });
                return;
            }
            if (!rosterOnly) {
                finishBackfill(report, true);
                return;
            }
        }
        result.accept(report);
    }

    private void finishBackfill(Report report, boolean saved) {
        saveRoster();
        if (saved && (report.state() == State.PARTIAL || report.state() == State.UNAVAILABLE) && !finishedClasses.isEmpty()) {
            var rule = new Preferences(context).rule();
            if (retryScope.equals(CourseReview.retryScope(rule, provider, sync.reviewCourses(rule, provider)))) {
                var courses = new HashSet<String>();
                finishedClasses.forEach((key, target) -> { if (classCoverage.complete(target)) courses.add(key); });
                try { journal.remember(retryScope, catalogHash, courses, System.currentTimeMillis()); }
                catch (IOException unavailable) { System.err.println("Course resume progress unavailable"); }
            }
        }
        CourseSync.saveNoticeAssessments(context, noticePlans, classCoverage, false, refs -> {
            for (var ref : refs) recovered.put(ref.id(), ref);
            result.accept(new Report(report.state(), report.term(), report.checked(), report.total(), report.added(),
                    List.copyOf(recovered.values())));
        });
    }

    private void clearJournal() {
        try { journal.clear(); }
        catch (IOException unavailable) { partial = true; }
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (parent != null) parent.removeView(view);
        // WebView callbacks may be on the stack when a redirect ends this scan.
        main.post(view::destroy);
    }

    static JSONObject object(String raw) {
        if (raw == null || raw.length() > 1_000_000) return null;
        try { return new JSONObject(raw); }
        catch (Exception invalid) { return null; }
    }

    static String frames(String expression, boolean offerFrameLink) {
        return String.format(Locale.ROOT, """
                (() => {
                  const read = w => {
                    const document = w.document, location = w.location, getComputedStyle = w.getComputedStyle.bind(w);
                    return %s;
                  };
                  let visited = 0;
                  const walk = (w, depth) => {
                    if (++visited > 20 || depth > 4) return null;
                    try {
                      const value = read(w);
                      if (value && (value.rows ? value.inspected || value.empty :
                          value.state !== 'list' || value.empty || value.courses && value.courses.length)) {
                        return value;
                      }
                      for (let i = 0; i < Math.min(w.frames.length, 16); i++) {
                        const child = walk(w.frames[i], depth + 1);
                        if (child) return child;
                      }
                      if (%s) for (const frame of w.document.querySelectorAll('iframe[src], frame[src]')) {
                        const url = new URL(frame.src);
                        if (/(?:work|homework)\\/(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./]|$)|\\/courselist\\/(?:mycourse|courselist)(?:[./]|$)/i.test(url.pathname))
                          return {frame: url.href};
                      }
                      return null;
                    } catch (_) { return null; }
                  };
                  return walk(window, 0);
                })()
                """, expression.trim(), offerFrameLink);
    }
}
