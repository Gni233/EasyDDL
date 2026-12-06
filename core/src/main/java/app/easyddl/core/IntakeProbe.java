package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.EnumSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class IntakeProbe {
    public static final String HEADING = "核对原文";
    public static final String ACTION = "核对一条原文";
    public static final String RESULT = "原文核对结果";
    public static final int MAX_BODY = 12_000;
    private static final Pattern COMMAND = Pattern.compile("^(?:请|帮我|我想)?\\s*(?:核对|检查|试一下|测试).{0,45}(?:原文|正文|这(?:一)?条|这段|一条|能否汇入|能不能收)");
    private static final Pattern BODY = Pattern.compile("(?:^|\\R)\\s*(?:原文|正文)\\s*[:：]\\s*");
    private static final Pattern INLINE = Pattern.compile("(?:原文|正文)\\s*[:：]\\s*");
    private static final Pattern GROUP = Pattern.compile("群(?:聊)?\\s*[「『“\"]([^」』”\"\\r\\n]{1,120})[」』”\"]");

    public enum Source {
        QQ("QQ", Intake.Source.QQ), WECHAT("微信", Intake.Source.WECHAT),
        COURSE("课程平台", Intake.Source.CHAOXING), WEB("网页", Intake.Source.IMPORT);

        public final String label;
        public final Intake.Source intake;
        Source(String label, Intake.Source intake) { this.label = label; this.intake = intake; }
        public boolean chat() { return this == QQ || this == WECHAT; }
        @Override public String toString() { return label; }
    }

    public record Request(Source source, String origin, String body) {
        public static Request from(SourceCoverage.Query query) {
            if (query.targets().size() != 1) return new Request(null, "", "");
            var source = switch (query.targets().iterator().next()) {
                case QQ -> Source.QQ;
                case WECHAT -> Source.WECHAT;
                case COURSES, CHAOXING, UCAS -> Source.COURSE;
                case WEB -> Source.WEB;
                default -> null;
            };
            return new Request(source, "", "");
        }
    }

    public record Sample(Source source, String origin, String body, LocalDate sent) {
        public Sample {
            if (source == null) throw new IllegalArgumentException("请选择原文来源。");
            origin = origin.strip();
            body = body.strip();
            if (origin.length() > 2048) throw new IllegalArgumentException("来源名称或地址过长。");
            if (body.isEmpty() || body.length() > MAX_BODY) throw new IllegalArgumentException("请填写 1 至 12000 字的原文。");
        }

        public long time(long now, ZoneId zone) {
            return sent == null ? now : sent.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        }
    }

    public enum Cause {
        INCLUDED, SOURCE, KIND, EXCLUDED_WORD, REQUIRED_WORD, TOPIC, UNRECOGNIZED, GROUP_REQUIRED, GROUP_OUTSIDE,
        COURSE_GROUP, HOMEWORK_DATE, NOT_ANNOUNCEMENT, FEED_ADDRESS
    }

    public record Match(Intake.Candidate candidate, Cause cause, String word) {
        public Match(Intake.Candidate candidate, Cause cause) { this(candidate, cause, ""); }
        public boolean included() { return cause == Cause.INCLUDED; }
        public String explanation() {
            return switch (cause) {
                case INCLUDED -> "原文符合当前汇入规则";
                case SOURCE -> "这个来源未纳入当前汇入规则";
                case KIND -> "识别出的事项类型未纳入当前范围";
                case EXCLUDED_WORD -> "命中排除词「" + word + "」";
                case REQUIRED_WORD -> word.isEmpty() ? "原文和来源名称未命中当前关键词" : "缺少关键词「" + word + "」";
                case TOPIC -> "原文未命中当前主题词";
                case UNRECOGNIZED -> "原文尚未识别为可汇入事项";
                case GROUP_REQUIRED -> "当前范围需要可核对的群聊名称";
                case GROUP_OUTSIDE -> "这个群名未匹配当前汇入范围";
                case COURSE_GROUP -> "缺少能确认本学期课程群的记录";
                case HOMEWORK_DATE -> "发送日期早于作业的四个月范围";
                case NOT_ANNOUNCEMENT -> "原文尚未识别为作业布置或明确变更";
                case FEED_ADDRESS -> "这个地址尚未作为网页源接入";
            };
        }
    }

    public record Route(Intake.Rule rule, Match match) {}
    public record Notice(Intake.Candidate candidate, boolean learned) {}

    public record Section(Sample sample, Intake.Kind kind, String title, Report report) {
        public String row() {
            String status = report.storedIds().size() == 1 ? "已收录"
                    : report.storedIds().isEmpty() ? report.match().explanation() : "找到多处相同原文";
            return kind.label + " · " + title + "  ·  " + status;
        }
    }

    public record Report(Match match, List<Long> storedIds, List<String> notes, List<Section> sections) {
        public Report(Match match, List<Long> storedIds, List<String> notes) {
            this(match, storedIds, notes, List.of());
        }

        public Report {
            storedIds = List.copyOf(storedIds);
            notes = List.copyOf(notes);
            sections = List.copyOf(sections);
        }

        public String text() {
            if (!sections.isEmpty()) return sections.stream().map(Section::row).collect(Collectors.joining("\n"));
            var lines = new java.util.ArrayList<String>();
            if (storedIds.size() == 1) lines.add("已在一个事项的来源原文中找到，可能已与其他来源归并。");
            else if (storedIds.size() > 1) lines.add("多个事项保留了这段原文。可补充准确的来源名称或发送日期再核对。");
            else {
                lines.add(match.explanation());
                if (match.candidate() != null) lines.add("识别为" + match.candidate().kind().label + " · " + match.candidate().title());
                lines.addAll(notes);
            }
            return String.join("\n", lines);
        }
    }

    private IntakeProbe() {}

    public static Report inspect(Sample sample, long now, ZoneId zone, Function<Sample, Report> check) {
        Report whole = check.apply(sample);
        if (!sample.source().chat() || !whole.storedIds().isEmpty()) return whole;
        long time = sample.time(now, zone);
        var parts = ChatNoticeParts.split(sample.source().intake, sample.origin(), sample.body(), time, zone);
        if (parts.isEmpty()) return whole;
        var sections = parts.stream().map(part -> {
            var section = new Sample(sample.source(), sample.origin(), part.body(), sample.sent());
            var candidate = Intake.parse(section.source().intake, section.origin(), section.body(), time, zone, null);
            return new Section(section, part.kind(), candidate.title(), check.apply(section));
        }).collect(Collectors.toList());
        return new Report(null, List.of(), List.of(), sections);
    }

    public static Request read(String raw) {
        var split = BODY.matcher(raw);
        boolean includesBody = split.find();
        if (!includesBody) {
            split = INLINE.matcher(raw);
            includesBody = split.find() && COMMAND.matcher(Intake.normalize(raw.substring(0, split.end()))).find();
        }
        String head = includesBody ? raw.substring(0, split.start()) : raw;
        String intent = includesBody && !head.isBlank() ? head + "原文" : head;
        var coverage = includesBody ? SourceCoverage.read(head) : null;
        if (!COMMAND.matcher(Intake.normalize(intent)).find() && (coverage == null || !coverage.diagnosing())) return null;
        var group = GROUP.matcher(head);
        String origin = group.find() ? group.group(1) : "";
        String plain = GROUP.matcher(Intake.normalize(head)).replaceAll(" ");
        var candidates = EnumSet.noneOf(Source.class);
        if (Intake.QQ_SOURCE.matcher(plain).find()) candidates.add(Source.QQ);
        if (plain.contains("微信")) candidates.add(Source.WECHAT);
        if (plain.contains("学习通") || plain.contains("国科大在线") || plain.contains("课程平台")) candidates.add(Source.COURSE);
        if (plain.contains("网页") || plain.contains("网站")) candidates.add(Source.WEB);
        Source source = candidates.size() == 1 ? candidates.iterator().next() : null;
        return new Request(source, origin, includesBody ? raw.substring(split.end()).strip() : "");
    }

    public static LocalDate date(String raw, LocalDate today) {
        if (raw.isBlank()) return null;
        try {
            var day = LocalDate.parse(raw.strip());
            if (!day.isAfter(today)) return day;
        } catch (java.time.DateTimeException invalid) { }
        throw new IllegalArgumentException("发送或发布日期请填写 YYYY-MM-DD，日期应在今天或之前。");
    }

    public static Notice recognize(Intake.Source source, String origin, String body, long time, ZoneId zone,
                                   HomeworkPatterns.Rules patterns, Intake.Kind chosen) {
        var candidate = Intake.parse(source, origin, body, time, zone, chosen);
        boolean learned = chosen == null && patterns.recognizes(body) && !HomeworkPatterns.question(body);
        if (learned && (candidate == null || candidate.kind() == Intake.Kind.OTHER)) {
            candidate = Intake.parse(source, origin, body, time, zone, Intake.Kind.HOMEWORK);
        }
        return new Notice(candidate, learned);
    }

    public static Match check(Intake.Rule route, Intake.Source source, String context, String body, Intake.Candidate candidate) {
        if (!route.usesSource(source)) return new Match(candidate, Cause.SOURCE);
        if (candidate == null) return new Match(null, Cause.UNRECOGNIZED);
        var proof = route.admission(source, candidate.kind(), context, body, "");
        if (proof.included()) return new Match(candidate, Cause.INCLUDED);
        return new Match(candidate, Cause.valueOf(proof.exclusion().name()), proof.word());
    }

    public static Cause homework(String body, boolean learned, LocalDate sent, LocalDate since) {
        if (sent.isBefore(since)) return Cause.HOMEWORK_DATE;
        return HomeworkPatterns.announcement(body) || learned ? Cause.INCLUDED : Cause.NOT_ANNOUNCEMENT;
    }

    public static Match history(Intake.Rule rule, Intake.Source source, String origin, String body, long time, ZoneId zone,
                                LocalDate since, HomeworkPatterns.Rules learned) {
        var notice = recognize(source, origin, body, time, zone, learned, null);
        var candidate = Intake.applyTopic(rule, source, origin, body, time, zone, notice.candidate());
        var ruleCheck = check(rule, source, origin, body, candidate);
        if (!ruleCheck.included() || candidate.kind() != Intake.Kind.HOMEWORK) return ruleCheck;
        return new Match(candidate, homework(body, notice.learned(), Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), since));
    }

    public static Iterable<Route> notification(Intake.Rule full, Intake.Source source, String group, String context, String body,
                                           long time, ZoneId zone, Intake.Candidate recognized, Predicate<Intake.Rule> courseVerified) {
        return () -> full.chatRoutes(source, group).stream().map(route -> {
            var candidate = Intake.applyTopic(route, source, context, body, time, zone, recognized);
            var outcome = check(route, source, context, body, candidate);
            if (candidate != null && candidate.kind() == Intake.Kind.HOMEWORK && route.kinds().contains(candidate.kind())
                    && route.currentQqCourses() && !courseVerified.test(route)) outcome = new Match(candidate, Cause.COURSE_GROUP);
            return new Route(route, outcome);
        }).iterator();
    }

    public static Match noChatRoute(Intake.Rule rule, Intake.Source source, String group, Intake.Candidate recognized) {
        return new Match(recognized, !rule.usesSource(source) ? Cause.SOURCE : group.isBlank() ? Cause.GROUP_REQUIRED : Cause.GROUP_OUTSIDE);
    }

    public static Match strongest(Match first, Match next) {
        if (first == null || next.included()) return next;
        if (first.included()) return first;
        return strength(next.cause()) > strength(first.cause()) ? next : first;
    }

    private static int strength(Cause cause) {
        return switch (cause) {
            case HOMEWORK_DATE, NOT_ANNOUNCEMENT, COURSE_GROUP -> 3;
            case EXCLUDED_WORD, REQUIRED_WORD, TOPIC -> 2;
            case KIND -> 1;
            default -> 0;
        };
    }

    public static Report textual(Sample sample, List<Long> found, Intake.Rule rule, List<String> feeds,
                                 HomeworkPatterns.Rules learned, long now, ZoneId zone) {
        if (!found.isEmpty()) return new Report(null, found, List.of());
        var notes = new java.util.ArrayList<String>();
        Intake.Source source = sample.source().intake;
        String context = sample.origin();
        long time = sample.time(now, zone);
        boolean web = sample.source() == Source.WEB;
        Intake.Rule scope = rule.forSource(source);
        if (web) {
            String address = context.startsWith("https://") ? FeedReader.address(context).toString() : feeds.size() == 1 ? feeds.get(0) : "";
            if (!address.isEmpty() && !feeds.contains(address)) return new Report(new Match(null, Cause.FEED_ADDRESS), List.of(), List.of());
            scope = address.isEmpty() ? scope : rule.forWeb(address);
            if (address.isEmpty() && !feeds.isEmpty()) notes.add("按网页默认范围核对。填写已接入的地址可核对该来源的专属规则。");
            if (context.startsWith("https://")) context = "";
            if (feeds.isEmpty()) notes.add("尚未添加网页源。");
            if (!address.isEmpty() && rule.calendarFeed(address)) {
                notes.add("此地址按日历接入。原文可核对文字，实际日程取决于日历文件中的事件。");
                return new Report(new Match(null, Cause.UNRECOGNIZED), List.of(), notes);
            }
            notes.add("实际汇入还取决于网页是否读到这段正文、发布日期和分页覆盖。");
        } else notes.add("课程同步还要核对课程目录、作业状态和正式入口。");
        var notice = recognize(source, context, sample.body(), time, zone, learned, web ? null : Intake.Kind.HOMEWORK);
        var candidate = web ? Intake.applyTopic(scope, source, context, sample.body(), time, zone, notice.candidate()) : notice.candidate();
        Match result = check(scope, source, context, sample.body(), candidate);
        if (web && result.included() && candidate.kind() == Intake.Kind.HOMEWORK && sample.sent() != null
                && sample.sent().isBefore(Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4))) {
            result = new Match(candidate, Cause.HOMEWORK_DATE);
        }
        return new Report(result, List.of(), notes);
    }
}
