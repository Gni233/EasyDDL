package app.luohui.core;

import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class WebMeetingCases {
    public static final String FEED = "https://notices.example.test/meetings.xml";
    public static final String PAGE = "https://notices.example.test/meetings/project-review.html";
    public static final String TITLE = "科研项目周会";
    public static final String JOIN = ScheduleReconciliationCases.LINK;
    public static final String SIGNUP = "https://notices.example.test/registration/review-2";

    public static void main(String[] args) throws Exception {
        var zone = ZoneId.systemDefault();
        long published = Instant.parse("2026-11-29T12:00:00Z").toEpochMilli();
        var day = LocalDate.of(2026, 12, 2);
        var requests = new ArrayList<String>();
        var rule = rule(true);
        var first = load(rule, day, published, 0, Map.of(), requests);
        var initial = item(first, Intake.Kind.SCHEDULE);
        var signup = item(first, Intake.Kind.EVENT);
        require(first.entries().size() == 2 && requests.equals(List.of(FEED, PAGE))
                && JOIN.equals(initial.feed().article().candidate().link()) && SIGNUP.equals(signup.feed().article().signup()), "read one public article for two distinct actions");
        require(initial.feed().article().candidate().due().equals(day.atTime(14, 0).atZone(zone).toInstant().toEpochMilli())
                && signup.feed().article().candidate().due().equals(day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()), "keep both clocks independent");
        var cached = load(rule, day, published, 0, first.articleChecks(), new ArrayList<>());
        require(cached.entries().isEmpty(), "a cached teaser does not create an extra reference item");
        var moved = item(load(rule, day, published, 1, first.articleChecks(), new ArrayList<>()), Intake.Kind.SCHEDULE);
        var before = apply(null, initial, published);
        var after = apply(before, moved, published);
        require(after.due() > before.due() && after.state().status() == GeneralItems.Status.RESCHEDULED && initial.feed().reference().equals(moved.feed().reference()),
                "verified publisher revision updates the same original");
        require(apply(after, initial, published).equals(after), "an old article cannot undo a newer timing decision");
        var cancel = item(load(rule, day, published, 2, Map.of(), new ArrayList<>()), Intake.Kind.SCHEDULE);
        require(apply(after, cancel, published).state().status() == GeneralItems.Status.CANCELLED, "an explicit cancellation closes the matched meeting");
        var scheduleOnly = rule(false);
        require(!AnnouncementHistory.Scope.forFeed(scheduleOnly, FEED).calendarOnly()
                && load(scheduleOnly, day, published, 0, Map.of(), new ArrayList<>()).entries().size() == 1, "ordinary sites can be filtered to schedules only");
        require(item(inspect(scheduleOnly, day, published, 0, Map.of(), new ArrayList<>(), true, false), Intake.Kind.SCHEDULE)
                .feed().article().candidate().due().equals(initial.feed().article().candidate().due()),
                "a dated plain HTML list gives the same schedule detail as RSS");
        require(inspect(rule, day, published, 0, Map.of(), new ArrayList<>(), false, true).entries().size() == 2,
                "a timed feed preview does not duplicate its confirmed body");
        String encoded = ModelRules.encodeWebScopes(scheduleOnly);
        var legacy = new org.json.JSONObject(encoded);
        legacy.getJSONObject(FEED).remove("calendar");
        require(!ModelRules.decodeWebScopes(encoded).get(FEED).calendar() && ModelRules.decodeWebScopes(legacy.toString()).get(FEED).calendar(),
                "old schedule-only persisted scopes retain their calendar mode while new websites retain theirs");
        var calendar = ScheduleReconciliationCases.event("meeting-authority", day, 16, 1, published, zone, false);
        require(apply(apply(after, calendar, published), cancel, published).state().calendar() != null,
                "a website update cannot replace calendar authority after adoption");
        System.out.println("PASS meeting article extraction, signup clock, scoped RSS, publisher edits, cancellation and calendar priority");
    }

    public static Intake.Rule rule(boolean signup) {
        var kinds = signup ? EnumSet.of(Intake.Kind.SCHEDULE, Intake.Kind.EVENT, Intake.Kind.REFERENCE) : EnumSet.of(Intake.Kind.SCHEDULE);
        var base = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT), kinds, 24, true, List.of());
        return base.withWebScopes(Map.of(FEED, new Intake.Scope(kinds, List.of())));
    }

    public static FeedDiscovery.Loaded load(Intake.Rule rule, LocalDate day, long published, int phase, Map<String, Long> checks, List<String> requests) throws Exception {
        return inspect(rule, day, published, phase, checks, requests, false, false);
    }

    private static FeedDiscovery.Loaded inspect(Intake.Rule rule, LocalDate day, long published, int phase, Map<String, Long> checks,
                                                List<String> requests, boolean htmlList, boolean timedPreview) throws Exception {
        final String heading = "关于" + TITLE + "的通知";
        String rss = "<rss version='2.0'><channel><title>项目公告</title><item><guid>project-review</guid><title>" + heading + "</title>"
                + "<link>" + PAGE + "</link><pubDate>" + Instant.ofEpochMilli(published) + "</pubDate><description>"
                + (timedPreview ? "会议时间：" + day + " 14:00" : "完整安排请查看公告。") + "</description></item></channel></rss>";
        String listingTime = "<time datetime='" + Instant.ofEpochMilli(published) + "'>" + day.minusDays(2) + "</time>";
        String list = "<html><head><title>项目公告</title></head><body><main><ul><li><a href='" + PAGE + "'>" + heading + "</a>"
                + listingTime + "</li><li><a href='/notices/resources.html'>项目组资料索引</a>" + listingTime + "</li></ul></main></body></html>";
        long edited = published + phase * 7_200_000L;
        String detail = "<html><head><meta property='article:modified_time' content='" + Instant.ofEpochMilli(edited) + "'></head><body><article><h1>"
                + heading + "</h1><p>请项目组成员围绕当前进度准备详细议程和技术讨论材料。</p>"
                + (phase == 2 ? "<p>本次会议已取消。</p>" : "<p>会议时间：" + day + " " + (phase == 1 ? "16:00" : "14:00") + "</p>")
                + "<p>报名截止时间：" + day + " 09:00。</p><p><a href='" + SIGNUP + "'>报名入口</a></p>"
                + "<p><a href='" + JOIN + "'>加入会议</a></p></article></body></html>";
        return FeedDiscovery.load(FEED, (FeedChecks.Route) null, null, AnnouncementHistory.Scope.forFeed(rule, FEED), checks,
                edited + 1000, null, address -> {
                    requests.add(address.toString());
                    if (!Set.of(FEED, PAGE).contains(address.toString())) throw new AssertionError("Unexpected external address " + address);
                    boolean article = address.toString().equals(PAGE);
                    return fixture(address, article ? detail : htmlList ? list : rss,
                            article || htmlList ? "text/html; charset=utf-8" : "application/rss+xml");
                });
    }

    public static FeedReader.Entry item(FeedDiscovery.Loaded loaded, Intake.Kind kind) {
        return loaded.entries().stream().filter(entry -> entry.feed() != null && entry.feed().article() != null
                && entry.feed().article().candidate().kind() == kind).findFirst().orElseThrow();
    }

    private static GeneralItems.Item apply(GeneralItems.Item earlier, FeedReader.Entry entry, long now) {
        return GeneralItems.apply(earlier, entry.feed().article().candidate(), entry.body(), entry.feed(), entry.time(), now).item();
    }

    private static HttpURLConnection fixture(URI address, String payload, String type) throws java.io.IOException {
        return new HttpURLConnection(address.toURL()) {
            @Override public int getResponseCode() { return 200; }
            @Override public String getContentType() { return type; }
            @Override public ByteArrayInputStream getInputStream() { return new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)); }
            @Override public void disconnect() {}
            @Override public void connect() {}
            @Override public boolean usingProxy() { return false; }
        };
    }

    private static void require(boolean okay, String detail) { if (!okay) throw new AssertionError(detail); }
}
