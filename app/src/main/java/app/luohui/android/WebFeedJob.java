package app.luohui.android;

import app.luohui.core.FeedChecks;
import app.luohui.core.AnnouncementHistory;
import app.luohui.core.FeedDiscovery;
import app.luohui.core.FeedRefresh;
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

import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

public final class WebFeedJob extends JobService {
    private static final int AUTOMATIC = 7220;
    private static final int IMMEDIATE = 7221;
    private static final int VERIFY = 7222;
    private static final String CANDIDATE = "candidate";
    private static final String NEXT_CHECK = "nextCheck";
    private static final Object FEED_WRITES = new Object();
    private static final Set<String> ACTIVE_FEEDS = new LinkedHashSet<>();
    private static volatile boolean automaticRunning;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService verification = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<Integer, Run> running = new LinkedHashMap<>();

    private record Run(JobParameters parameters, Future<?> future) {}

    static FeedChecks checks(Context context) { return new FeedChecks(context.getFilesDir().toPath()); }

    static boolean scheduled(Context context) {
        return automaticRunning || context.getSystemService(JobScheduler.class).getPendingJob(AUTOMATIC) != null;
    }

    static boolean schedule(Context context, boolean immediate) {
        boolean waiting = scheduleVerification(context, false);
        return scheduleFeeds(context, immediate) || waiting;
    }

    private static boolean scheduleFeeds(Context context, boolean immediate) {
        return scheduleFeeds(context, immediate, false);
    }

    private static boolean scheduleFeeds(Context context, boolean immediate, boolean replaceFinished) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var preferences = new Preferences(context);
        long now = System.currentTimeMillis();
        long next = checks(context).plan(preferences.webFeeds(), preferences.rule(), now).nextCheck();
        if (next < 0) {
            scheduler.cancel(AUTOMATIC);
            scheduler.cancel(IMMEDIATE);
            return false;
        }
        var service = new ComponentName(context, WebFeedJob.class);
        JobInfo pending = scheduler.getPendingJob(AUTOMATIC);
        boolean scheduled = automaticRunning || !replaceFinished && pending != null && !pending.isPeriodic() && !usesLegacyNetwork(pending)
                && pending.getExtras().getLong(NEXT_CHECK, -1) == next;
        if (!scheduled) {
            var extras = new PersistableBundle();
            extras.putLong(NEXT_CHECK, next);
            scheduled = scheduler.schedule(networkJob(AUTOMATIC, service).setPersisted(true).setExtras(extras)
                    .setMinimumLatency(Math.max(15_000L, next - now)).build()) == JobScheduler.RESULT_SUCCESS;
        }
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
                else if (id == AUTOMATIC) refresh(network, null, true);
                else refresh(network, null);
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
            catch (Exception failure) { Log.w("Luohui", "Web feed task failed: " + failure.getClass().getSimpleName()); }
            finally {
                if (!Thread.currentThread().isInterrupted()) main.post(() -> finish(parameters));
            }
            return null;
        });
        running.put(id, new Run(parameters, future));
        if (id == AUTOMATIC) automaticRunning = true;
        (id == VERIFY ? verification : worker).execute(future);
        return true;
    }

    private void finish(JobParameters parameters) {
        int id = parameters.getJobId();
        Run current = running.get(id);
        if (current == null || current.parameters() != parameters) return;
        running.remove(id);
        jobFinished(parameters, false);
        if (id == AUTOMATIC) automaticRunning = false;
        if (id == VERIFY) {
            scheduleVerification(this, true);
            InboxStore.changed();
        }
        scheduleFeeds(this, false, id == AUTOMATIC);
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        int id = parameters.getJobId();
        Run run = running.remove(id);
        if (run != null) run.future().cancel(true);
        if (id == AUTOMATIC) {
            automaticRunning = false;
            var preferences = new Preferences(this);
            return !preferences.rule().activeWebFeeds(preferences.webFeeds()).isEmpty();
        }
        if (id != VERIFY) return false;
        var preferences = new Preferences(this);
        String candidate = parameters.getExtras().getString(CANDIDATE);
        return preferences.includesWeb() && preferences.pendingWebsites().stream()
                .anyMatch(item -> item.id().equals(candidate) && item.nextCheck() >= 0);
    }

    @Override public void onDestroy() {
        if (running.containsKey(AUTOMATIC)) automaticRunning = false;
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
        refresh(network, requested, false);
    }

    private void refresh(Network network, String requested, boolean automatic) throws Exception {
        var preferences = new Preferences(this);
        var rule = preferences.rule();
        var configured = preferences.webFeeds();
        var journal = checks(this);
        var active = automatic ? journal.plan(configured, rule, System.currentTimeMillis()).due() : rule.activeWebFeeds(configured);
        var pending = new LinkedHashSet<String>();
        synchronized (FEED_WRITES) {
            for (String source : active) {
                if ((requested == null || requested.equals(source)) && ACTIVE_FEEDS.add(source)) pending.add(source);
            }
        }
        if (pending.isEmpty()) return;
        try (var inbox = new InboxStore(this)) {
            var sources = List.copyOf(pending);
            var targets = sources.stream().map(source -> FeedRefresh.Target.from(rule, source)).collect(java.util.stream.Collectors.toList());
            var followed = new LinkedHashMap<String, AnnouncementHistory.Scope>();
            for (var target : targets) {
                var scope = target.scope();
                followed.put(target.address(), scope.topicRule() == null ? scope
                        : scope.withFollowedTopics(inbox.followedTopics(target.address(), scope.topicRule())));
            }
            var connections = connections(network);
            var publicConnections = PublicWebSuggestions.guarded(connections);
            var routes = journal.routes(sources);
            var histories = journal.histories(sources);
            var articles = journal.articles(sources);
            FeedRefresh.read(targets, target -> {
                String source = target.address();
                return FeedDiscovery.load(source, routes.get(source), histories.get(source), followed.get(source),
                        articles.getOrDefault(source, java.util.Collections.emptyMap()), System.currentTimeMillis(),
                        target.name(), target.verified() ? publicConnections : connections);
            }, result -> {
                boolean saved = false;
                try {
                    synchronized (FEED_WRITES) {
                        saved = preferences.withCurrentWebScope(result.target(), currentFeeds -> saveFeed(inbox, journal, currentFeeds, result));
                    }
                } catch (IOException | RuntimeException failure) {
                    Log.w("Luohui", "Web source write failed: " + failure.getClass().getSimpleName());
                } finally {
                    synchronized (FEED_WRITES) {
                        String source = result.target().address();
                        pending.remove(source);
                        ACTIVE_FEEDS.remove(source);
                    }
                }
                if (saved) InboxStore.changed();
            });
        } finally {
            synchronized (FEED_WRITES) { ACTIVE_FEEDS.removeAll(pending); }
        }
    }

    private static void saveFeed(InboxStore inbox, FeedChecks journal, List<String> configured,
                                 FeedRefresh.Result<FeedDiscovery.Loaded> result) throws IOException, InterruptedException {
        String source = result.target().address();
        var loaded = result.loaded();
        var check = new FeedChecks.Result("", result.problem());
        if (loaded != null) {
            for (var entry : loaded.entries()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                inbox.captureFeed(source, entry);
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var calendar = loaded.calendar();
            if (calendar != null) inbox.reconcileCalendar(calendar);
            String detail = calendar == null ? "" : calendar.summary(loaded.entries().size());
            check = new FeedChecks.Result(loaded.address(), "", loaded.announcements(), loaded.history(), loaded.articleChecks(), detail);
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        journal.record(configured, result.target(), check, result.retryable(), System.currentTimeMillis());
    }
}
