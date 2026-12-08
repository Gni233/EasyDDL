package app.easyddl.core;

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
        listingCards(zone, published);
        numberedSignupDeadline(zone, published);
        distinguishNoticeSection(published);
        System.out.println("PASS meeting articles, direct schedule listings, scoped exclusion, publisher edits and calendar priority");
    }

    private static void distinguishNoticeSection(long published) throws Exception {
        String root = "https://faculty.example.org/";
        String notice = root + "index/tzgg.htm";
        String news = root + "index/xwdt.htm";
        String home = "<html><head><title>示例大学商学院</title></head><body><main>"
                + "<a href='" + news + "'>新闻动态</a><a href='" + notice + "'>通知公告</a></main></body></html>";
        String date = "<time datetime='" + Instant.ofEpochMilli(published) + "'>11月24日</time>";
        String items = "<html><head><title>%s - 示例大学商学院</title></head><body><main><ul>"
                + "<li><a href='/info/article.htm'>学术研讨会报名通知</a>" + date + "</li>"
                + "<li><a href='/info/another.htm'>关于技术会议的通知</a>" + date + "</li></ul></main></body></html>";
        var fetched = new ArrayList<String>();
        FeedDiscovery.Connections routes = address -> {
            String path = address.toString();
            fetched.add(path);
            String content = path.equals(root) ? home : path.equals(notice) ? items.formatted("通知公告") : items.formatted("新闻动态");
            return fixture(address, content, "text/html; charset=utf-8");
        };
        var scope = new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("研讨会"));
        var selected = PublicWebSuggestions.candidate("示例大学商学院", root, scope, "跟进示例大学商学院官网通知公告里的研讨会报名");
        require(selected.section() == PublicWebSuggestions.Section.NOTICES
                        && FeedDiscovery.verifyPublic(selected, routes, System.nanoTime() + 5_000_000_000L).equals(notice)
                        && fetched.equals(List.of(root, notice)), "announcement route skips the separate news section");
        fetched.clear();
        var selectedNews = PublicWebSuggestions.candidate("示例大学商学院", root, scope, "跟进示例大学商学院官网新闻动态");
        require(selectedNews.section() == PublicWebSuggestions.Section.NEWS
                        && FeedDiscovery.verifyPublic(selectedNews, routes, System.nanoTime() + 5_000_000_000L).equals(news)
                        && fetched.equals(List.of(root, news)), "an explicit news request can still follow news");
    }

    private static void numberedSignupDeadline(ZoneId zone, long published) {
        String title = "关于举办技术交流研讨会的通知";
        var day = LocalDate.of(2026, 12, 5);
        var listing = new FeedReader.Entry("技术交流公告", title + "\n" + PAGE, published, "listed",
                new GeneralItems.Feed("public-article", "", false), PAGE);
        var candidate = new Intake.Candidate(Intake.Kind.EVENT, title, null, PAGE, null, false);
        String document = "<html><head><title>" + title + "</title></head><body>"
                + "<form name='_newscontent_fromname'><div><h3>" + title + "</h3></div>"
                + "<div id='vsb_content_1104'><div class='v_news_content'><p>请扫码报名参加本次技术交流研讨会。</p>"
                + "<p>（二）报名截止日</p><p>" + day + "</p><p>通过官方公告查看报名方式。</p></div></div></form></body></html>";
        var initial = AnnouncementDetails.read(org.jsoup.Jsoup.parse(document), listing, candidate, zone);
        require(initial != null && initial.feed().article().deadlineDay().equals(day)
                && initial.feed().article().candidate().due() == null && initial.time() == published,
                "a read-only CMS wrapper and numbered two-line cutoff preserve the first day without a clock");
        var initialState = apply(null, initial, published + 1000);
        var dateOnly = new HomeworkDates.Date(day, null, false).point(zone);
        String publishedTitle = "某大学关于举行学术研讨会的通知";
        require(dateOnly.axisCaption(Intake.Kind.EVENT, false, false).equals(Timeline.TIME_PENDING)
                        && dateOnly.recoveredCaption(Intake.Kind.EVENT).equals("报名截止  " + day + "（" + Timeline.TIME_PENDING + "）")
                        && Timeline.previewTitle(Intake.Kind.EVENT, publishedTitle, true).equals("学术研讨会")
                        && Timeline.previewTitle(Intake.Kind.EVENT, publishedTitle, false).equals(publishedTitle),
                "timeline scans the date and topic while the official original remains available");
        var today = day.minusDays(4);
        var oldDay = today.minusDays(12);
        var previous = Timeline.layout(Timeline.days(List.of(dateOnly), List.of(oldDay), today), today, today, 80);
        var moved = new HomeworkDates.Date(day.plusDays(1), null, false).point(zone);
        var refreshed = Timeline.layout(Timeline.days(List.of(moved), List.of(oldDay.minusDays(2), oldDay), today), today, today, 500);
        require(refreshed.scrollAfterChange(previous, 4, 400, true) == 504
                        && refreshed.scrollAfterChange(previous, previous.scrollStart(400, true), 400, true) == refreshed.scrollStart(400, true),
                "background updates preserve a panned historical day and keep defaults at recent dates");
        var legacy = GeneralItems.apply(null, candidate, initial.body(), listing.feed(), published, published).item();
        require(GeneralItems.refreshEventDateEvidence(legacy.state(), initial.feed())
                && !GeneralItems.refreshEventDateEvidence(initialState.state(), initial.feed())
                && apply(legacy, initial, published + 1000).state().deadlineDay().equals(day),
                "the same earlier original can gain its day once without duplicating its evidence");
        var undated = AnnouncementDetails.read(org.jsoup.Jsoup.parse(document.replace(day.toString(), day.plusDays(2).toString())),
                listing, candidate, zone);
        require(apply(initialState, undated, published + 2000).equals(initialState), "an undated edit cannot move the first official day");
        var versioned = document.replace("</head>", "<meta property='article:modified_time' content='"
                + Instant.ofEpochMilli(published + 1000) + "'></head>").replace(day.toString(), day.plusDays(1) + " 20:00");
        var revision = AnnouncementDetails.read(org.jsoup.Jsoup.parse(versioned), listing, candidate, zone, null, published + 2000);
        var revised = apply(initialState, revision, published + 2000);
        require(revised.due().equals(day.plusDays(1).atTime(20, 0).atZone(zone).toInstant().toEpochMilli())
                && revised.state().status() == GeneralItems.Status.RESCHEDULED, "a timestamped publisher edit moves the same event");
        var reminders = ItemRules.local("以后所有报名提前两小时提醒", ItemRules.empty());
        require(reminders.rules().size() == 1 && reminders.rules().get(0).kind() == Intake.Kind.EVENT
                && reminders.rules().get(0).reminderMinutes() == 120 && ReminderSchedule.at(initialState.due(), 120) == null
                && !ItemRules.recognizesLocal("给这些报名提前两小时提醒"),
                "only a persistent category instruction becomes a rule and date-only evidence schedules no reminder");
        require(AnnouncementDetails.read(org.jsoup.Jsoup.parse(document.replace("<form name", "<form action='/register' name")),
                listing, candidate, zone) == null, "a form with a submission endpoint is excluded");
    }

    private static void listingCards(ZoneId zone, long now) throws Exception {
        var week = AgendaQuery.local("未来一周有哪些日程");
        require(week.kinds().equals(Set.of(Intake.Kind.SCHEDULE)) && week.period() == AgendaQuery.Period.NEXT_7_DAYS
                && AgendaQuery.followUp("那接下来一周呢", AgendaQuery.local("这周有哪些日程")).equals(week),
                "natural query and follow-up understand the coming week");
        String site = "https://notices.example.test/";
        var initial = rule(true);
        var proposed = ModelRules.localDraft("汇入 " + site + " 的讲座日程，排除广告、营销", initial).rule();
        require(proposed.forWeb(site).kinds().equals(Set.of(Intake.Kind.SCHEDULE))
                        && proposed.forWeb(site).excludedKeywords().equals(List.of("广告", "营销"))
                        && proposed.forWeb(FEED).equals(initial.forWeb(FEED)) && proposed.excludedKeywords().isEmpty(),
                "natural language sets literal exclusions for only the linked site");
        var snapshot = new InstructionPlan.Snapshot(proposed, List.of(site), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var expanded = InstructionPlan.local("也汇入微信报名", snapshot).prepare().rule();
        require(expanded.usesWeb(site) && expanded.forWeb(site).excludedKeywords().equals(List.of("广告", "营销"))
                        && expanded.forSource(Intake.Source.WECHAT).kinds().equals(Set.of(Intake.Kind.EVENT)),
                "adding a chat source retains the website and its exclusions");
        require(!InstructionPlan.local("只汇入微信报名", snapshot).prepare().rule().usesWeb(site),
                "an explicitly exclusive source replaces the current sources");
        var page = """
                <html><head><title>校园公告</title></head><body><main>
                <ul>
                  <li><span class="event-date"><span>2026.12</span><span>03</span></span>
                    <a href="/lecture/physics">物理前沿讲座</a><span>18:30-20:05 教室 106</span></li>
                  <li><span class="event-date"><span>2026.12</span><span>04</span></span>
                    <a href="/lecture/history">科学史讲座</a><span>13:30-15:00 教室 205</span></li>
                  <li><span class="event-date"><span>2026.12</span><span>05</span></span>
                    <a href="/lecture/ads">广告讲座</a><span>13:30-15:00 教室 205</span></li>
                  <li><span class="event-date">2026.12.06</span>
                    <a href="/lecture/pending">计算机讲座</a><span>13:30-15:00 暂定</span></li>
                  <li><span class="event-date">2026.12.07</span>
                    <a href="/lecture/signup">文学讲座</a><span>13:30-15:00 报名</span></li>
                  <li><span class="event-date">2026.12.08</span>
                    <a href="/lecture/conflict">数学讲座</a><span>13:30-15:00 研究楼</span></li>
                  <li><span class="event-date">2026.12.08</span>
                    <a href="/lecture/conflict">数学讲座</a><span>14:30-16:00 研究楼</span></li>
                </ul>
                <ul>
                  <li><time datetime="2026-11-28">11月28日</time><a href="/notice/materials">材料领取通知</a></li>
                  <li><time datetime="2026-11-29">11月29日</time><a href="/notice/results">竞赛结果通知</a></li>
                </ul>
                </main></body></html>
                """;
        FeedDiscovery.Connections source = address -> fixture(address, page, "text/html; charset=utf-8");
        var scope = AnnouncementHistory.Scope.forFeed(proposed, site);
        var first = FeedDiscovery.load(site, (FeedChecks.Route) null, null, scope, Map.of(), now, null, source);
        var second = FeedDiscovery.load(site, (FeedChecks.Route) null, first.history(), scope,
                first.articleChecks(), now + 60_000, null, source);
        var typed = first.entries().stream().filter(WebMeetingCases::isSchedule).toList();
        require(typed.stream().map(FeedReader.Entry::articleAddress).toList()
                        .equals(List.of(site + "lecture/physics", site + "lecture/history", site + "lecture/ads")),
                "only structurally dated and unambiguous cards produce schedules: " + typed.stream().map(FeedReader.Entry::articleAddress).toList());
        require(typed.stream().filter(entry -> proposed.forWeb(site).accepts(Intake.Source.IMPORT, Intake.Kind.SCHEDULE, entry.origin(), entry.body()))
                .map(FeedReader.Entry::articleAddress).toList().equals(List.of(site + "lecture/physics", site + "lecture/history")),
                "the stored exclusion filters an actual matching schedule");
        var physics = typed.get(0);
        require(physics.feed().article().candidate().due().equals(LocalDate.of(2026, 12, 3).atTime(18, 30).atZone(zone).toInstant().toEpochMilli())
                        && physics.articleAddress().equals(physics.feed().article().candidate().link()) && !GeneralItems.schedulePublication(physics.feed()),
                "use the announced start and preserve its link without publication authority");
        require(first.entries().stream().anyMatch(entry -> entry.articleAddress().endsWith("notice/materials") && !isSchedule(entry))
                        && typed.stream().map(FeedReader.Entry::key).toList().equals(second.entries().stream()
                        .filter(WebMeetingCases::isSchedule).map(FeedReader.Entry::key).toList()), "keep ordinary notices and stable identities on refresh");
        var unscoped = FeedDiscovery.load(site, (FeedChecks.Route) null, null, null, Map.of(), now, null, source);
        require(unscoped.entries().stream().noneMatch(WebMeetingCases::isSchedule), "schedule extraction respects feed scope");
    }

    private static boolean isSchedule(FeedReader.Entry entry) {
        return entry.feed() != null && entry.feed().article() != null && entry.feed().article().candidate().kind() == Intake.Kind.SCHEDULE;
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
