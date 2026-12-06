package app.easyddl.android;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import app.easyddl.core.AppNotice;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.HomeworkTiming;
import app.easyddl.core.Intake;
import app.easyddl.core.NotificationReplay;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs the existing anonymized homework learning without tying it to an open activity. */
public final class HomeworkLearningJob extends JobService {
    static final int ID = 7225;
    private static final long ATTEMPT_INTERVAL = 10 * 60_000L;
    private static final int ATTEMPTS_PER_REQUEST = 3;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean REQUEST_POSTED = new AtomicBoolean();
    private static HomeworkLearningJob active;

    private record Scope(Intake.Rule rule, boolean capturing, List<String> feeds, Map<String, AppNotice.Binding> applications,
                         Set<HomeworkTiming.Label> labels, ZoneId zone) {
        static Scope read(Preferences preferences) {
            return new Scope(preferences.rule(), preferences.capturing(), preferences.webFeeds(), preferences.appNotices(),
                    preferences.syncedCutoffLabels(), ZoneId.systemDefault());
        }
    }

    private record Attempt(String request, long at, int count) {
        static Attempt read(SharedPreferences store) {
            return new Attempt(store.getString("request", ""), store.getLong("at", 0), store.getInt("count", 0));
        }

        long waitTime(long now) { return at > 0 && at <= now ? Math.max(0, ATTEMPT_INTERVAL - (now - at)) : 0; }

        int countFor(String key) { return request.equals(key) ? count : 0; }

        boolean reserve(SharedPreferences store, String key, long now) throws java.io.IOException {
            if (!store.edit().putString("request", key).putLong("at", now).putInt("count", countFor(key) + 1).commit()) {
                throw new java.io.IOException("Could not save the learning attempt.");
            }
            return true;
        }
    }

    private static final class Run {
        final JobParameters parameters;
        Future<?> future;
        volatile boolean cancelled;
        boolean changed;

        Run(JobParameters parameters) { this.parameters = parameters; }
    }

    private Run running;

    static void request(Context context) {
        if (!REQUEST_POSTED.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        MAIN.post(() -> {
            REQUEST_POSTED.set(false);
            enqueue(app, false);
        });
    }

    private static void enqueue(Context app, boolean followUp) {
        try {
            var scheduler = app.getSystemService(JobScheduler.class);
            var pending = scheduler.getPendingJob(ID);
            if (!new ModelClient(app).trainingConfiguration().configured()) {
                if (active != null || pending != null) scheduler.cancel(ID);
                return;
            }
            if (active != null) {
                active.running.changed = true;
                return;
            }
            if (pending != null && !followUp) return;
            long wait = Attempt.read(attempts(app)).waitTime(System.currentTimeMillis());
            var job = new JobInfo.Builder(ID, new ComponentName(app, HomeworkLearningJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setMinimumLatency(Math.max(1_000, wait));
            scheduler.schedule(job.build());
        } catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Homework learning scheduling unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    private static SharedPreferences attempts(Context context) {
        return context.getSharedPreferences("homework-learning", Context.MODE_PRIVATE);
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (active != null) return false;
        var run = new Run(parameters);
        var app = getApplicationContext();
        running = run;
        active = this;
        run.future = WORKER.submit(() -> {
            boolean again = learn(app, run);
            MAIN.post(() -> finish(run, again));
        });
        return true;
    }

    private void finish(Run run, boolean again) {
        if (running != run) return;
        running = null;
        active = null;
        jobFinished(run.parameters, false);
        if (again || run.changed) MAIN.post(() -> enqueue(getApplicationContext(), true));
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (running == null || running.parameters != parameters) return false;
        stop();
        return new ModelClient(this).trainingConfiguration().configured();
    }

    private void stop() {
        running.cancelled = true;
        running.future.cancel(true);
        running = null;
        if (active == this) active = null;
    }

    @Override public void onDestroy() {
        if (running != null) stop();
        super.onDestroy();
    }

    private static boolean learn(Context context, Run run) {
        var model = new ModelClient(context);
        var settings = model.trainingConfiguration();
        if (run.cancelled || !settings.configured()) return false;
        var preferences = new Preferences(context);
        boolean retry = false;
        try {
            var scope = preferences.withSyncSettings(() -> Scope.read(preferences));
            var previous = preferences.homeworkPatterns();
            var observed = corpus(context);
            var training = previous.training(observed, scope.labels());
            if (!apply(context, run, model, settings, preferences, scope, observed, previous, training.local())) return !run.cancelled;
            if (run.cancelled || !training.request().usable()) return false;

            var store = attempts(context);
            var attempt = Attempt.read(store);
            String key = CourseProgress.hash(settings.model().url() + '\n' + settings.model().model() + '\n' + settings.revision()
                    + '\n' + training.request());
            int count = attempt.countFor(key);
            if (count >= ATTEMPTS_PER_REQUEST) return false;
            long now = System.currentTimeMillis();
            if (attempt.waitTime(now) > 0) return true;
            long version = currentCorpusVersion(context, observed);
            if (version < 0) return !run.cancelled;
            boolean reserved = model.withTrainingConfiguration(settings, () -> preferences.withSyncSettings(() ->
                    !run.cancelled && scope.equals(Scope.read(preferences)) && preferences.homeworkPatterns().equals(training.local())
                            && InboxStore.changeVersion() == version && attempt.reserve(store, key, System.currentTimeMillis())));
            if (!reserved) return !run.cancelled;

            retry = count + 1 < ATTEMPTS_PER_REQUEST;
            var learned = model.learnHomework(settings, training.request());
            return !apply(context, run, model, settings, preferences, scope, observed, training.local(), training.finish(learned)) && !run.cancelled;
        } catch (Exception unavailable) {
            if (!run.cancelled) Log.w("EasyDdl", "Homework patterns unavailable: " + unavailable.getClass().getSimpleName());
            return retry && !run.cancelled;
        }
    }

    private static HomeworkPatterns.Corpus corpus(Context context) {
        try (var inbox = new InboxStore(context)) { return inbox.homeworkCorpus(); }
    }

    private static long currentCorpusVersion(Context context, HomeworkPatterns.Corpus expected) {
        // Some inbox writes read settings inside a database transaction, so take this snapshot before the settings locks.
        long version = InboxStore.changeVersion();
        return expected.equals(corpus(context)) && InboxStore.changeVersion() == version ? version : -1;
    }

    private static boolean apply(Context context, Run run, ModelClient model, ModelClient.TrainingConfiguration settings,
                                 Preferences preferences, Scope scope, HomeworkPatterns.Corpus observed,
                                 HomeworkPatterns.Rules previous, HomeworkPatterns.Rules learned) throws Exception {
        boolean unchanged = previous.equals(learned);
        long version = unchanged ? InboxStore.changeVersion() : currentCorpusVersion(context, observed);
        if (version < 0) return false;
        boolean applied = model.withTrainingConfiguration(settings, () -> preferences.withSyncSettings(() ->
                !run.cancelled && scope.equals(Scope.read(preferences))
                        && (unchanged || InboxStore.changeVersion() == version)
                        && preferences.replaceHomeworkPatterns(previous, learned)));
        if (!applied || unchanged) return applied;
        NotificationCapture.replayChanges(context, NotificationReplay.learnedHomework(scope.rule(), previous, learned));
        if (!learned.timing().equals(previous.timing())) {
            InboxStore.changed();
            Reminders.schedule(context);
        }
        return true;
    }
}
