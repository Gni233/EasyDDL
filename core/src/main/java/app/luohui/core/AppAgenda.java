package app.luohui.core;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Interprets a read-only query whose application identity was confirmed on this device. */
public final class AppAgenda {
    private static final String ASK = "还有哪些|有哪些|还有什么|有什么|有多少|有几条|查一下|查一查|查查|查看|看看|列出|给我看";
    private static final String CONTROLS = AgendaQuery.PERIOD_WORDS + "|" + AgendaQuery.STATUS_WORDS;
    private static final String QUALIFIER = "(?:(?:" + CONTROLS + ")\\s*(?:的\\s*)?)*";
    private static final Pattern TOPIC = Pattern.compile("^(.*?(?:" + ASK + ")\\s*" + QUALIFIER + ")\\s*(.+?)\\s*[？?。！!]*$");
    private static final Pattern TRAILING_QUESTION = Pattern.compile("^(.+?)\\s*(" + ASK + ")[？?。！!]*$");
    private static final Pattern SIMPLE_TOPIC = Pattern.compile("[\\p{L}\\p{N}_· -]{1,48}");
    private static final String APPLICATION_GUIDANCE = """
            The device has already selected exactly one application. Leave sources empty.
            Interpret keywords as literal phrases in that application's notification text.
            For dates of notices, use RECEIVED unless the user asks for deadlines, changes or completion dates.
            Use ALL unless the user asks for a particular status or for upcoming or overdue items.
            """;

    private AppAgenda() {}

    public static final class Request {
        private final List<SourceAlias.QueryPart> parts;

        private Request(List<SourceAlias.QueryPart> parts) {
            this.parts = List.copyOf(parts);
        }

        private Request(AgendaSource source, String filters) {
            this(List.of(new SourceAlias.QueryPart(filters, source.platform(), source)));
        }

        public AgendaQuery local() {
            var part = parts.get(0);
            return parts.size() == 1 ? AppAgenda.local(part.target(), part.filters()) : AgendaQuery.namedLocal(parts);
        }

        public AgendaQuery model(String model, LocalDate today, InstructionMemory memory, InstructionPlan.Complete complete) throws Exception {
            if (parts.size() > 1) return AgendaQuery.namedModel(model, parts, today, complete);
            var part = parts.get(0);
            var request = AgendaQuery.request(model, part.filters(), today, memory, null, APPLICATION_GUIDANCE);
            return AgendaQuery.response(complete.run(request)).scoped(part.target());
        }
    }

    static AgendaQuery local(AgendaSource source, String filters) {
        String plain = Intake.normalize(filters);
        if (deadline(plain)) plain = plain.replace("截止", "").replace("到期", "");
        var trailing = TRAILING_QUESTION.matcher(plain);
        if (trailing.matches()) plain = trailing.group(2) + " " + trailing.group(1);
        AgendaQuery query;
        try { query = AgendaQuery.local(plain); }
        catch (IllegalArgumentException specific) {
            var literal = TOPIC.matcher(AgendaQuery.reads(plain) ? plain : "查一下 " + plain);
            if (!literal.matches()) throw specific;
            String raw = literal.group(2).strip().replaceFirst("^(?:所有|全部)\\s*", "");
            String topic = InstructionMemory.unquote(raw);
            boolean quoted = !raw.equals(topic);
            if (!quoted) topic = topic.replaceFirst("(?:通知|提醒)$", "").strip();
            query = AgendaQuery.local(literal.group(1) + "事项");
            if (!topic.isEmpty() || !raw.isEmpty() && !raw.matches("通知|提醒")) {
                if (!quoted && (!SIMPLE_TOPIC.matcher(topic).matches() || topic.matches(".*(?:以及|或者|同时|除了|来自|的|和|"
                        + CONTROLS + ").*"))) throw specific;
                query = query.withKeyword(topic);
                if (query == null) throw specific;
            }
        }
        return bind(source, filters, query);
    }

    private static AgendaQuery bind(AgendaSource source, String filters, AgendaQuery query) {
        var parsed = Intake.normalize(filters);
        return AgendaQuery.union(query.filtersInOrder().stream().map(filter -> {
            var basis = filter.dateBy();
            var status = filter.status();
            if (deadline(parsed) && basis == AgendaQuery.DateBy.COMPLETED) {
                basis = AgendaQuery.DateBy.DEADLINE;
            } else if (basis == AgendaQuery.DateBy.DEADLINE && !deadline(parsed)
                    && !parsed.matches(".*(?:过期|逾期|明天|下周|未来).*")) {
                basis = AgendaQuery.DateBy.RECEIVED;
                if (status == AgendaQuery.Status.OPEN && AgendaQuery.explicitStatus(parsed).isEmpty()) status = AgendaQuery.Status.ALL;
            }
            return new AgendaQuery(filter.kinds(), filter.sources(), filter.keywords(), status, filter.period(),
                    basis, filter.from(), filter.through(), filter.activityTypes(), source);
        }).collect(java.util.stream.Collectors.toList()));
    }

    private static boolean deadline(String text) { return text.contains("截止") || text.contains("到期"); }

    public static Request read(String spoken, InstructionPlan.Snapshot before, Map<String, String> names) {
        if (names.isEmpty()) return null;
        var parts = SourceAlias.combinedSearch(spoken, before, names);
        return parts.isEmpty() ? read(spoken, names) : new Request(parts);
    }

    public static AgendaQuery shareable(AgendaQuery query, Map<String, String> names) {
        if (!query.usesApplicationTargets()) return null;
        for (var filter : query.filtersInOrder()) {
            var source = filter.target();
            if (source == null || source.isApplicationIntent()) continue;
            if (source.platform() != ItemRules.Source.APP) return null;
            var matches = targetsNamed(names, source.label());
            if (matches.size() != 1 || !matches.get(0).key().equals(source.key())) return null;
        }
        return query.mapTargets(AgendaSource::applicationIntent);
    }

    public record ResolvedQuery(AgendaQuery query, List<String> missing, List<String> ambiguous) {
        public String note() {
            var lines = new java.util.ArrayList<String>(2);
            if (!missing.isEmpty()) lines.add("待接入应用 · " + String.join("、", missing) + "。在「汇入」确认本机应用后，可重新打开此查询。");
            if (!ambiguous.isEmpty()) lines.add("本机有同名来源 · " + String.join("、", ambiguous) + "。可用应用标识单独查询。");
            return String.join("\n", lines);
        }
    }

    public static ResolvedQuery resolve(AgendaQuery query, Map<String, String> names) {
        if (!query.usesApplicationIntents()) return new ResolvedQuery(query, List.of(), List.of());
        var missing = new LinkedHashSet<String>();
        var ambiguous = new LinkedHashSet<String>();
        var resolved = query.mapTargets(source -> {
            if (!source.isApplicationIntent()) return source;
            var matches = targetsNamed(names, source.label());
            if (matches.size() == 1) return matches.get(0);
            (matches.isEmpty() ? missing : ambiguous).add(source.label());
            return source;
        });
        return new ResolvedQuery(resolved, List.copyOf(missing), List.copyOf(ambiguous));
    }

    private static List<AgendaSource> targetsNamed(Map<String, String> names, String name) {
        String normalized = Intake.normalize(name);
        return names.entrySet().stream().filter(app -> Intake.normalize(app.getValue()).equals(normalized))
                .map(app -> application(app.getKey(), app.getValue())).collect(java.util.stream.Collectors.toList());
    }

    public static AgendaQuery followUp(String text, Map<String, String> apps, AgendaQuery previous) {
        String name = SourceAlias.followUpName(text);
        if (name == null) return null;
        AgendaSource source = null;
        for (var entry : apps.entrySet()) {
            if (Intake.normalize(entry.getKey()).equals(name)) {
                source = application(entry.getKey(), entry.getValue());
                break;
            }
        }
        if (source == null) for (var entry : apps.entrySet()) {
            if (!Intake.normalize(entry.getValue()).equals(name)) continue;
            if (source != null) throw ambiguous();
            source = application(entry.getKey(), entry.getValue());
        }
        if (source == null) return null;
        if (previous == null) throw new IllegalArgumentException("请先查一次事项，再按应用缩小范围。");
        return resolve(previous, apps).query().only(source);
    }

    public static Request read(String spoken, Map<String, String> names) {
        if (names.isEmpty() || !AgendaQuery.reads(spoken)) return null;
        var input = Intake.normalize(spoken);
        Request selected = null;
        int longest = 0;
        boolean ambiguous = false;
        for (var app : names.entrySet()) {
            for (var value : List.of(app.getValue(), app.getKey())) {
                var label = Intake.normalize(value);
                var filters = SourceAlias.queryFilters(input, label);
                if (filters == null) filters = possessive(input, label);
                if (filters == null) filters = endingQuestion(input, label);
                if (filters == null || label.length() < longest) continue;
                var target = application(app.getKey(), app.getValue());
                if (label.length() > longest) {
                    selected = new Request(target, filters);
                    longest = label.length();
                    ambiguous = false;
                } else if (!selected.parts.get(0).target().key().equals(target.key())) ambiguous = true;
            }
        }
        if (ambiguous) throw ambiguous();
        return selected;
    }

    static AgendaSource application(String identity, String label) {
        return new AgendaSource(ItemRules.Source.APP, AgendaSource.applicationKey(identity), label);
    }

    private static IllegalArgumentException ambiguous() {
        return new IllegalArgumentException("找到同名应用，请用包名或 Windows 应用标识指定。");
    }

    private static String possessive(String input, String label) {
        String name = Pattern.quote(label);
        var match = Pattern.compile("^((?:(?:请|帮我|我想)\\s*)*(?:" + ASK + "))\\s*(?:应用\\s*)?[「『“\"]?"
                + name + "[」』”\"]?\\s*(?:里面的|里的|的)\\s*(.+)$").matcher(input);
        return match.matches() ? match.group(1) + " " + match.group(2) : null;
    }

    private static String endingQuestion(String input, String label) {
        var match = Pattern.compile("^(" + QUALIFIER + ")\\s*[「『“\"]?" + Pattern.quote(label)
                + "[」』”\"]?\\s*(?:里(?:面)?的|的)\\s*(.+?)\\s*(" + ASK + ")[？?。！!]*$").matcher(input);
        return match.matches() ? match.group(1) + " " + match.group(3) + " " + match.group(2) : null;
    }
}
