package app.easyddl.core;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class CalendarFeed {
    private static final String HEADER = "BEGIN:VCALENDAR";
    private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    static final String ADDRESS_REQUIRED = "请附上日历提供的 HTTPS 地址，例如「汇入日历 https://…/calendar.ics」。";
    static final String SOURCE_NAME = "(?:(?:我的|个人|这个|这份|这些|以下|下列)\\s*)?"
            + "(?:日历(?:里|的|里的)?(?:全部)?(?:日程)?|icalendar(?:日历)?)";
    private static final String REQUEST_END = "\\s*[。！!：:「」]*$";
    private static final Pattern REQUEST = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*)?(?:(?:并且|并|也|同时|另外|然后|再|以及)\\s*)?(?:汇入|接入|同步|跟进|添加|收录)\\s*"
            + "(?:" + SOURCE_NAME + "|日程)" + REQUEST_END);
    private static final Pattern SOURCE = Pattern.compile("^" + SOURCE_NAME + REQUEST_END);
    static final String ADDRESS_PREFIX = "(?:(?:这个|这份|我的)\\s*)?日历(?:的)?(?:共享|订阅)?(?:地址|链接)";
    private static final Pattern ADDRESS_REPLY = Pattern.compile("^" + ADDRESS_PREFIX
            + "\\s*(?:(?:是|为)\\s*)?[:：]?\\s*((?i:https?://).*|)$", Pattern.DOTALL);
    private static final int MAX_OUTPUT = 512;
    private static final int MAX_EXPANSION_DAYS = 60_000;

    private CalendarFeed() {}

    static boolean requested(String instruction) {
        return REQUEST.matcher(Intake.normalize(FeedReader.withoutLinks(instruction))).matches();
    }

    static boolean namedSource(String instruction) {
        return SOURCE.matcher(Intake.normalize(FeedReader.withoutLinks(instruction))).matches();
    }

    static String addressReply(String input) {
        var reply = ADDRESS_REPLY.matcher(input.strip());
        if (reply.matches()) return reply.group(1);
        if (!input.matches("(?i)^https://[^\\s]+$")) return null;
        try {
            String path = FeedReader.address(input).getPath().toLowerCase(Locale.ROOT);
            return path.endsWith(".ics") || path.endsWith(".ical") || path.endsWith(".icalendar") ? input : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    record IntakeRequest(List<String> addresses, boolean needsAddress) {
        IntakeRequest { addresses = List.copyOf(addresses); }
    }

    static boolean looksLike(byte[] bytes) {
        return new String(bytes, 0, Math.min(bytes.length, 128), StandardCharsets.UTF_8).replaceFirst("^\ufeff", "")
                .trim().regionMatches(true, 0, HEADER, 0, HEADER.length());
    }

    private record Property(String name, String parameters, String value) {
        String parameter(String key) {
            var matcher = Pattern.compile("(?:^|;)" + key + "=(?:\"([^\"]+)\"|([^;]+))", Pattern.CASE_INSENSITIVE).matcher(parameters);
            return matcher.find() ? (matcher.group(1) == null ? matcher.group(2) : matcher.group(1)) : "";
        }
    }

    private record Start(LocalDate date, LocalDateTime clock, ZoneId zone) {
        String key() { return clock == null ? date.toString() : Long.toString(millis()); }
        long millis() { return (clock == null ? date.atStartOfDay(zone) : clock.atZone(zone)).toInstant().toEpochMilli(); }
        LocalDate in(ZoneId device) { return clock == null ? date : Instant.ofEpochMilli(millis()).atZone(device).toLocalDate(); }
        Start on(LocalDate day) { return new Start(day, clock == null ? null : day.atTime(clock.toLocalTime()), zone); }
        boolean validOccurrence() { return clock == null || !zone.getRules().getValidOffsets(clock).isEmpty(); }
        String display(ZoneId device) { return clock == null ? date + " 全天" : DISPLAY.format(Instant.ofEpochMilli(millis()).atZone(device)); }
    }

    private record Event(String uid, Start start, Start recurrence, String title, String notes, String location, String link,
                         Duration duration, long dayCount, long changed, int sequence, boolean cancelled,
                         String rule, List<Start> included, List<Start> excluded, boolean complete) {}
    private record Weekday(int ordinal, DayOfWeek day) {}
    private record Dates(List<Start> values, boolean complete) {}
    private record Expansion(List<Start> values, boolean complete) {}
    record Parsed(URI address, List<FeedReader.Entry> entries, CalendarCoverage coverage) {}

    static Parsed parse(byte[] bytes, URI resource, URI source, long now, ZoneId device, boolean snapshotResponse) throws FeedReader.FeedException {
        String content = new String(bytes, StandardCharsets.UTF_8).replaceFirst("^\ufeff", "");
        // Unfold before reading event fields. Nested components such as alarms are ignored.
        content = content.replaceAll("(?:\r\n|\n|\r)[ \t]", "");
        var calendar = new LinkedHashMap<String, List<Property>>();
        var groups = new LinkedHashMap<String, LinkedHashMap<String, Event>>();
        var incomplete = new LinkedHashSet<String>();
        var components = new ArrayDeque<String>();
        Map<String, List<Property>> event = null;
        boolean finished = false;
        boolean complete = snapshotResponse && content.indexOf('\ufffd') < 0;
        for (String line : content.split("\r\n|\n|\r")) {
            if (line.isBlank()) continue;
            if (finished) { complete = false; break; }
            var property = property(line);
            if (property == null) { complete = false; continue; }
            int depth = components.size();
            if (property.name.equals("BEGIN")) {
                String component = property.value.toUpperCase(Locale.ROOT);
                if (depth == 0 && !component.equals("VCALENDAR")) break;
                if (depth == 1 && component.equals("VEVENT")) event = new LinkedHashMap<>();
                components.push(component);
            } else if (property.name.equals("END")) {
                if (components.isEmpty() || !components.pop().equalsIgnoreCase(property.value)) break;
                if (event != null && depth == 2) {
                    String uid = value(event, "UID").trim();
                    Event parsed = null;
                    try {
                        parsed = event(event, device);
                    } catch (RuntimeException invalidEvent) { }
                    if (parsed != null) groups.computeIfAbsent(parsed.uid, key -> new LinkedHashMap<>())
                            .merge(parsed.recurrence == null ? "" : parsed.recurrence.key(), parsed, CalendarFeed::newer);
                    if (parsed == null || !parsed.complete) {
                        if (uid.isEmpty() || uid.length() > 1000 || event.get("UID").size() != 1) complete = false;
                        else incomplete.add(series(source, uid));
                    }
                    event = null;
                }
                if (components.isEmpty()) finished = property.value.equalsIgnoreCase("VCALENDAR");
            } else if (depth == 1 || depth == 2 && event != null) {
                (depth == 1 ? calendar : event).computeIfAbsent(property.name, key -> new ArrayList<>()).add(property);
            }
        }
        if (!finished || !looksLike(bytes)) throw new FeedReader.FeedException("该地址没有返回完整的 iCalendar 日历。");
        var name = text(value(calendar, "NAME"));
        if (name.isEmpty()) name = text(value(calendar, "X-WR-CALNAME"));
        if (name.isEmpty()) name = "日历 · " + resource.getHost();
        var today = Instant.ofEpochMilli(now).atZone(device).toLocalDate();
        var first = today.minusDays(7);
        var last = today.plusDays(45);
        var entries = new ArrayList<FeedReader.Entry>();
        var present = new LinkedHashSet<String>();
        String sourceKey = FeedChecks.key(source.toString());
        int[] budget = {MAX_EXPANSION_DAYS};
        for (var group : groups.values()) {
            var base = group.remove("");
            if (base != null) {
                boolean repeating = !base.rule.isEmpty() || !base.included.isEmpty() || !group.isEmpty() || !base.excluded.isEmpty();
                if (!repeating) {
                    add(entries, present, source, sourceKey, name, base, null, base.start, first, last, device, now, base.cancelled);
                } else {
                    var starts = new LinkedHashMap<String, Start>();
                    if (base.start != null) {
                        starts.put(base.start.key(), base.start);
                        var expansion = expand(base, first, last, device, budget);
                        expansion.values.forEach(start -> starts.putIfAbsent(start.key(), start));
                        if (!expansion.complete) incomplete.add(series(source, base.uid));
                    }
                    for (var start : base.included) starts.putIfAbsent(start.key(), start);
                    for (var start : base.excluded) {
                        starts.remove(start.key());
                        if (!group.containsKey(start.key())) add(entries, present, source, sourceKey, name, base, start, start, first, last, device, now, true);
                    }
                    for (var start : starts.values()) if (!group.containsKey(start.key())) {
                        add(entries, present, source, sourceKey, name, base, start, start, first, last, device, now, base.cancelled);
                    }
                }
            }
            for (var change : group.values()) {
                var start = change.start == null ? change.recurrence : change.start;
                if (base != null) change = new Event(change.uid, start, change.recurrence,
                        change.title.isEmpty() ? base.title : change.title, change.notes.isEmpty() ? base.notes : change.notes,
                        change.location.isEmpty() ? base.location : change.location, change.link == null ? base.link : change.link,
                        change.duration == null ? base.duration : change.duration, change.dayCount < 0 ? base.dayCount : change.dayCount,
                        base.cancelled && base.sequence >= change.sequence ? Math.max(base.changed, change.changed) : change.changed,
                        Math.max(base.cancelled ? base.sequence : 0, change.sequence), change.cancelled || base.cancelled && base.sequence >= change.sequence,
                        "", List.of(), List.of(), change.complete);
                add(entries, present, source, sourceKey, name, change, change.recurrence, start, first, last, device, now, change.cancelled);
            }
        }
        entries.sort(Comparator.comparingLong(entry -> entry.feed().article().candidate().due() == null
                ? Long.MIN_VALUE : entry.feed().article().candidate().due()));
        if (entries.size() > MAX_OUTPUT) {
            complete = false;
            entries = new ArrayList<>(entries.subList(0, MAX_OUTPUT));
        }
        boolean auditable = complete && "2.0".equals(value(calendar, "VERSION").trim()) && !calendar.containsKey("METHOD");
        var coverage = new CalendarCoverage(sourceKey, now, last, device, present, incomplete, auditable);
        return new Parsed(resource, List.copyOf(entries), coverage);
    }

    private static Event newer(Event a, Event b) {
        return b.sequence > a.sequence || b.sequence == a.sequence && (b.changed > a.changed || b.changed == a.changed && b.cancelled) ? b : a;
    }

    private static Event event(Map<String, List<Property>> fields, ZoneId device) {
        String uid = value(fields, "UID").trim();
        if (uid.isEmpty() || uid.length() > 1000 || fields.get("UID").size() != 1) return null;
        boolean cancelled = value(fields, "STATUS").equalsIgnoreCase("CANCELLED");
        var start = start(first(fields, "DTSTART"), device);
        var identifier = first(fields, "RECURRENCE-ID");
        if (identifier != null && !identifier.parameter("RANGE").isEmpty()) return null;
        var recurrence = start(identifier, device);
        if (start == null && !cancelled) return null;
        var end = start(first(fields, "DTEND"), device);
        Duration duration = null;
        long days = -1;
        if (start != null && end != null && start.clock == null && end.clock == null) days = ChronoUnit.DAYS.between(start.date, end.date);
        if (start != null && end != null && start.clock != null && end.clock != null) duration = Duration.ofMillis(end.millis() - start.millis());
        if (end == null && !value(fields, "DURATION").isEmpty()) {
            var given = value(fields, "DURATION").toUpperCase(Locale.ROOT);
            var length = given.matches("P\\d{1,3}W") ? Duration.ofDays(7L * Integer.parseInt(given.substring(1, given.length() - 1))) : Duration.parse(given);
            if (start != null && start.clock == null) days = length.toDays();
            else duration = length;
        }
        var changed = start(first(fields, "LAST-MODIFIED"), ZoneOffset.UTC);
        if (changed == null) changed = start(first(fields, "DTSTAMP"), ZoneOffset.UTC);
        var link = value(fields, "URL").trim();
        if (GeneralItems.origin(link).isEmpty()) link = null;
        var sequence = value(fields, "SEQUENCE");
        var included = dates(fields, "RDATE", device);
        var excluded = dates(fields, "EXDATE", device);
        boolean complete = included.complete && excluded.complete && fields.getOrDefault("RRULE", List.of()).size() <= 1
                && !fields.containsKey("EXRULE");
        return new Event(uid, start, recurrence, text(value(fields, "SUMMARY")).replaceAll("[\\t\\n]+", " "), text(value(fields, "DESCRIPTION")),
                text(value(fields, "LOCATION")), link, duration, days, changed == null ? 0 : changed.millis(),
                sequence.isEmpty() ? 0 : Math.max(0, Integer.parseInt(sequence)), cancelled, value(fields, "RRULE"),
                included.values, excluded.values, complete);
    }

    private static void add(List<FeedReader.Entry> entries, Set<String> present, URI source, String sourceKey, String name, Event event, Start occurrence, Start start,
                            LocalDate first, LocalDate last, ZoneId device, long now, boolean cancelled) {
        String reference = FeedChecks.key(source + "\n" + event.uid + "\n" + (occurrence == null ? "" : occurrence.key()));
        present.add(reference);
        if (entries.size() >= 4 * MAX_OUTPUT) return;
        var day = start == null ? null : start.in(device);
        var original = occurrence == null ? null : occurrence.in(device);
        if (day == null && !cancelled || day != null && !within(day, first, last) && !within(original, first, last)) return;
        var title = event.title.isEmpty() ? "日程" : event.title;
        Long due = start == null ? null : start.millis();
        LocalDate allDay = start == null || start.clock != null ? null : start.date;
        var display = new StringBuilder(title);
        if (start != null) display.append("\n开始 ").append(start.display(device));
        if (allDay != null && event.dayCount > 1 && event.dayCount < 1000) display.append("\n至 ").append(allDay.plusDays(event.dayCount - 1));
        if (allDay == null && due != null && event.duration != null && event.duration.compareTo(Duration.ZERO) > 0
                && event.duration.compareTo(Duration.ofDays(366)) <= 0) {
            display.append("\n结束 ").append(DISPLAY.format(Instant.ofEpochMilli(due).plus(event.duration).atZone(device)));
        }
        if (!event.location.isEmpty()) display.append("\n地点 ").append(event.location);
        if (!event.notes.isEmpty()) display.append("\n").append(event.notes);
        if (cancelled) display.append("\n已取消");
        if (event.link != null) display.append("\n").append(event.link);
        var body = cut(display.toString(), 11000);
        var candidate = new Intake.Candidate(Intake.Kind.SCHEDULE, cut(title, 160), null, event.link, due, false);
        var article = new GeneralItems.Article(candidate, title, null, cancelled ? GeneralItems.Status.CANCELLED : GeneralItems.Status.OPEN,
                new GeneralItems.CalendarSlot(allDay, event.sequence, sourceKey, series(source, event.uid), 0));
        long stamp = event.changed > 0 && event.changed < now + 172_800_000L ? event.changed : now;
        entries.add(new FeedReader.Entry(cut(name, 200), body, stamp,
                "calendar:" + reference + "\n" + event.sequence + "\n" + event.changed + "\n" + cancelled + "\n" + due + "\n" + body,
                new GeneralItems.Feed(reference, GeneralItems.origin(source.toString()), true, article)));
    }

    private static String series(URI source, String uid) { return FeedChecks.key(source + "\n" + uid); }

    private static boolean within(LocalDate day, LocalDate first, LocalDate last) {
        return day != null && !day.isBefore(first) && !day.isAfter(last);
    }

    private static Expansion expand(Event event, LocalDate first, LocalDate last, ZoneId device, int[] budget) {
        if (event.rule.isEmpty()) return new Expansion(List.of(), true);
        try {
            var options = new LinkedHashMap<String, String>();
            for (String option : event.rule.toUpperCase(Locale.ROOT).split(";")) {
                int equals = option.indexOf('=');
                if (equals <= 0 || !List.of("FREQ", "INTERVAL", "COUNT", "UNTIL", "BYDAY", "BYMONTHDAY", "BYMONTH", "WKST").contains(option.substring(0, equals))
                        || options.put(option.substring(0, equals), option.substring(equals + 1)) != null) return new Expansion(List.of(), false);
            }
            String frequency = options.getOrDefault("FREQ", "");
            if (!List.of("DAILY", "WEEKLY", "MONTHLY", "YEARLY").contains(frequency)) return new Expansion(List.of(), false);
            int interval = Integer.parseInt(options.getOrDefault("INTERVAL", "1"));
            int count = Integer.parseInt(options.getOrDefault("COUNT", Integer.toString(Integer.MAX_VALUE)));
            if (interval < 1 || count < 1 || options.containsKey("COUNT") && options.containsKey("UNTIL")
                    || frequency.equals("WEEKLY") && options.containsKey("BYMONTHDAY")) return new Expansion(List.of(), false);
            var weekdays = new ArrayList<Weekday>();
            if (options.containsKey("BYDAY")) for (String day : options.get("BYDAY").split(",")) {
                String prefix = day.substring(0, day.length() - 2);
                int ordinal = prefix.isEmpty() ? 0 : Integer.parseInt(prefix);
                if (ordinal != 0 && (!frequency.equals("MONTHLY") && !(frequency.equals("YEARLY") && options.containsKey("BYMONTH")))) return new Expansion(List.of(), false);
                weekdays.add(new Weekday(ordinal, weekday(day.substring(day.length() - 2))));
            }
            var monthDays = numbers(options.get("BYMONTHDAY"));
            var months = numbers(options.get("BYMONTH"));
            var weekStart = weekday(options.getOrDefault("WKST", "MO"));
            var until = options.containsKey("UNTIL") ? start(new Property("UNTIL", "", options.get("UNTIL")), event.start.zone) : null;
            var base = event.start.date;
            var cursor = !options.containsKey("COUNT") && first.minusDays(2).isAfter(base) ? first.minusDays(2) : base.plusDays(1);
            var output = new ArrayList<Start>();
            for (int seen = 1; seen < count && !cursor.isAfter(last.plusDays(2)) && budget[0] > 0; cursor = cursor.plusDays(1)) {
                budget[0]--;
                var start = event.start.on(cursor);
                if (until != null && (until.clock == null ? cursor.isAfter(until.date) : start.millis() > until.millis())) break;
                long offset = switch (frequency) {
                    case "DAILY" -> ChronoUnit.DAYS.between(base, cursor);
                    case "WEEKLY" -> ChronoUnit.WEEKS.between(base.with(TemporalAdjusters.previousOrSame(weekStart)), cursor.with(TemporalAdjusters.previousOrSame(weekStart)));
                    case "MONTHLY" -> ChronoUnit.MONTHS.between(base.withDayOfMonth(1), cursor.withDayOfMonth(1));
                    default -> cursor.getYear() - base.getYear();
                };
                if (offset % interval != 0 || !matchesDate(cursor, base, frequency, weekdays, monthDays, months) || !start.validOccurrence()) continue;
                seen++;
                if (within(start.in(device), first, last)) output.add(start);
            }
            return new Expansion(output, budget[0] > 0);
        } catch (RuntimeException invalid) { return new Expansion(List.of(), false); }
    }

    private static boolean matchesDate(LocalDate day, LocalDate base, String frequency, List<Weekday> weekdays,
                                       List<Integer> monthDays, List<Integer> months) {
        if (!months.isEmpty() && !months.contains(day.getMonthValue())) return false;
        if (frequency.equals("YEARLY") && months.isEmpty() && monthDays.isEmpty() && weekdays.isEmpty()
                && day.getMonthValue() != base.getMonthValue()) return false;
        if (!weekdays.isEmpty() && weekdays.stream().noneMatch(entry -> entry.day == day.getDayOfWeek() && (entry.ordinal == 0
                || entry.ordinal == (day.getDayOfMonth() + 6) / 7 || entry.ordinal == -((day.lengthOfMonth() - day.getDayOfMonth()) / 7 + 1)))) return false;
        if (!monthDays.isEmpty() && !monthDays.contains(day.getDayOfMonth()) && !monthDays.contains(day.getDayOfMonth() - day.lengthOfMonth() - 1)) return false;
        if (frequency.equals("WEEKLY") && weekdays.isEmpty()) return day.getDayOfWeek() == base.getDayOfWeek();
        if ((frequency.equals("MONTHLY") || frequency.equals("YEARLY")) && monthDays.isEmpty() && weekdays.isEmpty()) return day.getDayOfMonth() == base.getDayOfMonth();
        return true;
    }

    private static List<Integer> numbers(String raw) {
        if (raw == null) return List.of();
        var result = new ArrayList<Integer>();
        for (var number : raw.split(",")) result.add(Integer.parseInt(number));
        return result;
    }

    private static DayOfWeek weekday(String abbreviated) {
        return switch (abbreviated) {
            case "MO" -> DayOfWeek.MONDAY; case "TU" -> DayOfWeek.TUESDAY; case "WE" -> DayOfWeek.WEDNESDAY;
            case "TH" -> DayOfWeek.THURSDAY; case "FR" -> DayOfWeek.FRIDAY; case "SA" -> DayOfWeek.SATURDAY;
            case "SU" -> DayOfWeek.SUNDAY; default -> throw new IllegalArgumentException("Invalid weekday");
        };
    }

    private static Property property(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') quoted = !quoted;
            if (ch != ':' || quoted) continue;
            String tag = line.substring(0, i);
            int separator = tag.indexOf(';');
            return new Property((separator < 0 ? tag : tag.substring(0, separator)).toUpperCase(Locale.ROOT),
                    separator < 0 ? "" : tag.substring(separator), line.substring(i + 1));
        }
        return null;
    }

    private static Dates dates(Map<String, List<Property>> fields, String name, ZoneId device) {
        var output = new ArrayList<Start>();
        boolean complete = true;
        for (var property : fields.getOrDefault(name, List.of())) for (String token : property.value.split(",")) {
            try { output.add(start(new Property(name, property.parameters, token), device)); }
            catch (RuntimeException unsupported) { complete = false; }
        }
        return new Dates(output, complete);
    }

    private static Start start(Property property, ZoneId device) {
        if (property == null) return null;
        String value = property.value.trim();
        if (value.length() == 8) return new Start(LocalDate.parse(value, DATE), null, device);
        boolean utc = value.endsWith("Z");
        String name = property.parameter("TZID");
        ZoneId zone = utc ? ZoneOffset.UTC : name.isEmpty() ? device : ZoneId.of(name);
        var time = LocalDateTime.parse(utc ? value.substring(0, value.length() - 1) : value, CLOCK);
        return new Start(time.toLocalDate(), time, zone);
    }

    private static Property first(Map<String, List<Property>> fields, String name) {
        var values = fields.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String value(Map<String, List<Property>> fields, String name) {
        var property = first(fields, name);
        return property == null ? "" : property.value;
    }

    private static String text(String raw) {
        var output = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                output.append(next == 'n' || next == 'N' ? '\n' : next);
            } else if (ch == '\t' || !Character.isISOControl(ch)) output.append(ch);
        }
        return output.toString().trim();
    }

    private static String cut(String text, int max) { return text.length() <= max ? text : text.substring(0, max); }
}
