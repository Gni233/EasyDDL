package app.luohui.android;

import app.luohui.core.FeedChecks;
import app.luohui.core.FeedReader;
import app.luohui.core.Intake;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.net.Network;
import android.util.Log;

import java.net.HttpURLConnection;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

public final class WebFeedJob extends JobService {
    private static final int PERIODIC = 7220;
    private static final int IMMEDIATE = 7221;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<Integer, Run> running = new LinkedHashMap<>();

    private record Run(JobParameters parameters, Future<?> future) {}

    static FeedChecks checks(Context context) { return new FeedChecks(context.getFilesDir().toPath()); }

    static boolean schedule(Context context, boolean immediate) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var preferences = new Preferences(context);
        if (!preferences.rule().sources().contains(Intake.Source.IMPORT) || preferences.webFeeds().isEmpty()) {
            scheduler.cancel(PERIODIC);
            scheduler.cancel(IMMEDIATE);
            return false;
        }
        var service = new ComponentName(context, WebFeedJob.class);
        boolean scheduled = scheduler.getPendingJob(PERIODIC) != null || scheduler.schedule(new JobInfo.Builder(PERIODIC, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setPeriodic(15 * 60_000L).build()) == JobScheduler.RESULT_SUCCESS;
        if (!immediate) return scheduled;
        return scheduler.schedule(new JobInfo.Builder(IMMEDIATE, service).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
                == JobScheduler.RESULT_SUCCESS;
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        int id = parameters.getJobId();
        if (running.containsKey(id)) return false;
        Network network = Build.VERSION.SDK_INT >= 28 ? parameters.getNetwork() : null;
        // Retain the parameters object to distinguish a replacement for the same job ID.
        var future = new FutureTask<Void>(() -> {
            try { refresh(network); }
            catch (Exception failure) { Log.w("Luohui", "Web feed task failed: " + failure.getClass().getSimpleName()); }
            finally {
                if (!Thread.currentThread().isInterrupted()) main.post(() -> finish(parameters));
            }
            return null;
        });
        running.put(id, new Run(parameters, future));
        worker.execute(future);
        return true;
    }

    private void finish(JobParameters parameters) {
        int id = parameters.getJobId();
        Run current = running.get(id);
        if (current == null || current.parameters() != parameters) return;
        running.remove(id);
        jobFinished(parameters, false);
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        int id = parameters.getJobId();
        Run run = running.remove(id);
        if (run != null) run.future().cancel(true);
        return false;
    }

    @Override public void onDestroy() {
        running.clear();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void refresh(Network network) throws Exception {
        var preferences = new Preferences(this);
        var results = new LinkedHashMap<String, String>();
        try (var inbox = new InboxStore(this)) {
            for (String source : preferences.webFeeds()) {
                if (Thread.currentThread().isInterrupted() || !preferences.rule().sources().contains(Intake.Source.IMPORT)) return;
                try {
                    var address = FeedReader.address(source);
                    var entries = network == null ? FeedReader.load(source, System.currentTimeMillis(), null)
                            : FeedReader.read(address, System.currentTimeMillis(), (HttpURLConnection) network.openConnection(address.toURL()));
                    if (!preferences.webFeeds().contains(source)) continue;
                    for (var entry : entries) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (!preferences.webFeeds().contains(source)) break;
                        inbox.captureFeed(entry);
                    }
                    results.put(source, "");
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    results.put(source, FeedReader.describeFailure(failure));
                }
            }
        }
        if (Thread.currentThread().isInterrupted() || results.isEmpty()) return;
        checks(this).record(preferences.webFeeds(), results, System.currentTimeMillis());
        InboxStore.changed();
    }
}
