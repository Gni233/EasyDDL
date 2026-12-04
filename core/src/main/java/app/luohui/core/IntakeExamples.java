package app.luohui.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Optional, local-only check of a proposed intake rule against retained originals. */
public final class IntakeExamples {
    public record ComposerExample(String label, String text) {}

    public static final String PASTE_PLACEHOLDER = "【粘贴一段内容】";
    public static final String LECTURE_EXAMPLE = "汇入与课表时间不冲突的科沿三讲座";
    public static final String COLOR_EXAMPLE = "界面改成黄绿色系层级色";
    public static final String CAMPUS_PORTAL = "https://sep.ucas.ac.cn/";
    public static final String CAMPUS_CALENDAR = "https://calendar.ucas.ac.cn/index/monthIndex.do?classificationId=1";
    public static final List<ComposerExample> COMPOSER = List.of(
            new ComposerExample("看看汇入状态", "看看汇入状态"),
            new ComposerExample("不撞课的科沿三讲座", LECTURE_EXAMPLE),
            new ComposerExample("粘贴内容自动处理", PASTE_PLACEHOLDER + "\n自动处理"),
            new ComposerExample("改成黄绿色系", COLOR_EXAMPLE));

    public static boolean campusLectureRequest(String text) {
        String query = Intake.normalize(text);
        return query.contains("讲座") && (query.contains("科沿三") || query.contains("科沿3") || query.contains("科学前沿")
                || query.contains("人文讲座"))
                && !query.matches("(?s).*(?:已(?:经)?汇入|已收录|事项[中里库]|群聊|qq群|微信群).*")
                && (query.matches("(?s).*(?:课表|撞课|冲突|查|看看|列出|哪些|什么|几点|在哪|几场|安排).*")
                    || query.matches("(?:科沿[三3]|科学前沿|人文)讲座[。？?]?"));
    }

    public static boolean limeAppearanceRequest(String text) {
        String phrase = Intake.normalize(text);
        return !phrase.contains("#") && phrase.contains("黄绿") && (phrase.contains("界面") || phrase.contains("主题"))
                && phrase.matches(".*(?:改成|改为|换成|切换|设为|启用|使用).*")
                && !phrase.matches(".*(?:不要|不用|别|不想).*");
    }

    public static final String SHOW = "查看近期样例";
    public static final String HIDE = "收起近期样例";
    public static final int LIMIT = 240;
    private static final int DISPLAY_LIMIT = 6;

    public record Original(Intake.Source source, String context, String body, long time, Set<String> receipts) {}

    private record Target(Intake.Source source, String address, String label, String receipt, AppNotice.Change app) {}
    public record Example(String source, String title, String excerpt, boolean beforeIncluded, boolean included, String explanation) {
        boolean changed() { return beforeIncluded != included; }
        public String outcome() {
            return (beforeIncluded ? "目前可汇入" : "目前跳过") + " → "
                    + (included ? "将汇入" : "会跳过 · " + explanation);
        }
        private String text() {
            return title + "\n" + (beforeIncluded ? "目前可汇入" : "目前跳过") + " → "
                    + (included ? "应用后可汇入" : "应用后跳过 · " + explanation) + "\n" + excerpt;
        }
    }

    public record Group(String source, List<Example> rows) {}
    public record Inspection(List<Group> groups, boolean limited) {
        public List<Example> rows() {
            return groups.stream().flatMap(group -> group.rows().stream()).collect(java.util.stream.Collectors.toList());
        }
    }
    public record Change(String source, String before, String after) {}

    private final Intake.Rule before;
    private final Intake.Rule after;
    private final List<String> beforeFeeds;
    private final List<String> afterFeeds;
    private final List<Target> targets = new ArrayList<>();
    private final EnumSet<Intake.Source> broadChats = EnumSet.noneOf(Intake.Source.class);

    public IntakeExamples(Intake.Rule before, List<String> beforeFeeds, Intake.Rule after, List<String> afterFeeds,
                          List<AppNotice.Change> apps) {
        this.before = before;
        this.after = after;
        this.beforeFeeds = beforeFeeds;
        this.afterFeeds = afterFeeds;
        for (var app : apps) if (!java.util.Objects.equals(app.before(), app.after())) {
            var binding = app.after() == null ? app.before() : app.after();
            targets.add(new Target(Intake.Source.APP, "", binding.label(), AgendaSource.applicationKey(app.identity()), app));
        }
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            if (!sameRoute(before.forSource(source), after.forSource(source))) broadChats.add(source);
            var groups = new LinkedHashSet<String>();
            for (var rule : List.of(before, after)) {
                groups.addAll(rule.groups(source));
                for (var addition : rule.chatAdditions()) if (addition.source() == source) groups.addAll(addition.groups());
            }
            for (String group : groups) if (!sameRoutes(before.chatRoutes(source, group), after.chatRoutes(source, group))) {
                var target = chat(source, group);
                if (targets.stream().noneMatch(existing -> existing.receipt.equals(target.receipt))) targets.add(target);
            }
        }
        var sites = new LinkedHashSet<>(beforeFeeds);
        sites.addAll(afterFeeds);
        for (String site : sites) {
            if (before.calendarFeed(site) || after.calendarFeed(site)) continue;
            if (!sameRoute(before.forWeb(site), after.forWeb(site)) || beforeFeeds.contains(site) != afterFeeds.contains(site)) {
                targets.add(new Target(Intake.Source.IMPORT, site, FeedChecks.label(site), AgendaSource.websiteKey(site), null));
            }
        }
        if (!sameRoute(before.forSource(Intake.Source.CHAOXING), after.forSource(Intake.Source.CHAOXING))) {
            targets.add(new Target(Intake.Source.CHAOXING, "", "课程平台", "", null));
        }
    }

    public boolean available() { return !targets.isEmpty() || !broadChats.isEmpty(); }

    public List<Change> chatChanges() {
        var changes = new ArrayList<Change>();
        for (var source : broadChats) {
            changes.add(new Change(source.label + " · 默认范围", describe(before.forSource(source), source), describe(after.forSource(source), source)));
        }
        for (var target : targets) if (ChatGroups.supports(target.source)) {
            changes.add(new Change(target.label, describe(before.chatRoutes(target.source, target.address), target.source),
                    describe(after.chatRoutes(target.source, target.address), target.source)));
        }
        return List.copyOf(changes);
    }

    private static String describe(List<Intake.Rule> routes, Intake.Source source) {
        var lines = routes.stream().filter(rule -> !rule.kinds().isEmpty()).map(rule -> describe(rule, source)).distinct()
                .collect(java.util.stream.Collectors.toList());
        return lines.isEmpty() ? "未汇入" : String.join("\n", lines);
    }

    private static String describe(Intake.Rule rule, Intake.Source source) {
        if (rule.kinds().isEmpty()) return "未汇入";
        String groups = rule.groups(source).isEmpty() ? "" : "群聊「" + String.join("」「", rule.groups(source)) + "」 · ";
        return groups + rule.filterScope().summary() + (rule.currentQqCourses() ? " · 按本学期课程匹配" : "");
    }

    public Set<String> appIdentities() {
        return Set.copyOf(targets.stream().filter(target -> target.app != null).map(target -> target.app.identity())
                .collect(java.util.stream.Collectors.toSet()));
    }

    public static long since(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    public String inspect(List<Original> originals, HomeworkPatterns.Rules patterns, long now, ZoneId zone) {
        var inspected = inspectRows(originals, patterns, now, zone);
        var sections = new ArrayList<String>();
        for (var group : inspected.groups()) {
            sections.add(group.source() + "\n" + (group.rows().isEmpty() ? "暂无可核对的近期原文，待观察。"
                    : group.rows().stream().map(Example::text).collect(java.util.stream.Collectors.joining("\n\n"))));
        }
        if (sections.isEmpty()) return "暂无可核对的近期原文，待观察。";
        if (inspected.limited()) sections.add("已展示前 " + DISPLAY_LIMIT + " 个来源的样例。");
        return String.join("\n\n", sections);
    }

    public Inspection inspectRows(List<Original> originals, HomeworkPatterns.Rules patterns, long now, ZoneId zone) {
        var examples = new LinkedHashMap<Target, List<Example>>();
        targets.stream().limit(DISPLAY_LIMIT).forEach(target -> examples.put(target, new ArrayList<>()));
        long since = since(now, zone);
        for (var original : originals) {
            if (original.time < since || original.time > now || original.body.isBlank() || original.body.length() > IntakeProbe.MAX_BODY) continue;
            var target = target(original);
            if (target == null || !examples.containsKey(target) && examples.size() >= DISPLAY_LIMIT) continue;
            var rows = examples.computeIfAbsent(target, ignored -> new ArrayList<>());
            int unchanged = firstChanged(rows, false);
            int changedIndex = firstChanged(rows, true);
            if (changedIndex >= 0 && unchanged >= 0 && rows.get(unchanged).included) continue;
            var old = check(target, original, false, patterns, now, zone);
            var next = check(target, original, true, patterns, now, zone);
            if (old.cause() == IntakeProbe.Cause.COURSE_GROUP || next.cause() == IntakeProbe.Cause.COURSE_GROUP) continue;
            var candidate = next.candidate() == null ? old.candidate() : next.candidate();
            if (candidate == null) continue;
            boolean changed = old.included() != next.included();
            String title = candidate.title();
            String snippet = original.body.replaceAll("https?://\\S+", "链接").replaceAll("\\s+", " ").strip();
            if (snippet.codePointCount(0, snippet.length()) > 96) snippet = snippet.substring(0, snippet.offsetByCodePoints(0, 96)) + "…";
            var row = new Example(target.label, title, snippet, old.included(), next.included(), next.explanation());
            int prior = changed ? changedIndex : unchanged;
            if (prior < 0) rows.add(row);
            else if (!changed && !rows.get(prior).included && row.included) rows.set(prior, row);
        }
        var groups = new ArrayList<Group>();
        examples.forEach((target, rows) -> {
            rows.sort(java.util.Comparator.comparing(Example::changed).reversed());
            groups.add(new Group(target.label, List.copyOf(rows)));
        });
        return new Inspection(List.copyOf(groups), targets.size() > DISPLAY_LIMIT);
    }

    private static int firstChanged(List<Example> rows, boolean changed) {
        for (int index = 0; index < rows.size(); index++) if (rows.get(index).changed() == changed) return index;
        return -1;
    }

    private Target target(Original original) {
        for (var target : targets) if (target.source == original.source &&
                (target.receipt.isEmpty() || original.receipts.contains(target.receipt))) return target;
        if (!broadChats.contains(original.source) || original.context.isBlank()) return null;
        var target = chat(original.source, original.context);
        return original.receipts.contains(target.receipt)
                && !sameRoutes(before.chatRoutes(target.source, target.address), after.chatRoutes(target.source, target.address)) ? target : null;
    }

    private static Target chat(Intake.Source source, String group) {
        return new Target(source, group, source.label + "群「" + group + "」", AgendaSource.groupKey(source, group), null);
    }

    private IntakeProbe.Match check(Target target, Original original, boolean proposed, HomeworkPatterns.Rules patterns, long now, ZoneId zone) {
        var rule = proposed ? after : before;
        var source = original.source;
        String body = original.body;
        String context = original.context;
        long time = original.time;
        if (target.app != null) {
            var binding = proposed ? target.app.after() : target.app.before();
            return binding == null ? new IntakeProbe.Match(null, IntakeProbe.Cause.SOURCE)
                    : binding.probe(context, body, time, zone, rule.excludedKeywords());
        }
        if (ChatGroups.supports(source)) {
            var notice = IntakeProbe.recognize(source, context, body, time, zone, patterns, null);
            IntakeProbe.Match result = null;
            for (var outcome : IntakeProbe.notification(rule, source, target.address, context, body, time, zone, notice.candidate(), ignored -> false)) {
                result = IntakeProbe.strongest(result, outcome.match());
                if (result.included()) break;
            }
            if (result == null) return IntakeProbe.noChatRoute(rule, source, target.address, notice.candidate());
            if (result.included() && result.candidate().kind() == Intake.Kind.HOMEWORK) {
                result = new IntakeProbe.Match(result.candidate(), IntakeProbe.homework(body, notice.learned(),
                        Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), Instant.ofEpochMilli(since(now, zone)).atZone(zone).toLocalDate()));
            }
            return result;
        }
        var route = source == Intake.Source.IMPORT ? rule.forWeb(target.address) : rule.forSource(source);
        var candidate = IntakeProbe.recognize(source, context, body, time, zone, patterns,
                source == Intake.Source.CHAOXING ? Intake.Kind.HOMEWORK : null).candidate();
        if (source == Intake.Source.IMPORT) {
            if (!(proposed ? afterFeeds : beforeFeeds).contains(target.address)) return new IntakeProbe.Match(candidate, IntakeProbe.Cause.FEED_ADDRESS);
            candidate = Intake.applyTopic(route, source, context, body, time, zone, candidate);
        }
        return IntakeProbe.check(route, source, context, body, candidate);
    }

    private static boolean sameRoutes(List<Intake.Rule> before, List<Intake.Rule> after) {
        if (before.size() != after.size()) return false;
        for (int index = 0; index < before.size(); index++) if (!sameRoute(before.get(index), after.get(index))) return false;
        return true;
    }

    private static boolean sameRoute(Intake.Rule before, Intake.Rule after) {
        return before.sources().equals(after.sources()) && before.kinds().equals(after.kinds())
                && before.chatGroups().equals(after.chatGroups()) && before.currentQqCourses() == after.currentQqCourses()
                && (before.kinds().isEmpty() || before.filterScope().equals(after.filterScope()));
    }
}
