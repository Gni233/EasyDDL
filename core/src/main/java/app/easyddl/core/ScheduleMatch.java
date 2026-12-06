package app.easyddl.core;

import java.time.ZoneId;
import java.util.regex.Pattern;

/** Identifies a timed occurrence even when multiple meetings share the same URL. */
public final class ScheduleMatch {
    private static final String MEETING = "会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试";
    private static final Pattern SUBJECT = Pattern.compile(MEETING);
    private static final Pattern ANNOUNCED_START = Pattern.compile("^(?:(?:(?:" + MEETING + "|活动)(?:的)?)?"
            + "(?:开始|召开|举办|举行)(?:时间|时刻)?|(?:(?:" + MEETING + "|活动)(?:的)?)?时间)[:\\s]+(.+)$");
    private static final Pattern UNCONFIRMED = Pattern.compile("请问|是否|能否|要不要|可以吗|有空吗|暂定|待定|建议|如果|可能|[?？]");
    private static final Pattern OTHER_CLOCK = Pattern.compile("原定|改期|调整|推迟|提前|延期|取消|报名|截止|截至|签到");
    private static final Pattern TIME_RANGE = Pattern.compile("\\s*(?:至|到|~|—|–|(?<=:[0-9]{2})-(?=[0-9]))\\s*");
    private static final Pattern GENERIC = Pattern.compile("(?:本次|近期|下次|本周|每周)?(?:" + MEETING + "|活动|日程)(?:通知|安排)?");
    private static final Pattern LABELLED_SUBJECT = Pattern.compile("^【([^】]{4,72})】");

    private ScheduleMatch() {}

    public record Key(String title, String address, long begins) {}

    static boolean requested(String text) { return SUBJECT.matcher(text).find(); }

    static String headline(String body, String fallback) {
        var label = LABELLED_SUBJECT.matcher(body.stripLeading());
        return label.find() && SUBJECT.matcher(label.group(1)).find() && !GENERIC.matcher(label.group(1)).matches()
                ? label.group(1) : fallback;
    }

    static Long announcedStart(String title, String text, long observedAt, ZoneId zone) {
        return announcedStart(title, text, observedAt, zone, null);
    }

    static Long announcedStart(String title, String text, long observedAt, ZoneId zone, Pattern requiredDate) {
        String name = Intake.normalize(title);
        if (!SUBJECT.matcher(name).find() || OTHER_CLOCK.matcher(name).find() || UNCONFIRMED.matcher(text).find()) return null;
        return start(text, observedAt, zone, requiredDate);
    }

    public static Long start(String body, long observedAt, ZoneId zone) { return start(body, observedAt, zone, null); }

    private static Long start(String body, long observedAt, ZoneId zone, Pattern requiredDate) {
        Long result = null;
        for (String line : Intake.normalize(FeedReader.withoutLinks(body)).split("[\\r\\n,，。；;]+")) {
            var field = ANNOUNCED_START.matcher(line.trim());
            if (!field.matches() || OTHER_CLOCK.matcher(field.group(1)).find() || UNCONFIRMED.matcher(field.group(1)).find()) continue;
            String first = TIME_RANGE.split(field.group(1), 2)[0];
            if (requiredDate != null && !requiredDate.matcher(first).find()) return null;
            Long time = Intake.deadline(first, observedAt, zone);
            if (time == null || result != null && !result.equals(time)) return null;
            result = time;
        }
        return result;
    }

    public static Key key(String title, String link, Long begins) {
        if (begins == null) return null;
        String address = GeneralItems.linkKey(link);
        if (address == null) return null;
        String name = reviewTitle(title);
        return name == null ? null : new Key(name, address, begins);
    }

    static String reviewTitle(String title) {
        String name = Intake.normalize(title).replaceAll("[^\\p{L}\\p{N}]", "")
                .replaceFirst("^关于", "").replaceFirst("(?:的通知|通知|安排)$", "");
        return name.length() < 4 || GENERIC.matcher(name).matches() ? null : name;
    }

    public static boolean original(Key key, String body, String link, long observedAt, ZoneId zone) {
        return key.equals(key(headline(body, Intake.itemTitle(body)), link, start(body, observedAt, zone)));
    }

    public static String publication(String origin, String body) {
        if (!origin.endsWith(AnnouncementDetails.SCHEDULE_SUFFIX)) return null;
        String[] lines = body.split("[\\r\\n]+", 3);
        if (lines.length < 2) return null;
        return publicationKey(lines[0], lines[1]);
    }

    public static String previewPublication(String body, String link) {
        return publicationKey(body.split("[\\r\\n]+", 2)[0], link);
    }

    public static boolean samePublication(String proof, boolean confirmed, String origin, String body, String link) {
        return proof != null && (proof.equals(publication(origin, body)) || confirmed && proof.equals(previewPublication(body, link)));
    }

    private static String publicationKey(String title, String address) {
        String page = GeneralItems.linkKey(address);
        return page == null ? null : page + '\n' + Intake.normalize(title);
    }
}
