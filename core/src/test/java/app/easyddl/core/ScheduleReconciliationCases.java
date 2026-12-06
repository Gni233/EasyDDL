package app.easyddl.core;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

public final class ScheduleReconciliationCases {
    public static final String TITLE = "科研项目周会";
    public static final String LINK = "https://meeting.example.test/project/room-147";
    public static final String WEB = "https://news.example.test/meetings/updates.xml";
    public static final String CALENDAR = "https://calendar.example.test/team.ics";
    private static final DateTimeFormatter ICAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC);

    public static void main(String[] args) throws Exception {
        var zone = ZoneId.of("Asia/Shanghai");
        long now = Instant.parse("2026-11-30T00:00:00Z").toEpochMilli();
        LocalDate day = LocalDate.of(2026, 12, 1);
        var chat = Intake.parse(Intake.Source.QQ, "项目群", chat(day, 14), now, zone, null);
        var announcement = article(day, 14, now);
        var web = Intake.parse(Intake.Source.IMPORT, announcement.origin(), announcement.body(), now, zone, null);
        require(chat.kind() == Intake.Kind.SCHEDULE && web.kind() == Intake.Kind.SCHEDULE && chat.title().equals(TITLE),
                "confirmed meeting starts are schedules in both chat and website previews");
        var key = ScheduleMatch.key(chat.title(), chat.link(), chat.due());
        require(key != null && key.equals(ScheduleMatch.key(web.title(), web.link(), web.due())), "the notice and calendar can share an occurrence key");
        var next = Intake.parse(Intake.Source.WECHAT, "项目群", chat(day.plusDays(7), 14), now, zone, null);
        require(!key.equals(ScheduleMatch.key(next.title(), next.link(), next.due())), "reusing a meeting room at another time stays separate");
        var registration = Intake.parse(Intake.Source.QQ, "项目群", TITLE + "报名通知\n报名截止时间 " + day + " 12:00\n" + LINK, now, zone, null);
        var speculative = Intake.parse(Intake.Source.QQ, "项目群", chat(day, 14) + "\n时间暂定", now, zone, null);
        require(registration.kind() == Intake.Kind.EVENT && registration.due() < chat.due()
                && (speculative == null || speculative.kind() != Intake.Kind.SCHEDULE), "signup deadlines and unconfirmed proposals do not become starts");
        require(Intake.interpret("只汇入微信里的会议安排", Intake.Rule.defaults()).kinds().equals(Set.of(Intake.Kind.SCHEDULE)),
                "a meeting rule does not require a calendar connector");

        var start = event("meeting-1", day, 14, 1, now, zone, false);
        var move = event("meeting-1", day, 16, 2, now, zone, false);
        var cancel = event("meeting-1", day, 16, 3, now, zone, true);
        var announced = apply(null, chat, null, now, now);
        var verified = apply(announced, start, now);
        var moved = apply(verified, move, now);
        require(moved.due() > verified.due() && moved.state().status() == GeneralItems.Status.RESCHEDULED
                && ScheduleMatch.original(key, start.body(), start.feed().article().candidate().link(), start.time(), zone),
                "calendar changes retain the earlier occurrence as source evidence");
        var cancelled = apply(moved, cancel, now);
        require(cancelled.done() && cancelled.state().status() == GeneralItems.Status.CANCELLED
                && apply(cancelled, chat, null, now + 60_000, now).equals(cancelled), "an old chat copy does not reopen a cancelled meeting");
        System.out.println("PASS typed meeting start, publication and chat identity, shared room separation, and calendar precedence");
    }

    public static String chat(LocalDate day, int hour) {
        return "【" + TITLE + "】\n会议时间：" + day + " " + hour + ":00至" + (hour + 1) + ":00\n" + LINK;
    }

    public static FeedReader.Entry article(LocalDate day, int hour, long now) throws Exception {
        String xml = "<rss version='2.0'><channel><title>项目通知</title><item><title>关于" + TITLE + "的通知</title><description>会议时间："
                + day + " " + hour + ":00</description><link>" + LINK + "?utm_source=notice</link><pubDate>" + Instant.ofEpochMilli(now)
                + "</pubDate></item></channel></rss>";
        return FeedReader.parse(xml.getBytes(StandardCharsets.UTF_8), URI.create(WEB), now).get(0);
    }

    public static FeedReader.Entry event(String id, LocalDate day, int hour, int sequence, long now, ZoneId zone, boolean cancelled) throws Exception {
        String ical = String.join("\r\n", List.of("BEGIN:VCALENDAR", "VERSION:2.0", "X-WR-CALNAME:科研项目日历", "BEGIN:VEVENT", "UID:" + id,
                "SUMMARY:" + TITLE, "SEQUENCE:" + sequence, "DTSTAMP:" + ICAL.format(Instant.ofEpochMilli(now)),
                "DTSTART:" + ICAL.format(day.atTime(hour, 0).atZone(zone).toInstant()), "URL:" + LINK,
                "STATUS:" + (cancelled ? "CANCELLED" : "CONFIRMED"), "END:VEVENT", "END:VCALENDAR", ""));
        var address = URI.create(CALENDAR);
        return CalendarFeed.parse(ical.getBytes(StandardCharsets.UTF_8), address, address, now, zone, true).entries().get(0);
    }

    private static GeneralItems.Item apply(GeneralItems.Item item, FeedReader.Entry entry, long now) {
        return GeneralItems.apply(item, entry.feed().article().candidate(), entry.body(), entry.feed(), entry.time(), now).item();
    }

    private static GeneralItems.Item apply(GeneralItems.Item item, Intake.Candidate notice, GeneralItems.Feed feed, long time, long now) {
        return GeneralItems.apply(item, notice, "", feed, time, now).item();
    }

    private static void require(boolean okay, String description) { if (!okay) throw new AssertionError(description); }
}
