package app.easyddl.core;

import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class FeedRefreshCases {
    public static void main(String[] args) throws Exception {
        var rule = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT), EnumSet.of(Intake.Kind.SCHEDULE), 24, true, List.of());
        var slow = FeedRefresh.Target.from(rule, "https://calendar.example.org/weekly.ics");
        var fast = FeedRefresh.Target.from(rule, "https://notices.example.org/weekly.xml");
        var stop = new CountDownLatch(1);
        var began = new CountDownLatch(1);
        var first = new CountDownLatch(1);
        var results = new CopyOnWriteArrayList<FeedRefresh.Result<String>>();
        var runner = Executors.newSingleThreadExecutor();
        try {
            var scan = runner.submit(() -> {
                FeedRefresh.read(List.of(slow, fast), target -> {
                    if (target.equals(fast)) return "meeting";
                    began.countDown();
                    stop.await();
                    throw new FeedReader.FeedException("网页源返回 HTTP 503。", 503);
                }, result -> {
                    results.add(result);
                    first.countDown();
                });
                return null;
            });
            require(began.await(4, TimeUnit.SECONDS) && first.await(4, TimeUnit.SECONDS) && !scan.isDone()
                    && results.size() == 1 && results.get(0).target().equals(fast) && results.get(0).loaded().equals("meeting"),
                    "the healthy source is delivered while the first address is still waiting");
            stop.countDown();
            scan.get(4, TimeUnit.SECONDS);
            require(results.size() == 2 && results.get(1).loaded() == null && results.get(1).problem().contains("503"),
                    "the later failure is limited to its own source");

            var reading = new CountDownLatch(1);
            var cancelled = new CountDownLatch(1);
            var interrupted = runner.submit(() -> {
                FeedRefresh.read(List.of(slow), target -> {
                    reading.countDown();
                    try { new CountDownLatch(1).await(); }
                    finally { cancelled.countDown(); }
                    return "invalid";
                }, result -> { throw new AssertionError("cancelled read delivered"); });
                return null;
            });
            require(reading.await(4, TimeUnit.SECONDS) && interrupted.cancel(true) && cancelled.await(4, TimeUnit.SECONDS),
                    "cancelling the coordinator interrupts the active reader");
            require(fast.matches(rule) && !fast.matches(new Intake.Rule(EnumSet.of(Intake.Source.IMPORT),
                    EnumSet.of(Intake.Kind.HOMEWORK), 24, true, List.of())), "changed source scope rejects late results");
        } finally {
            stop.countDown();
            runner.shutdownNow();
        }
        System.out.println("FeedRefreshCases passed");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
