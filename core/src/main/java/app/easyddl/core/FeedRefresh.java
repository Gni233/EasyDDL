package app.easyddl.core;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;

/** Reads a bounded number of sources together and delivers results serially as they arrive. */
public final class FeedRefresh {
    private static final int PARALLEL_READS = 3;

    private FeedRefresh() {}

    public record Target(String address, AnnouncementHistory.Scope scope, boolean verified, PublicWebSuggestions.WebsiteName name) {
        public static Target from(Intake.Rule rule, String address) {
            return new Target(address, AnnouncementHistory.Scope.forFeed(rule, address), rule.verifiedWebsites().contains(address),
                    rule.websiteNames().get(address));
        }

        public boolean matches(Intake.Rule rule) {
            return rule.usesWeb(address) && verified == rule.verifiedWebsites().contains(address)
                    && Objects.equals(name, rule.websiteNames().get(address))
                    && scope.equals(AnnouncementHistory.Scope.forFeed(rule, address));
        }

        String scheduleKey() { return FeedChecks.key(scope.key() + '\n' + verified + '\n' + name); }
    }

    public record Result<T>(Target target, T loaded, String problem, boolean retryable) {}

    public enum State { CHECKED, FAILED, STALE, UNAVAILABLE }

    public record Report(State state, long added, List<AgendaSelection.Ref> refs) {
        public Report { refs = List.copyOf(refs); }
        public Report(State state, long added) { this(state, added, List.of()); }
        public static final Report FAILED = new Report(State.FAILED, 0);
        public static final Report STALE = new Report(State.STALE, 0);
        public static final Report UNAVAILABLE = new Report(State.UNAVAILABLE, 0);

        public String feedback() {
            return switch (state) {
                case CHECKED -> "已检查 · 新增来源 " + added + " 条";
                case FAILED -> "";
                case STALE -> "这个来源的汇入范围已更新。";
                case UNAVAILABLE -> "本次检查未完成，可重试。";
            };
        }
    }

    public interface Loader<T> { T read(Target target) throws Exception; }
    public interface Receiver<T> { void accept(Result<T> result) throws InterruptedException; }

    public static <T> void read(List<Target> targets, Loader<T> loader, Receiver<T> receiver)
            throws InterruptedException, ExecutionException {
        if (targets.isEmpty()) return;
        var readers = Executors.newFixedThreadPool(Math.min(PARALLEL_READS, targets.size()), task -> {
            var thread = new Thread(task, "easyddl-feed-reader");
            thread.setDaemon(true);
            return thread;
        });
        try {
            var completed = new ExecutorCompletionService<Result<T>>(readers);
            for (var target : targets) completed.submit(() -> {
                try { return new Result<>(target, loader.read(target), "", false); }
                catch (InterruptedException cancelled) { throw cancelled; }
                catch (Exception unavailable) {
                    return new Result<>(target, null, FeedReader.describeFailure(unavailable), FeedReader.retryable(unavailable));
                }
            });
            for (int remaining = targets.size(); remaining > 0; remaining--) receiver.accept(completed.take().get());
        } finally { readers.shutdownNow(); }
    }
}
