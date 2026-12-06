package app.easyddl.core;

import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** User-confirmed defaults for unqualified category queries. */
public final class AgendaDefaults {
    public static final String HINT = "试试说「查作业时默认只看未来七天未完成的」。";
    private static final String KIND = "(作业|报名|资料|日程)";
    private static final String POLITE = "^(?:请(?:帮我)?|帮我)?\\s*";
    private static final String END = "\\s*[。！!？?]*$";
    private static final String FILTER = "\\s*[，,：:]?\\s*(.+?)" + END;
    private static final String DEFAULT = "的?默认(?:查询|清单)";
    private static final Pattern REMEMBER = Pattern.compile(POLITE + "(?:(?:记住|记下|记一下)\\s*[，,：:]?\\s*)?"
            + "(?:以后|今后)?\\s*(?:我)?(?:查询|查|看)?" + KIND
            + "(?:的时候|时)?\\s*[，,：:]?\\s*默认(?:只)?(?:查看|显示|看|查)" + FILTER);
    private static final Pattern FUTURE = Pattern.compile(POLITE + "(?:(?:记住|记下|记一下)\\s*[，,：:]?\\s*)?"
            + "(?:以后|今后)\\s*(?:我)?(?:问|查)\\s*(?:还有哪些|有哪些)?" + KIND + "(?:的时候|时)?"
            + "\\s*[，,：:]?\\s*(?:就(?:只)?|只)(?:给我看|让我看|显示|查看|看)" + FILTER);
    private static final Pattern CHANGE = Pattern.compile(POLITE + "(?:把|将)?\\s*" + KIND + DEFAULT
            + "\\s*(?:设为|设置为|设成|改为|改成|换成)" + FILTER);
    private static final Pattern REMOVE = Pattern.compile(POLITE + "(?:取消|清除|忘记|删除|移除)\\s*" + KIND + DEFAULT + END);
    private static final String LOOK = "查(?:一下|一查|查)?|查询|查看|看看|列出|给我看";
    private static final String WHICH = "还有哪些|有哪些|还剩哪些|还有什么|有什么|有啥";
    private static final Pattern QUESTION = Pattern.compile(POLITE + "(?:(" + LOOK + "|" + WHICH + ")\\s*)?"
            + KIND + "\\s*(" + WHICH + ")?" + END);

    private AgendaDefaults() {}

    public record Edit(Intake.Kind kind, String filters) {}

    public static Edit readEdit(String raw) {
        String text = raw.strip();
        for (var form : new Pattern[]{REMEMBER, FUTURE, CHANGE}) {
            var match = form.matcher(text);
            if (match.matches()) return new Edit(kind(match.group(1)), match.group(2));
        }
        var remove = REMOVE.matcher(text);
        return remove.matches() ? new Edit(kind(remove.group(1)), "") : null;
    }

    public static AgendaQuery lookup(String raw, InstructionMemory memory) {
        if (memory.agendaDefaults().isEmpty()) return null;
        var kind = bareKind(raw);
        return kind == null || SavedAgendaQuery.requested(raw, memory) != null ? null : memory.agendaDefaults().get(kind);
    }

    static Intake.Kind bareKind(String raw) {
        var match = QUESTION.matcher(raw.strip());
        return match.matches() && (match.group(1) != null || match.group(3) != null) ? kind(match.group(2)) : null;
    }

    public static <E extends Exception> InstructionPlan propose(Edit edit, InstructionPlan.Snapshot snapshot,
                                                                SavedQueryEdit.Compile<E> compiler) throws E {
        var memory = snapshot.memory();
        var current = memory.agendaDefaults().get(edit.kind());
        AgendaQuery query = null;
        if (!edit.filters().isBlank()) {
            var plan = compiler.query("查看 " + edit.filters());
            if (plan.query() == null || plan.hasRuleChanges() || plan.action() != null || plan.memoryProposal() != null) {
                throw new IllegalArgumentException("请只描述默认清单要查看的事项。");
            }
            query = forKind(plan.query(), edit.kind());
        } else if (current == null) {
            throw new IllegalArgumentException("这类事项还没有默认查询。");
        }
        return preview(snapshot, edit.kind(), query);
    }

    static InstructionPlan preview(InstructionPlan.Snapshot snapshot, Intake.Kind kind, AgendaQuery query) {
        var memory = snapshot.memory();
        var current = memory.agendaDefaults().get(kind);
        String previous = current == null ? "" : "原范围\n" + current.summary() + "\n\n";
        String preview = kind.label + "的默认查询\n\n" + previous
                + (query == null ? "清除这个默认范围" : (current == null ? "保存范围\n" : "改为\n") + query.summary());
        return new InstructionPlan(snapshot, null, "", null, "", null, null, null, null, null,
                new InstructionMemory.Proposal(preview, memory.withAgendaDefault(kind, query)));
    }

    static boolean matchesKind(AgendaQuery query, Intake.Kind kind) {
        return kind != Intake.Kind.OTHER && query.filtersInOrder().stream().allMatch(filter -> filter.kinds().equals(Set.of(kind)));
    }

    static AgendaQuery readPortable(Intake.Kind kind, JSONObject encoded) {
        var query = AgendaQuery.stored(encoded.toString());
        if (query == null || query.usesTargets() || !matchesKind(query, kind)) {
            throw new IllegalArgumentException("同步的默认查询范围无效。");
        }
        return query;
    }

    private static AgendaQuery forKind(AgendaQuery query, Intake.Kind kind) {
        var filters = new java.util.ArrayList<AgendaQuery>();
        var kinds = Set.of(kind);
        for (var filter : query.filtersInOrder()) {
            if (!filter.kinds().isEmpty() && !filter.kinds().equals(kinds)) {
                throw new IllegalArgumentException("默认查询需要和所设置的事项类别一致。");
            }
            filters.add(new AgendaQuery(kinds, filter.sources(), filter.keywords(), filter.status(), filter.period(),
                    filter.dateBy(), filter.from(), filter.through(), filter.activityTypes(), filter.target()));
        }
        return AgendaQuery.union(filters);
    }

    private static Intake.Kind kind(String name) {
        return switch (name) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名" -> Intake.Kind.EVENT;
            case "资料" -> Intake.Kind.REFERENCE;
            case "日程" -> Intake.Kind.SCHEDULE;
            default -> throw new IllegalArgumentException("无法识别事项类别。");
        };
    }
}
