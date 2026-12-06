package app.easyddl.android;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Log;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseReview;

import java.io.IOException;
import java.util.IdentityHashMap;

public final class CourseSyncJob extends JobService {
    private static final int ID = 7223;
    private static final String PLATFORM = "platform";
    private static final String EARLIEST = "earliest";
    private static final String CLASS = "courseClass";
    private static final long INTERACTIVE_DELAY = 2 * 60_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final IdentityHashMap<Object, Provider> INTERACTIVE = new IdentityHashMap<>();
    private static volatile CourseSyncJob active;

    private record Check(Provider provider, String scope, long earliest, CourseSync.NoticeReview notice, CourseReturnReviews.Work returned) {
        String courseClass() {
            if (returned != null) return "receipt:" + CourseProgress.hash(returned.request().key());
            return notice == null ? "" : notice.target().course();
        }
    }

    private JobParameters running;
    private volatile Check selected;
    private CourseDiscovery discovery;

    static void schedule(Context context) {
        var app = context.getApplicationContext();
        if (Looper.myLooper() == Looper.getMainLooper()) refresh(app);
        else MAIN.post(() -> refresh(app));
    }

    private static void refresh(Context app) {
        if (active == null) {
            enqueue(app);
            return;
        }
        if (!current(app, active.selected)) active.finish();
    }

    private static boolean current(Context app, Check check) {
        if (check == null) return false;
        if (check.returned() != null) return new CourseSync(app).hasSession(check.provider())
                && CourseReturnReviews.current(app, check.returned(), System.currentTimeMillis());
        var rule = new Preferences(app).rule();
        var reviewed = new CourseSync(app).reviewCourses(rule, check.provider());
        return CourseSync.needed(rule, check.provider(), reviewed)
                && check.scope().equals(CourseReview.scope(rule, check.provider(), reviewed))
                && (check.notice() == null || CourseSync.noticeAllowed(rule, check.notice().target(), reviewed));
    }

    static void beginInteractive(Context context, Object owner, Provider provider) {
        INTERACTIVE.put(owner, provider);
        if (checking(provider)) active.finish();
        else schedule(context);
    }

    static void endInteractive(Context context, Object owner) {
        if (INTERACTIVE.remove(owner) != null) schedule(context);
    }

    static boolean checking(Provider provider) {
        return active != null && active.selected.provider() == provider;
    }

    static boolean checkingAll(Provider provider, String scope) {
        var running = active;
        var check = running == null ? null : running.selected;
        return check != null && check.provider() == provider && check.notice() == null && check.returned() == null && scope.equals(check.scope());
    }

    static boolean checking(CourseBackfill.Target target) {
        return checking(target.provider()) && active.selected.returned() == null
                && (active.selected.notice() == null || active.selected.notice().target().equals(target));
    }

    private static Check next(Context context, long now) {
        var rule = new Preferences(context).rule();
        var sync = new CourseSync(context);
        var noticeChecks = sync.noticeChecks();
        Check next = null;
        for (var review : CourseReturnReviews.pending(context, now)) {
            if (!review.provider().active() || !sync.hasSession(review.provider())) continue;
            long heldUntil = INTERACTIVE.containsValue(review.provider()) ? now + INTERACTIVE_DELAY : 0;
            long planned = Math.max(review.request().earliest(), heldUntil);
            if (next == null || planned < next.earliest()) next = new Check(review.provider(), "", planned, null, review);
        }
        if (next != null && next.earliest() <= now) return next;
        for (var provider : CourseLinks.ACTIVE_PROVIDERS) {
            var reviewed = sync.reviewCourses(rule, provider);
            if (!CourseSync.needed(rule, provider, reviewed)) continue;
            var scope = CourseReview.scope(rule, provider, reviewed);
            long earliest = sync.nextCheck(provider, now, scope);
            long heldUntil = INTERACTIVE.containsValue(provider) ? now + INTERACTIVE_DELAY : 0;
            if (earliest >= 0) {
                long planned = Math.max(earliest, heldUntil);
                if (next == null || planned < next.earliest()) next = new Check(provider, scope, planned, null, null);
            }
            if (!sync.hasSession(provider)) continue;
            for (var notice : sync.noticeReviews(rule, provider, reviewed, now)) {
                long planned = Math.max(sync.noticeDue(notice, noticeChecks, now), heldUntil);
                if (planned != Long.MAX_VALUE && (next == null || planned < next.earliest())) {
                    next = new Check(provider, scope, planned, notice, null);
                }
            }
        }
        return next;
    }

    private static void enqueue(Context context) {
        try {
            var scheduler = context.getSystemService(JobScheduler.class);
            long now = System.currentTimeMillis();
            var next = next(context, now);
            var pending = scheduler.getPendingJob(ID);
            if (next == null) {
                if (pending != null) scheduler.cancel(ID);
                return;
            }
            long earliest = next.earliest() <= now ? 0 : next.earliest();
            if (pending != null && next.provider().name().equals(pending.getExtras().getString(PLATFORM))
                    && next.courseClass().equals(pending.getExtras().getString(CLASS, ""))) {
                long scheduled = pending.getExtras().getLong(EARLIEST);
                if (scheduled == earliest || (INTERACTIVE.containsValue(next.provider())
                        && scheduled > now && scheduled <= earliest)) return;
            }
            var extras = new PersistableBundle();
            extras.putString(PLATFORM, next.provider().name());
            extras.putString(CLASS, next.courseClass());
            extras.putLong(EARLIEST, earliest);
            var job = new JobInfo.Builder(ID, new ComponentName(context, CourseSyncJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setExtras(extras);
            if (earliest > 0) job.setMinimumLatency(earliest - now);
            scheduler.schedule(job.build());
        } catch (RuntimeException failure) {
            Log.w("EasyDdl", "Could not schedule course sync", failure);
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        long now = System.currentTimeMillis();
        var due = next(this, now);
        if (active != null) return false;
        if (due == null || due.earliest() > now) {
            MAIN.post(() -> schedule(this));
            return false;
        }
        running = params;
        selected = due;
        active = this;
        // Start after returning from onStartJob. All WebView operations run on the main thread.
        MAIN.post(() -> start(params, due));
        InboxStore.changed();
        return true;
    }

    private void start(JobParameters params, Check due) {
        if (running != params) return;
        if (!current(this, due)) { finish(); return; }
        if (due.returned() != null) {
            CourseSync.resolveTarget(this, due.returned().address(), target -> startReturnReview(params, due, target.list()));
            return;
        }
        try {
            discovery = new CourseDiscovery(getApplicationContext(), due.provider(), due.notice(), report -> {
                if (running == params && selected == due) finish();
            });
            discovery.start();
        } catch (IOException | RuntimeException unavailable) {
            if (due.notice() == null) {
                new CourseSync(this).record(due.provider(), new CourseSync.Report(CourseSync.State.UNAVAILABLE, "", 0, 0, 0), due.scope());
                finish();
            } else {
                CourseSync.saveNoticeAssessments(this, java.util.List.of(due.notice()), new CourseBackfill.Coverage(), true, refs -> {
                    if (running == params && selected == due) finish();
                });
            }
        }
    }

    private void startReturnReview(JobParameters params, Check due, String list) {
        if (running != params || selected != due) return;
        if (!current(this, due)) { finish(); return; }
        var work = due.returned();
        long started = System.currentTimeMillis();
        try {
            discovery = new CourseDiscovery(getApplicationContext(), due.provider(), report -> {
                if (running != params || selected != due) return;
                if (report.state() == CourseSync.State.LOGIN) new CourseSync(this).loginRequired(due.provider());
                else CourseReturnReviews.finish(this, work, report.verified(), started, System.currentTimeMillis());
                finish();
            });
            discovery.reviewReturnedAssignment(work, list);
        } catch (IOException | RuntimeException unavailable) {
            CourseReturnReviews.finish(this, work, false, started, System.currentTimeMillis());
            finish();
        }
    }

    private void finish() {
        var params = running;
        if (params == null) return;
        stop();
        jobFinished(params, false);
        MAIN.post(() -> schedule(this));
    }

    private void stop() {
        if (discovery != null) discovery.close();
        discovery = null;
        running = null;
        selected = null;
        if (active == this) active = null;
        InboxStore.changed();
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (running != params) return false;
        stop();
        return next(this, System.currentTimeMillis()) != null;
    }

    @Override public void onDestroy() {
        if (running != null) stop();
        super.onDestroy();
    }
}
