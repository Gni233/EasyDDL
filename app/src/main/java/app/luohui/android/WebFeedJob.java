package app.luohui.android;

import app.luohui.core.FeedChecks;
import app.luohui.core.AnnouncementHistory;
import app.luohui.core.FeedDiscovery;
import app.luohui.core.FeedReader;
import app.luohui.core.Intake;
import app.luohui.core.PendingWebsites;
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
import android.os.PersistableBundle;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.util.Log;

import java.net.HttpURLConnection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

public final class WebFeedJob extends JobService {
    private static final int PERIODIC = 7220;
    private static final int IMMEDIATE = 7221;
    private static final int VERIFY = 7222;
    private static final String CANDIDATE = "candidate";
    private static final String NEXT_CHECK = "nextCheck";
    private static final Object FEED_WRITES = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService verification = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<Integer, Run> running = new LinkedHashMap<>();

    private record Run(JobParameters parameters, Future<?> future) {}

    static FeedChecks checks(Context context) { return new FeedChecks(context.getFilesDir().toPath()); }

    static boolean scheduled(Context context) {
        return context.getSystemService(JobScheduler.class).getPendingJob(PERIODIC) != null;
    }

    static boolean schedule(Context context, boolean immediate) {
        boolean waiting = scheduleVerification(context, false);
        return scheduleFeeds(context, immediate) || waiting;
    }

    private static boolean scheduleFeeds(Context context, boolean immediate) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var preferences = new Preferences(context);
        if (preferences.rule().activeWebFeeds(preferences.webFeeds()).isEmpty()) {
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

    static boolean scheduleVerification(Context context, boolean replace) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var preferences = new Preferences(context);
        var candidate = preferences.includesWeb()
                ? PendingWebsites.next(preferences.pendingWebsites()) : null;
        var existing = scheduler.getPendingJob(VERIFY);
        if (candidate == null) {
            if (existing != null) scheduler.cancel(VERIFY);
            return false;
        }
        if (!replace && existing != null && candidate.id().equals(existing.getExtras().getString(CANDIDATE))
                && candidate.nextCheck() == existing.getExtras().getLong(NEXT_CHECK)) return true;
        var extras = new PersistableBundle();
        extras.putString(CANDIDATE, candidate.id());
        extras.putLong(NEXT_CHECK, candidate.nextCheck());
        var service = new ComponentName(context, WebFeedJob.class);
        return scheduler.schedule(networkJob(VERIFY, service).setPersisted(true).setExtras(extras)
                .setMinimumLatency(Math.max(0L, candidate.nextCheck() - System.currentTimeMillis())).build()) == JobScheduler.RESULT_SUCCESS;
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
            try {
                if (id == VERIFY) verifyPending(parameters.getExtras().getString(CANDIDATE), network);
                else refresh(network, null);
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
            catch (Exception failure) { Log.w("Luohui", "Web feed task failed: " + failure.getClass().getSimpleName()); }
            finally {
                if (!Thread.currentThread().isInterrupted()) main.post(() -> finish(parameters));
            }
            return null;
        });
        running.put(id, new Run(parameters, future));
        (id == VERIFY ? verification : worker).execute(future);
        return true;
    }

    private void finish(JobParameters parameters) {
        int id = parameters.getJobId();
        Run current = running.get(id);
        if (current == null || current.parameters() != parameters) return;
        running.remove(id);
        jobFinished(parameters, false);
        if (id == VERIFY) {
            scheduleVerification(this, true);
            InboxStore.changed();
        }
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        int id = parameters.getJobId();
        Run run = running.remove(id);
        if (run != null) run.future().cancel(true);
        if (id != VERIFY) return false;
        var preferences = new Preferences(this);
        String candidate = parameters.getExtras().getString(CANDIDATE);
        return preferences.includesWeb() && preferences.pendingWebsites().stream()
                .anyMatch(item -> item.id().equals(candidate) && item.nextCheck() >= 0);
    }

    @Override public void onDestroy() {
        running.clear();
        worker.shutdownNow();
        verification.shutdownNow();
        super.onDestroy();
    }

    private void verifyPending(String id, Network network) throws Exception {
        var preferences = new Preferences(this);
        if (!preferences.rule().sources().contains(Intake.Source.IMPORT)) return;
        long now = System.currentTimeMillis();
        var pending = preferences.pendingWebsites().stream().filter(item -> item.id().equals(id)
                && item.nextCheck() >= 0 && item.nextCheck() <= now).findFirst().orElse(null);
        if (pending == null) return;
        var checked = PendingWebsites.check(pending, connections(network));
        if (Thread.currentThread().isInterrupted() || !preferences.completeWebsite(checked, System.currentTimeMillis())) return;
        main.post(() -> scheduleFeeds(this, false));
        refresh(network, checked.verified().address());
    }

    private static FeedDiscovery.Connections connections(Network network) {
        return address -> (HttpURLConnection) (network == null
                ? address.toURL().openConnection() : network.openConnection(address.toURL()));
    }

    private void refresh(Network network, String requested) throws Exception {
        var preferences = new Preferences(this);
        var rule = preferences.rule();
        var configured = rule.activeWebFeeds(preferences.webFeeds());
        var sources = requested == null ? configured : configured.contains(requested)
                ? Collections.singletonList(requested) : Collections.<String>emptyList();
        var scopes = AnnouncementHistory.webScopes(rule, sources);
        var verified = rule.verifiedWebsites();
        var websiteNames = rule.websiteNames();
        var connections = connections(network);
        var publicConnections = PublicWebSuggestions.guarded(connections);
        var routes = checks(this).routes(sources);
        var histories = checks(this).histories(sources);
        var articles = checks(this).articles(sources);
        var results = new LinkedHashMap<String, FeedChecks.Result>();
        try (var inbox = new InboxStore(this)) {
            for (String source : sources) {
                if (Thread.currentThread().isInterrupted()) return;
                if (!preferences.rule().usesWeb(source)) continue;
                var scope = scopes.get(source);
                try {
                    var followed = scope.topicRule() == null ? scope : scope.withFollowedTopics(inbox.followedTopics(source, scope.topicRule()));
                    var loaded = FeedDiscovery.load(source, routes.get(source), histories.get(source), followed,
                            articles.getOrDefault(source, java.util.Collections.emptyMap()),
                            System.currentTimeMillis(), websiteNames.get(source), verified.contains(source) ? publicConnections : connections);
                    synchronized (FEED_WRITES) {
                        var current = preferences.rule();
                        if (!current.usesWeb(source) || !scope.equals(AnnouncementHistory.Scope.of(current.forWeb(source)))
                                || verified.contains(source) != current.verifiedWebsites().contains(source)
                                || !java.util.Objects.equals(websiteNames.get(source), current.websiteNames().get(source))) continue;
                        if (!preferences.webFeeds().contains(source)) continue;
                        boolean captured = true;
                        for (var entry : loaded.entries()) {
                            if (Thread.currentThread().isInterrupted()) return;
                            if (!preferences.rule().usesWeb(source) || !preferences.webFeeds().contains(source)) { captured = false; break; }
                            inbox.captureFeed(source, entry);
                        }
                        if (!captured || Thread.currentThread().isInterrupted()) continue;
                        var calendar = loaded.calendar();
                        if (calendar != null) preferences.withCurrentWebScope(source, scope, () -> inbox.reconcileCalendar(calendar));
                        String detail = calendar == null ? "" : calendar.summary(loaded.entries().size());
                        results.put(source, new FeedChecks.Result(loaded.address(), "", loaded.announcements(), loaded.history(), loaded.articleChecks(), detail));
                    }
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    results.put(source, new FeedChecks.Result("", FeedReader.describeFailure(failure)));
                }
            }
        }
        synchronized (FEED_WRITES) {
            var latest = preferences.webFeeds();
            var applied = preferences.rule();
            var effective = AnnouncementHistory.webScopes(applied, applied.activeWebFeeds(latest));
            results.keySet().removeIf(source -> !scopes.get(source).equals(effective.get(source))
                    || verified.contains(source) != applied.verifiedWebsites().contains(source)
                    || !java.util.Objects.equals(websiteNames.get(source), applied.websiteNames().get(source)));
            if (Thread.currentThread().isInterrupted() || results.isEmpty()) return;
            checks(this).record(latest, results, System.currentTimeMillis());
        }
        InboxStore.changed();
    }
}
