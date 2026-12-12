package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public final class SourceStatisticsCases {
    private static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");
    private static final SourceStatistics.Health HEALTHY = SourceStatistics.Health.HEALTHY;
    private static final long NOW = time("2026-12-02T16:15:00Z"); // Dec 3 in the UI.
    private static final long SUNDAY = time("2026-11-29T15:59:59Z");
    private static final long MONDAY = time("2026-11-29T16:00:00Z");
    private static final long THURSDAY = time("2026-12-02T16:00:00Z");

    public static void main(String[] args) {
        countsFollowLocalCalendarAndStableIdentities();
        healthDoesNotDependOnNewIntake();
        unknownHistoryRemainsVisible();
        daylightSavingDoesNotShiftTheDays();
        healthTermsMatchBothPlatforms();
        statusReportsOnlyConfiguredAndVerifiedSources();
        System.out.println("PASS source statistics: real intake dates, deduplication, honest coverage, automatic health and local calendar");
    }

    private static void countsFollowLocalCalendarAndStableIdentities() {
        var connections = List.of(connection("course"), connection("chat"));
        var originals = List.of(
                original("same-as-sunday", "chat", SUNDAY), original("same-as-sunday", "chat", MONDAY),
                original("first-on-monday", "course", MONDAY), original("first-on-monday", "course", NOW),
                original("first-on-monday", "chat", NOW), original("today", "course", THURSDAY),
                original("unlisted-accepted", "unlisted", NOW), original("unknown", "course", 0),
                original("future", "course", NOW + 1));
        var newItems = List.of(
                item("canonical-older", SUNDAY), item("canonical-older", THURSDAY),
                item("canonical-new", NOW), item("canonical-new", MONDAY),
                item("today-new", THURSDAY), item("unknown", 0), item("future", NOW + 1));

        var summary = SourceStatistics.compute(NOW, CHINA, MONDAY, connections, originals, newItems);
        require(summary.today().equals(LocalDate.of(2026, 12, 3)) && summary.weekStarted().equals(LocalDate.of(2026, 11, 30)),
                "Monday midnight belongs to the new week even when it is still Sunday UTC");
        require(summary.weekOriginals() == 3 && summary.weekNewItems() == 2 && summary.weekCoverageComplete(),
                "deduplicate global originals and merged item births by earliest known intake");
        var course = summary.sources().get("course");
        var chat = summary.sources().get("chat");
        require(course.days().size() == 7 && course.days().getFirst().date().equals(LocalDate.of(2026, 11, 27))
                && course.days().getLast().date().equals(summary.today()), "history includes seven local days ending today");
        require(course.totalOriginals() == 2 && course.days().get(3).originals() == 1 && course.days().getLast().originals() == 1,
                "an original replay is credited to its first day for the source");
        require(chat.totalOriginals() == 2 && chat.days().get(2).originals() == 1 && chat.days().getLast().originals() == 1,
                "per-source acquisition remains visible while the overview counts the shared original only once");
    }

    private static void healthDoesNotDependOnNewIntake() {
        var active = connection("active");
        var paused = new SourceStatistics.Connection("paused", true, true, false, SourceStatistics.Health.PAUSED, MONDAY, MONDAY, true);
        var manual = new SourceStatistics.Connection("manual", true, true, false, HEALTHY, MONDAY, MONDAY, true);
        var newScope = new SourceStatistics.Connection("old-scope", true, true, true, HEALTHY, MONDAY, MONDAY, false);
        var problem = new SourceStatistics.Connection("failed", true, true, true, SourceStatistics.Health.ATTENTION, NOW, MONDAY, true);
        var newerAttempt = new SourceStatistics.Connection("newer-attempt", true, true, true, HEALTHY, NOW, MONDAY, true);
        var unchecked = new SourceStatistics.Connection("unknown", true, true, true, HEALTHY, 0, 0, true);
        var disconnected = new SourceStatistics.Connection("configured-only", true, false, true, SourceStatistics.Health.UNKNOWN, 0, 0, false);
        var unconfigured = new SourceStatistics.Connection("setup", false, false, false, SourceStatistics.Health.UNKNOWN, 0, 0, false);
        var clockSkew = new SourceStatistics.Connection("future", true, true, true, HEALTHY, NOW, NOW + 1, true);
        var sources = List.of(active, paused, manual, newScope, problem, newerAttempt, unchecked, disconnected, unconfigured, clockSkew, active);
        var summary = SourceStatistics.compute(NOW, CHINA, MONDAY, sources, List.of(), List.of());
        require(summary.configuredCount() == 9 && summary.connectedCount() == 8 && summary.automaticHealthyCount() == 1,
                "configured, connected, paused, successfully automated and unknown stay distinct");
        require(summary.weekOriginals() == 0 && summary.weekNewItems() == 0 && summary.sources().get("active").automaticHealthy(),
                "zero new originals does not mean a healthy source has failed");
        require(!summary.sources().get("failed").automaticHealthy()
                && summary.sources().get("failed").connection().lastSuccessAt() == MONDAY
                && summary.sources().get("failed").connection().lastAttemptAt() == NOW,
                "last successful check and newest failed attempt remain independently visible");
    }

    private static void unknownHistoryRemainsVisible() {
        var source = connection("course");
        var unknown = SourceStatistics.compute(NOW, CHINA, 0, List.of(source),
                List.of(original("legacy", "course", 0)), List.of(item("legacy-item", 0)));
        require(!unknown.weekCoverageComplete() && unknown.weekOriginals() == 0
                && unknown.sources().get("course").days().stream().noneMatch(SourceStatistics.Day::coverageComplete),
                "unknown old intake cannot create an invented zero-coverage claim");
        var partial = SourceStatistics.compute(NOW, CHINA, THURSDAY, List.of(source),
                List.of(original("new", "course", NOW)), List.of());
        var days = partial.sources().get("course").days();
        require(!partial.weekCoverageComplete() && partial.weekOriginals() == 1
                && !days.get(5).coverageComplete() && days.getLast().coverageComplete(), "tracking can be partial for the week but complete today");
    }

    private static void daylightSavingDoesNotShiftTheDays() {
        var zone = ZoneId.of("America/New_York");
        long afterFall = time("2026-11-02T05:05:00Z");
        var repeatedHour = List.of(original("early", "course", time("2026-11-01T05:30:00Z")),
                original("late", "course", time("2026-11-01T06:30:00Z")),
                original("monday", "course", time("2026-11-02T05:00:00Z")));
        var summary = SourceStatistics.compute(afterFall, zone, time("2026-10-25T04:00:00Z"),
                List.of(connection("course")), repeatedHour, List.of());
        require(summary.weekOriginals() == 1 && summary.sources().get("course").days().get(5).originals() == 2
                && summary.sources().get("course").days().getLast().originals() == 1,
                "both occurrences of the repeated local hour remain in Sunday's count");
    }

    private static void healthTermsMatchBothPlatforms() {
        require(SourceStatistics.Health.HEALTHY.label.equals("正常")
                        && SourceStatistics.Health.CHECKING.label.equals("检查中")
                        && SourceStatistics.Health.ATTENTION.label.equals("需处理")
                        && SourceStatistics.Health.PAUSED.label.equals("已暂停")
                        && SourceStatistics.Health.UNKNOWN.label.equals("待检查"),
                "both platforms share one state word per health");
    }

    private static void statusReportsOnlyConfiguredAndVerifiedSources() {
        var unconfigured = new SourceStatistics.NamedConnection("微信",
                new SourceStatistics.Connection("chat", false, false, false, SourceStatistics.Health.UNKNOWN, 0, 0, false));
        require(SourceStatistics.brief(NOW, List.of(unconfigured)).startsWith("还没有设置"), "no phantom setup");
        var ok = new SourceStatistics.NamedConnection("校历", connection("feed"));
        var expired = new SourceStatistics.NamedConnection("课程",
                new SourceStatistics.Connection("course", true, false, true, SourceStatistics.Health.ATTENTION, NOW, MONDAY, false));
        var paused = new SourceStatistics.NamedConnection("QQ",
                new SourceStatistics.Connection("qq", true, false, false, SourceStatistics.Health.PAUSED, MONDAY, MONDAY, true));
        var partial = new SourceStatistics.NamedConnection("网页",
                new SourceStatistics.Connection("web", true, true, true, HEALTHY, MONDAY, MONDAY, false));
        var manual = new SourceStatistics.NamedConnection("群聊",
                new SourceStatistics.Connection("named", true, true, false, SourceStatistics.Health.UNKNOWN, MONDAY, MONDAY, true));
        var busy = new SourceStatistics.NamedConnection("日历",
                new SourceStatistics.Connection("ics", true, true, true, SourceStatistics.Health.CHECKING, NOW, MONDAY, false));
        String result = SourceStatistics.brief(NOW, List.of(ok, unconfigured, partial, paused, manual, busy, expired, ok));
        require(result.equals("课程需处理。\nQQ已暂停。\n日历检查中。\n网页待检查。\n校历自动汇入正常。\n群聊按需检查。"), result);
    }

    private static SourceStatistics.Connection connection(String key) {
        return new SourceStatistics.Connection(key, true, true, true, HEALTHY, MONDAY, MONDAY, true);
    }

    private static SourceStatistics.Original original(String identity, String source, long at) {
        return new SourceStatistics.Original(identity, source, at);
    }

    private static SourceStatistics.NewItem item(String identity, long at) { return new SourceStatistics.NewItem(identity, at); }
    private static long time(String iso) { return Instant.parse(iso).toEpochMilli(); }
    private static void require(boolean condition, String description) { if (!condition) throw new AssertionError(description); }
}
