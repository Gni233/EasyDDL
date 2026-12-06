package app.easyddl.core;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class AnnouncementHistory {
    static final int MAX_PAGES = 8;
    static final int PAGES_PER_REFRESH = 3;
    private static final Pattern NEXT = Pattern.compile("(?i)^(?:下一[页頁]|下页|next(?: page)?)[\\s»›>»→]*$");
    private static final Pattern REL_NEXT = Pattern.compile("(?i)(?:^|\\s)next(?:$|\\s)");
    private static final Pattern PAGE_PARAM = Pattern.compile("(?i)^(?:page|p|pageno|pageindex|pagenum|page_number|offset|start)$");
    private static final Pattern STATIC_PAGE = Pattern.compile("(?i)^(.*?)(?:[_-]?\\d+)?(\\.s?html?)$");
    private static final Pattern DIRECTORY_PAGE = Pattern.compile("(?i)^(.*?/)(?:page/\\d+/?|)$");

    public enum Stop { MORE, END, AGE, LIMIT, UNVERIFIED }

    public record Scope(String key, boolean homeworkOnly, boolean homework, boolean events, Intake.Rule topicRule,
                        boolean calendarOnly, boolean references, Set<FollowedTopic> followedTopics, boolean schedules) {
        public Scope { followedTopics = Set.copyOf(followedTopics); }

        public Scope(String key, boolean homeworkOnly, boolean homework, boolean events) {
            this(key, homeworkOnly, homework, events, null);
        }
        public Scope(String key, boolean homeworkOnly, boolean homework, boolean events, Intake.Rule topicRule) {
            this(key, homeworkOnly, homework, events, topicRule, false, false);
        }
        public Scope(String key, boolean homeworkOnly, boolean homework, boolean events, Intake.Rule topicRule,
                     boolean calendarOnly, boolean references) {
            this(key, homeworkOnly, homework, events, topicRule, calendarOnly, references, Set.of(), false);
        }

        public static Scope of(Intake.Rule rule) {
            return of(rule, rule.forSource(Intake.Source.IMPORT).kinds().equals(java.util.EnumSet.of(Intake.Kind.SCHEDULE)));
        }

        public static Scope forFeed(Intake.Rule rule, String address) {
            return of(rule.forWeb(address), rule.calendarFeed(address));
        }

        private static Scope of(Intake.Rule rule, boolean calendar) {
            var web = rule.forSource(Intake.Source.IMPORT);
            var kinds = web.kinds();
            String exclusions = web.excludedKeywords().isEmpty() ? "" : "\n排除\n" + String.join("\n", web.excludedKeywords());
            String topics = web.topicKeywords().isEmpty() ? "" : "\n主题\n" + String.join("\n", web.topicKeywords());
            return new Scope(FeedChecks.key(kinds + "\n" + String.join("\n", web.keywords()) + (web.requireAllKeywords() ? "\n同时包含" : "")
                    + exclusions + topics + (calendar ? "\n日历" : "")),
                    kinds.size() == 1 && kinds.contains(Intake.Kind.HOMEWORK),
                    kinds.contains(Intake.Kind.HOMEWORK), kinds.contains(Intake.Kind.EVENT),
                    topics.isEmpty() || !kinds.contains(Intake.Kind.OTHER) ? null : web,
                    calendar, kinds.contains(Intake.Kind.REFERENCE), Set.of(), !calendar && kinds.contains(Intake.Kind.SCHEDULE));
        }

        public Scope withFollowedTopics(Set<FollowedTopic> topics) {
            return new Scope(key, homeworkOnly, homework, events, topicRule, calendarOnly, references, topics, schedules);
        }

        boolean follows(FeedReader.Entry preview) {
            if (topicRule == null || followedTopics.isEmpty()) return false;
            var identity = FollowedTopic.of(preview.feed(), preview.articleAddress());
            return identity != null && followedTopics.contains(identity);
        }

        boolean checksDetails(Intake.Kind kind) {
            return kind == Intake.Kind.HOMEWORK && homework || kind == Intake.Kind.EVENT && events
                    || kind == Intake.Kind.REFERENCE && references;
        }

        boolean checksTopicDetails(Intake.Kind kind) { return topicRule != null && kind != Intake.Kind.HOMEWORK; }
    }

    public record Progress(String scope, String head, List<String> seen, String next, int pages, Stop stop, String issue) {
        public Progress { seen = Collections.unmodifiableList(new ArrayList<>(seen)); }

        String encode() {
            return scope + "\n" + head + "\n" + String.join(",", seen) + "\n" + next + "\n" + pages + "\n" + stop + "\n" + issue;
        }

        static Progress decode(String value) {
            if (value == null || value.isEmpty()) return null;
            String[] parts = value.split("\n", 7);
            if (parts.length != 7 || !digest(parts[0]) || !digest(parts[1]) || parts[3].length() > 2048 || parts[6].length() > 240) return null;
            try {
                int pages = Integer.parseInt(parts[4]);
                Stop stop = Stop.valueOf(parts[5]);
                var seen = java.util.Arrays.asList(parts[2].split(","));
                if (pages < 1 || pages > MAX_PAGES || seen.size() != pages * 2 || seen.stream().anyMatch(word -> !digest(word))) return null;
                if (stop == Stop.MORE) FeedReader.address(parts[3]);
                else if (!parts[3].isEmpty()) return null;
                return new Progress(parts[0], parts[1], seen, parts[3], pages, stop, parts[6]);
            } catch (IllegalArgumentException invalid) { return null; }
        }

        String description() {
            String state = switch (stop) {
                case MORE -> issue.isEmpty() ? "将继续补查" : "下次重试 · " + issue;
                case END -> pages == 1 ? "已核对当前页" : "已到可识别末页";
                case AGE -> "已到作业四个月边界";
                case LIMIT -> "已达 " + MAX_PAGES + " 页补查上限";
                case UNVERIFIED -> issue.isEmpty() ? "后续页待核对" : issue;
            };
            return "已核对 " + pages + " 页 · " + state;
        }
    }

    record Next(URI url, boolean uncertain) {}

    private AnnouncementHistory() {}

    public static Map<String, Scope> webScopes(Intake.Rule rule, List<String> addresses) {
        var scopes = new LinkedHashMap<String, Scope>();
        for (String address : addresses) scopes.put(address, Scope.forFeed(rule, address));
        return scopes;
    }

    static Next next(Document document, URI first, URI page) {
        var declared = new LinkedHashSet<URI>();
        var labelled = new LinkedHashSet<URI>();
        boolean unavailable = false;
        for (Element element : document.select("link[rel], a, button")) {
            boolean rel = REL_NEXT.matcher(element.attr("rel")).find();
            if (!rel && !NEXT.matcher(element.text().trim()).matches() && !NEXT.matcher(element.attr("aria-label").trim()).matches()
                    && !NEXT.matcher(element.attr("title").trim()).matches()) continue;
            if (element.closest("template, noscript, [hidden], [aria-hidden=true], [disabled], [aria-disabled=true], .disabled") != null) continue;
            URI candidate = FeedDiscovery.sameSite(first, page, element.absUrl("href"));
            if (candidate == null || !sameList(first, candidate) || pageKey(page).equals(pageKey(candidate))) {
                unavailable = true;
                continue;
            }
            (rel ? declared : labelled).add(candidate);
        }
        var choices = declared.isEmpty() ? labelled : declared;
        return choices.size() == 1 ? new Next(choices.iterator().next(), false) : new Next(null, unavailable || choices.size() > 1);
    }

    static boolean sameList(URI first, URI target) {
        if (!GeneralItems.origin(first.toString()).equals(GeneralItems.origin(target.toString()))
                || !filters(first).equals(filters(target))) return false;
        String path = first.getRawPath();
        String next = target.getRawPath();
        if (path.equals(next)) return true;
        var left = STATIC_PAGE.matcher(path);
        var right = STATIC_PAGE.matcher(next);
        if (left.matches() && right.matches() && left.group(1).equals(right.group(1)) && left.group(2).equalsIgnoreCase(right.group(2))) return true;
        left = DIRECTORY_PAGE.matcher(path);
        right = DIRECTORY_PAGE.matcher(next);
        return left.matches() && right.matches() && left.group(1).equals(right.group(1));
    }

    private static List<String> filters(URI address) {
        var values = new ArrayList<String>();
        String query = address.getRawQuery();
        if (query == null || query.isEmpty()) return values;
        for (String part : query.split("&", -1)) {
            String name = part.split("=", 2)[0].toLowerCase(Locale.ROOT);
            if (PAGE_PARAM.matcher(name).matches() || part.equals("type=0")) continue;
            values.add(part);
        }
        Collections.sort(values);
        return values;
    }

    static String pageKey(URI page) {
        String key = GeneralItems.linkKey(page.normalize().toString());
        return FeedChecks.key("url:" + (key == null ? GeneralItems.origin(page.toString()) : key));
    }

    static String contentKey(List<FeedReader.Entry> entries) {
        var values = new ArrayList<String>();
        for (FeedReader.Entry entry : entries) values.add(entry.feed().reference());
        Collections.sort(values);
        return FeedChecks.key("list:" + String.join("\n", values));
    }

    private static boolean digest(String value) { return value.matches("[A-Za-z0-9_-]{43}"); }
}
