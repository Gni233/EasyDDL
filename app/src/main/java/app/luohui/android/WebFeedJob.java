package app.luohui.android;

import app.luohui.core.FeedChecks;
import app.luohui.core.AnnouncementHistory;
import app.luohui.core.FeedDiscovery;
import app.luohui.core.FeedReader;
import app.luohui.core.Intake;
import app.luohui.core.PublicWebSuggestions;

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
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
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

    static boolean scheduled(Context context) {
        return context.getSystemService(JobScheduler.class).getPendingJob(PERIODIC) != null;
    }

    static boolean schedule(Context context, boolean immediate) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var preferences = new Preferences(context);
        if (!preferences.rule().sources().contains(Intake.Source.IMPORT) || preferences.webFeeds().isEmpty()) {
            scheduler.cancel(PERIODIC);
            scheduler.cancel(IMMEDIATE);
            return false;
        }
        var service = new ComponentName(context, WebFeedJob.class);
        JobInfo pending = scheduler.getPendingJob(PERIODIC);
        boolean scheduled = pending != null && !usesLegacyNetwork(pending) || scheduler.schedule(networkJob(PERIODIC, service)
                .setPersisted(true).setPeriodic(15 * 60_000L).build()) == JobScheduler.RESULT_SUCCESS;
        if (!immediate && !usesLegacyNetwork(scheduler.getPendingJob(IMMEDIATE))) return scheduled;
        boolean queued = scheduler.schedule(networkJob(IMMEDIATE, service).build()) == JobScheduler.RESULT_SUCCESS;
        return immediate ? queued : scheduled;
    }

    private static boolean usesLegacyNetwork(JobInfo job) {
        return Build.VERSION.SDK_INT >= 28 && job != null && job.getRequiredNetwork() != null
                && job.getRequiredNetwork().hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static JobInfo.Builder networkJob(int id, ComponentName service) {
        var job = new JobInfo.Builder(id, service);
        if (Build.VERSION.SDK_INT < 28) return job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        // A source can be reachable on a connection that did not pass the system's Internet probe.
        return job.setRequiredNetwork(new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build());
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
        var sources = preferences.webFeeds();
        var rule = preferences.rule();
        var scopes = AnnouncementHistory.webScopes(rule, sources);
        var verified = rule.verifiedWebsites();
        FeedDiscovery.Connections connections = address -> (HttpURLConnection) (network == null
                ? address.toURL().openConnection() : network.openConnection(address.toURL()));
        var publicConnections = PublicWebSuggestions.guarded(connections);
        var resolved = checks(this).resolved(sources);
        var histories = checks(this).histories(sources);
        var articles = checks(this).articles(sources);
        var results = new LinkedHashMap<String, FeedChecks.Result>();
        try (var inbox = new InboxStore(this)) {
            for (String source : sources) {
                if (Thread.currentThread().isInterrupted() || !preferences.rule().sources().contains(Intake.Source.IMPORT)) return;
                var scope = scopes.get(source);
                try {
                    var loaded = FeedDiscovery.load(source, resolved.get(source), histories.get(source), scope,
                            articles.getOrDefault(source, java.util.Collections.emptyMap()),
                            System.currentTimeMillis(), verified.contains(source) ? publicConnections : connections);
                    var current = preferences.rule();
                    if (!scope.equals(AnnouncementHistory.Scope.of(current.forWeb(source)))
                            || verified.contains(source) != current.verifiedWebsites().contains(source)) continue;
                    if (!preferences.webFeeds().contains(source)) continue;
                    for (var entry : loaded.entries()) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (!preferences.webFeeds().contains(source)) break;
                        inbox.captureFeed(source, entry);
                    }
                    results.put(source, new FeedChecks.Result(loaded.address(), "", loaded.announcements(), loaded.history(), loaded.articleChecks()));
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    results.put(source, new FeedChecks.Result("", FeedReader.describeFailure(failure)));
                }
            }
        }
        var latest = preferences.webFeeds();
        var applied = preferences.rule();
        var effective = AnnouncementHistory.webScopes(applied, latest);
        results.keySet().removeIf(source -> !scopes.get(source).equals(effective.get(source))
                || verified.contains(source) != applied.verifiedWebsites().contains(source));
        if (Thread.currentThread().isInterrupted() || results.isEmpty()) return;
        checks(this).record(latest, results, System.currentTimeMillis());
        InboxStore.changed();
    }
}
