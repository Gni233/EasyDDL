package app.easyddl.core;

import app.easyddl.core.harness.Proposal;
import app.easyddl.core.harness.Tool;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Comparator;
import java.time.format.DateTimeFormatter;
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
    public static final String TOOL_NAME = "query_ucas_lectures";
    public static final String TOOL_HELP = "实时查询国科大选课系统的科学前沿讲座（含科沿三）或人文讲座。这个来源独立于已汇入事项和群聊。"
            + "由应用读取官方讲座页。只有需要核对撞课时才读取个人课表，登录失效由应用提供入口。";
    private static final DateTimeFormatter SHOW_START = DateTimeFormatter.ofPattern("M月d日 HH:mm");
    private static final DateTimeFormatter SHOW_END = DateTimeFormatter.ofPattern("HH:mm");

    public record Page(String schedule, String lectures) {}
    public record Request(String series, boolean checkSchedule, boolean importItems, LocalDate from, LocalDate through,
                          String keyword) implements AgendaAction {
        @Override public Intake.Kind kind() { return Intake.Kind.SCHEDULE; }
        public boolean humanities() { return series.equals("humanities"); }
        public String label() {
            return switch (series) {
                case "science_iii" -> "科沿三讲座";
                case "humanities" -> "人文讲座";
                default -> "科学前沿讲座";
            };
        }
    }
    private record Lecture(String name, LocalDateTime start, LocalDateTime end, String timeText, String location, String detail) {}
    private record Listings(boolean recognized, List<Lecture> lectures) {}
    private record Slot(int weekday, LocalTime from, LocalTime to) {}

    private UcasLecturePortal() {}

    public static boolean humanities(String text) { return text.contains("人文讲座"); }

    public static Request local(String phrase) {
        if (!IntakeExamples.campusLectureRequest(phrase)) return null;
        boolean schedule = phrase.matches("(?s).*(?:课表|撞课|冲突).*");
        String series = humanities(phrase) ? "humanities" : phrase.contains("科沿") || THIRD.matcher(phrase).find() ? "science_iii" : "science";
        return new Request(series, schedule, schedule && CampusLectures.shouldImport(phrase), null, null, "");
    }

    public static JSONObject parameters() throws org.json.JSONException {
        var properties = new JSONObject()
                .put("series", new JSONObject().put("type", "string")
                        .put("enum", new JSONArray(List.of("science_iii", "science", "humanities"))))
                .put("checkSchedule", new JSONObject().put("type", "boolean").put("description", "仅在用户要求核对撞课时设为 true"))
                .put("from", new JSONObject().put("type", "string").put("description", "起始日期 YYYY-MM-DD，可省略"))
                .put("through", new JSONObject().put("type", "string").put("description", "结束日期 YYYY-MM-DD，可省略"))
                .put("keyword", new JSONObject().put("type", "string").put("description", "用户指定的讲座、地点或主讲人关键词，可省略"))
                .put("importItems", new JSONObject().put("type", "boolean").put("description", "仅当用户明确要求汇入不撞课的场次时设为 true"));
        return new JSONObject().put("type", "object").put("properties", properties)
                .put("required", new JSONArray(List.of("series"))).put("additionalProperties", false);
    }

    public static Request request(JSONObject arguments, String instruction) {
        String series = arguments.optString("series");
        if (!List.of("science_iii", "science", "humanities").contains(series)) throw new IllegalArgumentException("请核对讲座类型。");
        LocalDate from = dateArgument(arguments, "from");
        LocalDate through = dateArgument(arguments, "through");
        if (from != null && through != null && from.isAfter(through)) throw new IllegalArgumentException("请核对讲座查询的日期范围。");
        boolean schedule = arguments.optBoolean("checkSchedule");
        String keyword = arguments.optString("keyword").strip();
        return new Request(series, schedule, schedule && arguments.optBoolean("importItems") && CampusLectures.shouldImport(instruction),
                from, through, keyword.length() > 80 ? keyword.substring(0, 80) : keyword);
    }

    public static Tool tool(String instruction) throws org.json.JSONException {
        return new Tool(TOOL_NAME, TOOL_HELP, parameters(), Tool.Mode.PROPOSE, args -> {
            var request = request(args, instruction);
            return Tool.Outcome.propose(new JSONObject(), new Proposal(TOOL_NAME, "查询" + request.label(), args, null, request));
        });
    }

    private static LocalDate dateArgument(JSONObject arguments, String name) {
        String text = arguments.optString(name).strip();
        if (text.isEmpty()) return null;
        try { return LocalDate.parse(text); }
        catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("讲座查询日期应为 YYYY-MM-DD。"); }
    }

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
        return compare(pages, local(request), now);
    }

    public static CampusLectures.Check compare(Page pages, Request request, long now) {
        var slots = slots(Jsoup.parseBodyFragment(pages.schedule()));
        var listing = listings(pages, request, now);
        var selected = new ArrayList<PastedMessages.Message>();
        int uncertain = 0;
        for (var lecture : listing.lectures()) {
            var start = lecture.start();
            var end = lecture.end();
            if (start == null || end == null || !end.toLocalDate().equals(start.toLocalDate()) || !end.isAfter(start) || slots == null
                    || slots.stream().anyMatch(slot -> slot.weekday() == start.getDayOfWeek().getValue()
                    && start.toLocalTime().isBefore(slot.to()) && slot.from().isBefore(end.toLocalTime()))) {
                uncertain++;
                continue;
            }
            long at = start.atZone(ZONE).toInstant().toEpochMilli();
            String body = lecture.name() + "\n开始 " + start.toString().replace('T', ' ') + "\n结束 " + end.toString().replace('T', ' ')
                    + "\n" + lecture.detail() + "\n" + lectures(request.humanities());
            var item = new Intake.Candidate(Intake.Kind.SCHEDULE, lecture.name(), null, null, at, false);
            selected.add(new PastedMessages.Message(body, at, item));
        }
        return new CampusLectures.Check(new CampusLectures.Result(selected, 0, uncertain), slots != null, listing.recognized());
    }

    public static String answer(Page pages, Request request, long now) {
        var data = listings(pages, request, now);
        if (!data.recognized()) return "暂时无法读取国科大选课系统的" + request.label() + "列表。";
        if (data.lectures().isEmpty()) return "国科大选课系统目前没有列出符合条件的" + request.label() + "。";
        var lines = new ArrayList<String>();
        lines.add("国科大选课系统列出 " + data.lectures().size() + " 场" + request.label() + "。");
        lines.add("");
        for (var lecture : data.lectures().stream().limit(12).collect(java.util.stream.Collectors.toList())) {
            String timing = lecture.start() == null ? lecture.timeText().isBlank() ? "时间待公布" : lecture.timeText()
                    : SHOW_START.format(lecture.start()) + (lecture.end() == null ? "" : "–" + SHOW_END.format(lecture.end()));
            lines.add("- " + plain(lecture.name()) + " · " + plain(timing)
                    + (lecture.location().isBlank() ? "" : " · " + plain(lecture.location())));
        }
        if (data.lectures().size() > 12) lines.add("\n已显示前 12 场。");
        return String.join("\n", lines);
    }

    private static String plain(String value) {
        return value.replace("\\", "\\\\").replace("*", "\\*").replace("_", "\\_").replace("`", "\\`").replace("[", "\\[");
    }

    private static Listings listings(Page pages, Request request, long now) {
        var candidates = new LinkedHashMap<String, Lecture>();
        boolean onlyThird = request.series().equals("science_iii");
        boolean read = false;
        for (var table : Jsoup.parseBodyFragment(pages.lectures()).select("table")) {
            var rows = table.select("tr");
            for (var header : rows) {
                var labels = header.select("> th, > td").eachText();
                int title = column(labels, "(?:讲座|报告)?(?:名称|题[目名]|标题)|讲座内容");
                if (title < 0) title = column(labels, "(?:讲座|报告)?(?:主题|专题)");
                int time = column(labels, "(?:讲座|报告|开讲|活动|举办|开课|上课)?(?:开始|起止)?(?:时间|日期)");
                int ending = column(labels, "(?:讲座|报告|活动)?结束时间");
                int location = column(labels, "(?:讲座|报告|活动|举办)?(?:地点|地?址|场地|教室)");
                if (title < 0 || time < 0) continue;
                read = true;
                for (var row : rows.subList(rows.indexOf(header) + 1, rows.size())) {
                    var cells = row.select("> td");
                    if (cells.size() <= Math.max(title, time)) continue;
                    String name = cells.get(title).text().strip();
                    if (name.isEmpty() || onlyThird && !THIRD.matcher(row.text()).find()) continue;
                    if (!request.keyword().isEmpty() && !Intake.normalize(row.text()).contains(Intake.normalize(request.keyword()))) continue;
                    String shownTime = cells.get(time).text();
                    var start = time(shownTime, null);
                    if (!inRange(start, request, now)) continue;
                    var end = start == null ? null : endTime(shownTime, cell(cells, ending), start);
                    candidates.putIfAbsent(name + "\n" + shownTime, new Lecture(name, start, end, shownTime, cell(cells, location), row.text()));
                }
                break;
            }
        }
        var ordered = new ArrayList<>(candidates.values());
        ordered.sort(Comparator.comparing(Lecture::start, Comparator.nullsLast(Comparator.naturalOrder())));
        return new Listings(read, ordered);
    }

    private static String cell(org.jsoup.select.Elements cells, int index) {
        return index < 0 || index >= cells.size() ? "" : cells.get(index).text();
    }

    private static boolean inRange(LocalDateTime start, Request request, long now) {
        if (start == null) return request.from() == null && request.through() == null;
        if (request.from() == null && request.through() == null) return start.atZone(ZONE).toInstant().toEpochMilli() >= now;
        var date = start.toLocalDate();
        return (request.from() == null || !date.isBefore(request.from())) && (request.through() == null || !date.isAfter(request.through()));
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
