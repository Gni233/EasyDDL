package app.easyddl.core;

import java.nio.file.Files;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

public final class FeedScheduleCases {
    public static void main(String[] args) throws Exception {
        String web = "https://notices.example.org/news.xml";
        String calendar = "https://calendar.example.org/days.ics";
        var sources = List.of(web, calendar);
        var categories = EnumSet.of(Intake.Kind.SCHEDULE);
        var base = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT), categories, 24, true, List.of());
        var rule = base.withWebScopes(Map.of(calendar, new Intake.Scope(categories, List.of(), List.of(), List.of(), true)));
        var site = FeedRefresh.Target.from(rule, web);
        var diary = FeedRefresh.Target.from(rule, calendar);
        long minute = 60_000, now = 2_000_000_000_000L;
        var directory = Files.createTempDirectory("easyddl-feed-schedule-");
        var file = directory.resolve("web-feed-checks.properties");
        try {
            var checks = new FeedChecks(directory);
            require(checks.plan(sources, rule, now).due().equals(sources), "unchecked addresses are eligible");
            checks.record(sources, site, new FeedChecks.Result(web, ""), false, now);
            checks.record(sources, diary, new FeedChecks.Result(calendar, ""), false, now);
            checks.record(sources, diary, new FeedChecks.Result("", "HTTP 503"), true, now + minute);
            checks = new FeedChecks(directory);
            var beforeRetry = checks.plan(sources, rule, now + 2 * minute);
            require(beforeRetry.due().isEmpty() && beforeRetry.nextCheck() == now + 3 * minute,
                    "persist next retry without touching healthy source");
            require(checks.plan(sources, rule, now + 3 * minute).due().equals(List.of(calendar))
                    && checks.describe(sources, rule, String::valueOf).get(1).contains("上次成功"),
                    "only failed calendar retries and its old success is retained");
            checks.record(sources, diary, new FeedChecks.Result("", "HTTP 503"), true, now + 3 * minute);
            require(checks.plan(sources, rule, now + 4 * minute).nextCheck() == now + 7 * minute, "second failure increases the delay");
            var changed = rule.withWebScopes(Map.of(calendar, new Intake.Scope(categories, List.of("项目会"), List.of(), List.of(), true)));
            require(checks.plan(sources, changed, now + 4 * minute).due().equals(List.of(calendar)), "new scope is checked promptly");
            require(checks.plan(List.of(web), rule, now + 4 * minute).due().isEmpty(), "removed address does not retry");
            checks.record(sources, diary, new FeedChecks.Result(calendar, ""), false, now + 7 * minute);
            require(checks.plan(sources, rule, now + 15 * minute).due().equals(List.of(web)), "recovery returns calendar to its regular interval");
            checks.record(sources, diary, new FeedChecks.Result("", "HTTP 503"), true, now + 16 * minute);
            require(checks.plan(List.of(calendar), rule, now + 17 * minute).nextCheck() == now + 18 * minute,
                    "a failure after recovery starts with the first delay");
            for (int i = 0; i < 7; i++) {
                checks.record(sources, diary, new FeedChecks.Result("", "HTTP 503"), true, now + 20 * minute);
            }
            require(checks.plan(List.of(calendar), rule, now + 21 * minute).nextCheck() == now + 80 * minute, "retry delay is capped");
            checks.record(sources, diary, new FeedChecks.Result("", "HTTPS 校验失败"), false, now + 20 * minute);
            require(checks.plan(List.of(calendar), rule, now + 21 * minute).nextCheck() == now + 35 * minute, "nontransient error keeps the ordinary interval");
            checks.record(sources, Map.of(web, new FeedChecks.Result(web, "")), now);
            require(checks.plan(List.of(web), rule, now + minute).due().equals(List.of(web))
                    && checks.describe(List.of(web), rule, String::valueOf).get(0).contains("上次成功"),
                    "legacy check retains evidence and receives its first scheduled due time");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
        System.out.println("FeedScheduleCases passed");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
