package app.easyddl.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseReview;
import app.easyddl.core.FeedRefresh;
import app.easyddl.core.Intake;
import app.easyddl.core.NotificationReplay;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** One manual pass over the sources already enabled on this device. */
final class IntakeCheckAll {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean checking;
    private static String lastFeedback = "";
    private static Consumer<Report> observer;

    record Report(int courseRequests, NotificationReplay.Outcome notifications, int websitesChecked, int websitesIncomplete,
                  boolean startFailed) {
        String feedback() {
            var lines = new ArrayList<String>();
            if (courseRequests > 0) lines.add("已请求检查 " + courseRequests + " 个课程平台，等待 Android 安排");
            if (notifications != null) lines.add(switch (notifications) {
                case CHECKED -> "已重读系统保留通知";
                case PARTIAL -> "已重读部分系统保留通知";
                case UNAVAILABLE -> "暂未能重读系统保留通知";
            });
            if (websitesChecked > 0) lines.add("已检查 " + websitesChecked + " 个网页或日历");
            if (websitesIncomplete > 0) lines.add(websitesIncomplete + " 个网页或日历未完成检查");
            if (startFailed) lines.add("本次检查暂未能完成，可重试");
            return lines.isEmpty() ? "当前没有可检查的已接入来源。" : String.join("\n", lines);
        }
    }

    private IntakeCheckAll() {}

    static synchronized boolean checking() { return checking; }

    static synchronized String lastFeedback() { return lastFeedback; }

    static synchronized void observe(Consumer<Report> listener) { observer = listener; }

    static synchronized void clearObserver() { observer = null; }

    static synchronized boolean start(Context context) {
        if (checking) return false;
        checking = true;
        lastFeedback = "";
        var app = context.getApplicationContext();
        MAIN.post(() -> run(app));
        return true;
    }

    private static void run(Context app) {
        try {
            var preferences = new Preferences(app);
            var rule = preferences.rule();
            int courses = requestCourses(app, rule);
            var notification = checkNotifications(app, preferences, rule);
            var targets = rule.activeWebFeeds(preferences.webFeeds()).stream()
                    .map(address -> FeedRefresh.Target.from(rule, address)).collect(java.util.stream.Collectors.toList());
            var websites = WebFeedJob.recheck(app, targets).stream()
                    .map(report -> report.exceptionally(failure -> FeedRefresh.Report.UNAVAILABLE))
                    .collect(java.util.stream.Collectors.toList());
            var waiting = new ArrayList<CompletableFuture<?>>(websites);
            waiting.add(notification);
            CompletableFuture.allOf(waiting.toArray(new CompletableFuture<?>[0])).thenRun(() ->
                    MAIN.post(() -> {
                        int checked = (int) websites.stream().filter(report -> report.join().state() == FeedRefresh.State.CHECKED).count();
                        finish(new Report(courses, notification.join(), checked, websites.size() - checked, false));
                    }));
        } catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not start a complete intake check.");
            finish(new Report(0, null, 0, 0, true));
        }
    }

    private static int requestCourses(Context app, Intake.Rule rule) {
        var courses = new CourseSync(app);
        int requests = 0;
        for (var provider : CourseLinks.ACTIVE_PROVIDERS) {
            if (!courses.hasSession(provider)) continue;
            var reviewed = courses.reviewCourses(rule, provider);
            if (!CourseSync.needed(rule, provider, reviewed)) continue;
            if (!CourseSyncJob.checkingAll(provider, CourseReview.scope(rule, provider, reviewed))) courses.checkSoon(provider);
            requests++;
        }
        return requests;
    }

    private static CompletableFuture<NotificationReplay.Outcome> checkNotifications(Context app, Preferences preferences, Intake.Rule rule) {
        if (!preferences.capturing()) return CompletableFuture.completedFuture(null);
        var scopes = new EnumMap<Intake.Source, String>(Intake.Source.class);
        for (var source : NotificationReplay.SOURCES) {
            var scope = NotificationReplay.scope(rule, source);
            if (!scope.isEmpty()) scopes.put(source, scope);
        }
        var applications = preferences.appNotices();
        if (scopes.isEmpty() && applications.isEmpty()) return CompletableFuture.completedFuture(null);
        return NotificationCapture.recheckAll(app, scopes, applications)
                .exceptionally(failure -> NotificationReplay.Outcome.UNAVAILABLE);
    }

    private static void finish(Report report) {
        Consumer<Report> listener;
        synchronized (IntakeCheckAll.class) {
            checking = false;
            lastFeedback = report.feedback();
            listener = observer;
        }
        if (listener != null) listener.accept(report);
    }
}
