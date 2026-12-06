package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** The portable item fields and their independent clocks. Local database IDs are mapped by each device. */
public final class SyncState {
    private static final int FORMAT = 1;
    private static final int FORMAT_WITH_DEFAULTS = 2;
    private static final int FORMAT_WITH_RECEIPTS = 3;
    private static final int FORMAT_WITH_REDIRECTS = 4;
    private static final int FORMAT_WITH_SAVED_QUERIES = 5;
    private static final int FORMAT_WITH_APPLICATION_QUERIES = 6;
    private static final int FORMAT_WITH_COURSE_MATCHED_CHAT = 7;
    private static final int FORMAT_WITH_CONJUNCTIVE_KEYWORDS = 8;
    private static final int FORMAT_WITH_PUBLIC_WEBSITES = 9;
    private static final int FORMAT_WITH_PUBLIC_SCHEDULE_IDENTITIES = 10;
    private static final int FORMAT_WITH_PUBLIC_NOTICE_IDENTITIES = 11;
    private static final int FORMAT_WITH_CUTOFF_LABELS = 12;
    private static final int FORMAT_WITH_APPLICATION_ITEM_RULES = 13;
    private static final int FORMAT_WITH_APPLICATION_ORIGINAL_TEXT = 14;
    private static final int FORMAT_WITH_APPLICATION_DEADLINE_MARKERS = 15;
    private static final int FORMAT_WITH_DEADLINE_REGISTERS = 16;
    private static final int FORMAT_WITH_COURSE_OUTCOMES = 17;
    private static final int FORMAT_WITH_EXTENDED_ITEM_RULES = 18;
    private static final int MAX_ITEMS = 15_000;
    private static final int MAX_SAVED_QUERY_RECORDS = 4096;
    private static final long MAX_CLOCK = 9_000_000_000_000_000L;

    public static final class NewerVersion extends IOException {
        private NewerVersion() { super("同步数据由新版 EasyDDL 写入。请更新这台设备上的 EasyDDL。"); }
    }

    public record Summary(Intake.Kind kind, String title, long collectedAt) {
        public Summary {
            Objects.requireNonNull(kind);
            if (title.isBlank() || title.length() > 500 || collectedAt <= 0) throw new IllegalArgumentException("Invalid item summary");
        }
    }

    public record Deadline(Long time, LocalDate day, boolean approximate, boolean corrected) {
        public Deadline(Long time, LocalDate day, boolean approximate) { this(time, day, approximate, false); }

        public Deadline {
            if (time != null && (time <= 0 || day != null) || approximate && time == null
                    || corrected && (approximate || time == null && day == null)) {
                throw new IllegalArgumentException("Invalid deadline");
            }
        }

        private boolean empty() { return time == null && day == null; }
    }

    private static final Deadline NO_DEADLINE = new Deadline(null, null, false);

    /** A declared manual choice. A null value explicitly restores the source deadline. */
    public record ManualDeadline(Deadline value) {
        public ManualDeadline {
            if (value != null && !value.corrected) throw new IllegalArgumentException("Invalid manual deadline");
        }
    }

    public enum Status { OPEN, DONE, SUBMITTED, CANCELLED, SOURCE_MISSING }

    public record Completion(Status status, Long time) {
        public Completion {
            Objects.requireNonNull(status);
            if (time != null && (time <= 0 || status == Status.OPEN)) throw new IllegalArgumentException("Invalid completion");
        }
    }

    public enum CourseStatus { SUBMITTED, REWORK }

    /** An official disposition read from a matched course source. Legacy summaries may contain only a submitted status. */
    public record CourseOutcome(CourseStatus status, long checkedAt, boolean verified) {
        public CourseOutcome(CourseStatus status, long checkedAt) { this(status, checkedAt, true); }

        public CourseOutcome {
            Objects.requireNonNull(status);
            if (checkedAt < 0 || verified && checkedAt == 0 || !verified && status != CourseStatus.SUBMITTED) {
                throw new IllegalArgumentException("Invalid course outcome");
            }
        }

        int compareEvidence(CourseOutcome other) {
            int order = Boolean.compare(verified, other.verified);
            return order == 0 ? Long.compare(checkedAt, other.checkedAt) : order;
        }
    }

    public record Item(Summary summary, Deadline sourceDeadline, ManualDeadline manualDeadline, Completion manualCompletion,
                       Integer reminderMinutes, Map<ItemRules.Source, Long> receipts, CourseOutcome courseOutcome, Long manualCourseBasis) {
        public Item(Summary summary, Deadline sourceDeadline, ManualDeadline manualDeadline, Completion completion, Integer reminderMinutes,
                    Map<ItemRules.Source, Long> receipts) {
            this(summary, sourceDeadline, manualDeadline, completion, reminderMinutes, receipts, null, null);
        }

        public Item(Summary summary, Deadline deadline, Completion completion, Integer reminderMinutes) {
            this(summary, deadline, completion, reminderMinutes, Map.of());
        }

        public Item(Summary summary, Deadline deadline, Completion completion, Integer reminderMinutes,
                    Map<ItemRules.Source, Long> receipts) {
            this(summary, !deadline.corrected && !deadline.empty() ? deadline : null,
                    deadline.corrected ? new ManualDeadline(deadline) : null, completion, reminderMinutes, receipts);
        }

        public Item {
            Objects.requireNonNull(summary);
            Objects.requireNonNull(manualCompletion);
            if (courseOutcome != null || manualCourseBasis != null) {
                if (summary.kind != Intake.Kind.HOMEWORK || manualCourseBasis != null && manualCourseBasis <= 0) {
                    throw new IllegalArgumentException("Invalid course completion");
                }
            }
            if (sourceDeadline != null && sourceDeadline.corrected) throw new IllegalArgumentException("Invalid source deadline");
            if (reminderMinutes != null && (reminderMinutes < 0 || reminderMinutes > ReminderSchedule.MAX_MINUTES)) {
                throw new IllegalArgumentException("Invalid item reminder");
            }
            receipts = Map.copyOf(receipts);
            if (receipts.values().stream().anyMatch(at -> at <= 0)) throw new IllegalArgumentException("Invalid source timestamp");
        }

        public Completion completion() {
            if (courseOutcome == null) return manualCompletion;
            if (courseOutcome.status == CourseStatus.SUBMITTED) {
                return new Completion(Status.SUBMITTED, courseOutcome.checkedAt == 0 ? null : courseOutcome.checkedAt);
            }
            return Objects.equals(manualCourseBasis, courseOutcome.checkedAt) ? manualCompletion : OPEN_COMPLETION;
        }

        public Item withCourseOutcome(CourseOutcome outcome) {
            return new Item(summary, sourceDeadline, manualDeadline, manualCompletion, reminderMinutes, receipts, outcome, manualCourseBasis);
        }

        public Item withManualCourseBasis(Long basis) {
            return new Item(summary, sourceDeadline, manualDeadline, manualCompletion, reminderMinutes, receipts, courseOutcome, basis);
        }

        public Deadline deadline() {
            if (manualDeadline != null && manualDeadline.value != null) return manualDeadline.value;
            return sourceDeadline == null ? NO_DEADLINE : sourceDeadline;
        }

        private boolean needsDeadlineRegisters() {
            return sourceDeadline != null && (sourceDeadline.empty() || manualDeadline != null)
                    || manualDeadline != null && manualDeadline.value == null;
        }
    }

    static Map<ItemRules.Source, Long> mergeReceipts(Map<ItemRules.Source, Long> left, Map<ItemRules.Source, Long> right) {
        if (left.isEmpty()) return right;
        if (right.isEmpty()) return left;
        var merged = new EnumMap<ItemRules.Source, Long>(ItemRules.Source.class);
        merged.putAll(left);
        right.forEach((source, at) -> merged.merge(source, at, Math::min));
        return Map.copyOf(merged);
    }

    private record Stamp(long count, UUID device) implements Comparable<Stamp> {
        private Stamp {
            if (count <= 0 || count > MAX_CLOCK) throw new IllegalArgumentException("Invalid sync revision");
            Objects.requireNonNull(device);
        }
        @Override public int compareTo(Stamp other) {
            int order = Long.compare(count, other.count);
            return order != 0 ? order : device.compareTo(other.device);
        }
    }

    private record Field<T>(Stamp revision, T value) {
        static <T> Field<T> edit(Field<T> previous, T value, Stamp revision) {
            return previous != null && Objects.equals(previous.value, value) ? previous : new Field<>(revision, value);
        }

        static <T> Field<T> merge(Field<T> left, Field<T> right) {
            if (left == null) return right;
            if (right == null) return left;
            int order = left.revision.compareTo(right.revision);
            if (order == 0 && !Objects.equals(left.value, right.value)) {
                throw new IllegalArgumentException("同一设备的同步版本冲突。");
            }
            return order >= 0 ? left : right;
        }
    }

    // Creation alone cannot undo a completion on another device that discovered the same item.
    private static final Stamp INITIAL_OPEN = new Stamp(1, new UUID(Long.MIN_VALUE, Long.MIN_VALUE));
    private static final Completion OPEN_COMPLETION = new Completion(Status.OPEN, null);

    private record ManualCompletion(Completion value, Long courseBasis) {}

    private record Row(Field<Summary> summary, Field<Deadline> deadline, Field<ManualDeadline> manualDeadline,
                       Field<ManualCompletion> completion, Field<CourseOutcome> courseOutcome,
                       Field<Integer> reminder, Map<ItemRules.Source, Long> receipts, Stamp deleted) {
        static Row deleted(Stamp revision) { return new Row(null, null, null, null, null, null, Map.of(), revision); }

        Row {
            if (deleted == null) validateCourseCompletion(summary.value, completion.value, valueOf(courseOutcome));
        }

        Item value(boolean independent) {
            return independent ? new Item(summary.value, valueOf(deadline), valueOf(manualDeadline),
                    completion.value.value, reminder.value, receipts, valueOf(courseOutcome), completion.value.courseBasis)
                    : new Item(summary.value, deadline.value, completion.value.value, reminder.value, receipts);
        }

        Row migrateDeadline() {
            if (deleted != null) return this;
            if (deadline.value.corrected) return new Row(summary, null, new Field<>(deadline.revision, new ManualDeadline(deadline.value)),
                    completion, courseOutcome, reminder, receipts, null);
            if (deadline.value.empty()) return new Row(summary, null, null, completion, courseOutcome, reminder, receipts, null);
            return this;
        }

        Row migrateCourseOutcome() {
            if (!legacyCourseSubmission()) return this;
            var time = completion.value.value.time;
            var legacy = new CourseOutcome(CourseStatus.SUBMITTED, time == null ? 0 : time, false);
            return new Row(summary, deadline, manualDeadline, new Field<>(INITIAL_OPEN, new ManualCompletion(OPEN_COMPLETION, null)),
                    new Field<>(completion.revision, legacy), reminder, receipts, null);
        }

        boolean legacyCourseSubmission() {
            return deleted == null && summary.value.kind == Intake.Kind.HOMEWORK && completion.value.value.status == Status.SUBMITTED;
        }

        static Row edit(Row row, Row effective, Item item, Stamp revision, boolean independent) {
            var completion = new ManualCompletion(item.manualCompletion, item.manualCourseBasis);
            if (row == null) return new Row(new Field<>(revision, item.summary),
                    independent ? editRegister(null, null, item.sourceDeadline, revision) : new Field<>(revision, item.deadline()),
                    independent ? editRegister(null, null, item.manualDeadline, revision) : null,
                    new Field<>(item.manualCompletion.status == Status.OPEN && item.manualCourseBasis == null ? INITIAL_OPEN : revision, completion),
                    editCourse(null, item.courseOutcome, revision),
                    new Field<>(revision, item.reminderMinutes), item.receipts, null);
            if (row.deleted != null) throw new IllegalArgumentException("已删除的事项需要新的标识才能重新加入。");
            return new Row(editField(row.summary, effective.summary, item.summary, revision),
                    independent ? editRegister(row.deadline, effective.deadline, item.sourceDeadline, revision)
                            : editField(row.deadline, effective.deadline, item.deadline(), revision),
                    independent ? editRegister(row.manualDeadline, effective.manualDeadline, item.manualDeadline, revision) : null,
                    Objects.equals(effective.completion.value, completion) ? row.completion
                            : mergeCompletion(row.completion, new Field<>(revision, completion)),
                    editCourse(row.courseOutcome, item.courseOutcome, revision),
                    editField(row.reminder, effective.reminder, item.reminderMinutes, revision),
                    mergeReceipts(row.receipts, item.receipts), null);
        }

        private static <T> T valueOf(Field<T> field) { return field == null ? null : field.value; }

        private static <T> Field<T> editRegister(Field<T> own, Field<T> effective, T value, Stamp revision) {
            return value == null ? own : editField(own, effective, value, revision);
        }

        private static <T> Field<T> editField(Field<T> own, Field<T> effective, T value, Stamp revision) {
            return Objects.equals(valueOf(effective), value) ? own : new Field<>(revision, value);
        }

        private static Field<CourseOutcome> editCourse(Field<CourseOutcome> own, CourseOutcome outcome, Stamp revision) {
            return outcome == null || Objects.equals(valueOf(own), outcome) ? own : mergeCourse(own, new Field<>(revision, outcome));
        }

        private static Field<CourseOutcome> mergeCourse(Field<CourseOutcome> left, Field<CourseOutcome> right) {
            if (left == null || right == null || left.revision.equals(right.revision)) return Field.merge(left, right);
            int order = left.value.compareEvidence(right.value);
            return order == 0 ? Field.merge(left, right) : order > 0 ? left : right;
        }

        private static Field<ManualCompletion> mergeCompletion(Field<ManualCompletion> left, Field<ManualCompletion> right) {
            if (left.revision.equals(right.revision)) return Field.merge(left, right);
            long first = left.value.courseBasis == null ? 0 : left.value.courseBasis;
            long second = right.value.courseBasis == null ? 0 : right.value.courseBasis;
            return first == second ? Field.merge(left, right) : first > second ? left : right;
        }

        static Row merge(Row left, Row right) {
            if (left.deleted != null) {
                return right.deleted == null || left.deleted.compareTo(right.deleted) >= 0 ? left : right;
            }
            if (right.deleted != null) return right;
            return new Row(Field.merge(left.summary, right.summary), Field.merge(left.deadline, right.deadline),
                    Field.merge(left.manualDeadline, right.manualDeadline), mergeCompletion(left.completion, right.completion),
                    mergeCourse(left.courseOutcome, right.courseOutcome),
                    Field.merge(left.reminder, right.reminder),
                    mergeReceipts(left.receipts, right.receipts), null);
        }

        Row legacyAction() {
            // Old clients gave a first observation's OPEN status the same stamp as every other field.
            if (completion.value.value.status == Status.OPEN && completion.revision.equals(summary.revision)
                    && (deadline == null || completion.revision.equals(deadline.revision))
                    && (manualDeadline == null || completion.revision.equals(manualDeadline.revision))
                    && completion.revision.equals(reminder.revision)) {
                return new Row(summary, deadline, manualDeadline, new Field<>(INITIAL_OPEN, completion.value), courseOutcome, reminder, receipts, null);
            }
            return this;
        }
    }

    private static void validateCourseCompletion(Summary summary, ManualCompletion completion, CourseOutcome outcome) {
        Long basis = completion.courseBasis;
        if (outcome == null && basis == null) return;
        if (summary.kind != Intake.Kind.HOMEWORK || completion.value.status == Status.SUBMITTED
                || basis != null && (basis <= 0 || outcome == null || !outcome.verified || basis > outcome.checkedAt
                || completion.value.status != Status.OPEN && completion.value.status != Status.DONE)) {
            throw new IllegalArgumentException("Invalid course completion register");
        }
    }

    private final long clock;
    private final Map<UUID, Row> rows;
    private final Map<UUID, Row> resolvedRows;
    private final Map<UUID, UUID> redirects;
    private final Field<Intake.Rule> intake;
    private final Field<ItemRules> itemRules;
    private final Map<Intake.Kind, Field<AgendaQuery>> agendaDefaults;
    private final Map<String, Field<SavedAgendaQuery>> savedQueries;
    private final Map<String, Field<PublicWebSuggestions.Candidate>> publicWebsites;
    private final Set<HomeworkTiming.Label> cutoffLabels;
    private final boolean deadlineRegisters;
    private final boolean courseOutcomes;

    private SyncState(long clock, Map<UUID, Row> rows, Field<Intake.Rule> intake, Field<ItemRules> itemRules,
                      Map<Intake.Kind, Field<AgendaQuery>> agendaDefaults, Map<UUID, UUID> redirects,
                      Map<String, Field<SavedAgendaQuery>> savedQueries,
                      Map<String, Field<PublicWebSuggestions.Candidate>> publicWebsites, Set<HomeworkTiming.Label> cutoffLabels,
                      boolean deadlineRegisters, boolean courseOutcomes) {
        if (clock < 0 || clock > MAX_CLOCK || rows.size() > MAX_ITEMS) throw new IllegalArgumentException("同步记录超出范围。");
        if (savedQueries.size() > MAX_SAVED_QUERY_RECORDS) throw new IllegalArgumentException("常用查询同步记录超出范围。");
        if (publicWebsites.size() > PublicWebSync.MAX_RECORDS) throw new IllegalArgumentException("公开网页来源超出范围。");
        this.clock = clock;
        this.redirects = Map.copyOf(redirects);
        this.resolvedRows = resolveRows(Map.copyOf(rows), this.redirects);
        if (redirects.isEmpty()) {
            this.rows = resolvedRows;
        } else {
            var retained = new LinkedHashMap<>(rows);
            redirects.forEach((from, to) -> {
                var target = rows.get(to);
                if (target.deleted != null) retained.merge(from, Row.deleted(target.deleted), Row::merge);
            });
            this.rows = Map.copyOf(retained);
        }
        this.intake = intake;
        this.itemRules = itemRules;
        this.agendaDefaults = Map.copyOf(agendaDefaults);
        this.savedQueries = Map.copyOf(savedQueries);
        this.publicWebsites = Map.copyOf(publicWebsites);
        this.cutoffLabels = Set.copyOf(cutoffLabels);
        this.deadlineRegisters = deadlineRegisters;
        this.courseOutcomes = courseOutcomes;
    }

    public static SyncState empty() {
        return new SyncState(0, Map.of(), null, null, Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), false, false);
    }

    public boolean usesDeadlineRegisters() { return deadlineRegisters; }
    public boolean usesCourseOutcomes() { return courseOutcomes; }

    boolean hasLegacyCourseSubmission() { return !courseOutcomes && rows.values().stream().anyMatch(Row::legacyCourseSubmission); }

    public SyncState withDeadlineRegisters() {
        if (deadlineRegisters) return this;
        var migrated = new LinkedHashMap<UUID, Row>();
        rows.forEach((id, row) -> migrated.put(id, row.migrateDeadline()));
        return new SyncState(clock, migrated, intake, itemRules, agendaDefaults, redirects, savedQueries,
                publicWebsites, cutoffLabels, true, false);
    }

    public SyncState withCourseOutcomes() {
        if (courseOutcomes) return this;
        if (!deadlineRegisters) return withDeadlineRegisters().withCourseOutcomes();
        var migrated = new LinkedHashMap<UUID, Row>();
        rows.forEach((id, row) -> migrated.put(id, row.migrateCourseOutcome()));
        return new SyncState(clock, migrated, intake, itemRules, agendaDefaults, redirects, savedQueries,
                publicWebsites, cutoffLabels, true, true);
    }

    public Set<HomeworkTiming.Label> cutoffLabels() { return cutoffLabels; }

    SyncState withCutoffLabels(Set<HomeworkTiming.Label> labels) {
        if (cutoffLabels.containsAll(labels)) return this;
        return new SyncState(clock, rows, intake, itemRules, agendaDefaults, redirects, savedQueries, publicWebsites,
                union(cutoffLabels, labels), deadlineRegisters, courseOutcomes);
    }

    private static Set<HomeworkTiming.Label> union(Set<HomeworkTiming.Label> a, Set<HomeworkTiming.Label> b) {
        var labels = new java.util.LinkedHashSet<>(a);
        labels.addAll(b);
        return labels;
    }

    private static boolean actionKind(Row row) { return row != null && (row.deleted != null || SyncFields.actionKind(row.summary.value.kind)); }

    private static boolean stableAction(UUID id) { return id.version() == 3 || id.version() == 5; }

    private static boolean hasScheduleIdentities(Map<UUID, Row> rows) {
        return rows.entrySet().stream().anyMatch(entry -> entry.getKey().version() == 3 && entry.getValue().deleted == null
                && entry.getValue().summary.value.kind == Intake.Kind.SCHEDULE);
    }

    private static Map<UUID, Row> resolveRows(Map<UUID, Row> rows, Map<UUID, UUID> redirects) {
        if (redirects.isEmpty()) return rows;
        var resolved = new LinkedHashMap<>(rows);
        redirects.forEach((from, to) -> {
            var source = resolved.remove(from);
            var target = resolved.get(to);
            if (from.version() != 4 || !stableAction(to) || !actionKind(source) || !actionKind(target)
                    || source.deleted == null && target.deleted == null && source.summary.value.kind != target.summary.value.kind) {
                throw new IllegalArgumentException("事项归并指向了不匹配的记录。");
            }
            if (source.deleted == null && target.deleted == null) resolved.put(to, Row.merge(target, source.legacyAction()));
        });
        return Map.copyOf(resolved);
    }

    UUID resolvedId(UUID id) { return redirects.getOrDefault(id, id); }
    Map<UUID, UUID> redirects() { return redirects; }

    SyncState redirectActions(Map<UUID, UUID> requested) {
        if (requested.isEmpty()) return this;
        var next = new LinkedHashMap<>(rows);
        var aliases = new LinkedHashMap<>(redirects);
        requested.forEach((from, to) -> {
            if (aliases.containsKey(from)) return;
            var source = next.get(from);
            var target = next.get(to);
            if (from.version() != 4 || !stableAction(to) || !actionKind(source) || source.deleted != null
                    || target != null && (target.deleted != null || target.summary.value.kind != source.summary.value.kind)) return;
            if (target == null) {
                if (next.size() >= MAX_ITEMS) return;
                next.put(to, source.legacyAction());
            }
            aliases.put(from, to);
        });
        return aliases.equals(redirects) ? this : new SyncState(clock, next, intake, itemRules, agendaDefaults, aliases, savedQueries,
                publicWebsites, cutoffLabels, deadlineRegisters, courseOutcomes);
    }

    public Map<UUID, Item> items() {
        var result = new LinkedHashMap<UUID, Item>();
        resolvedRows.forEach((id, row) -> { if (row.deleted == null) result.put(id, row.value(deadlineRegisters)); });
        return Map.copyOf(result);
    }

    public boolean isDeleted(UUID id) {
        var row = resolvedRows.get(id);
        return row != null && row.deleted != null;
    }

    Map<ItemRules.Source, Long> receipts(UUID id) {
        var row = resolvedRows.get(id);
        return row == null ? Map.of() : row.receipts;
    }

    public SyncRules rules() {
        return intake == null ? null : new SyncRules(intake.value, itemRules.value);
    }

    public PublicWebSync.Catalog publicWebsites() {
        var sites = new LinkedHashMap<String, PublicWebSuggestions.Candidate>();
        var removed = new java.util.LinkedHashSet<String>();
        publicWebsites.forEach((key, entry) -> {
            if (entry.value == null) removed.add(key);
            else sites.put(key, entry.value);
        });
        return new PublicWebSync.Catalog(sites, removed);
    }

    public InstructionMemory restoreMemory(InstructionMemory local) {
        var updated = local;
        for (var entry : agendaDefaults.entrySet()) {
            var kind = entry.getKey();
            var current = local.agendaDefaults().get(kind);
            if (current == null || !current.usesTargets()) updated = updated.withAgendaDefault(kind, entry.getValue().value);
        }
        for (var query : local.savedQueries()) {
            var change = savedQueries.get(SavedAgendaQuery.key(query.name()));
            if (query.query().portableSavedQuery() && change != null) updated = updated.editSavedQuery(query, change.value);
        }
        for (var entry : new TreeMap<>(savedQueries).entrySet()) {
            if (updated.savedQueries().size() >= SavedAgendaQuery.LIMIT) break;
            var query = entry.getValue().value;
            if (query != null && updated.savedQuery(entry.getKey()) == null) updated = updated.editSavedQuery(null, query);
        }
        return updated;
    }

    /** Record local edits and explicit removals. An absent ID in changes does not imply deletion. */
    public SyncState edit(UUID device, Map<UUID, Item> changes, Set<UUID> removals, SyncRules rules) {
        return edit(device, changes, removals, rules, Map.of(), Map.of());
    }

    SyncState edit(UUID device, Map<UUID, Item> changes, Set<UUID> removals, SyncRules rules,
                   Map<Intake.Kind, AgendaQuery> defaultChanges, Map<String, SavedAgendaQuery> queryChanges) {
        return edit(device, changes, removals, rules, defaultChanges, queryChanges, Map.of());
    }

    SyncState edit(UUID device, Map<UUID, Item> changes, Set<UUID> removals, SyncRules rules,
                   Map<Intake.Kind, AgendaQuery> defaultChanges, Map<String, SavedAgendaQuery> queryChanges,
                   Map<String, PublicWebSuggestions.Candidate> websiteChanges) {
        if (changes.keySet().stream().anyMatch(removals::contains)) throw new IllegalArgumentException("Conflicting item change");
        if (!courseOutcomes && changes.values().stream().anyMatch(item -> item.courseOutcome != null || item.manualCourseBasis != null)) {
            return withCourseOutcomes().edit(device, changes, removals, rules, defaultChanges, queryChanges, websiteChanges);
        }
        if (!deadlineRegisters && changes.values().stream().anyMatch(Item::needsDeadlineRegisters)) {
            return withDeadlineRegisters().edit(device, changes, removals, rules, defaultChanges, queryChanges, websiteChanges);
        }
        var revision = new Stamp(clock + 1, device);
        var next = new LinkedHashMap<>(rows);
        changes.forEach((id, item) -> {
            if (redirects.containsKey(id)) throw new IllegalArgumentException("请使用归并后的事项标识。");
            if (courseOutcomes && item.summary.kind == Intake.Kind.HOMEWORK && item.manualCompletion.status == Status.SUBMITTED) {
                throw new IllegalArgumentException("Invalid manual course completion");
            }
            var before = rows.get(id);
            var after = Row.edit(before, resolvedRows.get(id), item, revision, deadlineRegisters);
            if (!after.equals(before)) next.put(id, after);
        });
        for (var id : removals) {
            var row = resolvedRows.get(id);
            if (row != null && row.deleted == null) next.put(id, Row.deleted(revision));
        }
        var collection = rules == null ? intake : Field.edit(intake, rules.intake(), revision);
        var processing = rules == null ? itemRules : Field.edit(itemRules, rules.items(), revision);
        var defaults = new EnumMap<Intake.Kind, Field<AgendaQuery>>(Intake.Kind.class);
        defaults.putAll(agendaDefaults);
        defaultChanges.forEach((kind, query) -> {
            if (kind == Intake.Kind.OTHER || query != null && (query.usesTargets() || !AgendaDefaults.matchesKind(query, kind))) {
                throw new IllegalArgumentException("同步的默认查询范围无效。");
            }
            defaults.put(kind, Field.edit(defaults.get(kind), query, revision));
        });
        var queries = new LinkedHashMap<>(savedQueries);
        queryChanges.forEach((key, query) -> {
            if (!validQueryKey(key) || query != null && (!query.query().portableSavedQuery() || !SavedAgendaQuery.key(query.name()).equals(key))) {
                throw new IllegalArgumentException("同步的常用查询范围无效。");
            }
            queries.put(key, Field.edit(queries.get(key), query, revision));
        });
        var websites = new LinkedHashMap<>(publicWebsites);
        websiteChanges.forEach((key, site) -> {
            if (!PublicWebSync.validKey(key) || site != null && (!site.address().equals(key) || !PublicWebSync.portable(site))) {
                throw new IllegalArgumentException("同步的公开网页来源无效。");
            }
            websites.put(key, Field.edit(websites.get(key), site, revision));
        });
        if (next.equals(rows) && collection == intake && processing == itemRules && defaults.equals(agendaDefaults)
                && queries.equals(savedQueries) && websites.equals(publicWebsites)) return this;
        return new SyncState(revision.count, next, collection, processing, defaults, redirects, queries, websites,
                cutoffLabels, deadlineRegisters, courseOutcomes);
    }

    private static boolean validQueryKey(String key) {
        return !key.isBlank() && key.length() <= 512 && key.equals(SavedAgendaQuery.key(key));
    }

    public SyncState merge(SyncState other) {
        if (courseOutcomes != other.courseOutcomes || hasLegacyCourseSubmission() || other.hasLegacyCourseSubmission()) {
            return withCourseOutcomes().merge(other.withCourseOutcomes());
        }
        if (deadlineRegisters != other.deadlineRegisters) return withDeadlineRegisters().merge(other.withDeadlineRegisters());
        var combined = new LinkedHashMap<>(rows);
        other.rows.forEach((id, row) -> combined.merge(id, row, Row::merge));
        var defaults = new EnumMap<Intake.Kind, Field<AgendaQuery>>(Intake.Kind.class);
        defaults.putAll(agendaDefaults);
        other.agendaDefaults.forEach((kind, field) -> defaults.merge(kind, field, Field::merge));
        var queries = new LinkedHashMap<>(savedQueries);
        other.savedQueries.forEach((key, field) -> queries.merge(key, field, Field::merge));
        var websites = new LinkedHashMap<>(publicWebsites);
        other.publicWebsites.forEach((key, field) -> websites.merge(key, field, Field::merge));
        var aliases = new LinkedHashMap<>(redirects);
        other.redirects.forEach((from, to) -> aliases.merge(from, to, (first, second) -> {
            if (!first.equals(second)) throw new IllegalArgumentException("旧事项的归并证据不一致。");
            return first;
        }));
        return new SyncState(Math.max(clock, other.clock), combined,
                Field.merge(intake, other.intake), Field.merge(itemRules, other.itemRules), defaults, aliases, queries, websites,
                union(cutoffLabels, other.cutoffLabels), deadlineRegisters, courseOutcomes);
    }

    boolean sameRevision(SyncState other) {
        return clock == other.clock && deadlineRegisters == other.deadlineRegisters && courseOutcomes == other.courseOutcomes
                && rows.equals(other.rows) && Objects.equals(intake, other.intake)
                && Objects.equals(itemRules, other.itemRules) && agendaDefaults.equals(other.agendaDefaults) && redirects.equals(other.redirects)
                && savedQueries.equals(other.savedQueries) && publicWebsites.equals(other.publicWebsites) && cutoffLabels.equals(other.cutoffLabels);
    }

    JSONObject encode() throws Exception {
        boolean extendedRules = extendedRules(itemRules);
        if (extendedRules && !courseOutcomes) return withCourseOutcomes().encode();
        var entries = new JSONArray();
        boolean hasReceipts = false;
        for (var entry : new TreeMap<>(rows).entrySet()) {
            var row = entry.getValue();
            var data = new JSONObject().put("id", entry.getKey().toString());
            if (row.deleted != null) data.put("deleted", encodeStamp(row.deleted));
            else {
                var summary = row.summary.value;
                var completion = row.completion.value;
                data.put("summary", encodeField(row.summary, new JSONArray().put(summary.kind.name()).put(summary.title).put(summary.collectedAt)));
                if (!deadlineRegisters) data.put("deadline", encodeField(row.deadline, encodeDeadline(row.deadline.value)));
                else {
                    if (row.deadline != null) data.put("sourceDeadline", encodeField(row.deadline, encodeDeadline(row.deadline.value)));
                    if (row.manualDeadline != null) data.put("manualDeadline", encodeField(row.manualDeadline, encodeManualValue(row.manualDeadline.value)));
                }
                var manual = new JSONArray().put(completion.value.status.name()).put(nullable(completion.value.time));
                if (courseOutcomes) {
                    manual.put(nullable(completion.courseBasis));
                    if (row.courseOutcome != null) {
                        data.put("courseOutcome", encodeField(row.courseOutcome, encodeCourseOutcome(row.courseOutcome.value)));
                    }
                }
                data.put("completion", encodeField(row.completion, manual));
                data.put("reminder", encodeField(row.reminder, nullable(row.reminder.value)));
                if (!row.receipts.isEmpty()) {
                    hasReceipts = true;
                    var records = new JSONObject();
                    for (var receipt : new TreeMap<>(row.receipts).entrySet()) records.put(receipt.getKey().name(), receipt.getValue());
                    data.put("receipts", records);
                }
            }
            entries.put(data);
        }
        int format = !redirects.isEmpty() ? FORMAT_WITH_REDIRECTS : hasReceipts ? FORMAT_WITH_RECEIPTS : agendaDefaults.isEmpty() ? FORMAT : FORMAT_WITH_DEFAULTS;
        if (!savedQueries.isEmpty()) format = FORMAT_WITH_SAVED_QUERIES;
        if (savedQueries.values().stream().anyMatch(field -> field.value != null && field.value.query().usesApplicationIntents())) {
            format = FORMAT_WITH_APPLICATION_QUERIES;
        }
        if (intake != null && intake.value.chatAdditions().stream().anyMatch(ChatGroups.Addition::requiresCourseMatch)) {
            format = FORMAT_WITH_COURSE_MATCHED_CHAT;
        }
        if (intake != null && SyncRules.hasConjunctiveKeywords(intake.value)) format = FORMAT_WITH_CONJUNCTIVE_KEYWORDS;
        if (!publicWebsites.isEmpty()) format = FORMAT_WITH_PUBLIC_WEBSITES;
        if (hasScheduleIdentities(rows)) format = FORMAT_WITH_PUBLIC_SCHEDULE_IDENTITIES;
        if (rows.keySet().stream().anyMatch(id -> id.version() == 5) || publicWebsites.values().stream().anyMatch(field -> field.value != null
                && field.value.section() == PublicWebSuggestions.Section.NOTICES)) format = FORMAT_WITH_PUBLIC_NOTICE_IDENTITIES;
        if (!cutoffLabels.isEmpty()) format = FORMAT_WITH_CUTOFF_LABELS;
        if (itemRules != null && itemRules.value.hasApplicationRules()) format = FORMAT_WITH_APPLICATION_ITEM_RULES;
        if (itemRules != null && itemRules.value.hasOriginalTextRules()) format = FORMAT_WITH_APPLICATION_ORIGINAL_TEXT;
        if (itemRules != null && itemRules.value.hasApplicationDeadlineMarkers()) format = FORMAT_WITH_APPLICATION_DEADLINE_MARKERS;
        if (deadlineRegisters) format = FORMAT_WITH_DEADLINE_REGISTERS;
        if (courseOutcomes) format = FORMAT_WITH_COURSE_OUTCOMES;
        if (extendedRules) format = FORMAT_WITH_EXTENDED_ITEM_RULES;
        var data = new JSONObject().put("format", format)
                .put("clock", clock).put("items", entries);
        if (!cutoffLabels.isEmpty()) data.put("cutoffLabels", HomeworkTiming.encodeLabels(cutoffLabels));
        if (intake != null) {
            data.put("intake", encodeField(intake, SyncRules.encodeIntake(intake.value)));
            data.put("rules", encodeField(itemRules, itemRules.value.json()));
        }
        if (!agendaDefaults.isEmpty()) {
            var defaults = new JSONObject();
            for (var entry : new TreeMap<>(agendaDefaults).entrySet()) {
                var field = entry.getValue();
                defaults.put(entry.getKey().name(), encodeField(field, field.value == null ? JSONObject.NULL : field.value.json()));
            }
            data.put("agendaDefaults", defaults);
        }
        if (!redirects.isEmpty()) {
            var aliases = new JSONArray();
            for (var entry : new TreeMap<>(redirects).entrySet()) aliases.put(new JSONArray()
                    .put(entry.getKey().toString()).put(entry.getValue().toString()));
            data.put("actionRedirects", aliases);
        }
        if (!savedQueries.isEmpty()) {
            var queries = new JSONObject();
            for (var entry : new TreeMap<>(savedQueries).entrySet()) {
                var field = entry.getValue();
                queries.put(entry.getKey(), encodeField(field, field.value == null ? JSONObject.NULL : field.value.json()));
            }
            data.put("savedQueries", queries);
        }
        if (!publicWebsites.isEmpty()) {
            var websites = new JSONObject();
            for (var entry : new TreeMap<>(publicWebsites).entrySet()) {
                var field = entry.getValue();
                websites.put(entry.getKey(), encodeField(field, field.value == null ? JSONObject.NULL : PublicWebSync.encode(field.value)));
            }
            data.put("publicWebsites", websites);
        }
        return data;
    }

    static SyncState decode(JSONObject data) throws Exception {
        int format = data.getInt("format");
        if (format > FORMAT_WITH_EXTENDED_ITEM_RULES) throw new NewerVersion();
        if (format < FORMAT) throw new IllegalArgumentException("同步格式版本不受支持。");
        boolean independent = format >= FORMAT_WITH_DEADLINE_REGISTERS;
        boolean officialCourses = format >= FORMAT_WITH_COURSE_OUTCOMES;
        long clock = data.getLong("clock");
        var rows = new LinkedHashMap<UUID, Row>();
        var entries = data.getJSONArray("items");
        if (entries.length() > MAX_ITEMS) throw new IllegalArgumentException("同步事项数量超出范围。");
        for (int index = 0; index < entries.length(); index++) {
            var encoded = entries.getJSONObject(index);
            var id = UUID.fromString(encoded.getString("id"));
            var value = readRow(encoded, clock, format, independent, officialCourses);
            if (rows.putIfAbsent(id, value) != null) throw new IllegalArgumentException("Duplicate item ID");
        }
        if (data.has("intake") != data.has("rules")) throw new IllegalArgumentException("Incomplete sync settings");
        var defaults = new EnumMap<Intake.Kind, Field<AgendaQuery>>(Intake.Kind.class);
        if (format == FORMAT_WITH_DEFAULTS || format >= FORMAT_WITH_RECEIPTS && data.has("agendaDefaults")) {
            var encoded = data.getJSONObject("agendaDefaults");
            for (var keys = encoded.keys(); keys.hasNext(); ) {
                String key = keys.next();
                var kind = Intake.Kind.valueOf(key);
                if (kind == Intake.Kind.OTHER) throw new IllegalArgumentException("同步的默认查询范围无效。");
                defaults.put(kind, readField(encoded, key, clock, array -> array.isNull(2) ? null
                        : AgendaDefaults.readPortable(kind, array.getJSONObject(2))));
            }
        } else if (data.has("agendaDefaults")) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        var aliases = new LinkedHashMap<UUID, UUID>();
        if (format == FORMAT_WITH_REDIRECTS || format >= FORMAT_WITH_SAVED_QUERIES && data.has("actionRedirects")) {
            var encoded = data.getJSONArray("actionRedirects");
            if (encoded.length() > MAX_ITEMS) throw new IllegalArgumentException("归并记录超出范围。");
            for (int index = 0; index < encoded.length(); index++) {
                var pair = encoded.getJSONArray(index);
                if (pair.length() != 2 || aliases.putIfAbsent(UUID.fromString(pair.getString(0)), UUID.fromString(pair.getString(1))) != null) {
                    throw new IllegalArgumentException("事项归并标识重复。");
                }
            }
        } else if (data.has("actionRedirects")) throw new IllegalArgumentException("同步格式与数据不匹配。");
        var queries = new LinkedHashMap<String, Field<SavedAgendaQuery>>();
        if (format >= FORMAT_WITH_SAVED_QUERIES && (format < FORMAT_WITH_COURSE_MATCHED_CHAT || data.has("savedQueries"))) {
            var encoded = data.getJSONObject("savedQueries");
            if (encoded.length() > MAX_SAVED_QUERY_RECORDS) throw new IllegalArgumentException("常用查询同步记录超出范围。");
            for (var keys = encoded.keys(); keys.hasNext(); ) {
                String key = keys.next();
                if (!validQueryKey(key)) throw new IllegalArgumentException("同步的常用查询名称无效。");
                queries.put(key, readField(encoded, key, clock, array -> array.isNull(2) ? null
                        : SavedAgendaQuery.readPortable(key, array.getJSONObject(2), format >= FORMAT_WITH_APPLICATION_QUERIES)));
            }
        } else if (data.has("savedQueries")) throw new IllegalArgumentException("同步格式与数据不匹配。");
        var intake = data.has("intake") ? readField(data, "intake", clock, array -> SyncRules.decodeIntake(array.getJSONObject(2))) : null;
        if (format < FORMAT_WITH_COURSE_MATCHED_CHAT && intake != null
                && intake.value.chatAdditions().stream().anyMatch(ChatGroups.Addition::requiresCourseMatch)) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        if (format < FORMAT_WITH_CONJUNCTIVE_KEYWORDS && intake != null && SyncRules.hasConjunctiveKeywords(intake.value)) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        var websites = new LinkedHashMap<String, Field<PublicWebSuggestions.Candidate>>();
        if (format == FORMAT_WITH_PUBLIC_WEBSITES || format > FORMAT_WITH_PUBLIC_WEBSITES && data.has("publicWebsites")) {
            var encoded = data.getJSONObject("publicWebsites");
            if (encoded.length() == 0 || encoded.length() > PublicWebSync.MAX_RECORDS) throw new IllegalArgumentException("公开网页来源超出范围。");
            for (var keys = encoded.keys(); keys.hasNext(); ) {
                String key = keys.next();
                if (!PublicWebSync.validKey(key)) throw new IllegalArgumentException("同步的公开网页来源无效。");
                websites.put(key, readField(encoded, key, clock, array -> {
                    if (array.isNull(2)) return null;
                    var candidate = PublicWebSync.decode(key, array.getJSONObject(2));
                    if (format < FORMAT_WITH_PUBLIC_NOTICE_IDENTITIES && candidate.section() == PublicWebSuggestions.Section.NOTICES) {
                        throw new IllegalArgumentException("同步格式与数据不匹配。");
                    }
                    return candidate;
                }));
            }
        } else if (data.has("publicWebsites")) throw new IllegalArgumentException("同步格式与数据不匹配。");
        if (format < FORMAT_WITH_PUBLIC_SCHEDULE_IDENTITIES && hasScheduleIdentities(rows)
                || format < FORMAT_WITH_PUBLIC_NOTICE_IDENTITIES && rows.keySet().stream().anyMatch(id -> id.version() == 5)) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        boolean hasCutoffLabels = data.has("cutoffLabels");
        if (hasCutoffLabels && format < FORMAT_WITH_CUTOFF_LABELS) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        var cutoffLabels = hasCutoffLabels ? HomeworkTiming.decodeLabels(data.getJSONArray("cutoffLabels"))
                : Set.<HomeworkTiming.Label>of();
        if ((format == FORMAT_WITH_CUTOFF_LABELS || hasCutoffLabels) && cutoffLabels.isEmpty()) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        var itemRules = data.has("rules") ? readField(data, "rules", clock,
                array -> ItemRules.response(array.getJSONObject(2).toString())) : null;
        if ((format == FORMAT_WITH_EXTENDED_ITEM_RULES) != extendedRules(itemRules)) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        boolean hasOriginalText = itemRules != null && itemRules.value.hasOriginalTextRules();
        boolean hasApplicationDeadline = itemRules != null && itemRules.value.hasApplicationDeadlineMarkers();
        if (format <= FORMAT_WITH_APPLICATION_DEADLINE_MARKERS
                && ((format == FORMAT_WITH_APPLICATION_DEADLINE_MARKERS) != hasApplicationDeadline
                || format < FORMAT_WITH_APPLICATION_DEADLINE_MARKERS && (format == FORMAT_WITH_APPLICATION_ORIGINAL_TEXT) != hasOriginalText)) {
            throw new IllegalArgumentException("同步格式与数据不匹配。");
        }
        return new SyncState(clock, rows, intake, itemRules, defaults, aliases, queries, websites, cutoffLabels, independent, officialCourses);
    }

    private static boolean extendedRules(Field<ItemRules> field) {
        return field != null && (field.value.hasMultipleReminderRules() || field.value.hasChapterTitleRules());
    }

    private static Row readRow(JSONObject row, long clock, int format, boolean independent, boolean officialCourses) throws Exception {
        boolean hasRegister = row.has("sourceDeadline") || row.has("manualDeadline");
        if (independent && row.has("deadline") || hasRegister && (!independent || row.has("deleted"))) {
            throw new IllegalArgumentException("截止时间同步格式与数据不匹配。");
        }
        if (row.has("courseOutcome") && (!officialCourses || row.has("deleted"))
                || officialCourses && row.has("deleted") && row.has("completion")) {
            throw new IllegalArgumentException("Invalid course outcome format");
        }
        if (row.has("deleted")) return Row.deleted(readStamp(row.getJSONArray("deleted"), clock));
        Field<Deadline> source = independent ? readDeadlineRegister(row, "sourceDeadline", clock,
                field -> readSourceDeadline(field.getJSONArray(2)))
                : readField(row, "deadline", clock, field -> decodeDeadline(field.getJSONArray(2)));
        Field<ManualDeadline> manual = independent ? readDeadlineRegister(row, "manualDeadline", clock, field -> readManualValue(field, 2)) : null;
        var summary = readField(row, "summary", clock, array -> {
            var fields = array.getJSONArray(2);
            return new Summary(Intake.Kind.valueOf(fields.getString(0)), fields.getString(1), fields.getLong(2));
        });
        var completion = readField(row, "completion", clock, array -> {
            var fields = array.getJSONArray(2);
            if (fields.length() != (officialCourses ? 3 : 2) || officialCourses && (!wholeNumber(array.get(0))
                    || !fields.isNull(1) && !wholeNumber(fields.get(1)) || !fields.isNull(2) && !wholeNumber(fields.get(2)))) {
                throw new IllegalArgumentException("Invalid manual completion format");
            }
            var status = Status.valueOf(fields.getString(0));
            if (officialCourses && summary.value.kind == Intake.Kind.HOMEWORK && status == Status.SUBMITTED) {
                throw new IllegalArgumentException("Invalid manual course completion");
            }
            return new ManualCompletion(new Completion(status, longOrNull(fields, 1)), officialCourses ? longOrNull(fields, 2) : null);
        });
        var outcome = row.has("courseOutcome") ? readField(row, "courseOutcome", clock, array -> {
            if (!wholeNumber(array.get(0))) throw new IllegalArgumentException("Invalid course outcome revision");
            return readCourseOutcome(array.getJSONArray(2));
        }) : null;
        return new Row(summary, source, manual, completion, outcome, readField(row, "reminder", clock, array -> {
            Integer minutes = array.isNull(2) ? null : array.getInt(2);
            if (minutes != null && (minutes < 0 || minutes > ReminderSchedule.MAX_MINUTES)) {
                throw new IllegalArgumentException("Invalid item reminder");
            }
            return minutes;
        }), readReceipts(row, format), null);
    }

    private static Map<ItemRules.Source, Long> readReceipts(JSONObject row, int format) throws JSONException {
        if (!row.has("receipts")) return Map.of();
        if (format < FORMAT_WITH_RECEIPTS) throw new IllegalArgumentException("同步格式与数据不匹配。");
        var encoded = row.getJSONObject("receipts");
        var receipts = new EnumMap<ItemRules.Source, Long>(ItemRules.Source.class);
        for (var keys = encoded.keys(); keys.hasNext(); ) {
            String key = keys.next();
            long at = encoded.getLong(key);
            if (at <= 0) throw new IllegalArgumentException("Invalid source timestamp");
            receipts.put(ItemRules.Source.valueOf(key), at);
        }
        return Map.copyOf(receipts);
    }

    private interface ReadValue<T> { T read(JSONArray field) throws Exception; }

    private static <T> Field<T> readField(JSONObject data, String key, long clock, ReadValue<T> value) throws Exception {
        var field = data.getJSONArray(key);
        if (field.length() != 3) throw new IllegalArgumentException("Invalid field");
        return new Field<>(readStamp(field, clock), value.read(field));
    }

    private static <T> Field<T> readDeadlineRegister(JSONObject data, String key, long clock, ReadValue<T> value) throws Exception {
        if (!data.has(key)) return null;
        var field = data.getJSONArray(key);
        if (field.length() != 3 || !wholeNumber(field.get(0))) throw new IllegalArgumentException("Invalid deadline revision");
        return new Field<>(readStamp(field, clock), value.read(field));
    }

    private static Stamp readStamp(JSONArray data, long clock) throws JSONException {
        long count = data.getLong(0);
        if (count > clock) throw new IllegalArgumentException("Revision exceeds sync clock");
        return new Stamp(count, UUID.fromString(data.getString(1)));
    }

    private static JSONArray encodeStamp(Stamp stamp) {
        return new JSONArray().put(stamp.count).put(stamp.device.toString());
    }

    private static JSONArray encodeField(Field<?> field, Object value) { return encodeStamp(field.revision).put(value); }
    private static Object nullable(Object value) { return value == null ? JSONObject.NULL : value; }

    static JSONArray encodeDeadline(Deadline date) {
        return new JSONArray().put(nullable(date.time)).put(nullable(date.day == null ? null : date.day.toString()))
                .put(date.approximate).put(date.corrected);
    }

    static Deadline decodeDeadline(JSONArray fields) throws JSONException {
        return new Deadline(longOrNull(fields, 0), fields.isNull(1) ? null : LocalDate.parse(fields.getString(1)),
                fields.getBoolean(2), fields.optBoolean(3));
    }

    private static boolean wholeNumber(Object value) { return value instanceof Integer || value instanceof Long; }

    private static Deadline readRegisteredDeadline(JSONArray fields) throws JSONException {
        if (fields.length() != 4 || !fields.isNull(0) && !wholeNumber(fields.get(0))
                || !(fields.get(2) instanceof Boolean) || !(fields.get(3) instanceof Boolean)) {
            throw new IllegalArgumentException("Invalid registered deadline");
        }
        return decodeDeadline(fields);
    }

    private static Deadline readSourceDeadline(JSONArray fields) throws JSONException {
        var date = readRegisteredDeadline(fields);
        if (date.corrected) throw new IllegalArgumentException("Invalid source deadline");
        return date;
    }

    private static Object encodeManualValue(ManualDeadline manual) {
        return manual.value == null ? JSONObject.NULL : encodeDeadline(manual.value);
    }

    private static ManualDeadline readManualValue(JSONArray fields, int index) throws JSONException {
        return new ManualDeadline(fields.isNull(index) ? null : readRegisteredDeadline(fields.getJSONArray(index)));
    }

    private static JSONArray encodeCourseOutcome(CourseOutcome outcome) {
        return new JSONArray().put(outcome.status.name()).put(outcome.checkedAt).put(outcome.verified);
    }

    private static CourseOutcome readCourseOutcome(JSONArray fields) throws JSONException {
        if (fields.length() != 3 || !wholeNumber(fields.get(1)) || !(fields.get(2) instanceof Boolean)) {
            throw new IllegalArgumentException("Invalid course outcome format");
        }
        return new CourseOutcome(CourseStatus.valueOf(fields.getString(0)), fields.getLong(1), fields.getBoolean(2));
    }

    static JSONArray encodeItem(Item item) {
        var encoded = new JSONArray().put(item.summary.kind.name()).put(item.summary.title).put(item.summary.collectedAt)
                .put(encodeDeadline(item.deadline())).put(item.manualCompletion.status.name()).put(nullable(item.manualCompletion.time))
                .put(nullable(item.reminderMinutes));
        boolean course = item.courseOutcome != null || item.manualCourseBasis != null;
        if (course || item.needsDeadlineRegisters()) encoded.put(item.sourceDeadline == null ? JSONObject.NULL : encodeDeadline(item.sourceDeadline))
                .put(item.manualDeadline == null ? JSONObject.NULL : new JSONArray().put(encodeManualValue(item.manualDeadline)));
        if (course) encoded.put(item.courseOutcome == null ? JSONObject.NULL : encodeCourseOutcome(item.courseOutcome))
                .put(nullable(item.manualCourseBasis));
        return encoded;
    }

    static Item decodeItem(JSONArray fields) throws JSONException {
        if (fields.length() != 7 && fields.length() != 9 && fields.length() != 11) {
            throw new IllegalArgumentException("Invalid item snapshot");
        }
        boolean course = fields.length() == 11;
        if (course && (fields.isNull(9) && fields.isNull(10) || !fields.isNull(10) && !wholeNumber(fields.get(10)))) {
            throw new IllegalArgumentException("Invalid course snapshot");
        }
        var summary = new Summary(Intake.Kind.valueOf(fields.getString(0)), fields.getString(1), fields.getLong(2));
        var effective = fields.length() == 7 ? decodeDeadline(fields.getJSONArray(3)) : readRegisteredDeadline(fields.getJSONArray(3));
        var completion = new Completion(Status.valueOf(fields.getString(4)), longOrNull(fields, 5));
        Integer reminder = fields.isNull(6) ? null : fields.getInt(6);
        if (fields.length() == 7) return new Item(summary, effective, completion, reminder);
        var source = fields.isNull(7) ? null : readSourceDeadline(fields.getJSONArray(7));
        var manual = fields.isNull(8) ? null : fields.getJSONArray(8);
        if (manual != null && manual.length() != 1) throw new IllegalArgumentException("Invalid manual deadline snapshot");
        var item = new Item(summary, source, manual == null ? null : readManualValue(manual, 0), completion, reminder, Map.of(),
                !course || fields.isNull(9) ? null : readCourseOutcome(fields.getJSONArray(9)), course ? longOrNull(fields, 10) : null);
        if (!effective.equals(item.deadline())) throw new IllegalArgumentException("Inconsistent item deadline snapshot");
        return item;
    }
    private static Long longOrNull(JSONArray values, int index) throws JSONException {
        return values.isNull(index) ? null : values.getLong(index);
    }
}
