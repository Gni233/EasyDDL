package app.luohui.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

public final class UcasLecturePortal {
    public static final String ORIGIN = "https://jwxk.ucas.ac.cn";
    public static final String SCHEDULE = ORIGIN + "/course/personSchedule";
    public static final String LOGIN = "https://sep.ucas.ac.cn/portal/site/226/821";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern DATE = Pattern.compile("(20\\d{2})[-/年](\\d{1,2})[-/月](\\d{1,2})日?");
    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)([01]?\\d|2[0-3])[:：]([0-5]\\d)");
    private static final Pattern SECTION = Pattern.compile("^(?:第\\s*)?(\\d{1,2})(?:\\s*节)?$");
    private static final Pattern THIRD = Pattern.compile("(?:科沿[三3]|(?:系列|科学前沿)?讲座\\s*[（(【]?(?:III|Ⅲ|3|三)(?![0-9IV]))",
            Pattern.CASE_INSENSITIVE);
    // Use the union of the two campus teaching periods when the weekly grid omits the campus.
    private static final String[] START = {"08:00", "08:50", "10:00", "10:50", "13:30", "14:20", "15:10", "16:10",
            "18:10", "19:00", "20:00", "20:50"};
    private static final String[] END = {"09:20", "10:10", "11:20", "12:10", "14:20", "15:10", "16:20", "17:10",
            "19:00", "19:50", "21:00", "21:50"};
    private static final String WEEK = "一二三四五六日";

    public record Page(String schedule, String lectures) {}
    private record Slot(int weekday, LocalTime from, LocalTime to) {}

    private UcasLecturePortal() {}

    public static boolean humanities(String text) { return text.contains("人文讲座"); }

    public static String lectures(boolean humanities) {
        return ORIGIN + (humanities ? "/subject/humanityLecture" : "/subject/lecture");
    }

    public static boolean selectionSite(String address) {
        if (!trusted(address)) return false;
        String host = java.net.URI.create(address).getHost();
        return host.equals("jwxk.ucas.ac.cn") || host.equals("xkcts.ucas.ac.cn") || host.equals("xkgo.ucas.ac.cn");
    }

    public static String onSite(String address, String destination) {
        return selectionSite(address) ? java.net.URI.create(address).resolve(java.net.URI.create(destination).getPath()).toString() : destination;
    }

    public static boolean samePath(String address, String target) {
        return selectionSite(address) && java.net.URI.create(address).getPath().equals(java.net.URI.create(target).getPath());
    }

    public static boolean trusted(String address) {
        try {
            var uri = java.net.URI.create(address);
            String host = uri.getHost();
            return host != null && "https".equalsIgnoreCase(uri.getScheme()) && uri.getRawUserInfo() == null
                    && (host.equals("jwxk.ucas.ac.cn") || host.equals("xkcts.ucas.ac.cn") || host.equals("xkgo.ucas.ac.cn")
                    || host.equals("sep.ucas.ac.cn") || host.equals("sep.ucas.edu.cn")
                    || host.equals("passport.ucas.ac.cn") || host.equals("pass.ucas.ac.cn") || host.equals("passport.escience.cn"));
        } catch (IllegalArgumentException invalid) { return false; }
    }

    public static CampusLectures.Check compare(Page pages, String request, long now) {
        boolean human = humanities(request);
        boolean onlyThird = !human && (request.contains("科沿") || THIRD.matcher(request).find());
        var slots = slots(Jsoup.parseBodyFragment(pages.schedule()));
        var candidates = new LinkedHashMap<String, PastedMessages.Message>();
        int uncertain = 0, potentialConflicts = 0;
        boolean read = false;
        for (var table : Jsoup.parseBodyFragment(pages.lectures()).select("table")) {
            var rows = table.select("tr");
            for (var header : rows) {
                var labels = header.select("> th, > td").eachText();
                int title = column(labels, "(?:讲座|报告)?(?:名称|题[目名]|标题)|讲座内容");
                if (title < 0) title = column(labels, "(?:讲座|报告)?(?:主题|专题)");
                int time = column(labels, "(?:讲座|报告|开讲|活动|举办|开课|上课)?(?:开始|起止)?(?:时间|日期)");
                int ending = column(labels, "(?:讲座|报告|活动)?结束时间");
                if (title < 0 || time < 0) continue;
                read = true;
                for (var row : rows.subList(rows.indexOf(header) + 1, rows.size())) {
                    var cells = row.select("> td");
                    if (cells.size() <= Math.max(title, time)) continue;
                    String name = cells.get(title).text().strip();
                    if (name.isEmpty() || onlyThird && !THIRD.matcher(row.text()).find()) continue;
                    String shownTime = cells.get(time).text();
                    var start = time(shownTime, null);
                    if (start == null) { uncertain++; continue; }
                    long at = start.atZone(ZONE).toInstant().toEpochMilli();
                    if (at < now) continue;
                    var end = endTime(shownTime, ending < 0 || ending >= cells.size() ? "" : cells.get(ending).text(), start);
                    if (end == null || !end.toLocalDate().equals(start.toLocalDate()) || !end.isAfter(start) || slots == null) {
                        uncertain++;
                        continue;
                    }
                    if (slots.stream().anyMatch(slot -> slot.weekday() == start.getDayOfWeek().getValue()
                            && start.toLocalTime().isBefore(slot.to()) && slot.from().isBefore(end.toLocalTime()))) {
                        // The page shows a term grid. A class might be off during this particular week.
                        potentialConflicts++;
                        continue;
                    }
                    String link = lectures(human);
                    String body = name + "\n开始 " + start.toString().replace('T', ' ') + "\n结束 " + end.toString().replace('T', ' ')
                            + "\n" + row.text();
                    var candidate = new Intake.Candidate(Intake.Kind.SCHEDULE, name, null, null, at, false);
                    body += "\n" + link;
                    candidates.putIfAbsent(name + "\n" + at, new PastedMessages.Message(body, at, candidate));
                }
                break;
            }
        }
        return new CampusLectures.Check(new CampusLectures.Result(new ArrayList<>(candidates.values()), 0,
                uncertain + potentialConflicts), slots != null, read);
    }

    private static List<Slot> slots(Element page) {
        for (var table : page.select("table")) {
            int[] map = null;
            boolean[] sections = new boolean[START.length];
            var result = new ArrayList<Slot>();
            for (var row : table.select("tr")) {
                var cells = row.select("> th, > td");
                if (cells.isEmpty()) continue;
                if (map == null) {
                    var days = cells.eachText().stream().mapToInt(UcasLecturePortal::weekday).toArray();
                    if (java.util.Arrays.stream(days).distinct().filter(day -> day > 0).count() == 7) map = days;
                    continue;
                }
                var index = SECTION.matcher(cells.first().text().strip());
                if (!index.matches()) continue;
                int section = Integer.parseInt(index.group(1)) - 1;
                if (section < 0 || section >= START.length || cells.size() != map.length) return null;
                sections[section] = true;
                for (int cell = 0; cell < map.length; cell++) {
                    if (map[cell] > 0 && !cells.get(cell).text().isBlank()) {
                        result.add(new Slot(map[cell], LocalTime.parse(START[section]), LocalTime.parse(END[section])));
                    }
                }
            }
            // A clipped grid or unrecognized span cannot prove that another time is free.
            if (map != null) {
                for (boolean found : sections) if (!found) return null;
                return result;
            }
        }
        return null;
    }

    private static int weekday(String text) {
        String name = text.strip().replace("星期", "").replace("周", "").replace('天', '日');
        return name.length() == 1 && (text.startsWith("周") || text.startsWith("星期")) ? WEEK.indexOf(name) + 1 : 0;
    }

    private static int column(List<String> labels, String pattern) {
        for (int index = 0; index < labels.size(); index++) {
            if (labels.get(index).replace(" ", "").matches(pattern)) return index;
        }
        return -1;
    }

    private static LocalDateTime time(String text, LocalDate fallback) {
        var date = DATE.matcher(text);
        var clock = CLOCK.matcher(text);
        try {
            LocalDate day = date.find() ? LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)),
                    Integer.parseInt(date.group(3))) : fallback;
            if (day == null || !clock.find()) return null;
            return day.atTime(Integer.parseInt(clock.group(1)), Integer.parseInt(clock.group(2)));
        } catch (java.time.DateTimeException invalid) { return null; }
    }

    private static LocalDateTime endTime(String combined, String separate, LocalDateTime start) {
        if (!separate.isBlank()) return time(separate, start.toLocalDate());
        var bounds = combined.split("\\s*(?:[~～至–—]|(?<=:\\d{2})-+)\\s*", 2);
        return bounds.length == 2 ? time(bounds[1], start.toLocalDate()) : null;
    }
}
