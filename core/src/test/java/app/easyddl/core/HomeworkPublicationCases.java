package app.easyddl.core;

import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class HomeworkPublicationCases {
    public static final String FEED = "https://notices.example.edu/updates.xml";
    public static final String PAGE = "https://notices.example.edu/courses/c/assignment-two.html";
    public static final String TITLE = "程序设计第二次作业布置";

    public static void main(String[] args) throws Exception {
        long now = Instant.parse("2026-11-30T12:00:00Z").toEpochMilli();
        String work = work(882, 82);
        var loaded = entries(now, work, null, new ArrayList<>());
        var listing = loaded.get(0);
        var article = loaded.get(1);
        var action = article.feed().article().candidate();
        require(action.kind() == Intake.Kind.HOMEWORK && work.equals(action.link()) && article.body().contains(PAGE),
                "the official action and original public article are both retained");
        var preview = HomeworkMatch.describe(TITLE, PAGE, now,
                List.of(new HomeworkMatch.Original(listing.origin(), listing.body(), PAGE, false, false, true)), HomeworkPatterns.Rules.empty());
        var detail = HomeworkMatch.describe(TITLE, work, now,
                List.of(new HomeworkMatch.Original(article.origin(), article.body(), PAGE, false, false, true)), HomeworkPatterns.Rules.empty());
        require(HomeworkMatch.samePublication(preview, detail) && HomeworkMatch.score(preview, detail) == 85,
                "a detail result updates the same publication despite acquiring a different action address");
        var replaced = HomeworkMatch.describe(TITLE, work(882, 83), now,
                List.of(new HomeworkMatch.Original(listing.origin(), listing.body(), PAGE, false, false, true)), HomeworkPatterns.Rules.empty());
        require(HomeworkMatch.score(replaced, detail) == 0, "one magazine page does not make different formal assignment IDs equivalent");
        var uncertain = entries(now, work, work(882, 83), new ArrayList<>()).get(1);
        require(PAGE.equals(uncertain.feed().article().candidate().link()) && Intake.assignmentLinks(uncertain.body()).isEmpty(),
                "multiple formal actions leave the article as the only entry point");
        var calls = new ArrayList<String>();
        require(entries(now, work, null, calls, Instant.ofEpochMilli(now).minusSeconds(160 * 86400L).toEpochMilli()).size() == 1
                && calls.equals(List.of(FEED)), "articles beyond four months are never visited for homework");
        System.out.println("PASS web homework source, release links, publication identity, competing URLs and four-month scope");
    }

    public static List<FeedReader.Entry> entries(long now, String work, String competing, List<String> visited) throws Exception {
        return entries(now, work, competing, visited, now - 120_000);
    }

    private static List<FeedReader.Entry> entries(long now, String work, String competing, List<String> visited, long published) throws Exception {
        var due = LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).plusDays(4);
        String feed = "<rss version='2.0'><channel><title>课程通知站</title><item><title>" + TITLE + "</title>"
                + "<link>" + PAGE + "</link><guid>course-c-work-two</guid><pubDate>" + Instant.ofEpochMilli(published)
                + "</pubDate><description>本周作业说明</description></item></channel></rss>";
        String html = "<html><body><article><h1>" + TITLE + "</h1><p>请同学们完成程序设计第二次作业，源文件按题目要求命名。</p>"
                + "<p>提交截止时间 " + due + " 18:00。作业要求请查看课程平台。</p><p><a href='" + xml(work) + "'>前往作答</a></p>"
                + (competing == null ? "" : "<p><a href='" + xml(competing) + "'>另一个作业</a></p>")
                + "<nav><a href='" + xml(work(882, 99)) + "'>导航里的其他作业</a></nav></article></body></html>";
        var scope = new AnnouncementHistory.Scope("fixture-homework", true, true, false);
        return FeedDiscovery.load(FEED, (FeedChecks.Route) null, null, scope, Map.of(), now, null, address -> {
            String target = address.toString();
            visited.add(target);
            if (!Set.of(FEED, PAGE).contains(target)) throw new AssertionError("unexpected network request " + target);
            return fixture(address, target.equals(FEED) ? feed : html, target.equals(FEED) ? "application/rss+xml" : "text/html; charset=utf-8");
        }).entries();
    }

    public static String work(int course, int id) {
        return "https://mooc.mooc.ucas.edu.cn/work/task?courseId=" + course + "&clazzId=49&workId=" + id;
    }

    private static String xml(String source) { return source.replace("&", "&amp;"); }

    private static HttpURLConnection fixture(URI address, String content, String type) throws java.io.IOException {
        return new HttpURLConnection(address.toURL()) {
            @Override public int getResponseCode() { return 200; }
            @Override public String getContentType() { return type; }
            @Override public ByteArrayInputStream getInputStream() { return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)); }
            @Override public void disconnect() {}
            @Override public void connect() {}
            @Override public boolean usingProxy() { return false; }
        };
    }

    private static void require(boolean okay, String message) { if (!okay) throw new AssertionError(message); }
}
