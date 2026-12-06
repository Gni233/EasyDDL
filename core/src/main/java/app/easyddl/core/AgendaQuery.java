package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public record AgendaQuery(Set<Intake.Kind> kinds, Set<ItemRules.Source> sources, List<String> keywords,
                          Status status, Period period, DateBy dateBy, LocalDate from, LocalDate through,
                          Set<AgendaActivity.Type> activityTypes, AgendaSource target, List<AgendaQuery> alternatives) {
    private static final Set<String> FIELDS = Set.of("kinds", "sources", "keywords", "status", "period", "dateBy", "from", "through", "activityTypes");
    static final int MAX_ALTERNATIVES = 4;
    private static final int KEYWORD_LENGTH = 60;
    private static final Pattern QUESTION = Pattern.compile("有哪些|有哪几|还有什么|有什么|有啥|有没有|还有多少|有多少|有几(?:条|项|个)|还剩(?:哪些|多少)|发生了什么");
    private static final Pattern ACTIVITY = Pattern.compile("变化|变动|动态|发生了什么");
    private static final Pattern TYPES = Pattern.compile("改期|延期|推迟|(?<!已)取消|重新开放|恢复报名|恢复日程|恢复(?=了|的|[？?。！!]*$)|日历缺席|从日历移除");
    private static final String NEXT_SEVEN_DAYS = "(?:未来|接下来)(?:[七7]天|[一1]周)";
    private static final Pattern NEXT_SEVEN_DAYS_PATTERN = Pattern.compile(NEXT_SEVEN_DAYS);
    static final String PERIOD_WORDS = "过期|逾期|今天|昨天|明天|本周|这周|下周|" + NEXT_SEVEN_DAYS + "|最近(?:[七7]天)?|过去[七7]天|近[七7]天";
    private static final Pattern PERIODS = Pattern.compile(PERIOD_WORDS);
    static final String STATUS_WORDS = "已提交|日历未显示|从日历消失|已取消|还未完成|未完成|待做|待办|待处理|要交|已完成|已处理";
    private static final Pattern STATUSES = Pattern.compile(STATUS_WORDS);
    private static final String MODEL_QUERY = "这条查询包含更具体的条件，请用模型查询。";
    private static final Pattern SEARCH = Pattern.compile("^\\s*(?:请|帮我|我想|现在)?\\s*(?:查(?:一下|一查|查|看)|看看|列出|给我看|查看)");
    private static final Pattern PAUSED_TOPIC = Pattern.compile("^(?:(?:" + PERIOD_WORDS + "|" + STATUS_WORDS
            + "|qq|微信|学习通|国科大在线|网页|手动导入)\\s*的?\\s*){0,3}(?:作业|报名|资料|日程|事项)$");
    private static final Pattern PAUSED_QUESTION = Pattern.compile("^(?:(?:看看|查看)\\s*)?(?:(?:" + PERIOD_WORDS
            + ")\\s*)?(?:还有多少|有多少|还剩多少|有哪些|还有哪些|有几(?:条|项|个))[?？!！。]*$");
    private static final Pattern MUTATION = Pattern.compile("^\\s*(?:(?:请|帮我|我想)\\s*)?(?:把|将|汇入|收录|只收|停止|暂停|开启|关闭|设置|修改|调整|删除)");
    private static final Pattern QUOTED = Pattern.compile("「[^」]*」|『[^』]*』|“[^”]*”|\"[^\"]*\"");
    private static final Pattern FOLLOW_UP = Pattern.compile("^(那就|那么|那|换成|改查|只看|再看)?\\s*"
            + "(今天|昨天|明天|本周|这周|下周|" + NEXT_SEVEN_DAYS
            + "|最近(?:[七7]天)?|过去[七7]天|近[七7]天|qq|微信|学习通|国科大在线|网页|手动导入|改期|延期|取消|恢复|日历缺席)(的)?\\s*(呢)?[？?。！!]*$");
    private static final Pattern PREVIOUS = Pattern.compile("^(?:刚才|上次|上一轮)(?:查到的|查询结果|那些|这批)|^(?:这些|那批|其中)");
    private static final Pattern STATUS_FOLLOW_UP = Pattern.compile("^(?:(?:那就|那么|那|只看|改查)\\s*("
            + STATUS_WORDS + ")\\s*的?(?:呢)?|(?:刚才查到的|上次查到的|这批|其中)\\s*(?:里|中)?\\s*("
            + STATUS_WORDS + ")\\s*的?(?:有哪些|还有哪些|呢)?)[？?。！!]*$");
    private static final String LIST_REQUEST = "查一下|查一查|查查|查看|看看|列出|给我看|还有哪些|有哪些|还有什么|有什么|有多少";
    private static final String SOURCE_KIND = "(?:qq|微信|学习通|国科大在线|网页|手动导入)\\s*的?\\s*(?:作业|报名|资料|日程)";
    private static final String LIST_JOIN = "\\s*(?:、|和|与|以及)\\s*";
    private static final Pattern SIMPLE_UNION = Pattern.compile("^(?:请(?:帮我)?|帮我|我想)?\\s*(?:(" + PERIOD_WORDS + ")\\s*的?\\s*)?"
            + "(?:(" + LIST_REQUEST + ")\\s*)?(?:(" + PERIOD_WORDS + ")\\s*的?\\s*)?("
            + SOURCE_KIND + "(?:" + LIST_JOIN + SOURCE_KIND + "){1," + (MAX_ALTERNATIVES - 1) + "})\\s*"
            + "(" + LIST_REQUEST + ")?[？?。！!]*$");
    private static final String GUIDANCE = """
            Convert the current request into filters for a read-only list or count of locally collected items.
            No item text or results are provided. Return one filter object, an anyOf object for separate sets, or {"unsupported":true}.
            A filter object has kinds, sources, keywords, status, period, dateBy and the optional fields described below.
            kinds is an array drawn from HOMEWORK, EVENT (registrations), REFERENCE, OTHER, SCHEDULE (日程). Empty means all.
            sources is an array drawn from QQ, WECHAT, CHAOXING (includes 国科大在线), WEB, IMPORT. Empty means all.
            keywords is an array of up to eight literal phrases to match in titles, course names, or source display names.
            Do not add generic category words as keywords. A keyword can be a requested course or group name.
            status is OPEN (default), DONE (handled), SUBMITTED (confirmed homework submission), CANCELLED (explicitly cancelled),
            SOURCE_MISSING (confirmation that a calendar source no longer lists the item), or ALL.
            period is ANY, TODAY, YESTERDAY, TOMORROW, THIS_WEEK, NEXT_WEEK, NEXT_7_DAYS, LAST_7_DAYS, OVERDUE, NO_DATE or RANGE.
            dateBy is DEADLINE (default), COMPLETED (for when items were handled or submitted), RECEIVED (for items received during a period),
            or ACTIVITY (recent new items and confirmed changes from sources, such as reschedules, cancellations or reopening).
            For ACTIVITY, default status to ALL and period to LAST_7_DAYS unless the user specifies them.
            For ACTIVITY you may return an optional activityTypes array of RECEIVED, RESCHEDULED, CANCELLED, REOPENED,
            or SOURCE_MISSING. Empty means all. If the user asks which events happened (for example 最近哪些日程取消了),
            filter activityTypes and use status ALL, including items that later recovered.
            For a custom RANGE return both from and through as inclusive local YYYY-MM-DD dates, using today to resolve missing years.
            OVERDUE uses DEADLINE and OPEN. NO_DATE means items lacking the requested date.
            Examples: 这周还有哪些作业 => HOMEWORK, OPEN, THIS_WEEK, DEADLINE.
            今天完成了哪些报名 => EVENT, DONE, TODAY, COMPLETED.
            学习通还有什么过期作业 => HOMEWORK, CHAOXING, OPEN, OVERDUE, DEADLINE.
            这周有哪些日程 => SCHEDULE, OPEN, THIS_WEEK, DEADLINE (calendar start time).
            最近微信有什么变化 => WECHAT, ALL, LAST_7_DAYS, ACTIVITY.
            Use confirmedHistory only to resolve references. Translate just the current query, without applying previous actions.
            previousQuery is the last query's filters. For an explicit follow-up such as 刚才查到的里, keep its filters
            except for dimensions the current request changes. Keep its exact dates unless the user changes the period.
            Use the normal defaults for standalone queries. If a follow-up needs previousQuery and there is none, return {"unsupported":true}.
            A single filter object matches all the specified dimensions together. If the request asks for two to four distinct
            sets of items, return {"anyOf":[...]} with one complete filter object per set, in the user's order. Use this when
            different kinds, dates, keywords, or statuses belong to different sources and a single filter object would include
            the wrong combinations. Never nest anyOf or send top-level filters alongside it.
            For example, 这周的 QQ 作业和微信报名 has two filters: QQ + HOMEWORK + THIS_WEEK, WECHAT + EVENT + THIS_WEEK.
            For 今天已处理的资料和明天待报名的活动, use DONE + REFERENCE + TODAY + COMPLETED, then OPEN + EVENT + TOMORROW + DEADLINE.
            For a follow-up about a previousQuery with anyOf, preserve each applicable set and change only the requested dimensions.
            If this cannot be answered by filters over existing items, return {"unsupported":true}.
            """;

    public enum Status { OPEN, DONE, SUBMITTED, CANCELLED, SOURCE_MISSING, ALL }
    public enum Period { ANY, TODAY, YESTERDAY, TOMORROW, THIS_WEEK, NEXT_WEEK, NEXT_7_DAYS, LAST_7_DAYS, OVERDUE, NO_DATE, RANGE }
    public enum DateBy { DEADLINE, COMPLETED, RECEIVED, ACTIVITY }

    public AgendaQuery(Set<Intake.Kind> kinds, Set<ItemRules.Source> sources, List<String> keywords, Status status,
                       Period period, DateBy dateBy, LocalDate from, LocalDate through) {
        this(kinds, sources, keywords, status, period, dateBy, from, through, Set.of());
    }

    public AgendaQuery(Set<Intake.Kind> kinds, Set<ItemRules.Source> sources, List<String> keywords, Status status,
                       Period period, DateBy dateBy, LocalDate from, LocalDate through, Set<AgendaActivity.Type> activityTypes) {
        this(kinds, sources, keywords, status, period, dateBy, from, through, activityTypes, null);
    }

    public AgendaQuery(Set<Intake.Kind> kinds, Set<ItemRules.Source> sources, List<String> keywords, Status status,
                       Period period, DateBy dateBy, LocalDate from, LocalDate through, Set<AgendaActivity.Type> activityTypes,
                       AgendaSource target) {
        this(kinds, sources, keywords, status, period, dateBy, from, through, activityTypes, target, List.of());
    }

    public record Origin(ItemRules.Source source, String name, long receivedAt, java.util.Map<String, Long> receipts, String original) {
        public Origin(ItemRules.Source source, String name, long receivedAt, java.util.Map<String, Long> receipts) {
            this(source, name, receivedAt, receipts, "");
        }
        public Origin(ItemRules.Source source, String name, long receivedAt) { this(source, name, receivedAt, java.util.Map.of()); }
    }
    public record Fact(long id, ItemRules.Facts item, String displayTitle, List<Origin> origins,
                       Long preciseDue, Long completed, boolean done, boolean submitted, boolean cancelled,
                       boolean sample, boolean sourceMissing, List<AgendaActivity> changes,
                       Map<ItemRules.Source, Long> syncedReceipts) {
        public Fact(long id, ItemRules.Facts item, String displayTitle, List<Origin> origins, Long preciseDue, Long completed,
                    boolean done, boolean submitted, boolean cancelled, boolean sample, boolean sourceMissing, List<AgendaActivity> changes) {
            this(id, item, displayTitle, origins, preciseDue, completed, done, submitted, cancelled, sample, sourceMissing, changes, Map.of());
        }
        public Fact(long id, ItemRules.Facts item, String displayTitle, List<Origin> origins, Long preciseDue, Long completed,
                    boolean done, boolean submitted, boolean cancelled, boolean sample, boolean sourceMissing) {
            this(id, item, displayTitle, origins, preciseDue, completed, done, submitted, cancelled, sample, sourceMissing, List.of());
        }
        public Fact(long id, ItemRules.Facts item, String displayTitle, List<Origin> origins, Long preciseDue, Long completed,
                    boolean done, boolean submitted, boolean cancelled, boolean sample) {
            this(id, item, displayTitle, origins, preciseDue, completed, done, submitted, cancelled, sample, false);
        }
    }

    public record Match(Fact fact, AgendaQuery filter, AgendaActivity activity) {
        public AgendaActivity.Key activityKey() { return activity == null ? null : activity.key(); }
        public String caption(Timeline.Point point, LocalDate today, ZoneId zone) {
            return filter.caption(fact, point, today, zone, activity);
        }
    }

    public AgendaQuery {
        kinds = Collections.unmodifiableSet(kinds.isEmpty() ? EnumSet.noneOf(Intake.Kind.class) : EnumSet.copyOf(kinds));
        sources = Collections.unmodifiableSet(sources.isEmpty() ? EnumSet.noneOf(ItemRules.Source.class) : EnumSet.copyOf(sources));
        keywords = Collections.unmodifiableList(new ArrayList<>(keywords));
        activityTypes = activityTypes.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(activityTypes));
        alternatives = List.copyOf(alternatives);
        if (!alternatives.isEmpty() && (alternatives.size() < 2 || alternatives.size() > MAX_ALTERNATIVES
                || alternatives.stream().anyMatch(AgendaQuery::combined)
                || !kinds.isEmpty() || !sources.isEmpty() || !keywords.isEmpty() || target != null || !activityTypes.isEmpty()
                || status != Status.ALL || period != Period.ANY || dateBy != DateBy.DEADLINE || from != null || through != null)) {
            throw new IllegalArgumentException("可将 2 至 " + MAX_ALTERNATIVES + " 组完整的查询条件合在一起。");
        }
        if (!activityTypes.isEmpty() && dateBy != DateBy.ACTIVITY) throw new IllegalArgumentException("变化类型需要按变化日查询。");
        if (target != null && !sources.isEmpty() && !sources.equals(Set.of(target.platform()))) {
            throw new IllegalArgumentException("查询里的平台与简称指向的来源不一致，请明确要查的来源。");
        }
    }

    AgendaQuery scoped(AgendaSource next) {
        if (next == null) return this;
        if (combined()) return union(alternatives.stream().map(filter -> filter.scoped(next)).collect(java.util.stream.Collectors.toList()));
        return new AgendaQuery(kinds, sources, keywords, status, period, dateBy, from, through, activityTypes, next);
    }

    private boolean combined() { return !alternatives.isEmpty(); }

    List<AgendaQuery> filtersInOrder() { return combined() ? alternatives : List.of(this); }

    public boolean usesActivity() { return filtersInOrder().stream().anyMatch(filter -> filter.dateBy == DateBy.ACTIVITY); }
    public boolean usesTargets() { return filtersInOrder().stream().anyMatch(filter -> filter.target != null); }
    public boolean usesApplicationTargets() {
        return filtersInOrder().stream().anyMatch(filter -> filter.target != null && filter.target.platform() == ItemRules.Source.APP);
    }

    boolean usesApplicationIntents() {
        return filtersInOrder().stream().anyMatch(filter -> filter.target != null && filter.target.isApplicationIntent());
    }

    boolean portableSavedQuery() {
        return filtersInOrder().stream().allMatch(filter -> filter.target == null || filter.target.isApplicationIntent());
    }

    AgendaQuery mapTargets(java.util.function.UnaryOperator<AgendaSource> replace) {
        if (combined()) return union(alternatives.stream().map(filter -> filter.mapTargets(replace)).collect(java.util.stream.Collectors.toList()));
        return target == null ? this : scoped(replace.apply(target));
    }

    static AgendaQuery union(List<AgendaQuery> filters) {
        var distinct = filters.stream().distinct().collect(java.util.stream.Collectors.toList());
        if (distinct.size() > MAX_ALTERNATIVES) throw new IllegalArgumentException("一次可查询最多 " + MAX_ALTERNATIVES + " 组条件。");
        if (distinct.size() == 1) return distinct.get(0);
        return new AgendaQuery(Set.of(), Set.of(), List.of(), Status.ALL, Period.ANY, DateBy.DEADLINE, null, null, Set.of(), null, distinct);
    }

    static boolean referencesPrevious(String text) { return PREVIOUS.matcher(text.strip()).find(); }

    static boolean reads(String text) {
        String plain = QUOTED.matcher(text).replaceAll(" ");
        return allowsQuery(plain) && (SEARCH.matcher(plain).find() || QUESTION.matcher(plain).find()
                || plain.contains("哪些") && TYPES.matcher(plain).find());
    }

    static boolean allowsQuery(String text) { return !MUTATION.matcher(text).find(); }

    static AgendaQuery followUp(String text, AgendaQuery previous) {
        var phrase = Intake.normalize(text);
        if (previous != null && previous.combined()) {
            var status = STATUS_FOLLOW_UP.matcher(phrase);
            if (status.matches()) return previous.withStatus(namedStatus(status.group(1) == null ? status.group(2) : status.group(1)));
        }
        var match = FOLLOW_UP.matcher(phrase);
        if (!match.matches() || match.group(1) == null && match.group(4) == null) return null;
        if (previous == null) throw new IllegalArgumentException("请先查一次事项，例如「这周还有哪些作业」，再接着问。");
        String value = match.group(2);
        Period period = namedPeriod(value);
        if (period != null) return previous.withPeriod(period, null, null);
        var events = types(value);
        if (!events.isEmpty()) {
            var matching = previous.filtersInOrder().stream().filter(filter -> filter.dateBy == DateBy.ACTIVITY)
                    .map(filter -> new AgendaQuery(filter.kinds, filter.sources, filter.keywords, filter.status, filter.period,
                            filter.dateBy, filter.from, filter.through, events, filter.target)).collect(java.util.stream.Collectors.toList());
            if (matching.isEmpty()) throw new IllegalArgumentException("请先问「最近有什么变化」，再按变化类型追问。");
            return union(matching);
        }
        ItemRules.Source source = switch (value) {
            case "qq" -> ItemRules.Source.QQ;
            case "微信" -> ItemRules.Source.WECHAT;
            case "学习通", "国科大在线" -> ItemRules.Source.CHAOXING;
            case "网页" -> ItemRules.Source.WEB;
            case "手动导入" -> ItemRules.Source.IMPORT;
            default -> throw new IllegalArgumentException("无法识别查询来源。");
        };
        if (!previous.combined()) return previous.onPlatform(source, null);
        var matching = previous.alternatives.stream().filter(filter -> filter.acceptsPlatform(source))
                .map(filter -> filter.onPlatform(source, filter.target)).collect(java.util.stream.Collectors.toList());
        if (matching.isEmpty()) throw new IllegalArgumentException("上次查询没有包含这个来源，请说出这次要查的类别。");
        return union(matching);
    }

    AgendaQuery withStatus(Status next) {
        var filters = filtersInOrder();
        if (filters.stream().anyMatch(filter -> filter.period == Period.OVERDUE && next != Status.OPEN)) {
            throw new IllegalArgumentException("逾期范围针对待处理事项，请说明这次要查询的日期。");
        }
        return union(filters.stream().map(filter -> new AgendaQuery(filter.kinds, filter.sources, filter.keywords,
                next, filter.period, filter.dateBy, filter.from, filter.through, filter.activityTypes, filter.target))
                .collect(java.util.stream.Collectors.toList()));
    }

    AgendaQuery withPeriod(Period next, LocalDate start, LocalDate end) {
        if (combined()) return union(alternatives.stream().map(filter -> filter.withPeriod(next, start, end))
                .collect(java.util.stream.Collectors.toList()));
        if (next == Period.OVERDUE && (status != Status.OPEN || dateBy != DateBy.DEADLINE)) {
            throw new IllegalArgumentException("逾期范围针对按截止时间查的待处理事项。");
        }
        return new AgendaQuery(kinds, sources, keywords, status, next, dateBy, start, end, activityTypes, target);
    }

    private boolean acceptsPlatform(ItemRules.Source platform) {
        return (target == null || target.platform() == platform) && (sources.isEmpty() || sources.contains(platform));
    }

    AgendaQuery only(AgendaSource next) {
        var matching = filtersInOrder().stream().filter(filter -> filter.acceptsPlatform(next.platform())
                        && (filter.target == null || filter.target.key().equals(next.key())))
                .map(filter -> filter.onPlatform(next.platform(), next)).collect(java.util.stream.Collectors.toList());
        if (matching.isEmpty()) throw new IllegalArgumentException("上次查询没有包含「" + next.label() + "」，请发起一次新的查询。");
        return union(matching);
    }

    private AgendaQuery onPlatform(ItemRules.Source platform, AgendaSource scoped) {
        return new AgendaQuery(kinds, Set.of(platform), keywords, status, period, dateBy, from, through, activityTypes, scoped);
    }

    AgendaQuery scopedToPrevious(AgendaQuery previous) {
        if (!previous.combined()) return scoped(previous.target);
        var refined = new ArrayList<AgendaQuery>();
        for (var filter : filtersInOrder()) {
            var comparable = previous.alternatives.stream()
                    .filter(prior -> keepsWithin(filter.kinds, prior.kinds) && keepsWithin(filter.sources, prior.sources)
                            && (prior.target == null || filter.sources.isEmpty() || filter.sources.equals(Set.of(prior.target.platform()))))
                    .map(AgendaQuery::target).distinct().collect(java.util.stream.Collectors.toList());
            if (comparable.size() != 1) throw new IllegalArgumentException("请说明上次查询里要继续看的类别和来源。");
            refined.add(filter.scoped(comparable.get(0)));
        }
        return union(refined);
    }

    private static <T> boolean keepsWithin(Set<T> next, Set<T> previous) {
        return previous.isEmpty() || !next.isEmpty() && previous.containsAll(next);
    }

    static Period namedPeriod(String value) {
        if (NEXT_SEVEN_DAYS_PATTERN.matcher(value).matches()) return Period.NEXT_7_DAYS;
        return switch (value) {
            case "过期", "逾期" -> Period.OVERDUE;
            case "今天" -> Period.TODAY;
            case "昨天" -> Period.YESTERDAY;
            case "明天" -> Period.TOMORROW;
            case "本周", "这周" -> Period.THIS_WEEK;
            case "下周" -> Period.NEXT_WEEK;
            case "最近", "最近七天", "最近7天", "过去七天", "过去7天", "近七天", "近7天" -> Period.LAST_7_DAYS;
            default -> null;
        };
    }

    static Status namedStatus(String value) {
        return switch (value) {
            case "已提交" -> Status.SUBMITTED;
            case "日历未显示", "从日历消失" -> Status.SOURCE_MISSING;
            case "已取消" -> Status.CANCELLED;
            case "已完成", "已处理" -> Status.DONE;
            default -> Status.OPEN;
        };
    }

    static AgendaQuery local(String text) {
        String phrase = Intake.normalize(text);
        var combined = simpleUnion(phrase);
        return combined == null ? singleLocal(phrase) : combined;
    }

    static String explicitPeriod(String text) { return firstWord(PERIODS, text); }
    static String explicitStatus(String text) { return firstWord(STATUSES, text); }

    private static String firstWord(Pattern words, String text) {
        var matcher = words.matcher(QUOTED.matcher(text).replaceAll(" "));
        return matcher.find() ? matcher.group() : "";
    }

    private static AgendaQuery simpleUnion(String phrase) {
        var matched = SIMPLE_UNION.matcher(phrase);
        if (!matched.matches() || matched.group(2) == null && matched.group(5) == null) return null;
        String firstDate = matched.group(1), secondDate = matched.group(3);
        if (firstDate != null && secondDate != null && namedPeriod(firstDate) != namedPeriod(secondDate)) return null;
        String shared = firstDate != null ? firstDate : secondDate == null ? "" : secondDate;
        var filters = new ArrayList<AgendaQuery>();
        for (var pair : matched.group(4).split(LIST_JOIN)) filters.add(singleLocal(shared + " " + pair));
        return union(filters);
    }

    private static AgendaQuery singleLocal(String phrase) {
        var kinds = EnumSet.noneOf(Intake.Kind.class);
        if (phrase.contains("作业")) kinds.add(Intake.Kind.HOMEWORK);
        if (phrase.contains("报名")) kinds.add(Intake.Kind.EVENT);
        if (phrase.contains("资料")) kinds.add(Intake.Kind.REFERENCE);
        if (phrase.contains("日程")) kinds.add(Intake.Kind.SCHEDULE);
        var sources = EnumSet.noneOf(ItemRules.Source.class);
        if (Intake.QQ_SOURCE.matcher(phrase).find()) sources.add(ItemRules.Source.QQ);
        if (phrase.contains("微信")) sources.add(ItemRules.Source.WECHAT);
        if (phrase.contains("学习通") || phrase.contains("国科大在线")) sources.add(ItemRules.Source.CHAOXING);
        if (phrase.contains("网页")) sources.add(ItemRules.Source.WEB);
        if (phrase.contains("手动导入")) sources.add(ItemRules.Source.IMPORT);
        var events = types(phrase);
        boolean activity = ACTIVITY.matcher(phrase).find() || !events.isEmpty();
        boolean received = phrase.contains("新收录") || phrase.contains("刚收录");
        var periods = EnumSet.noneOf(Period.class);
        var dates = PERIODS.matcher(phrase);
        while (dates.find()) periods.add(namedPeriod(dates.group()));
        var statuses = EnumSet.noneOf(Status.class);
        var stateWords = STATUSES.matcher(phrase);
        while (stateWords.find()) statuses.add(namedStatus(stateWords.group()));
        if (periods.size() > 1 || statuses.size() > 1 || sources.size() > 1 && kinds.size() > 1
                || periods.contains(Period.OVERDUE) && (activity || received || !statuses.isEmpty() && !statuses.contains(Status.OPEN))) {
            throw new IllegalArgumentException(MODEL_QUERY);
        }
        Period period = periods.isEmpty() ? (activity ? Period.LAST_7_DAYS : Period.ANY) : periods.iterator().next();
        Status status = !statuses.isEmpty() ? statuses.iterator().next() : activity || received ? Status.ALL : Status.OPEN;
        if (activity && received && !events.isEmpty()) events.add(AgendaActivity.Type.RECEIVED);
        String remainder = TYPES.matcher(phrase).replaceAll("").replaceAll("请|帮我|我想|现在|查一下|查一查|查查|查看|看看|再看|列出|给我看|还有哪些|有哪些|还有什么|有什么|有没有"
                + "|还有多少|有多少|还?有几(?:条|项|个)?|有哪几(?:条|项|个)?|还剩哪些|还剩多少|" + PERIOD_WORDS + "|" + STATUS_WORDS
                + "|国科大在线|学习通|qq|微信|网页|手动导入|作业|报名|资料|日程|事项"
                + "|新收录|刚收录|变化|变动|动态|发生了什么|有啥|哪些|的|和|了|[\\s？?！!。,.，、]", "");
        if (!remainder.isEmpty()) throw new IllegalArgumentException(MODEL_QUERY);
        DateBy basis = period == Period.OVERDUE ? DateBy.DEADLINE : activity ? DateBy.ACTIVITY : received ? DateBy.RECEIVED
                : status == Status.OPEN ? DateBy.DEADLINE : DateBy.COMPLETED;
        return new AgendaQuery(kinds, sources, List.of(), status, period, basis, null, null,
                basis == DateBy.ACTIVITY ? events : Set.of());
    }

    private static Set<AgendaActivity.Type> types(String phrase) {
        var events = EnumSet.noneOf(AgendaActivity.Type.class);
        var matches = TYPES.matcher(phrase);
        while (matches.find()) {
            var event = switch (matches.group()) {
                case "改期", "延期", "推迟" -> AgendaActivity.Type.RESCHEDULED;
                case "取消" -> AgendaActivity.Type.CANCELLED;
                case "日历缺席", "从日历移除" -> AgendaActivity.Type.SOURCE_MISSING;
                default -> AgendaActivity.Type.REOPENED;
            };
            events.add(event);
        }
        return events;
    }

    static AgendaQuery completeLocal(String text) {
        if (!reads(text)) return null;
        try { return local(text); }
        catch (IllegalArgumentException specific) { return null; }
    }

    static AgendaQuery pausedLocal(String text, String topic, String question) {
        String head = Intake.normalize(topic);
        if (!SEARCH.matcher(head).find() && !PAUSED_TOPIC.matcher(head).matches()) return null;
        if (!PAUSED_QUESTION.matcher(Intake.normalize(question)).matches()) return null;
        return completeLocal(text);
    }

    AgendaQuery withKeyword(String keyword) {
        if (combined() || keyword.length() > KEYWORD_LENGTH) return null;
        var words = new ArrayList<>(keywords);
        words.add(keyword);
        return new AgendaQuery(kinds, sources, words, status, period, dateBy, from, through, activityTypes, target);
    }

    static AgendaQuery namedLocal(List<SourceAlias.QueryPart> parts) {
        return union(parts.stream().map(part -> {
            var filter = part.platform() == ItemRules.Source.APP ? AppAgenda.local(part.target(), part.filters()) : local(part.filters());
            return bindNamedFilter(filter, part);
        }).collect(java.util.stream.Collectors.toList()));
    }

    static AgendaQuery namedModel(String model, List<SourceAlias.QueryPart> parts, InstructionPlan.Complete complete) throws Exception {
        return namedModel(model, parts, LocalDate.now(), complete);
    }

    static AgendaQuery namedModel(String model, List<SourceAlias.QueryPart> parts, LocalDate today,
                                 InstructionPlan.Complete complete) throws Exception {
        try { return namedLocal(parts); }
        catch (IllegalArgumentException specific) {
            var sets = new JSONArray();
            for (var part : parts) sets.put(new JSONObject().put("instruction", part.filters()).put("platform", part.platform().name()));
            var input = new JSONObject().put("sets", sets).put("today", today.toString());
            var guide = GUIDANCE + """

                    When given sets, output exactly {"anyOf":[...]} with one complete filter object per input set, in the same order.
                    The app has already bound each set to its source. Use its platform or an empty sources array.
                    The source names were removed. Compile the other clauses, including any qualifier that explicitly applies to all sets.
                    Return {"unsupported":true} if a set mixes querying with another action or cannot be resolved.
                    """;
            if (parts.stream().anyMatch(part -> part.platform() == ItemRules.Source.APP)) guide += """
                    For APP sets only, interpret each keyword as a literal phrase in a notification from that app.
                    Use RECEIVED and ALL by default for APP sets. Preserve explicit dates for deadlines, activity and completion,
                    and use OPEN when the user explicitly asks for pending, upcoming or overdue items.
                    """;
            var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", guide))
                    .put(new JSONObject().put("role", "user").put("content", input.toString()));
            var result = ModelRules.object(complete.run(ModelRules.jsonRequest(model, messages, 1200).put("stream", false).put("temperature", 0)));
            var filters = result.optJSONArray("anyOf");
            if (result.length() != 1 || filters == null || filters.length() != parts.size()) {
                throw new IllegalArgumentException("无法对应每一组查询条件，请写明各组要看的事项。");
            }
            var bound = new ArrayList<AgendaQuery>();
            for (int i = 0; i < parts.size(); i++) bound.add(bindNamedFilter(parseFilter(filters.getJSONObject(i), false), parts.get(i)));
            return union(bound);
        }
    }

    private static AgendaQuery bindNamedFilter(AgendaQuery filter, SourceAlias.QueryPart part) {
        if (filter.combined() || !filter.sources.isEmpty() && !filter.sources.equals(Set.of(part.platform()))) {
            throw new IllegalArgumentException("查询里的平台与这组的来源不一致，请明确要查的来源。");
        }
        return filter.onPlatform(part.platform(), part.target());
    }

    static JSONObject request(String model, String instruction, LocalDate today, InstructionMemory memory,
                              AgendaQuery previous) throws Exception {
        return request(model, instruction, today, memory, previous, "");
    }

    static JSONObject request(String model, String instruction, LocalDate today, InstructionMemory memory,
                              AgendaQuery previous, String additionalGuidance) throws Exception {
        var data = memory.modelContext(new JSONObject().put("instruction", instruction).put("today", today.toString()));
        if (previous != null) data.put("previousQuery", previous.filters());
        var messages = new JSONArray().put(new JSONObject().put("role", "system")
                .put("content", GUIDANCE + additionalGuidance + memory.modelGuidance()))
                .put(new JSONObject().put("role", "user").put("content", data.toString()));
        return ModelRules.jsonRequest(model, messages, 1200).put("stream", false).put("temperature", 0);
    }

    public JSONObject json() throws Exception {
        if (combined()) {
            var parts = new JSONArray();
            for (var part : alternatives) parts.put(part.json());
            return new JSONObject().put("anyOf", parts);
        }
        var data = filters();
        if (target != null) {
            var source = new JSONObject().put("platform", target.platform().name()).put("key", target.key()).put("label", target.label());
            if (target.isApplicationIntent()) source.put("applicationIntent", true);
            data.put("target", source);
        }
        return data;
    }

    private JSONObject filters() throws Exception {
        if (combined()) {
            var parts = new JSONArray();
            for (var part : alternatives) parts.put(part.filters());
            return new JSONObject().put("anyOf", parts);
        }
        var data = new JSONObject().put("kinds", new JSONArray(kinds.stream().map(Enum::name).collect(java.util.stream.Collectors.toList())))
                .put("sources", new JSONArray(sources.stream().map(Enum::name).collect(java.util.stream.Collectors.toList())))
                .put("keywords", new JSONArray(keywords)).put("status", status.name()).put("period", period.name())
                .put("dateBy", dateBy.name());
        if (period == Period.RANGE) data.put("from", from.toString()).put("through", through.toString());
        if (!activityTypes.isEmpty()) data.put("activityTypes", new JSONArray(activityTypes.stream().map(Enum::name).collect(java.util.stream.Collectors.toList())));
        return data;
    }

    public static AgendaQuery stored(String value) {
        if (value.isBlank() || value.length() > 16384) return null;
        try { return parse(new JSONObject(value), true); }
        catch (Exception invalid) { return null; }
    }

    static AgendaQuery response(String content) throws Exception {
        return parse(ModelRules.object(content), false);
    }

    private static AgendaQuery parse(JSONObject data, boolean local) throws Exception {
        if (data.has("unsupported")) throw new IllegalArgumentException("可以查询本机事项的类型、来源、标题、日期和处理状态。");
        if (!data.has("anyOf")) return parseFilter(data, local);
        var parts = data.getJSONArray("anyOf");
        if (data.length() != 1 || parts.length() < 2 || parts.length() > MAX_ALTERNATIVES) {
            throw new IllegalArgumentException("可将 2 至 " + MAX_ALTERNATIVES + " 组完整的查询条件合在一起。");
        }
        var filters = new ArrayList<AgendaQuery>();
        for (int i = 0; i < parts.length(); i++) filters.add(parseFilter(parts.getJSONObject(i), local));
        return union(filters);
    }

    private static AgendaQuery parseFilter(JSONObject data, boolean local) throws Exception {
        var saved = local ? data.remove("target") : null;
        for (var keys = data.keys(); keys.hasNext(); ) if (!FIELDS.contains(keys.next())) {
            throw new IllegalArgumentException("模型返回了查询范围之外的设置。");
        }
        var kinds = names(data.getJSONArray("kinds"), Intake.Kind.class);
        var sources = names(data.getJSONArray("sources"), ItemRules.Source.class);
        var words = data.getJSONArray("keywords");
        if (words.length() > 8) throw new IllegalArgumentException("查询最多使用八个关键词。");
        var keywords = new ArrayList<String>();
        for (int i = 0; i < words.length(); i++) {
            String value = words.getString(i).trim();
            if (value.isBlank() || value.length() > KEYWORD_LENGTH || value.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("查询关键词格式无效。");
            }
            keywords.add(value);
        }
        var status = Status.valueOf(data.getString("status"));
        var period = Period.valueOf(data.getString("period"));
        var basis = DateBy.valueOf(data.getString("dateBy"));
        LocalDate from = null;
        LocalDate through = null;
        if (period == Period.RANGE) {
            from = LocalDate.parse(data.getString("from"));
            through = LocalDate.parse(data.getString("through"));
            if (from.isAfter(through)) throw new IllegalArgumentException("查询的开始日期应早于或等于结束日期。");
        }
        if (period == Period.OVERDUE && (status != Status.OPEN || basis != DateBy.DEADLINE)) {
            throw new IllegalArgumentException("逾期查询需要使用待处理事项的截止时间。");
        }
        var activityTypes = data.has("activityTypes") ? names(data.getJSONArray("activityTypes"), AgendaActivity.Type.class) : Set.<AgendaActivity.Type>of();
        var query = new AgendaQuery(kinds, sources, keywords, status, period, basis, from, through, activityTypes);
        if (saved == null) return query;
        if (!(saved instanceof JSONObject target)) throw new IllegalArgumentException("无法读取所保存的查询来源。");
        return query.scoped(new AgendaSource(ItemRules.Source.valueOf(target.getString("platform")), target.getString("key"),
                target.getString("label"), target.optBoolean("applicationIntent", false)));
    }

    private static <E extends Enum<E>> EnumSet<E> names(JSONArray choices, Class<E> type) throws Exception {
        var values = EnumSet.noneOf(type);
        if (choices.length() > type.getEnumConstants().length) throw new IllegalArgumentException("查询范围超出可用选项。");
        for (int i = 0; i < choices.length(); i++) values.add(Enum.valueOf(type, choices.getString(i).toUpperCase(Locale.ROOT)));
        return values;
    }

    public AgendaQuery anchor(LocalDate today) {
        if (combined()) return union(alternatives.stream().map(filter -> filter.anchor(today)).collect(java.util.stream.Collectors.toList()));
        LocalDate start = switch (period) {
            case TODAY, NEXT_7_DAYS -> today;
            case YESTERDAY -> today.minusDays(1);
            case LAST_7_DAYS -> today.minusDays(6);
            case TOMORROW -> today.plusDays(1);
            case THIS_WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case NEXT_WEEK -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
            default -> null;
        };
        if (start == null) return this;
        LocalDate end = period == Period.TODAY || period == Period.YESTERDAY || period == Period.TOMORROW ? start : start.plusDays(6);
        return new AgendaQuery(kinds, sources, keywords, status, Period.RANGE, dateBy, start, end, activityTypes, target);
    }

    public List<Fact> find(List<Fact> items, long time, ZoneId zone) {
        return results(items, time, zone).stream().map(Match::fact).collect(java.util.stream.Collectors.toList());
    }

    public List<Match> results(List<Fact> items, long time, ZoneId zone) {
        LocalDate today = day(time, zone);
        var filters = anchor(today).filtersInOrder();
        var basis = filters.get(0).dateBy;
        boolean sameBasis = filters.stream().allMatch(filter -> filter.dateBy == basis);
        var matches = new java.util.LinkedHashMap<Long, Match>();
        for (var filter : filters) {
            var rows = new ArrayList<Match>();
            for (var item : items) {
                if (!filter.matchesFields(item)) continue;
                if (filter.dateBy == DateBy.ACTIVITY) {
                    var activity = filter.activity(item, zone);
                    if (activity != null) rows.add(new Match(item, filter, activity));
                } else if (filter.matchesDate(item, today, time, zone)) rows.add(new Match(item, filter, null));
            }
            if (!sameBasis) rows.sort(order(filter.dateBy, zone));
            for (var match : rows) matches.merge(match.fact.id, match, (first, next) ->
                    sameBasis && basis == DateBy.ACTIVITY && next.activity.at() > first.activity.at() ? next : first);
        }
        var result = new ArrayList<>(matches.values());
        if (sameBasis) result.sort(order(basis, zone));
        return result;
    }

    private static Comparator<Match> order(DateBy basis, ZoneId zone) {
        if (basis == DateBy.ACTIVITY) {
            return Comparator.comparingLong((Match match) -> match.activity.at()).reversed().thenComparingLong(match -> match.fact.id);
        }
        return Comparator.comparing((Match match) -> match.filter.basis(match.fact, zone), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(match -> match.fact.preciseDue, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(match -> match.fact.id);
    }

    public boolean relatesToUpdate(Fact item, AgendaActivity event, long time, ZoneId zone) {
        LocalDate today = day(time, zone);
        var before = priorUpdateFact(item, event, zone);
        for (var filter : anchor(today).filtersInOrder()) {
            if (filter.matchesUpdate(item, event, today, time, zone)
                    || before != null && filter.matchesUpdate(before, event, today, time, zone)) return true;
        }
        return false;
    }

    private boolean matchesUpdate(Fact item, AgendaActivity event, LocalDate today, long time, ZoneId zone) {
        if (!matchesFields(item)) return false;
        if (dateBy != DateBy.ACTIVITY) return matchesDate(item, today, time, zone);
        return event == null ? receipt(item, zone) != null : applicationEvent(item, event) && acceptsType(event.type())
                && (sources.isEmpty() || sources.contains(event.source())) && acceptsActivityDay(event.at(), zone);
    }

    private static Fact priorUpdateFact(Fact item, AgendaActivity event, ZoneId zone) {
        if (event == null) return null;
        boolean closed = !item.submitted && (event.type() == AgendaActivity.Type.CANCELLED && item.cancelled
                || event.type() == AgendaActivity.Type.SOURCE_MISSING && item.sourceMissing);
        var earlier = event.before();
        if (!closed && earlier == null) return null;
        var previous = earlier == null ? item.item : new ItemRules.Facts(item.item.kind(), item.item.title(), item.item.course(),
                item.item.sources(), earlier.time() == null ? earlier.day() : day(earlier.time(), zone), item.item.applicationTexts(), item.item.chapter());
        return new Fact(item.id, previous, item.displayTitle, item.origins, earlier == null ? item.preciseDue : earlier.time(),
                closed ? null : item.completed, !closed && item.done, item.submitted, !closed && item.cancelled,
                item.sample, !closed && item.sourceMissing, item.changes, item.syncedReceipts);
    }

    private boolean matchesFields(Fact row) {
        if (!kinds.isEmpty() && !kinds.contains(row.item.kind()) || !sources.isEmpty()
                && Collections.disjoint(sources, row.item.sources()) && Collections.disjoint(sources, row.syncedReceipts.keySet())) return false;
        if (target != null && row.origins().stream().noneMatch(this::chosenOrigin)) return false;
        boolean matchesStatus = switch (status) {
            case OPEN -> !row.done && !row.cancelled && !row.sourceMissing;
            case DONE -> row.done && !row.cancelled && !row.sourceMissing;
            case SUBMITTED -> row.submitted;
            case CANCELLED -> row.cancelled;
            case SOURCE_MISSING -> row.sourceMissing;
            case ALL -> true;
        };
        if (!matchesStatus) return false;
        if (!keywords.isEmpty()) {
            if (applicationTarget()) return row.origins.stream().anyMatch(this::applicationOriginal);
            String origins = row.origins.stream().filter(this::chosenOrigin).map(Origin::name)
                    .collect(java.util.stream.Collectors.joining("\n"));
            String haystack = Intake.normalize(row.displayTitle + "\n" + row.item.title() + "\n" + row.item.course() + "\n" + origins);
            if (keywords.stream().anyMatch(word -> !haystack.contains(Intake.normalize(word)))) return false;
        }
        return true;
    }

    private boolean matchesDate(Fact row, LocalDate today, long time, ZoneId zone) {
        LocalDate date = basis(row, zone);
        return switch (period) {
            case ANY -> true;
            case NO_DATE -> date == null;
            case OVERDUE -> row.preciseDue != null ? row.preciseDue < time : date != null && date.isBefore(today);
            case RANGE -> date != null && !date.isBefore(from) && !date.isAfter(through);
            default -> throw new IllegalStateException("Relative query must be anchored before matching.");
        };
    }

    public LocalDate basis(Fact fact, ZoneId zone) {
        return switch (dateBy) {
            case DEADLINE -> fact.item.date();
            case COMPLETED -> day(fact.completed, zone);
            case RECEIVED -> applicationTarget()
                    ? day(fact.origins().stream().filter(this::applicationOriginal).map(this::receiptTime)
                            .filter(at -> period != Period.RANGE || acceptsActivityDay(at, zone)).max(Long::compare).orElse(null), zone)
                    : day(receiptOrigins(fact).filter(this::chosenOrigin).map(this::receiptTime).min(Long::compare).orElse(null), zone);
            case ACTIVITY -> {
                var event = activity(fact, zone);
                yield event == null ? null : day(event.at(), zone);
            }
        };
    }

    // Only date calculations use these unnamed records. Group matching still requires a local receipt.
    private Stream<Origin> receiptOrigins(Fact fact) {
        var originals = fact.origins.stream();
        if (target != null || fact.syncedReceipts.isEmpty()) return originals;
        return Stream.concat(originals, fact.syncedReceipts.entrySet().stream()
                .map(entry -> new Origin(entry.getKey(), "", entry.getValue())));
    }

    private AgendaActivity receipt(Fact fact, ZoneId zone) {
        if (!acceptsType(AgendaActivity.Type.RECEIVED)) return null;
        if (applicationTarget()) return fact.origins().stream().filter(this::applicationOriginal)
                .map(this::receiptTime).filter(at -> acceptsActivityDay(at, zone)).max(Long::compare)
                .map(at -> new AgendaActivity(AgendaActivity.Type.RECEIVED, ItemRules.Source.APP, at)).orElse(null);
        var first = receiptOrigins(fact).filter(origin -> target == null || chosenOrigin(origin))
                .filter(origin -> receiptTime(origin) > 0)
                .min(Comparator.comparingLong(this::receiptTime).thenComparing(origin -> !chosenOrigin(origin))).orElse(null);
        return first != null && chosenOrigin(first) && acceptsActivityDay(receiptTime(first), zone)
                ? new AgendaActivity(AgendaActivity.Type.RECEIVED, first.source(), receiptTime(first)) : null;
    }

    private AgendaActivity activity(Fact fact, ZoneId zone) {
        AgendaActivity latest = receipt(fact, zone);
        for (var event : fact.changes()) {
            if (applicationEvent(fact, event) && acceptsType(event.type())
                    && (sources.isEmpty() || sources.contains(event.source())) && acceptsActivityDay(event.at(), zone)
                    && (latest == null || event.at() >= latest.at())) latest = event;
        }
        return latest;
    }

    private boolean acceptsType(AgendaActivity.Type type) { return activityTypes.isEmpty() || activityTypes.contains(type); }

    public AgendaActivity.Key activityKey(Fact fact, LocalDate today, ZoneId zone) {
        var event = dateBy == DateBy.ACTIVITY ? anchor(today).activity(fact, zone) : null;
        return event == null ? null : event.key();
    }

    private boolean acceptsActivityDay(long at, ZoneId zone) {
        if (at <= 0) return false;
        if (period == Period.ANY) return true;
        if (period != Period.RANGE) return false;
        var date = day(at, zone);
        return !date.isBefore(from) && !date.isAfter(through);
    }

    private boolean chosenOrigin(Origin origin) {
        return (sources.isEmpty() || sources.contains(origin.source)) && (target == null || target.includes(origin));
    }

    private boolean applicationTarget() { return target != null && target.platform() == ItemRules.Source.APP; }

    private boolean applicationOriginal(Origin origin) {
        if (!chosenOrigin(origin)) return false;
        String text = Intake.normalize(origin.original());
        return keywords.stream().allMatch(word -> text.contains(Intake.normalize(word)));
    }

    private boolean applicationEvent(Fact fact, AgendaActivity event) {
        return !applicationTarget() || event.source() == ItemRules.Source.APP
                && fact.origins().stream().anyMatch(origin -> applicationOriginal(origin) && receiptTime(origin) == event.at());
    }

    private long receiptTime(Origin origin) { return target == null ? origin.receivedAt : origin.receipts.get(target.key()); }

    public String emptyText(List<Fact> items) {
        if (filtersInOrder().stream().anyMatch(filter -> filter.missingReceipts(items))) {
            return "没有符合条件的已收录事项。缺少明确来源的旧记录，在再次核对来源后可参与查询。";
        }
        return "没有符合条件的已收录事项。";
    }

    private boolean missingReceipts(List<Fact> items) {
        return target != null && items.stream().filter(item -> !item.sample && (kinds.isEmpty() || kinds.contains(item.item.kind())))
                .flatMap(item -> item.origins.stream()).anyMatch(origin -> origin.source == target.platform() && origin.receipts.isEmpty());
    }

    public String caption(Fact fact, Timeline.Point point, LocalDate today, ZoneId zone) {
        var event = dateBy == DateBy.ACTIVITY ? anchor(today).activity(fact, zone) : null;
        return caption(fact, point, today, zone, event);
    }

    private String caption(Fact fact, Timeline.Point point, LocalDate today, ZoneId zone, AgendaActivity event) {
        LocalDate date = event == null ? basis(fact, zone) : day(event.at(), zone);
        String when = switch (dateBy) {
            case DEADLINE -> point.scanTime(fact.item.kind(), today, true);
            case COMPLETED -> date == null ? "" : Timeline.label(date, today) + (fact.sourceMissing ? "核对" : fact.cancelled ? "取消" : "处理");
            case RECEIVED -> date == null ? "" : Timeline.label(date, today) + "收录";
            case ACTIVITY -> event == null ? "" : Timeline.label(date, today) + " · " + event.type().label;
        };
        String state = fact.sourceMissing ? GeneralItems.Status.SOURCE_MISSING.label : fact.cancelled ? "已取消"
                : fact.submitted ? "已提交" : fact.done ? "已处理" : "";
        var details = new ArrayList<String>();
        if (!when.isEmpty()) details.add(when);
        boolean repeatedState = event != null && (fact.cancelled && event.type() == AgendaActivity.Type.CANCELLED
                || fact.sourceMissing && event.type() == AgendaActivity.Type.SOURCE_MISSING);
        if (!state.isEmpty() && !repeatedState) details.add(state);
        if (fact.sample) details.add("示例");
        return String.join(" · ", details);
    }

    public String summary() {
        if (combined()) return alternatives.stream().map(AgendaQuery::summary).collect(java.util.stream.Collectors.joining(" / "));
        var tokens = new ArrayList<String>();
        if (target != null) tokens.add(target.label());
        else if (!sources.isEmpty()) tokens.add(String.join("、", sources.stream().map(source -> source.label).collect(java.util.stream.Collectors.toList())));
        tokens.add(kinds.isEmpty() ? "事项" : String.join("、", kinds.stream().map(kind -> kind.label).collect(java.util.stream.Collectors.toList())));
        if (status != Status.ALL) tokens.add(switch (status) {
            case OPEN -> "待处理";
            case DONE -> "已处理";
            case SUBMITTED -> "已提交";
            case CANCELLED -> "已取消";
            case SOURCE_MISSING -> GeneralItems.Status.SOURCE_MISSING.label;
            default -> "";
        });
        if (period != Period.ANY) tokens.add(switch (period) {
            case TODAY -> "今天";
            case YESTERDAY -> "昨天";
            case TOMORROW -> "明天";
            case THIS_WEEK -> "本周";
            case NEXT_WEEK -> "下周";
            case NEXT_7_DAYS -> "未来七天";
            case LAST_7_DAYS -> "最近七天";
            case NO_DATE -> "日期待确认";
            case OVERDUE -> "已逾期";
            case RANGE -> from.equals(through) ? from.toString() : from + " 至 " + through;
            default -> "";
        });
        if (period != Period.ANY && period != Period.OVERDUE) tokens.add(switch (dateBy) {
            case DEADLINE -> kinds.contains(Intake.Kind.SCHEDULE) ? kinds.size() == 1 ? "按开始日" : "按事项日期" : "按截止日";
            case COMPLETED -> "按处理日";
            case RECEIVED -> "按收录日";
            case ACTIVITY -> "按变化日";
        });
        if (!keywords.isEmpty()) tokens.add(String.join("、", keywords));
        if (!activityTypes.isEmpty()) tokens.add(activityTypes.stream().map(event -> event.label).collect(java.util.stream.Collectors.joining("、")));
        return String.join(" · ", tokens);
    }

    private static LocalDate day(Long time, ZoneId zone) {
        return time == null ? null : Instant.ofEpochMilli(time).atZone(zone).toLocalDate();
    }
}
