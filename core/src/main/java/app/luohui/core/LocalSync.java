package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongUnaryOperator;

/** Persists the mapping and the local projection alongside the native inbox transaction. */
public final class LocalSync {
    private static final String RESTORED = "live:sync:";
    public record NativeItem(SyncState.Item item, String assignmentKey) {}
    private record Link(UUID id, SyncState.Item baseline) {}
    public record Change(SyncState.Item previous, SyncState.Item incoming) {
        public boolean summaryChanged() { return previous == null || !previous.summary().equals(incoming.summary()); }
        public boolean deadlineChanged() { return previous == null || !previous.deadline().equals(incoming.deadline()); }
        public boolean completionChanged() { return previous == null || !previous.completion().equals(incoming.completion()); }
        public boolean reminderChanged() { return previous == null || !Objects.equals(previous.reminderMinutes(), incoming.reminderMinutes()); }
    }

    private final UUID workspace, device;
    private final SyncState state;
    private final Map<Long, Link> links;
    private final SyncRules nativeRules;

    private LocalSync(UUID workspace, UUID device, SyncState state, Map<Long, Link> links, SyncRules nativeRules) {
        this.workspace = workspace;
        this.device = device;
        this.state = state;
        this.links = Map.copyOf(links);
        this.nativeRules = nativeRules;
    }

    public static LocalSync open(String stored, UUID workspace) throws Exception {
        if (stored == null || stored.isEmpty()) return new LocalSync(workspace, UUID.randomUUID(), SyncState.empty(), Map.of(), null);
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
            if (local <= 0 || !ids.add(id) || links.putIfAbsent(local, new Link(id, SyncState.decodeItem(entry.getJSONArray(2)))) != null) {
                throw new IllegalArgumentException("本机同步标识重复。");
            }
        }
        SyncRules baseline = object.has("intake") ? new SyncRules(SyncRules.decodeIntake(object.getJSONObject("intake")),
                ItemRules.response(object.getJSONObject("rules").toString())) : null;
        return new LocalSync(workspace, UUID.fromString(object.getString("device")), state, links, baseline);
    }

    public String encode() throws Exception {
        var entries = new JSONArray();
        for (var entry : new java.util.TreeMap<>(links).entrySet()) {
            var link = entry.getValue();
            entries.put(new JSONArray().put(entry.getKey()).put(link.id.toString()).put(SyncState.encodeItem(link.baseline)));
        }
        var object = new JSONObject().put("workspace", workspace.toString()).put("device", device.toString())
                .put("state", state.encode()).put("links", entries);
        if (nativeRules != null) object.put("intake", SyncRules.encodeIntake(nativeRules.intake())).put("rules", nativeRules.items().json());
        return object.toString();
    }

    public SyncState state() { return state; }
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

    public LocalSync observe(Map<Long, NativeItem> current, LongUnaryOperator redirects, SyncRules rules) {
        var retained = new LinkedHashMap<Long, Link>();
        var removed = new HashSet<UUID>();
        var used = new HashSet<UUID>();
        links.forEach((id, link) -> {
            if (current.containsKey(id)) {
                retained.put(id, link);
                used.add(link.id);
            }
        });
        links.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            if (current.containsKey(entry.getKey())) return;
            long target = redirects.applyAsLong(entry.getKey());
            if (current.containsKey(target) && retained.putIfAbsent(target, entry.getValue()) == null) used.add(entry.getValue().id);
            else removed.add(entry.getValue().id);
        });
        var previouslySynced = state.items();
        var edited = new HashMap<UUID, SyncState.Item>();
        current.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var old = retained.get(entry.getKey());
            var actual = entry.getValue().item;
            if (old == null) {
                String key = entry.getValue().assignmentKey;
                UUID id = key == null ? UUID.randomUUID() : assignmentId(workspace, key);
                if (used.contains(id) || removed.contains(id) || state.isDeleted(id)) id = UUID.randomUUID();
                used.add(id);
                edited.put(id, actual);
                retained.put(entry.getKey(), new Link(id, actual));
            } else {
                var before = old.baseline;
                var agreed = previouslySynced.get(old.id);
                if (agreed == null) throw new IllegalArgumentException("本机同步记录缺少对应事项。");
                edited.put(old.id, new SyncState.Item(
                        actual.summary().equals(before.summary()) ? agreed.summary() : actual.summary(),
                        actual.deadline().equals(before.deadline()) ? agreed.deadline() : actual.deadline(),
                        actual.completion().equals(before.completion()) ? agreed.completion() : actual.completion(),
                        Objects.equals(actual.reminderMinutes(), before.reminderMinutes()) ? agreed.reminderMinutes() : actual.reminderMinutes()));
                retained.put(entry.getKey(), new Link(old.id, actual));
            }
        });
        SyncRules knownRules = state.rules();
        boolean untouchedDefaults = knownRules == null && rules.intake().equals(Intake.Rule.defaults())
                && rules.items().equals(ItemRules.empty());
        var desired = untouchedDefaults ? null : nativeRules == null || knownRules == null ? rules : new SyncRules(
                rules.intake().equals(nativeRules.intake()) ? knownRules.intake() : rules.intake(),
                rules.items().equals(nativeRules.items()) ? knownRules.items() : rules.items());
        return new LocalSync(workspace, device, state.edit(device, edited, removed, desired), retained, rules);
    }

    public Map<UUID, Long> locations() {
        var locations = new HashMap<UUID, Long>();
        links.forEach((local, link) -> locations.put(link.id, local));
        return locations;
    }

    public LocalSync applied(SyncState merged, Map<UUID, Long> locations, Map<Long, NativeItem> current, SyncRules rules) {
        var retained = new HashMap<Long, Link>();
        for (var id : merged.items().keySet()) {
            Long local = locations.get(id);
            if (local == null || !current.containsKey(local)) throw new IllegalArgumentException("同步事项尚未写入本机。");
            if (retained.putIfAbsent(local, new Link(id, current.get(local).item)) != null) {
                throw new IllegalArgumentException("两条同步事项指向同一条本机事项。");
            }
        }
        return new LocalSync(workspace, device, merged, retained, rules);
    }
}
