package app.easyddl.core;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** Compares the two calendars locally. An unreadable class interval cannot establish availability. */
public final class CampusLectures {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private static final int MAX_INPUT = 2 * 1024 * 1024;
    public record Result(List<PastedMessages.Message> free, int overlaps, int unverified) {
        public Result { free = List.copyOf(free); }

        public PastedMessages.Prepared toImport() {
            return toImport(false);
        }
        public PastedMessages.Prepared toImport(boolean humanities) {
            return new PastedMessages.Prepared(Intake.Source.IMPORT, humanities ? "国科大 · 人文讲座" : "国科大 · 科沿三", Intake.Kind.SCHEDULE,
                    true, free, 0, 0);
        }

        public String summary() {
            return "按所提供的课表核对\n可汇入 " + free.size() + " 场 · 撞课 " + overlaps + " 场 · 待核对 " + unverified + " 场";
        }
    }

    public record Check(Result result, boolean timetableAvailable, boolean listingsAvailable) {
        public String status() {
            if (!listingsAvailable) return "学校讲座页面暂时没有返回可核实的内容。";
            if (!timetableAvailable) return result.unverified() == 0 ? "已读取讲座页面，暂时没有读到可核对的场次。个人课表也还没读到。"
                    : "找到了 " + result.unverified() + " 场讲座。个人课表尚未读到，场次先保留待核对。";
            return "已核对课表。可汇入 " + result.free().size() + " 场，撞课 " + result.overlaps() + " 场，待核对 " + result.unverified() + " 场。";
        }
    }

    private record Interval(long start, long end) {
        boolean overlaps(Interval other) { return start < other.end && other.start < end; }
    }

    private CampusLectures() {}

    public static boolean shouldImport(String text) {
        return text.matches("(?s).*(?:汇入|收录|添加|导入).*")
                && !text.matches("(?s).*(?:不要|不用|不必|不需要|不想|无需|别|先不)[^，。！？]{0,8}(?:汇入|收录|添加|导入).*")
                && !text.matches("(?s).*(?:已经汇入|已汇入|已收录).*");
    }

    private static boolean verified(CalendarFeed.Parsed timetable) {
        return timetable.coverage().canCheckAbsences() && timetable.coverage().incompleteSeries().isEmpty()
                && !timetable.entries().isEmpty();
    }

    public static Result compare(String classes, String lectures, long now, ZoneId zone) throws IOException {
        var timetable = read(classes, URI.create(IntakeExamples.CAMPUS_PORTAL), now, zone);
        var listings = read(lectures, URI.create(IntakeExamples.CAMPUS_CALENDAR), now, zone);
        return compare(timetable, listings.entries(), now, zone);
    }

    private static Result compare(CalendarFeed.Parsed timetable, Iterable<FeedReader.Entry> listings, long now, ZoneId zone) {
        var occupied = new ArrayList<Interval>();
        boolean verifiedClasses = timetable != null && verified(timetable);
        for (var entry : timetable == null ? List.<FeedReader.Entry>of() : timetable.entries()) {
            if (entry.feed().article().noticeStatus().sourceClosed()) continue;
            var interval = interval(entry, zone);
            if (interval == null) verifiedClasses = false;
            else occupied.add(interval);
        }
        var free = new ArrayList<PastedMessages.Message>();
        int overlaps = 0;
        int unverified = 0;
        for (var lecture : listings) {
            var article = lecture.feed().article();
            var candidate = article.candidate();
            if (article.noticeStatus().sourceClosed() || candidate.due() != null && candidate.due() < now) continue;
            var interval = interval(lecture, zone);
            if (interval == null || !verifiedClasses || occupied.isEmpty()
                    || Instant.ofEpochMilli(interval.start()).atZone(zone).toLocalDate().isAfter(timetable.coverage().through())) unverified++;
            else if (occupied.stream().anyMatch(interval::overlaps)) overlaps++;
            else free.add(new PastedMessages.Message(lecture.body(), lecture.time(), candidate));
        }
        return new Result(free, overlaps, unverified);
    }

    private static CalendarFeed.Parsed read(String input, URI identity, long now, ZoneId zone) throws IOException {
        byte[] bytes = input.strip().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_INPUT || !CalendarFeed.looksLike(bytes)) {
            throw new IllegalArgumentException("请粘贴完整的 iCalendar 日历文件内容，每份不超过 2 MB。");
        }
        return CalendarFeed.parse(bytes, identity, identity, now, zone, true);
    }

    private static Interval interval(FeedReader.Entry entry, ZoneId zone) {
        var article = entry.feed().article();
        Long start = article.candidate().due();
        if (start == null || article.calendar() != null && article.calendar().day() != null) return null;
        String[] lines = entry.body().split("\\R", 4);
        if (lines.length < 3 || !lines[1].startsWith("开始 ") || !lines[2].startsWith("结束 ")) return null;
        try {
            long end = LocalDateTime.parse(lines[2].substring(3), CLOCK).atZone(zone).toInstant().toEpochMilli();
            return end > start ? new Interval(start, end) : null;
        } catch (DateTimeParseException invalid) { return null; }
    }
}
