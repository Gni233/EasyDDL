package app.easyddl.core;

import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class DeadlineRegistersStateCases {
    private static final UUID WINDOWS = new UUID(1, 2);
    private static final UUID ANDROID = new UUID(3, 4);
    private static final UUID THIRD = new UUID(5, 6);
    private static final UUID ID = new UUID(7, 8);
    private static final UUID SECOND = new UUID(9, 10);
    private static final UUID UNKNOWN = new UUID(11, 12);
    private static final SyncState.Summary SUMMARY = new SyncState.Summary(Intake.Kind.OTHER, "同步截止样例", 100);
    private static final SyncState.Completion OPEN = new SyncState.Completion(SyncState.Status.OPEN, null);
    private static final SyncState.Deadline EXACT = new SyncState.Deadline(1000L, null, false);
    private static final SyncState.Deadline DAY = new SyncState.Deadline(null, LocalDate.of(2026, 12, 30), false);
    private static final SyncState.Deadline WITHDRAWN = new SyncState.Deadline(null, null, false);
    private static final SyncState.ManualDeadline MANUAL = new SyncState.ManualDeadline(new SyncState.Deadline(9000L, null, false, true));
    private static final SyncState.ManualDeadline CLEAR = new SyncState.ManualDeadline(null);

    public static void main(String[] args) throws Exception {
        legacyMigrationKeepsEachKnownRevision();
        manualAndSourceConvergeIndependently();
        sourceAndManualFormatsRejectAmbiguousData();
        localSnapshotsKeepOnlyDeclaredDeadlineValues();
        System.out.println("PASS deadline registers: legacy stamps, mixed heads, convergence, explicit restoration, sticky format and strict codec");
    }

    private static SyncState oldSource() {
        return write(SyncState.empty(), WINDOWS, new SyncState.Item(SUMMARY, EXACT, OPEN, null));
    }

    private static void legacyMigrationKeepsEachKnownRevision() throws Exception {
        var manual = new SyncState.Item(SUMMARY, MANUAL.value(), OPEN, null);
        var unknown = new SyncState.Item(SUMMARY, WITHDRAWN, OPEN, null);
        var old = oldSource().edit(ANDROID, Map.of(SECOND, manual, UNKNOWN, unknown), Set.of(), null);
        JSONObject encoded = old.encode();
        require(encoded.getInt("format") == 1 && SyncState.decode(encoded).sameRevision(old), "legacy format remains unchanged without activation");
        var migrated = old.withDeadlineRegisters();
        JSONObject portable = migrated.encode();
        require(portable.getInt("format") == 16 && portable.getLong("clock") == encoded.getLong("clock")
                && row(encoded, ID).getJSONArray("deadline").similar(row(portable, ID).getJSONArray("sourceDeadline"))
                && row(encoded, SECOND).getJSONArray("deadline").similar(row(portable, SECOND).getJSONArray("manualDeadline")),
                "old source and manual values retain the exact original timestamps and device IDs");
        var blank = row(portable, UNKNOWN);
        require(!blank.has("deadline") && !blank.has("sourceDeadline") && !blank.has("manualDeadline"),
                "legacy empty value cannot express either an explicit withdrawal or a manual reset");
        require(migrated.items().get(ID).sourceDeadline().equals(EXACT)
                && migrated.items().get(SECOND).manualDeadline().equals(MANUAL)
                && migrated.items().get(UNKNOWN).deadline().equals(WITHDRAWN), "migrated records keep the previous effective dates");
        require(old.merge(migrated).sameRevision(migrated.merge(old)) && migrated.merge(old).sameRevision(migrated),
                "the same mixed-format heads merge in either order");
        var removed = migrated.edit(WINDOWS, Map.of(), migrated.items().keySet(), null);
        require(removed.items().isEmpty() && removed.encode().getInt("format") == 16
                && SyncState.decode(removed.encode()).sameRevision(removed), "deleted items cannot downgrade format");
        require(SyncState.decode(SyncState.empty().withDeadlineRegisters().encode()).usesDeadlineRegisters(), "a truly empty v16 state remains v16");
    }

    private static void manualAndSourceConvergeIndependently() throws Exception {
        var base = oldSource().withDeadlineRegisters();
        var userSet = write(base, ANDROID, item(null, MANUAL));
        var automatic = write(write(base, WINDOWS, item(DAY, null)), WINDOWS, item(WITHDRAWN, null));
        var withdrawn = automatic.merge(userSet);
        var visible = withdrawn.items().get(ID);
        require(withdrawn.sameRevision(userSet.merge(automatic)) && visible.deadline().equals(MANUAL.value())
                && visible.sourceDeadline().equals(WITHDRAWN), "a newer source withdrawal cannot remove an independently set manual day");

        var userRestored = write(withdrawn, ANDROID, item(null, CLEAR));
        var laterSource = write(write(automatic, THIRD, item(EXACT, null)), THIRD, item(DAY, null));
        var merged = userRestored.merge(laterSource);
        require(merged.items().get(ID).deadline().equals(DAY) && merged.items().get(ID).manualDeadline().equals(CLEAR)
                && merged.sameRevision(laterSource.merge(userSet).merge(userRestored))
                && merged.sameRevision(userSet.merge(userRestored).merge(laterSource)), "a restore only changes the manual register and reveals the latest source");
        require(row(merged.encode(), ID).getJSONArray("manualDeadline").isNull(2), "an explicit restore is a stamped tombstone");
        require(SyncState.decode(merged.encode()).sameRevision(merged), "both clocks survive a wire round trip");

        var legacySet = write(oldSource(), ANDROID, new SyncState.Item(SUMMARY, MANUAL.value(), OPEN, null));
        var mixed = legacySet.merge(automatic);
        require(mixed.sameRevision(automatic.merge(legacySet)) && mixed.items().get(ID).deadline().equals(MANUAL.value())
                && mixed.items().get(ID).sourceDeadline().equals(WITHDRAWN), "mixed-version heads migrate before the independent merge");
        var explicitEmpty = write(SyncState.empty(), WINDOWS, item(WITHDRAWN, null));
        require(explicitEmpty.usesDeadlineRegisters() && explicitEmpty.items().get(ID).sourceDeadline().equals(WITHDRAWN),
                "a new explicit withdrawal cannot silently become a legacy unknown");

        var divergent = write(automatic, THIRD, item(EXACT, null));
        var conflicting = write(automatic, THIRD, item(DAY, null));
        rejects(() -> divergent.merge(conflicting), "conflicting values at the same device revision");
    }

    private static void sourceAndManualFormatsRejectAmbiguousData() throws Exception {
        var independent = write(oldSource().withDeadlineRegisters(), WINDOWS, item(DAY, MANUAL));
        String baseline = independent.encode().toString();
        var encoded = new JSONObject(baseline);
        row(encoded, ID).put("deadline", row(oldSource().encode(), ID).getJSONArray("deadline"));
        rejects(() -> SyncState.decode(encoded), "a legacy field in v16");
        var old = oldSource().encode();
        row(old, ID).put("manualDeadline", row(independent.encode(), ID).getJSONArray("manualDeadline"));
        rejects(() -> SyncState.decode(old), "new fields in an old version");
        rejectsModifiedRegister(baseline, "sourceDeadline", register -> register.put(2, SyncState.encodeDeadline(MANUAL.value())));
        rejectsModifiedRegister(baseline, "sourceDeadline", register -> register.put(2, JSONObject.NULL));
        rejectsModifiedRegister(baseline, "manualDeadline", register -> register.put(2, SyncState.encodeDeadline(DAY)));
        rejectsModifiedRegister(baseline, "manualDeadline", register -> register.put(0, "2"));
        rejectsModifiedRegister(baseline, "manualDeadline", register -> register.put(0, 1000));
        rejectsModifiedRegister(baseline, "manualDeadline", register -> register.getJSONArray(2).put(0, "9000"));
        rejectsModifiedRegister(baseline, "sourceDeadline", register -> register.getJSONArray(2).put(2, "false"));
        rejectsModifiedRegister(baseline, "sourceDeadline", register -> register.getJSONArray(2).put("extra"));
        var deleted = independent.edit(WINDOWS, Map.of(), Set.of(ID), null).encode();
        row(deleted, ID).put("manualDeadline", row(independent.encode(), ID).getJSONArray("manualDeadline"));
        rejects(() -> SyncState.decode(deleted), "a deletion carrying a deadline register");
    }

    private static void localSnapshotsKeepOnlyDeclaredDeadlineValues() throws Exception {
        var legacy = new SyncState.Item(SUMMARY, MANUAL.value(), OPEN, null);
        require(SyncState.encodeItem(legacy).length() == 7 && SyncState.decodeItem(SyncState.encodeItem(legacy)).equals(legacy),
                "a single legacy value still uses seven slots");
        for (var example : Set.of(item(DAY, MANUAL), item(WITHDRAWN, MANUAL), item(null, CLEAR), item(DAY, CLEAR), item(WITHDRAWN, null))) {
            var encoded = SyncState.encodeItem(example);
            require(encoded.length() == 9 && SyncState.decodeItem(encoded).equals(example), "extended local snapshot round trip");
        }
        var mismatched = SyncState.encodeItem(item(DAY, MANUAL)).put(3, SyncState.encodeDeadline(DAY));
        rejects(() -> SyncState.decodeItem(mismatched), "a mismatch between the effective date and declared slots");
        var malformed = SyncState.encodeItem(item(null, CLEAR)).put(8, new JSONArray());
        rejects(() -> SyncState.decodeItem(malformed), "a manual slot without a value or tombstone");
    }

    private static SyncState.Item item(SyncState.Deadline source, SyncState.ManualDeadline manual) {
        return new SyncState.Item(SUMMARY, source, manual, OPEN, null, Map.of());
    }

    private static SyncState write(SyncState state, UUID device, SyncState.Item item) {
        return state.edit(device, Map.of(ID, item), Set.of(), null);
    }

    private static JSONObject row(JSONObject object, UUID id) {
        var rows = object.getJSONArray("items");
        for (int index = 0; index < rows.length(); index++) {
            var candidate = rows.getJSONObject(index);
            if (candidate.getString("id").equals(id.toString())) return candidate;
        }
        throw new AssertionError("fixture item is absent " + id);
    }

    private static void rejectsModifiedRegister(String baseline, String key, java.util.function.Consumer<JSONArray> change) throws Exception {
        var malformed = new JSONObject(baseline);
        change.accept(row(malformed, ID).getJSONArray(key));
        rejects(() -> SyncState.decode(malformed), "a malformed " + key + " register");
    }

    private interface Checked { void run() throws Exception; }

    private static void rejects(Checked action, String label) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | JSONException expected) { return; }
        throw new AssertionError("accepted " + label);
    }

    private static void require(boolean result, String label) {
        if (!result) throw new AssertionError(label);
    }
}
