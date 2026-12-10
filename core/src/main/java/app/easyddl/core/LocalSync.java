package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongUnaryOperator;

/** Persists the mapping and the local projection alongside the native inbox transaction. */
public final class LocalSync {
    private static final String RESTORED = "live:sync:";
    public enum DeadlineOrigin { LEGACY, SNAPSHOT, ORIGINAL }

    public record NativeItem(SyncState.Item item, String assignmentKey, String actionKey, DeadlineOrigin deadlineOrigin) {
        public NativeItem(SyncState.Item item, String assignmentKey) { this(item, assignmentKey, null); }
        public NativeItem(SyncState.Item item, String assignmentKey, String actionKey) {
            this(item, assignmentKey, actionKey, DeadlineOrigin.LEGACY);
        }
        boolean observesSource() { return deadlineOrigin == DeadlineOrigin.ORIGINAL; }
    }
    private record Link(UUID id, SyncState.Item baseline, boolean observedSource) {}
    private record AgendaMemory(Map<Intake.Kind, AgendaQuery> defaults, Map<String, SavedAgendaQuery> queries) {
        AgendaMemory {
            defaults = Map.copyOf(defaults);
            queries = Map.copyOf(queries);
        }
    }
    private record PendingAgenda(UUID receipt, AgendaMemory baseline) {}
    public record Prepared(LocalSync journal, SyncState outgoing) {}
    public record ActionLayout(Map<UUID, Long> locations, Map<Long, Long> transfers, Set<UUID> changed) {}
    public static final class SeparationConflict extends IOException {
        public SeparationConflict() { super("同步记录与本机的「分别保留」决定冲突。两条本机记录均已保留。"); }
    }
    public record Change(SyncState.Item previous, SyncState.Item incoming, boolean independentDeadlines) {
        public Change(SyncState.Item previous, SyncState.Item incoming) { this(previous, incoming, false); }
        public boolean summaryChanged() { return previous == null || !previous.summary().equals(incoming.summary()); }
        public boolean deadlineChanged() { return previous == null || !previous.deadline().equals(incoming.deadline()); }
        public boolean sourceDeadlineChanged() {
            return previous == null || !Objects.equals(previous.sourceDeadline(), incoming.sourceDeadline());
        }
        public boolean manualDeadlineChanged() {
            return previous == null || !Objects.equals(previous.manualDeadline(), incoming.manualDeadline());
        }
        public boolean completionChanged() { return previous == null || !previous.completion().equals(incoming.completion()); }
        public boolean courseOutcomeChanged() { return previous == null || !Objects.equals(previous.courseOutcome(), incoming.courseOutcome()); }
        public boolean reminderChanged() { return previous == null || !Objects.equals(previous.reminderMinutes(), incoming.reminderMinutes()); }
    }

    private final UUID workspace, device;
    private final SyncState state;
    private final Map<Long, Link> links;
    private final SyncRules nativeRules;
    private final AgendaMemory nativeAgenda;
    private final PendingAgenda pendingAgenda;

    private LocalSync(UUID workspace, UUID device, SyncState state, Map<Long, Link> links, SyncRules nativeRules,
                      AgendaMemory nativeAgenda, PendingAgenda pendingAgenda) {
        this.workspace = workspace;
        this.device = device;
        this.state = state;
        this.links = Map.copyOf(links);
        this.nativeRules = nativeRules;
        this.nativeAgenda = nativeAgenda;
        this.pendingAgenda = pendingAgenda;
    }

    public static LocalSync open(String stored, UUID workspace) throws Exception {
        if (stored == null || stored.isEmpty()) {
            return new LocalSync(workspace, UUID.randomUUID(), SyncState.empty(), Map.of(), null, new AgendaMemory(Map.of(), Map.of()), null);
        }
        var object = new JSONObject(stored);
        if (!workspace.toString().equals(object.getString("workspace"))) throw new IllegalArgumentException("本机已绑定另一个同步工作区。");
        var state = SyncState.decode(object.getJSONObject("state"));
        var links = new HashMap<Long, Link>();
        var entries = object.getJSONArray("links");
        var ids = new HashSet<UUID>();
        for (int index = 0; index < entries.length(); index++) {
            var entry = entries.getJSONArray(index);
            long local = entry.getLong(0);
            var id = UUID.fromString(entry.getString(1));
            var baseline = new Link(id, SyncState.decodeItem(entry.getJSONArray(2)), entry.optBoolean(3));
            if (local <= 0 || !ids.add(id) || links.putIfAbsent(local, baseline) != null) {
                throw new IllegalArgumentException("本机同步标识重复。");
            }
        }
        SyncRules baseline = object.has("intake") ? new SyncRules(SyncRules.decodeIntake(object.getJSONObject("intake")),
                ItemRules.response(object.getJSONObject("rules").toString()),
                new PublicWebSync.Observation(PublicWebSync.readBaseline(object.optJSONObject("nativeWebsites")), Set.of(), Set.of())) : null;
        var pending = object.optJSONObject("pendingAgendaDefaults");
        var nativeAgenda = new AgendaMemory(readDefaults(object.optJSONObject("nativeAgendaDefaults")),
                readQueries(object.optJSONObject("nativeSavedQueries")));
        return new LocalSync(workspace, UUID.fromString(object.getString("device")), state, links, baseline,
                nativeAgenda, pending == null ? null : new PendingAgenda(UUID.fromString(pending.getString("receipt")),
                new AgendaMemory(readDefaults(pending.getJSONObject("baseline")), readQueries(pending.optJSONObject("queries")))));
    }

    public String encode() throws Exception {
        var entries = new JSONArray();
        for (var entry : new java.util.TreeMap<>(links).entrySet()) {
            var link = entry.getValue();
            var encoded = new JSONArray().put(entry.getKey()).put(link.id.toString()).put(SyncState.encodeItem(link.baseline));
            if (link.observedSource) encoded.put(true);
            entries.put(encoded);
        }
        var object = new JSONObject().put("workspace", workspace.toString()).put("device", device.toString())
                .put("state", state.encode()).put("links", entries);
        if (nativeRules != null) object.put("intake", SyncRules.encodeIntake(nativeRules.intake())).put("rules", nativeRules.items().json());
        if (nativeRules != null && !nativeRules.publicWebsites().confirmed().isEmpty()) {
            var websites = new JSONObject();
            for (var entry : new java.util.TreeMap<>(nativeRules.publicWebsites().confirmed()).entrySet()) {
                websites.put(entry.getKey(), PublicWebSync.encode(entry.getValue()));
            }
            object.put("nativeWebsites", websites);
        }
        if (!nativeAgenda.defaults.isEmpty()) object.put("nativeAgendaDefaults", encodeDefaults(nativeAgenda.defaults));
        if (!nativeAgenda.queries.isEmpty()) object.put("nativeSavedQueries", encodeQueries(nativeAgenda.queries));
        if (pendingAgenda != null) {
            var encoded = new JSONObject().put("receipt", pendingAgenda.receipt.toString())
                    .put("baseline", encodeDefaults(pendingAgenda.baseline.defaults));
            if (!pendingAgenda.baseline.queries.isEmpty()) encoded.put("queries", encodeQueries(pendingAgenda.baseline.queries));
            object.put("pendingAgendaDefaults", encoded);
        }
        return object.toString();
    }

    private static JSONObject encodeDefaults(Map<Intake.Kind, AgendaQuery> defaults) throws Exception {
        var result = new JSONObject();
        for (var entry : defaults.entrySet()) result.put(entry.getKey().name(), entry.getValue().json());
        return result;
    }

    private static Map<Intake.Kind, AgendaQuery> readDefaults(JSONObject encoded) throws Exception {
        if (encoded == null) return Map.of();
        var result = new EnumMap<Intake.Kind, AgendaQuery>(Intake.Kind.class);
        for (var keys = encoded.keys(); keys.hasNext(); ) {
            String key = keys.next();
            var kind = Intake.Kind.valueOf(key);
            result.put(kind, AgendaDefaults.readPortable(kind, encoded.getJSONObject(key)));
        }
        return result;
    }

    private static JSONObject encodeQueries(Map<String, SavedAgendaQuery> queries) throws Exception {
        var result = new JSONObject();
        for (var entry : new TreeMap<>(queries).entrySet()) result.put(entry.getKey(), entry.getValue().json());
        return result;
    }

    private static Map<String, SavedAgendaQuery> readQueries(JSONObject encoded) throws Exception {
        if (encoded == null) return Map.of();
        if (encoded.length() > SavedAgendaQuery.LIMIT) throw new IllegalArgumentException("本机常用查询基准超出范围。");
        var result = new LinkedHashMap<String, SavedAgendaQuery>();
        for (var keys = encoded.keys(); keys.hasNext(); ) {
            String key = keys.next();
            result.put(key, SavedAgendaQuery.readPortable(key, encoded.getJSONObject(key), true));
        }
        return result;
    }

    private static AgendaMemory portableAgenda(InstructionMemory memory) {
        var defaults = new EnumMap<Intake.Kind, AgendaQuery>(Intake.Kind.class);
        memory.agendaDefaults().forEach((kind, query) -> {
            if (!query.usesTargets()) defaults.put(kind, query);
        });
        var queries = new LinkedHashMap<String, SavedAgendaQuery>();
        for (var query : memory.savedQueries()) {
            if (query.query().portableSavedQuery()) queries.put(SavedAgendaQuery.key(query.name()), query);
        }
        return new AgendaMemory(defaults, queries);
    }

    /** For separate item and settings stores, stage the settings baseline until the settings write commits. */
    public LocalSync stageAgendaMemory(InstructionMemory nextMemory) {
        var next = portableAgenda(nextMemory);
        if (nativeAgenda.equals(next)) return this;
        return new LocalSync(workspace, device, state, links, nativeRules, nativeAgenda, new PendingAgenda(UUID.randomUUID(), next));
    }

    public String agendaReceipt() { return pendingAgenda == null ? "" : pendingAgenda.receipt.toString(); }

    public LocalSync acknowledgeAgendaMemory(String receipt) {
        if (pendingAgenda == null || !agendaReceipt().equals(receipt)) return this;
        return new LocalSync(workspace, device, state, links, nativeRules, pendingAgenda.baseline, null);
    }

    public SyncState state() { return state; }

    public LocalSync withCutoffLabels(Set<HomeworkTiming.Label> labels) {
        var updated = state.withCutoffLabels(labels);
        return updated == state ? this : new LocalSync(workspace, device, updated, links, nativeRules, nativeAgenda, pendingAgenda);
    }
    public UUID workspace() { return workspace; }

    public static UUID savedWorkspace(String stored) {
        if (stored == null || stored.isEmpty()) return null;
        try { return UUID.fromString(new JSONObject(stored).getString("workspace")); }
        catch (org.json.JSONException | IllegalArgumentException invalid) { return null; }
    }

    public static boolean isRestoredIdentity(String identity) { return identity != null && identity.startsWith(RESTORED); }

    public static String restoredIdentity(UUID id) { return RESTORED + id; }

    public static String restoredAssignment(UUID workspace, String assignmentKey) {
        UUID id = assignmentId(workspace, assignmentKey);
        return id == null ? null : restoredIdentity(id);
    }

    public static UUID assignmentId(UUID workspace, String assignmentKey) {
        return workspace == null || assignmentKey == null ? null
                : UUID.nameUUIDFromBytes((workspace + "\nassignment\n" + assignmentKey).getBytes(StandardCharsets.UTF_8));
    }

    public static boolean replacesDeletedHomework(UUID deleted, UUID canonical, SyncState.Item replacement) {
        return canonical != null && !canonical.equals(deleted) && replacement != null
                && replacement.summary().kind() == Intake.Kind.HOMEWORK;
    }

    public static String restoredAction(UUID workspace, String actionKey) {
        var id = actionId(workspace, actionKey);
        return id == null ? null : restoredIdentity(id);
    }

    private static UUID actionId(UUID workspace, String actionKey) {
        if (workspace == null || actionKey == null) return null;
        if (!SyncFields.officialRegistrationKey(actionKey)) {
            return UUID.nameUUIDFromBytes((workspace + "\naction\n" + actionKey).getBytes(StandardCharsets.UTF_8));
        }
        var name = actionKey.getBytes(StandardCharsets.UTF_8);
        byte[] input = ByteBuffer.allocate(16 + name.length).putLong(workspace.getMostSignificantBits())
                .putLong(workspace.getLeastSignificantBits()).put(name).array();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(input);
            // Use a version 5 UUID so receivers can distinguish official article identities from legacy form identities.
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            var uuid = ByteBuffer.wrap(hash);
            return new UUID(uuid.getLong(), uuid.getLong());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    public Prepared prepare(Map<Long, NativeItem> current, LongUnaryOperator redirects, SyncRules rules,
                            InstructionMemory memory) {
        return prepare(current, redirects, rules, memory, Set.of());
    }

    public Prepared prepare(Map<Long, NativeItem> current, LongUnaryOperator redirects, SyncRules rules,
                            InstructionMemory memory, Collection<DuplicateResolution.Pair> separated) {
        var projection = separated.isEmpty() ? current : new HashMap<>(current);
        for (var pair : separated) {
            var first = current.get(pair.first());
            var other = current.get(pair.other());
            if (first == null || other == null) continue;
            boolean sameAction = first.actionKey != null && first.actionKey.equals(other.actionKey);
            boolean sameAssignment = CourseLinks.assignmentMatch(first.assignmentKey, other.assignmentKey) > 0;
            if (sameAction || sameAssignment) {
                projection.put(pair.first(), new NativeItem(first.item, null, null, first.deadlineOrigin));
                projection.put(pair.other(), new NativeItem(other.item, null, null, other.deadlineOrigin));
            }
        }
        var journal = observe(projection, redirects, rules, memory);
        var aliases = new LinkedHashMap<UUID, UUID>();
        projection.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var item = entry.getValue();
            var destination = item.assignmentKey == null ? actionId(workspace, item.actionKey) : null;
            if (destination != null) aliases.put(journal.links.get(entry.getKey()).id, destination);
        });
        return new Prepared(journal, journal.state.redirectActions(aliases));
    }

    public static void requireSeparate(ActionLayout layout, Collection<DuplicateResolution.Pair> pairs) throws SeparationConflict {
        var transfers = layout.transfers();
        if (transfers.isEmpty()) return;
        for (var pair : pairs) {
            if (redirected(pair.first(), transfers) == redirected(pair.other(), transfers)) throw new SeparationConflict();
        }
    }

    private static long redirected(long id, Map<Long, Long> transfers) {
        for (int remaining = transfers.size(); remaining > 0; remaining--) {
            Long target = transfers.get(id);
            if (target == null) break;
            id = target;
        }
        return id;
    }

    public LocalSync observe(Map<Long, NativeItem> current, LongUnaryOperator redirects, SyncRules rules,
                             InstructionMemory memory) {
        var retained = new LinkedHashMap<Long, Link>();
        var removed = new HashSet<UUID>();
        var used = new HashSet<UUID>();
        var transferredReceipts = new HashMap<Long, Map<ItemRules.Source, Long>>();
        links.forEach((id, link) -> {
            if (current.containsKey(id)) {
                retained.put(id, link);
                used.add(link.id);
            }
        });
        links.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            if (current.containsKey(entry.getKey())) return;
            long target = redirects.applyAsLong(entry.getKey());
            var id = entry.getValue().id;
            if (current.containsKey(target)) {
                transferredReceipts.merge(target, state.receipts(id), SyncState::mergeReceipts);
                if (retained.putIfAbsent(target, entry.getValue()) == null) {
                    used.add(id);
                    return;
                }
            }
            removed.add(id);
        });
        boolean courseOutcomes = state.usesCourseOutcomes() || state.hasLegacyCourseSubmission()
                || current.values().stream().anyMatch(item -> verifiedCourseOutcome(item.item) != null);
        boolean independent = courseOutcomes || state.usesDeadlineRegisters() || current.entrySet().stream()
                .anyMatch(entry -> requiresDeadlineRegisters(entry.getValue(), retained.get(entry.getKey())));
        var syncBase = courseOutcomes ? state.withCourseOutcomes() : independent ? state.withDeadlineRegisters() : state;
        var previouslySynced = syncBase.items();
        var edited = new HashMap<UUID, SyncState.Item>();
        current.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var old = retained.get(entry.getKey());
            var observed = entry.getValue();
            var actual = observed.item;
            if (old == null) {
                var item = entry.getValue();
                UUID id = item.assignmentKey == null ? actionId(workspace, item.actionKey) : assignmentId(workspace, item.assignmentKey);
                if (id == null || used.contains(id) || removed.contains(id) || state.isDeleted(id)) id = UUID.randomUUID();
                used.add(id);
                var initial = actual;
                var manual = actual.manualDeadline();
                if (!independent) {
                    initial = new SyncState.Item(actual.summary(), actual.deadline(), actual.completion(), actual.reminderMinutes(), actual.receipts());
                } else if (manual != null && manual.value() == null) {
                    initial = new SyncState.Item(actual.summary(), actual.sourceDeadline(), null, actual.completion(),
                            actual.reminderMinutes(), actual.receipts());
                }
                if (courseOutcomes && actual.summary().kind() == Intake.Kind.HOMEWORK) {
                    initial = courseCompletion(initial, actual, null, null);
                }
                edited.put(id, initial);
                retained.put(entry.getKey(), new Link(id, actual, observed.observesSource()));
            } else {
                var before = old.baseline;
                var agreed = previouslySynced.get(old.id);
                if (agreed == null) throw new IllegalArgumentException("本机同步记录缺少对应事项。");
                var summary = actual.summary().equals(before.summary()) ? agreed.summary() : actual.summary();
                var completion = actual.completion().equals(before.completion()) ? agreed.completion() : actual.completion();
                var reminder = Objects.equals(actual.reminderMinutes(), before.reminderMinutes()) ? agreed.reminderMinutes() : actual.reminderMinutes();
                var receipts = SyncState.mergeReceipts(actual.receipts(), transferredReceipts.getOrDefault(entry.getKey(), Map.of()));
                boolean keptDeadline = actual.deadline().equals(before.deadline()) || observed.deadlineOrigin == DeadlineOrigin.SNAPSHOT;
                var result = independent
                        ? new SyncState.Item(summary, sourceDeadline(observed, old, agreed), manualDeadline(actual, before, agreed),
                                completion, reminder, receipts)
                        : new SyncState.Item(summary, keptDeadline ? agreed.deadline() : actual.deadline(),
                                completion, reminder, receipts);
                if (courseOutcomes && summary.kind() == Intake.Kind.HOMEWORK) {
                    result = courseCompletion(result, actual, before, agreed);
                }
                edited.put(old.id, result);
                retained.put(entry.getKey(), new Link(old.id, actual, observed.observesSource()));
            }
        });
        SyncRules knownRules = state.rules();
        boolean untouchedDefaults = knownRules == null && rules.intake().equals(Intake.Rule.defaults())
                && rules.items().equals(ItemRules.empty());
        var desired = untouchedDefaults ? null : nativeRules == null || knownRules == null ? rules : new SyncRules(
                rules.intake().equals(nativeRules.intake()) ? knownRules.intake() : rules.intake(),
                rules.items().equals(nativeRules.items()) ? knownRules.items() : rules.items());
        var agenda = portableAgenda(memory);
        var defaultChanges = new EnumMap<Intake.Kind, AgendaQuery>(Intake.Kind.class);
        for (var kind : Intake.Kind.values()) {
            var query = agenda.defaults.get(kind);
            if (!Objects.equals(nativeAgenda.defaults.get(kind), query)) defaultChanges.put(kind, query);
        }
        var queryChanges = new LinkedHashMap<String, SavedAgendaQuery>();
        nativeAgenda.queries.forEach((key, previous) -> {
            if (memory.savedQuery(key) == null) queryChanges.put(key, null);
        });
        agenda.queries.forEach((key, query) -> {
            if (!query.equals(nativeAgenda.queries.get(key))) queryChanges.put(key, query);
        });
        var websiteChanges = PublicWebSync.changes(state.publicWebsites(), nativeRules == null ? Map.of() : nativeRules.publicWebsites().confirmed(),
                rules.publicWebsites());
        return new LocalSync(workspace, device, syncBase.edit(device, edited, removed, desired, defaultChanges, queryChanges, websiteChanges),
                retained, rules, agenda, null);
    }

    private static SyncState.CourseOutcome verifiedCourseOutcome(SyncState.Item item) {
        var outcome = item.courseOutcome();
        return outcome != null && outcome.verified() ? outcome : null;
    }

    private static SyncState.Item courseCompletion(SyncState.Item item, SyncState.Item nativeItem, SyncState.Item before,
                                                    SyncState.Item agreed) {
        var observed = verifiedCourseOutcome(nativeItem);
        var known = agreed == null ? null : agreed.courseOutcome();
        var outcome = observed == null || known != null && observed.compareEvidence(known) < 0 ? known : observed;
        var actual = nativeItem.manualCompletion();
        var raw = agreed == null ? new SyncState.Completion(SyncState.Status.OPEN, null) : agreed.manualCompletion();
        Long basis = agreed == null ? null : agreed.manualCourseBasis();
        Long rework = outcome != null && outcome.status() == SyncState.CourseStatus.REWORK ? outcome.checkedAt() : null;
        boolean nativeSourceTransition = observed != null && !observed.equals(before == null ? null : verifiedCourseOutcome(before));
        boolean explicit = rework != null && rework.equals(nativeItem.manualCourseBasis());
        boolean manualChanged = before == null || !actual.equals(before.manualCompletion())
                || explicit && !Objects.equals(before.manualCourseBasis(), nativeItem.manualCourseBasis());
        boolean manualDuringRework = rework != null && observed != null && observed.equals(outcome) && nativeSourceTransition
                && actual.status() == SyncState.Status.DONE && actual.time() != null && actual.time() > rework;
        boolean sourceDriven = nativeSourceTransition && !explicit && !manualDuringRework;
        if (actual.status() != SyncState.Status.SUBMITTED && (manualChanged && !sourceDriven || manualDuringRework)) {
            raw = actual;
            basis = actual.status() == SyncState.Status.OPEN || actual.status() == SyncState.Status.DONE ? rework : null;
        }
        return new SyncState.Item(item.summary(), item.sourceDeadline(), item.manualDeadline(), raw, item.reminderMinutes(),
                item.receipts(), outcome, basis);
    }

    private static boolean requiresDeadlineRegisters(NativeItem observed, Link previous) {
        if (observed.deadlineOrigin == DeadlineOrigin.LEGACY) return false;
        var actual = observed.item;
        var before = previous == null ? null : previous.baseline;
        var manual = actual.manualDeadline();
        if (manual != null && (manual.value() != null || before != null && hasManualDate(before.manualDeadline()))
                && (before == null || !manual.equals(before.manualDeadline()))) return true;
        if (!observed.observesSource()) return false;
        var source = actual.sourceDeadline();
        var oldSource = before == null ? null : before.sourceDeadline();
        if (Objects.equals(source, oldSource)) return false;
        if (source != null) return isEmpty(source) || hasManualDate(manual);
        return previous != null && previous.observedSource && oldSource != null && !isEmpty(oldSource);
    }

    private static SyncState.Deadline sourceDeadline(NativeItem observed, Link previous, SyncState.Item agreed) {
        if (observed.deadlineOrigin == DeadlineOrigin.SNAPSHOT) return agreed.sourceDeadline();
        var source = observed.item.sourceDeadline();
        var before = previous.baseline.sourceDeadline();
        if (source != null && (!source.equals(before) || agreed.sourceDeadline() == null && observed.observesSource())) return source;
        if (source == null && previous.observedSource && before != null && !isEmpty(before)) {
            return new SyncState.Deadline(null, null, false);
        }
        return agreed.sourceDeadline();
    }

    private static SyncState.ManualDeadline manualDeadline(SyncState.Item actual, SyncState.Item previous, SyncState.Item agreed) {
        var manual = actual.manualDeadline();
        if (manual == null || manual.equals(previous.manualDeadline())
                || manual.value() == null && !hasManualDate(previous.manualDeadline())) return agreed.manualDeadline();
        return manual;
    }

    private static boolean hasManualDate(SyncState.ManualDeadline manual) { return manual != null && manual.value() != null; }

    private static boolean isEmpty(SyncState.Deadline source) { return source.time() == null && source.day() == null; }

    public Map<UUID, Long> locations() {
        var locations = new HashMap<UUID, Long>();
        links.forEach((local, link) -> locations.put(link.id, local));
        return locations;
    }

    public ActionLayout actionLayout(SyncState merged) {
        var locations = locations();
        var transfers = new LinkedHashMap<Long, Long>();
        var changed = new HashSet<UUID>();
        links.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var original = entry.getValue().id;
            var destination = merged.resolvedId(original);
            if (original.equals(destination)) return;
            long local = entry.getKey();
            locations.remove(original);
            Long survivor = locations.putIfAbsent(destination, local);
            if (survivor != null) transfers.put(local, survivor);
            changed.add(destination);
        });
        return new ActionLayout(locations, transfers, changed);
    }

    public Map<Long, Set<UUID>> actionReferenceAliases() {
        var locations = locations();
        var result = new HashMap<Long, Set<UUID>>();
        state.redirects().forEach((from, to) -> {
            Long local = locations.get(to);
            if (local != null) result.computeIfAbsent(local, id -> new HashSet<>()).add(from);
        });
        return result;
    }

    public Map<Long, Map<ItemRules.Source, Long>> receiptIndex() {
        var result = new HashMap<Long, Map<ItemRules.Source, Long>>();
        links.forEach((local, link) -> {
            var receipts = state.receipts(link.id);
            if (!receipts.isEmpty()) result.put(local, receipts);
        });
        return Map.copyOf(result);
    }

    public LocalSync applied(SyncState merged, Map<UUID, Long> locations, Map<Long, NativeItem> current, SyncRules rules,
                             InstructionMemory memory) {
        var retained = new HashMap<Long, Link>();
        for (var id : merged.items().keySet()) {
            Long local = locations.get(id);
            if (local == null || !current.containsKey(local)) throw new IllegalArgumentException("同步事项尚未写入本机。");
            var observed = current.get(local);
            if (retained.putIfAbsent(local, new Link(id, observed.item, observed.observesSource())) != null) {
                throw new IllegalArgumentException("两条同步事项指向同一条本机事项。");
            }
        }
        return new LocalSync(workspace, device, merged, retained, rules, portableAgenda(memory), null);
    }
}
