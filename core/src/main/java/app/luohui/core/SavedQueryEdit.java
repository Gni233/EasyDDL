package app.luohui.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public record SavedQueryEdit(SavedAgendaQuery previous, Operation operation, String criteria) {
    public static final String PREVIEW = "编辑常用查询";
    public static final String APPLY = "保存修改";
    public static final String UNCHANGED = "这条常用查询已经包含相同条件。";
    private static final String QUERY_NAME = "(?:常用查询\\s*[:：]?\\s*)?";
    private static final String NAME = "「[^」]+」|『[^』]+』|“[^”]+”|\"[^\"]+\"|[^「」『』“”\"，,；;。！!？?]+?";
    private static final String END = "\\s*[。！!？?]*$";
    private static final String POLITE = "^(?:请(?:帮我)?|帮我|我想)?\\s*";
    private static final Pattern ADD_TO = Pattern.compile(POLITE + "(?:把|将)?\\s*(.+?)\\s*(?:也|再)?\\s*"
            + "(?:加进|加到|加入|添进|添加到|追加进|并入)\\s*(" + QUERY_NAME + "(?:" + NAME + ")\\s*(?:里|中)?)" + END);
    private static final Pattern EDIT = Pattern.compile(POLITE + "(?:把|将|给|在)?\\s*(" + QUERY_NAME + "(?:" + NAME + "))"
            + "\\s*(?:里|中)?\\s*(?:[也再]\\s*)?(加上|加进|补上|添上|添加|改成|改为|换成)"
            + "\\s*[:：]?\\s*(.+?)" + END);
    private static final Pattern NO_LIMIT = Pattern.compile("^(?:不限日期|不限时间)\\s*[，,：:]?\\s*"
            + "|[，,]?\\s*(?:不限日期|不限时间)$");
    private static final Pattern ONLY_STATE = Pattern.compile("^(?:" + AgendaQuery.STATUS_WORDS + ")$");

    public enum Operation { ADD, REPLACE }
    public interface Compile<E extends Exception> { InstructionPlan query(String text) throws E; }

    public static SavedQueryEdit read(String instruction, InstructionMemory memory) {
        String text = instruction.strip();
        var edit = EDIT.matcher(text);
        if (edit.matches()) {
            var previous = named(edit.group(1), memory);
            if (previous != null) {
                var verb = edit.group(2);
                var operation = verb.equals("改为") || verb.equals("改成") || verb.equals("换成") ? Operation.REPLACE : Operation.ADD;
                return new SavedQueryEdit(previous, operation, criteria(edit.group(3)));
            }
        }
        var add = ADD_TO.matcher(text);
        if (!add.matches()) return null;
        var previous = named(add.group(2), memory);
        return previous == null ? null : new SavedQueryEdit(previous, Operation.ADD, criteria(add.group(1)));
    }

    private static SavedAgendaQuery named(String source, InstructionMemory memory) {
        String name = source.strip();
        var literal = memory.savedQuery(InstructionMemory.unquote(name));
        if (literal != null) return literal;
        boolean explicit = name.startsWith(SavedAgendaQuery.LIST);
        if (explicit) name = name.substring(SavedAgendaQuery.LIST.length()).replaceFirst("^\\s*[:：]?\\s*", "");
        var saved = memory.savedQuery(InstructionMemory.unquote(name));
        if (saved == null && (name.endsWith("里") || name.endsWith("中"))) {
            saved = memory.savedQuery(InstructionMemory.unquote(name.substring(0, name.length() - 1).strip()));
        }
        if (saved == null && explicit) throw new IllegalArgumentException(SavedAgendaQuery.NOT_FOUND);
        return saved;
    }

    private static String criteria(String text) {
        return InstructionMemory.unquote(text.strip()).strip();
    }

    public <E extends Exception> SavedAgendaQuery propose(Compile<E> compiler) throws E {
        var original = previous.query();
        String normalized = Intake.normalize(criteria).replaceFirst("的$", "");
        var dateOnly = AgendaQuery.namedPeriod(normalized);
        var unlimited = NO_LIMIT.matcher(criteria);
        boolean noLimit = unlimited.find();
        String filters = unlimited.replaceAll("").strip();
        if (dateOnly != null) {
            var shifted = original.withPeriod(dateOnly, null, null);
            return updated(operation == Operation.REPLACE ? shifted : append(original, shifted, true));
        }
        if (operation == Operation.REPLACE && noLimit && filters.isEmpty()) {
            return updated(original.withPeriod(AgendaQuery.Period.ANY, null, null));
        }
        if (operation == Operation.REPLACE && ONLY_STATE.matcher(normalized).matches()) {
            return updated(original.withStatus(AgendaQuery.namedStatus(normalized)));
        }
        if (filters.isBlank() || ONLY_STATE.matcher(filters).matches()) {
            throw new IllegalArgumentException("请写明要查询的类别或来源。");
        }
        var plan = compiler.query(AgendaQuery.reads(filters) ? filters : "查看 " + filters);
        if (plan.query() == null || plan.hasRuleChanges() || plan.action() != null || plan.memoryProposal() != null) {
            throw new IllegalArgumentException("请只描述这条常用查询要查看的事项。");
        }
        if (noLimit && plan.query().filtersInOrder().stream().anyMatch(filter -> filter.period() != AgendaQuery.Period.ANY)) {
            throw new IllegalArgumentException("请使用具体日期或「不限日期」。");
        }
        return updated(operation == Operation.REPLACE ? plan.query() : append(original, plan.query(), noLimit));
    }

    private SavedAgendaQuery updated(AgendaQuery query) { return new SavedAgendaQuery(previous.name(), query); }

    private record DateWindow(AgendaQuery.Period period, LocalDate from, LocalDate through) {
        DateWindow(AgendaQuery filter) { this(filter.period(), filter.from(), filter.through()); }
    }

    private static AgendaQuery append(AgendaQuery original, AgendaQuery addition, boolean noLimit) {
        var result = new ArrayList<>(original.filtersInOrder());
        var dates = original.filtersInOrder().stream().map(DateWindow::new).distinct().collect(java.util.stream.Collectors.toList());
        for (var query : addition.filtersInOrder()) {
            var group = query;
            if (!noLimit && group.period() == AgendaQuery.Period.ANY) {
                if (dates.size() != 1) throw new IllegalArgumentException("原查询有不同的日期范围，请给新增条件写明日期或「不限日期」。");
                var date = dates.get(0);
                group = group.withPeriod(date.period, date.from, date.through);
            }
            if (!includes(result, group)) result.add(group);
        }
        return AgendaQuery.union(result);
    }

    private static boolean includes(List<AgendaQuery> groups, AgendaQuery candidate) {
        if (groups.contains(candidate)) return true;
        var target = candidate.target();
        if (target == null) return false;
        for (var group : groups) {
            var known = group.target();
            if (known == null || known.platform() != target.platform() || !known.key().equals(target.key())) continue;
            if (group.kinds().equals(candidate.kinds()) && group.keywords().equals(candidate.keywords())
                    && group.status() == candidate.status() && group.dateBy() == candidate.dateBy() && group.period() == candidate.period()
                    && Objects.equals(group.from(), candidate.from()) && Objects.equals(group.through(), candidate.through())
                    && group.activityTypes().equals(candidate.activityTypes())) return true;
        }
        return false;
    }
}
