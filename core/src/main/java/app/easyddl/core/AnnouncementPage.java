package app.easyddl.core;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class AnnouncementPage {
    private static final int MAX_LINKS = 1_500;
    private static final int MAX_ROWS = 40;
    private static final int MAX_ROW_DEPTH = 6;
    private static final URI UCAS_NOTICES = URI.create(PublicSources.UCAS_NOTICES);
    private static final String REMOVED = "nav, aside, footer, [role=banner], [role=navigation], [role=contentinfo], "
            + "script, style, template, noscript, [hidden], [aria-hidden=true]";
    private static final String DATE_MARKERS = "time, [itemprop=datePublished], [data-published], .date, .pub-date, .publish-date, .pubDate";
    private static final Pattern DATE_LABEL = Pattern.compile("^(?:发布(?:时间|日期)\\s*[:：]?\\s*)");
    private static final Pattern FULL_DATE = Pattern.compile(
            "^(\\d{4})[-./年](\\d{1,2})[-./月](\\d{1,2})(?:日)?(?:[T ](\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?$");
    private static final Pattern SHORT_DATE = Pattern.compile("^(\\d{1,2})[-./月](\\d{1,2})日?$");
    private static final Pattern YEAR_MONTH = Pattern.compile("^(\\d{4})[-./年](\\d{1,2})月?$");
    private static final Pattern DAY = Pattern.compile("^\\d{1,2}$");
    private static final Pattern SCHEDULE_DATE = Pattern.compile("^(\\d{4})[-./年](\\d{1,2})(?:[-./月]\\s*|\\s+)(\\d{1,2})日?$");
    private static final Pattern CLOCK_RANGE = Pattern.compile("^(\\d{1,2}):(\\d{2})\\s*[-–—~至到]\\s*(\\d{1,2}):(\\d{2})(?![\\d:]).*$");
    private static final Pattern NAV_LABEL = Pattern.compile("(?i)^(?:首页|上一页|下一页|末页|更多|查看详情|查看|详情|阅读全文|"
            + "read more|details|more|next|previous|page \\d+)(?:[\\s›»>…·.]+)?$");

    private record Link(Element element, String address, String key, String title) {}
    private record Group(Element parent, String tag) {}
    private record Row(Link link, long published, String summary) {}
    private record ClockRange(LocalTime start, LocalTime end, String original) {}
    record Listing(List<FeedReader.Entry> entries, String shape, List<FeedReader.Entry> schedules) {
        Listing(List<FeedReader.Entry> entries, String shape) { this(entries, shape, List.of()); }
    }

    private AnnouncementPage() {}

    static Listing read(Document document, URI page, URI first, String expectedShape, long now) {
        return read(document, page, first, expectedShape, now, null);
    }

    static Listing read(Document document, URI page, URI first, String expectedShape, long now, URI identity) {
        return read(document, page, first, expectedShape, now, identity, false);
    }

    static Listing read(Document document, URI page, URI first, String expectedShape, long now, URI identity, boolean schedules) {
        String origin = shorten(document.title().trim(), 180);
        if (origin.isEmpty()) origin = page.getHost();
        Element body = document.body();
        if (body == null) return new Listing(Collections.emptyList(), "");
        if (UCAS_NOTICES.equals(first)) {
            // This publisher puts its primary notice list inside an aside.
            Element notices = body.selectFirst("aside.gp-subRight");
            if (notices != null) notices.tagName("main");
        }
        body.select(REMOVED).remove();
        Element main = body.selectFirst("main, [role=main]");
        Element scope = main == null ? body : main;
        var links = new ArrayList<Link>();
        var unique = new IdentityHashMap<Element, String>();
        String current = GeneralItems.linkKey(page.toString());
        int count = 0;
        for (Element anchor : scope.select("a[href]")) {
            if (++count > MAX_LINKS) break;
            URI address = FeedDiscovery.sameSite(page, page, anchor.absUrl("href"));
            if (address == null) continue;
            String key = GeneralItems.linkKey(address.toString());
            if (key == null || key.equals(current)) continue;
            String title = title(anchor);
            if (title.length() < 3 || NAV_LABEL.matcher(title).matches() || title.codePoints().noneMatch(Character::isLetter)) continue;
            links.add(new Link(anchor, address.toASCIIString(), key, title));
            Element row = anchor;
            for (int depth = 0; row != null && row != scope && depth < MAX_ROW_DEPTH; depth++, row = row.parent()) {
                unique.merge(row, key, (before, next) -> before.equals(next) ? before : "");
            }
        }

        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        var advertised = schedules ? schedules(links, unique, scope, origin, today, zone, now) : List.<FeedReader.Entry>of();
        var groups = new LinkedHashMap<Group, LinkedHashMap<String, Row>>();
        for (Link link : links) {
            Long published = null;
            Element row = link.element();
            for (int depth = 0; row != null && row != scope && depth < MAX_ROW_DEPTH
                    && link.key().equals(unique.get(row)); depth++, row = row.parent()) {
                if (published == null) published = publication(row, today, zone);
                if (published == null) continue;
                var key = new Group(row.parent(), row.normalName());
                var group = groups.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
                var description = row.selectFirst("[itemprop=description], .description, .summary, .excerpt");
                String summary = description == null ? "" : shorten(description.text(), 800);
                group.putIfAbsent(link.key(), new Row(link, published, summary.equals(link.title()) ? "" : summary));
            }
        }
        Map<String, Row> best = Collections.emptyMap();
        String shape = "";
        for (var group : groups.entrySet()) {
            String candidate = shape(group.getKey());
            if (group.getValue().size() > best.size() && (expectedShape == null || expectedShape.equals(candidate))) {
                best = group.getValue();
                shape = candidate;
            }
        }
        if (best.size() < (expectedShape == null ? 2 : 1)) return new Listing(List.of(), "", advertised);

        var rows = new ArrayList<>(best.values());
        rows.sort(Comparator.comparingLong(Row::published).reversed());
        var entries = new ArrayList<FeedReader.Entry>();
        String listing = (identity == null ? first : identity).toString();
        String listingAddress = GeneralItems.linkKey(listing);
        String list = listingAddress == null ? GeneralItems.origin(listing) : listingAddress;
        for (Row row : rows.subList(0, Math.min(MAX_ROWS, rows.size()))) {
            Link link = row.link();
            String bodyText = link.title() + "\n" + link.address() + (row.summary().isEmpty() ? "" : "\n" + row.summary());
            String fingerprint = "announcement:" + list + "\n" + link.key() + "\n" + row.published() + "\n" + link.title() + "\n" + row.summary();
            // List excerpts preserve a stable reference and leave official change decisions to stronger evidence.
            var evidence = new GeneralItems.Feed(FeedChecks.key("announcement:" + link.key()), "", false);
            entries.add(new FeedReader.Entry(origin, bodyText, row.published(), fingerprint, evidence, link.address()));
        }
        return new Listing(Collections.unmodifiableList(entries), shape, advertised);
    }

    private static List<FeedReader.Entry> schedules(List<Link> links, Map<Element, String> unique, Element scope, String origin,
                                                    LocalDate today, ZoneId zone, long now) {
        var groups = new LinkedHashMap<Group, List<FeedReader.Entry>>();
        for (var link : links) {
            if (!ScheduleMatch.requested(link.title()) || ScheduleMatch.reviewTitle(link.title()) == null) continue;
            Element row = link.element();
            for (int depth = 0; row != null && row != scope && depth < MAX_ROW_DEPTH && link.key().equals(unique.get(row));
                 depth++, row = row.parent()) {
                LocalDate day = advertisedDate(row);
                if (day == null || day.isBefore(today) || day.isAfter(today.plusMonths(4))) continue;
                var clock = advertisedClock(row);
                if (clock == null) continue;
                long start = day.atTime(clock.start()).atZone(zone).toInstant().toEpochMilli();
                String timing = "开始时间 " + day + " " + clock.start() + " 至 " + clock.end() + '\n' + clock.original();
                Long checked = ScheduleMatch.announcedStart(link.title(), link.title() + '\n' + timing, now, zone);
                if (checked == null || checked != start) continue;
                String body = link.title() + '\n' + link.address() + '\n' + timing;
                var candidate = new Intake.Candidate(Intake.Kind.SCHEDULE, link.title(), null, link.address(), start, false);
                var feed = new GeneralItems.Feed(FeedChecks.key("announcement:" + link.key()), "", false,
                        new GeneralItems.Article(candidate, link.title()));
                var entry = new FeedReader.Entry(origin + " · 列表日程", body, now,
                        "schedule-list:" + link.key() + '\n' + FeedChecks.key(body), feed, link.address());
                groups.computeIfAbsent(new Group(row.parent(), row.normalName()), ignored -> new ArrayList<>()).add(entry);
                break;
            }
        }
        var found = new LinkedHashMap<String, FeedReader.Entry>();
        var conflicts = new HashSet<String>();
        for (var group : groups.values()) {
            if (group.stream().map(FeedReader.Entry::articleAddress).distinct().count() < 2) continue;
            for (var entry : group) {
                String key = GeneralItems.linkKey(entry.articleAddress());
                var earlier = found.putIfAbsent(key, entry);
                if (earlier != null && !earlier.key().equals(entry.key())) conflicts.add(key);
            }
        }
        conflicts.forEach(found::remove);
        var schedules = found.values().stream().filter(entry -> entry.feed().article().candidate().due() >= now)
                .sorted(Comparator.comparingLong(entry -> entry.feed().article().candidate().due()))
                .limit(MAX_ROWS).collect(java.util.stream.Collectors.toList());
        return List.copyOf(schedules);
    }

    private static LocalDate advertisedDate(Element row) {
        LocalDate found = null;
        for (var marker : row.select("time, .date, [class$=-date], [class^=date-]")) {
            String display = marker.hasAttr("datetime") ? marker.attr("datetime") : marker.text();
            if (!marker.hasAttr("datetime") && marker.childrenSize() == 2 && marker.ownText().isBlank()) {
                display = String.join(" ", marker.children().eachText());
            }
            var date = SCHEDULE_DATE.matcher(display.strip());
            if (!date.matches()) continue;
            try {
                var day = LocalDate.of(number(date, 1), number(date, 2), number(date, 3));
                if (found != null && !found.equals(day)) return null;
                found = day;
            } catch (DateTimeException invalid) { return null; }
        }
        return found;
    }

    private static ClockRange advertisedClock(Element row) {
        ClockRange found = null;
        for (var cell : row.select("span, td, p, div")) {
            if (cell.childrenSize() != 0) continue;
            String display = Intake.normalize(cell.ownText()).strip();
            if (display.length() > 160 || display.matches(".*(?:报名|截止|签到|暂定|待定).*")) continue;
            var clock = CLOCK_RANGE.matcher(display);
            if (!clock.matches()) continue;
            try {
                var start = LocalTime.of(number(clock, 1), number(clock, 2));
                var end = LocalTime.of(number(clock, 3), number(clock, 4));
                if (!end.isAfter(start)) return null;
                if (found != null && (!found.start().equals(start) || !found.end().equals(end))) return null;
                found = new ClockRange(start, end, display);
            } catch (DateTimeException invalid) { return null; }
        }
        return found;
    }

    private static String shape(Group group) {
        var shape = new StringBuilder(group.tag());
        Element parent = group.parent();
        for (int depth = 0; parent != null && depth < 3; depth++, parent = parent.parent()) {
            var classes = new ArrayList<>(parent.classNames());
            Collections.sort(classes);
            shape.append('/').append(parent.normalName()).append('#').append(parent.id()).append('.').append(String.join(".", classes));
        }
        return FeedChecks.key(shape.toString());
    }

    private static String title(Element anchor) {
        var heading = anchor.selectFirst("[itemprop=headline], .title, h2, h3, h4");
        if (heading != null && !heading.text().isEmpty()) return shorten(heading.text(), 300);
        var copy = anchor.clone();
        copy.select(DATE_MARKERS + ", .summary, .excerpt, .description").remove();
        String title = copy.text().trim();
        if (title.isEmpty()) title = anchor.attr("title").trim();
        return shorten(title, 300);
    }

    private static Long publication(Element row, LocalDate today, ZoneId zone) {
        for (Element element : row.select(DATE_MARKERS)) {
            String value = element.hasAttr("datetime") ? element.attr("datetime")
                    : element.hasAttr("data-published") ? element.attr("data-published")
                    : element.hasAttr("content") ? element.attr("content") : element.text();
            Long stamp = date(value, today, zone, true);
            if (stamp == null) {
                var year = element.selectFirst(".year, .year-month");
                var day = element.selectFirst(".day");
                if (year != null && day != null && DAY.matcher(day.text()).matches()) {
                    var parts = YEAR_MONTH.matcher(year.text());
                    if (parts.matches()) stamp = date(parts.group(1) + "-" + parts.group(2) + "-" + day.text(), today, zone, false);
                }
            }
            if (stamp != null) return stamp;
        }
        Long unique = null;
        for (Element element : row.select("span, small, td, p, div")) {
            if (element.childrenSize() != 0) continue;
            Long stamp = date(element.ownText(), today, zone, false);
            if (stamp == null) continue;
            if (unique != null && !unique.equals(stamp)) return null;
            unique = stamp;
        }
        return unique;
    }

    private static Long date(String input, LocalDate today, ZoneId zone, boolean shortAllowed) {
        if (input == null || input.length() > 56) return null;
        String value = DATE_LABEL.matcher(input.trim()).replaceFirst("");
        try {
            if (value.contains("T") && (value.endsWith("Z") || value.substring(value.indexOf('T')).contains("+")
                    || value.substring(value.indexOf('T')).contains("-"))) {
                var precise = OffsetDateTime.parse(value);
                return plausible(precise.atZoneSameInstant(zone).toLocalDate(), today) ? precise.toInstant().toEpochMilli() : null;
            }
            var full = FULL_DATE.matcher(value);
            if (full.matches()) {
                var day = LocalDate.of(number(full, 1), number(full, 2), number(full, 3));
                if (!plausible(day, today)) return null;
                return (full.group(4) == null ? day.atStartOfDay(zone)
                        : day.atTime(number(full, 4), number(full, 5), full.group(6) == null ? 0 : number(full, 6)).atZone(zone))
                        .toInstant().toEpochMilli();
            }
            var abbreviated = SHORT_DATE.matcher(value);
            if (shortAllowed && abbreviated.matches()) {
                int year = today.plusDays(1).getYear();
                var day = LocalDate.of(year, number(abbreviated, 1), number(abbreviated, 2));
                if (day.isAfter(today.plusDays(1))) day = day.minusYears(1);
                if (!day.isBefore(today.minusMonths(4))) return day.atStartOfDay(zone).toInstant().toEpochMilli();
            }
        } catch (DateTimeException invalid) { }
        return null;
    }

    private static boolean plausible(LocalDate date, LocalDate today) {
        return date.getYear() >= 1900 && !date.isAfter(today.plusDays(2));
    }

    private static int number(java.util.regex.Matcher matcher, int group) {
        return Integer.parseInt(matcher.group(group));
    }

    private static String shorten(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }
}
