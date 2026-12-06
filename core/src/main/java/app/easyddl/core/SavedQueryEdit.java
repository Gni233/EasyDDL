package app.easyddl.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record SavedQueryEdit(SavedAgendaQuery previous, Operation operation, String criteria) {
    public static final String PREVIEW = "编辑常用查询";
    public static final String APPLY = "保存修改";
    public static final String UNCHANGED = "这条常用查询已是所需范围。";
    private static final String QUERY_NAME = "(?:常用查询\\s*[:：]?\\s*)?";
    private static final String NAME = "「[^」]+」|『[^』]+』|“[^”]+”|\"[^\"]+\"|[^「」『』“”\"，,；;。！!？?]+?";
    private static final String END = "\\s*[。！!？?]*$";
    private static final String POLITE = "^(?:请(?:帮我)?|帮我|我想)?\\s*";
    private static final String NAMED_QUERY = "(" + QUERY_NAME + "(?:" + NAME + "))";
    private static final String DROP = "去掉|移除|删掉|删除|剔除";
    private static final Pattern ADD_TO = Pattern.compile(POLITE + "(?:把|将)?\\s*(.+?)\\s*(?:也|再)?\\s*"
            + "(?:加进|加到|加入|添进|添加到|追加进|并入)\\s*(" + QUERY_NAME + "(?:" + NAME + ")\\s*(?:里|中)?)" + END);
    private static final Pattern EDIT = Pattern.compile(POLITE + "(?:把|将|给|在|从)?\\s*" + NAMED_QUERY
            + "\\s*(?:里|中)?\\s*(?:[也再]\\s*)?(加上|加进|补上|添上|添加|改成|改为|换成|" + DROP + ")"
            + "\\s*[:：]?\\s*(.+?)" + END);
    private static final Pattern DROP_NAME_FIRST = Pattern.compile(POLITE + "(?:把|将)?\\s*" + NAMED_QUERY
            + "\\s*(?:(?:里|中)(?:面)?的?|的)\\s*(.+?)\\s*(?:" + DROP + ")" + END);
    private static final Pattern DROP_NAME_LAST = Pattern.compile(POLITE + "(?:把|将)?\\s*(.+?)\\s*从\\s*" + NAMED_QUERY
            + "\\s*(?:里|中)?\\s*(?:" + DROP + ")" + END);
    private static final Pattern DROP_FIRST = Pattern.compile(POLITE + "(?:" + DROP + ")\\s*" + NAMED_QUERY
            + "\\s*(?:(?:里|中)(?:面)?的?|的)\\s*(.+?)" + END);
    private static final Pattern NO_LIMIT = Pattern.compile("^(?:不限日期|不限时间)\\s*[，,：:]?\\s*"
            + "|[，,]?\\s*(?:不限日期|不限时间)$");
    private static final Pattern ONLY_STATE = Pattern.compile("^(?:" + AgendaQuery.STATUS_WORDS + ")$");

    public enum Operation { ADD, REPLACE, REMOVE }
    public interface Compile<E extends Exception> { InstructionPlan query(String text) throws E; }

    public static SavedQueryEdit read(String instruction, InstructionMemory memory) {
        String text = instruction.strip();
        var removing = readRemoval(text, memory);
        if (removing != null) return removing;
        var edit = EDIT.matcher(text);
        if (edit.matches()) {
            var previous = named(edit.group(1), memory);
            if (previous != null) {
                var verb = edit.group(2);
                var operation = switch (verb) {
                    case "改为", "改成", "换成" -> Operation.REPLACE;
                    case "去掉", "移除", "删掉", "删除", "剔除" -> Operation.REMOVE;
                    default -> Operation.ADD;
                };
                return new SavedQueryEdit(previous, operation, criteria(edit.group(3)));
            }
        }
        var add = ADD_TO.matcher(text);
        if (!add.matches()) return null;
        var previous = named(add.group(2), memory);
        return previous == null ? null : new SavedQueryEdit(previous, Operation.ADD, criteria(add.group(1)));
    }

    private static SavedQueryEdit readRemoval(String text, InstructionMemory memory) {
        for (var pattern : List.of(DROP_NAME_FIRST, DROP_NAME_LAST, DROP_FIRST)) {
            var removal = pattern.matcher(text);
            if (!removal.matches()) continue;
            int owner = pattern == DROP_NAME_LAST ? 2 : 1;
            var previous = named(removal.group(owner), memory);
            if (previous != null) return new SavedQueryEdit(previous, Operation.REMOVE, criteria(removal.group(3 - owner)));
        }
        return null;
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
        if (dateOnly != null && operation != Operation.REMOVE) {
            var shifted = original.withPeriod(dateOnly, null, null);
            return updated(operation == Operation.REPLACE ? shifted : append(original, shifted, true));
        }
        if (operation == Operation.REPLACE && noLimit && filters.isEmpty()) {
            return updated(original.withPeriod(AgendaQuery.Period.ANY, null, null));
        }
        if (operation == Operation.REPLACE && ONLY_STATE.matcher(normalized).matches()) {
            return updated(original.withStatus(AgendaQuery.namedStatus(normalized)));
        }
        if (filters.isBlank() || operation == Operation.ADD && ONLY_STATE.matcher(filters).matches()) {
            throw new IllegalArgumentException("请写明要查询的类别或来源。");
        }
        var plan = compiler.query(AgendaQuery.reads(filters) ? filters : "查看 " + filters);
        if (plan.query() == null || plan.hasRuleChanges() || plan.action() != null || plan.memoryProposal() != null) {
            throw new IllegalArgumentException("请只描述这条常用查询要查看的事项。");
        }
        if (noLimit && plan.query().filtersInOrder().stream().anyMatch(filter -> filter.period() != AgendaQuery.Period.ANY)) {
            throw new IllegalArgumentException("请使用具体日期或「不限日期」。");
        }
        return updated(switch (operation) {
            case REPLACE -> plan.query();
            case ADD -> append(original, plan.query(), noLimit);
            case REMOVE -> remove(original, plan.query(), noLimit, AgendaQuery.explicitStatus(Intake.normalize(filters)));
        });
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

    private static AgendaQuery remove(AgendaQuery original, AgendaQuery requested, boolean noLimit, String explicitStatus) {
        var remaining = original.filtersInOrder();
        boolean openOnly = !explicitStatus.isEmpty() && AgendaQuery.namedStatus(explicitStatus) == AgendaQuery.Status.OPEN;
        for (var selector : requested.filtersInOrder()) {
            boolean status = selector.status() == AgendaQuery.Status.OPEN ? openOnly : selector.status() != AgendaQuery.Status.ALL;
            if (selector.kinds().isEmpty() && selector.sources().isEmpty() && selector.target() == null
                    && selector.keywords().isEmpty() && selector.period() == AgendaQuery.Period.ANY && !noLimit && !status
                    && selector.dateBy() == AgendaQuery.DateBy.DEADLINE) {
                throw new IllegalArgumentException("请写明常用查询里要去掉的来源、类别或条件。");
            }
            var next = new ArrayList<AgendaQuery>();
            for (var existing : remaining) next.addAll(subtract(existing, selector, noLimit, status));
            remaining = next;
        }
        if (remaining.isEmpty()) throw new IllegalArgumentException("这些是这条常用查询的全部条件。可在常用查询列表中移除整条，或先加一组其他条件。");
        var update = AgendaQuery.union(remaining);
        if (update.equals(original)) throw new IllegalArgumentException("没有找到对应的一组查询条件，请核对要去掉的来源、类别或日期。");
        return update;
    }

    private static List<AgendaQuery> subtract(AgendaQuery existing, AgendaQuery selector, boolean noLimit, boolean status) {
        if ((noLimit || selector.period() != AgendaQuery.Period.ANY) && !new DateWindow(existing).equals(new DateWindow(selector))
                || status && selector.status() != existing.status()
                || selector.dateBy() == AgendaQuery.DateBy.ACTIVITY && selector.dateBy() != existing.dateBy()
                || selector.dateBy() == AgendaQuery.DateBy.RECEIVED && selector.dateBy() != existing.dateBy()
                || selector.period() != AgendaQuery.Period.ANY && selector.dateBy() == AgendaQuery.DateBy.COMPLETED && selector.dateBy() != existing.dateBy()
                || !selector.activityTypes().isEmpty() && !selector.activityTypes().equals(existing.activityTypes())
                || !selector.keywords().isEmpty() && (!selector.keywords().containsAll(existing.keywords())
                        || !existing.keywords().containsAll(selector.keywords()))) {
            return List.of(existing);
        }
        var kinds = choices(existing.kinds(), Intake.Kind.class);
        var selectedKinds = choices(selector.kinds(), Intake.Kind.class);
        var sources = platforms(existing);
        var selectedSources = platforms(selector);
        if (Collections.disjoint(kinds, selectedKinds) || Collections.disjoint(sources, selectedSources)) return List.of(existing);

        if (selector.target() != null) {
            if (existing.target() == null) {
                throw new IllegalArgumentException("这一组覆盖了该来源所在的整个平台。可先把这一组改成要保留的群或栏目。");
            }
            if (!existing.target().key().equals(selector.target().key())) return List.of(existing);
        }

        var result = new ArrayList<AgendaQuery>(2);
        var otherKinds = EnumSet.copyOf(kinds);
        otherKinds.removeAll(selectedKinds);
        if (!otherKinds.isEmpty()) result.add(scope(existing, otherKinds, existing.sources()));
        var otherSources = EnumSet.copyOf(sources);
        otherSources.removeAll(selectedSources);
        if (!otherSources.isEmpty()) {
            kinds.retainAll(selectedKinds);
            result.add(scope(existing, otherKinds.isEmpty() ? existing.kinds() : kinds, otherSources));
        }
        return result;
    }

    private static AgendaQuery scope(AgendaQuery original, Set<Intake.Kind> kinds, Set<ItemRules.Source> sources) {
        return new AgendaQuery(kinds, sources, original.keywords(), original.status(), original.period(), original.dateBy(), original.from(),
                original.through(), original.activityTypes(), original.target());
    }

    private static EnumSet<ItemRules.Source> platforms(AgendaQuery query) {
        return query.target() == null ? choices(query.sources(), ItemRules.Source.class) : EnumSet.of(query.target().platform());
    }

    private static <E extends Enum<E>> EnumSet<E> choices(Set<E> values, Class<E> type) {
        return values.isEmpty() ? EnumSet.allOf(type) : EnumSet.copyOf(values);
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
