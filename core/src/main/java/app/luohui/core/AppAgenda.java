package app.luohui.core;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Interprets a read-only query whose application identity was confirmed on this device. */
public final class AppAgenda {
    private static final String ASK = "还有哪些|有哪些|还有什么|有什么|有多少|有几条|查一下|查一查|查查|查看|看看|列出|给我看";
    private static final String CONTROLS = AgendaQuery.PERIOD_WORDS + "|" + AgendaQuery.STATUS_WORDS;
    private static final String QUALIFIER = "(?:(?:" + CONTROLS + ")\\s*(?:的\\s*)?)*";
    private static final Pattern TOPIC = Pattern.compile("^(.*?(?:" + ASK + ")\\s*" + QUALIFIER + ")\\s*(.+?)\\s*[？?。！!]*$");
    private static final Pattern SIMPLE_TOPIC = Pattern.compile("[\\p{L}\\p{N}_· -]{1,48}");
    private static final String APPLICATION_GUIDANCE = """
            The device has already selected exactly one application. Leave sources empty.
            Interpret keywords as literal phrases in that application's notification text.
            For dates of notices, use RECEIVED unless the user asks for deadlines, changes or completion dates.
            Use ALL unless the user asks for a particular status or for upcoming or overdue items.
            """;

    private AppAgenda() {}

    public record Request(AgendaSource source, String filters) {
        public AgendaQuery local() {
            String plain = Intake.normalize(filters);
            boolean deadline = deadline(plain);
            if (deadline) plain = plain.replace("截止", "").replace("到期", "");
            AgendaQuery query;
            try { query = AgendaQuery.local(plain); }
            catch (IllegalArgumentException specific) {
                var literal = TOPIC.matcher(plain);
                if (!literal.matches()) throw specific;
                String raw = literal.group(2).strip().replaceFirst("^(?:所有|全部)\\s*", "");
                String topic = InstructionMemory.unquote(raw);
                boolean quoted = !raw.equals(topic);
                if (!quoted) topic = topic.replaceFirst("(?:通知|提醒)$", "").strip();
                String structural = literal.group(1) + "事项";
                query = AgendaQuery.local(structural);
                if (topic.isEmpty() && (raw.isEmpty() || raw.matches("通知|提醒"))) return bind(query);
                if (!quoted && (!SIMPLE_TOPIC.matcher(topic).matches() || topic.matches(".*(?:以及|或者|同时|除了|来自|的|和|"
                        + CONTROLS + ").*"))) throw specific;
                query = query.withKeyword(topic);
                if (query == null) throw specific;
            }
            return bind(query);
        }

        public AgendaQuery model(String model, LocalDate today, InstructionMemory memory, InstructionPlan.Complete complete) throws Exception {
            var request = AgendaQuery.request(model, filters, today, memory, null, APPLICATION_GUIDANCE);
            return AgendaQuery.response(complete.run(request)).scoped(source);
        }

        private AgendaQuery bind(AgendaQuery query) {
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
                var target = new AgendaSource(ItemRules.Source.APP, AgendaSource.applicationKey(app.getKey()), app.getValue());
                if (label.length() > longest) {
                    selected = new Request(target, filters);
                    longest = label.length();
                    ambiguous = false;
                } else if (!selected.source.key().equals(target.key())) ambiguous = true;
            }
        }
        if (ambiguous) throw new IllegalArgumentException("找到同名应用，请用包名或 Windows 应用标识指定。");
        return selected;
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
