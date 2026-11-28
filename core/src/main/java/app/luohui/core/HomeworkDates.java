package app.luohui.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

public final class HomeworkDates {
    private static final String CALENDAR = "(?:\\d{4}[ \\t]*[年./-][ \\t]*)?\\d{1,2}[ \\t]*[月./-][ \\t]*\\d{1,2}(?!\\d)[ \\t]*[日号]?";
    private static final String OPTIONAL_CLOCK = "(?:[ \\t]*(?:t[ \\t]*)?" + Intake.CLOCK_TEXT + ")?";
    private static final String STAMP = CALENDAR + OPTIONAL_CLOCK;
    private static final Pattern LIST = Pattern.compile("^\\s*截止时间\\s+(" + STAMP + ")\\s*$", Pattern.MULTILINE);
    private static final Pattern CUTOFF = Pattern.compile("(?:截止|截至|结束)(?:时间|日期)?\\s*(?:为|至|到)?\\s*:?\\s*(" + STAMP + ")");
    private static final Pattern WINDOW = Pattern.compile("(?:作答|提交|开放)(?:时间|日期)\\s*:?\\s*" + STAMP
            + "\\s*(?:至|到|[~～–—])\\s*(" + STAMP + ")");
    private static final Pattern COUNTDOWN = Pattern.compile("^\\s*剩余\\s*(?:时间\\s*[:：]?\\s*)?"
            + "(?:(\\d{1,3})\\s*(?:天|日)\\s*)?(?:(\\d{1,4})\\s*(?:个\\s*)?小时\\s*)?"
            + "(?:(\\d{1,4})\\s*分钟\\s*)?(?:(\\d{1,2})\\s*秒\\s*)?\\(抓取时\\)\\s*$");
    static final String DATE_EXPRESSION = CALENDAR + "|(?:[上下本这])?(?:周|星期)[一二三四五六日天]|今天|今晚|明天|明晚|后天";
    private static final String NOTICE_VALUE = "((?:" + DATE_EXPRESSION + ")" + OPTIONAL_CLOCK + ")";
    private static final String NOTICE_DATE = "\\s*(?:是|为|在|至|到)?\\s*:?\\s*" + NOTICE_VALUE;
    private static final Pattern NOTICE = Pattern.compile("(?:截止|截至|到期|最晚)(?:时间|日期)?" + NOTICE_DATE);
    private static final Pattern BEFORE_SUBMISSION = Pattern.compile(NOTICE_VALUE + "[ \\t]*(?:之前|以前|前)[ \\t]*(?:请|须|要)?[ \\t]*"
            + "(?:提交|上交|上传|补交|交作业|交(?=[。；，！？\\s]|$))");
    private static final Pattern UNCLEAR = Pattern.compile("暂定|待定|可能|预计|是否|如果|示例|原定|原先|原来|此前|先前|之前(?:说|通知|发布|定|要求|公布)");
    private static final long MAX_COUNTDOWN = Duration.ofDays(125).toMillis();

    private HomeworkDates() {}

    public record Evidence(String body, long observedAt, ItemRules.Source source) {}

    public record Date(LocalDate day, Long time, boolean approximate) {
        public Long exactTime() { return approximate ? null : time; }
        public Timeline.Point point(ZoneId zone) {
            return time == null ? new Timeline.Point(day, true, "") : new Timeline.Point(day, true,
                    Timeline.point(time, time, zone).time(), approximate);
        }

        public long order(ZoneId zone) {
            return time == null ? day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1 : time;
        }
    }

    public static Long exactTime(Long stored, Date recovered) {
        return stored != null || recovered == null ? stored : recovered.exactTime();
    }

    public static Date resolve(Collection<Evidence> evidence, String overview, long updated, ZoneId zone,
                               Collection<ItemRules.DeadlineMarker> markers) {
        Date fromDetail = labeled(overview, updated, zone);
        Date platform = null;
        Date relative = null;
        long lastPlatform = Long.MIN_VALUE;
        long lastRelative = Long.MIN_VALUE;
        Date notice = null;
        boolean conflict = false;
        for (var source : evidence) {
            if (source.source == ItemRules.Source.CHAOXING) {
                String text = Intake.normalize(source.body());
                int start = text.indexOf('\n');
                if (start < 0) continue;
                var date = read(LIST, text.substring(start), source.observedAt(), zone);
                if (date != null && source.observedAt() >= lastPlatform) {
                    platform = date;
                    lastPlatform = source.observedAt();
                }
                Date clock = countdown(text, source.observedAt(), zone);
                if (clock != null && source.observedAt() >= lastRelative) {
                    relative = clock;
                    lastRelative = source.observedAt();
                }
            } else if (!HomeworkPatterns.question(source.body()) && !UNCLEAR.matcher(source.body()).find()) {
                var date = noticeDate(source, zone, markers);
                if (date == null) continue;
                if (notice == null) notice = date;
                else if (!notice.day.equals(date.day) || notice.time != null && date.time != null && !notice.time.equals(date.time)) conflict = true;
                else if (notice.time == null) notice = date;
            }
        }
        if (platform == null || fromDetail != null && fromDetail.time != null) platform = fromDetail;
        if (platform != null && platform.time != null) return platform;
        Date dateBasis = platform == null ? relative : platform;
        if (dateBasis != null) {
            if (!conflict && notice != null && notice.time != null && dateBasis.day.equals(notice.day)) return notice;
            if (relative != null && dateBasis.day.equals(relative.day)) return relative;
            return dateBasis;
        }
        return conflict ? null : notice;
    }

    private static Date noticeDate(Evidence source, ZoneId zone, Collection<ItemRules.DeadlineMarker> markers) {
        String body = Intake.normalize(source.body);
        var formats = new ArrayList<>(List.of(NOTICE, BEFORE_SUBMISSION));
        for (var marker : markers) if (marker.source() == null || marker.source() == source.source) {
            formats.add(Pattern.compile(Pattern.quote(Intake.normalize(marker.text())) + NOTICE_DATE));
        }
        return read(formats, body, source.observedAt, zone);
    }

    public static Long detailTime(String overview, long observedAt, ZoneId zone) {
        var date = labeled(overview, observedAt, zone);
        return date == null ? null : date.time;
    }

    public static Long listTime(String body, long observedAt, ZoneId zone) {
        String text = Intake.normalize(body);
        int firstLine = text.indexOf('\n');
        var date = firstLine < 0 ? null : read(LIST, text.substring(firstLine), observedAt, zone);
        return date == null ? null : date.time;
    }

    public static String deduplicationText(String body) {
        int tail = body.lastIndexOf('\n');
        return tail >= 0 && COUNTDOWN.matcher(Intake.normalize(body.substring(tail + 1))).matches()
                ? body.substring(0, tail) + "\n倒计时" : body;
    }

    public static boolean newerCountdown(String previous, long previousAt, String incoming, long incomingAt, ZoneId zone) {
        if (incomingAt <= previousAt) return false;
        Date next = countdown(Intake.normalize(incoming), incomingAt, zone);
        if (next == null) return false;
        Date old = countdown(Intake.normalize(previous), previousAt, zone);
        if (old == null) return true;
        if (old.time == null || next.time == null) return !old.day.equals(next.day) || old.time == null && next.time != null;
        return Math.abs(next.time - old.time) > 2 * 60_000L;
    }

    private static Date labeled(String overview, long at, ZoneId zone) {
        if (overview == null || overview.isBlank()) return null;
        String text = Intake.normalize(overview);
        Date date = read(CUTOFF, text, at, zone);
        return date == null ? read(WINDOW, text, at, zone) : date;
    }

    private static Date read(Pattern format, String text, long at, ZoneId zone) {
        return read(List.of(format), text, at, zone);
    }

    private static Date read(Collection<Pattern> formats, String text, long at, ZoneId zone) {
        Date result = null;
        for (var format : formats) {
            var match = format.matcher(text);
            while (match.find()) {
                String value = match.group(1).replace('t', ' ');
                var day = Intake.deadlineDay(value, at, zone);
                if (day == null) continue;
                var time = Intake.deadline(value, at, zone);
                var date = time == null ? new Date(day, null, false) : fromTime(time, false, zone);
                if (result != null && (!result.day.equals(date.day) || result.time != null && date.time != null && !result.time.equals(date.time))) return null;
                if (result == null || result.time == null) result = date;
            }
        }
        return result;
    }

    public static boolean hasCountdown(String value) {
        return COUNTDOWN.matcher(Intake.normalize(value) + "(抓取时)").matches();
    }

    public static long observedAt(long capture, long received) {
        return capture > 0 && capture <= received && received - capture <= 5 * 60_000L ? capture : received;
    }

    private static Date countdown(String text, long observedAt, ZoneId zone) {
        int last = text.lastIndexOf('\n');
        if (last < 0) return null;
        var match = COUNTDOWN.matcher(text.substring(last + 1));
        if (!match.matches()) return null;
        long millis = Duration.ofDays(unit(match.group(1))).plusHours(unit(match.group(2)))
                .plusMinutes(unit(match.group(3))).plusSeconds(unit(match.group(4))).toMillis();
        if (millis <= 0 || millis > MAX_COUNTDOWN) return null;
        if (match.group(1) != null && match.group(2) == null || match.group(2) != null && match.group(3) == null) {
            return new Date(Instant.ofEpochMilli(observedAt + millis).atZone(zone).toLocalDate(), null, true);
        }
        long estimate = observedAt + millis;
        return fromTime(estimate - Math.floorMod(estimate, 60_000), true, zone);
    }

    private static int unit(String value) { return value == null ? 0 : Integer.parseInt(value); }

    public static Date fromTime(long time, boolean approximate, ZoneId zone) {
        return new Date(Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), time, approximate);
    }
}
