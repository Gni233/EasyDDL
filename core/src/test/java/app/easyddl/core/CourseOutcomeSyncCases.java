package app.easyddl.core;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

public final class CourseOutcomeSyncCases {
    private static final UUID WORKSPACE = new UUID(12, 45);
    private static final UUID SOURCE = new UUID(1, 10);
    private static final UUID USER = new UUID(2, 20);
    private static final UUID ITEM = new UUID(3, 30);
    private static final SyncState.Summary SUMMARY = new SyncState.Summary(Intake.Kind.HOMEWORK, "制图作业", 10);
    private static final SyncState.Completion OPEN = new SyncState.Completion(SyncState.Status.OPEN, null);
    private static final SyncState.Completion DONE = new SyncState.Completion(SyncState.Status.DONE, 110L);
    private static final SyncState.Completion SUBMITTED = new SyncState.Completion(SyncState.Status.SUBMITTED, 120L);
    private static final SyncState.CourseOutcome SUBMISSION = new SyncState.CourseOutcome(SyncState.CourseStatus.SUBMITTED, 120);
    private static final SyncState.CourseOutcome REWORK = new SyncState.CourseOutcome(SyncState.CourseStatus.REWORK, 160);
    private static final SyncRules RULES = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
    private static final InstructionMemory MEMORY = InstructionMemory.empty();

    public static void main(String[] args) throws Exception {
        legacySnapshotsAndNewHeaders();
        newerCourseEvidenceAndManualScopeBothConverge();
        localObservationAndReopen();
        malformedWire();
        System.out.println("PASS official course outcomes: legacy migration, independent changes, chronology, rework, strict wire and journals");
    }

    private static void legacySnapshotsAndNewHeaders() throws Exception {
        var base = write(SyncState.empty().withDeadlineRegisters(), SOURCE, item(OPEN, null, null));
        var legacy = write(base, SOURCE, item(SUBMITTED, null, null));
        var migrated = legacy.withCourseOutcomes();
        var previous = row(legacy.encode(), ITEM).getJSONArray("completion");
        var source = row(migrated.encode(), ITEM).getJSONArray("courseOutcome");
        require(previous.getLong(0) == source.getLong(0) && previous.getString(1).equals(source.getString(1))
                && !get(migrated).courseOutcome().verified() && get(migrated).completion().equals(SUBMITTED),
                "legacy submission keeps its stamp and display time without pretending to be newly verified");
        var missingTime = new SyncState.Completion(SyncState.Status.SUBMITTED, null);
        require(get(write(base, SOURCE, item(missingTime, null, null)).withCourseOutcomes()).completion().equals(missingTime),
                "legacy submission can lack a completion time");
        var legacyDone = write(write(base, USER, item(DONE, null, null)), USER, item(OPEN, null, null));
        require(get(legacyDone.withCourseOutcomes()).manualCompletion().equals(OPEN)
                && get(legacyDone.withCourseOutcomes()).courseOutcome() == null, "legacy open cannot attest an official reopening");
        require(legacyDone.merge(migrated).sameRevision(migrated.merge(legacyDone))
                && get(legacyDone.merge(migrated)).completion().equals(SUBMITTED), "legacy manual edit cannot erase migrated submission");
        require(legacy.merge(legacyDone).sameRevision(legacyDone.merge(legacy))
                && get(legacy.merge(legacyDone)).completion().equals(SUBMITTED) && legacy.merge(legacyDone).usesCourseOutcomes(),
                "a v17 client protects even a remote head that contains only a legacy submission");
        var removed = migrated.edit(SOURCE, Map.of(), Set.of(ITEM), null);
        require(removed.items().isEmpty() && removed.encode().getInt("format") == 17
                && SyncState.decode(removed.encode()).sameRevision(removed), "v17 remains sticky through deletion and restart");
    }

    private static void newerCourseEvidenceAndManualScopeBothConverge() throws Exception {
        var base = write(SyncState.empty(), SOURCE, item(OPEN, null, null));
        var submitted = write(base, SOURCE, item(OPEN, SUBMISSION, null));
        var staleManual = write(write(base, USER, item(DONE, null, null)), USER, item(OPEN, null, null));
        require(get(submitted.merge(staleManual)).completion().equals(SUBMITTED)
                && submitted.merge(staleManual).sameRevision(staleManual.merge(submitted)), "manual reopen cannot overwrite an official submission");
        var rework = write(submitted, SOURCE, item(OPEN, REWORK, null));
        var futureManual = new SyncState.Completion(SyncState.Status.DONE, 180L);
        var marked = write(rework, USER, item(futureManual, REWORK, REWORK.checkedAt()));
        var olderSource = write(staleManual, SOURCE, item(OPEN, new SyncState.CourseOutcome(SyncState.CourseStatus.SUBMITTED, 140), null));
        var oldManual = write(write(write(staleManual, USER, item(DONE, null, null)), USER, item(OPEN, null, null)), USER,
                item(new SyncState.Completion(SyncState.Status.DONE, 190L), null, null));
        require(get(rework.merge(oldManual)).completion().equals(OPEN), "late offline manual completion belongs to the old course phase");
        require(get(marked.merge(oldManual)).completion().equals(futureManual)
                && marked.merge(oldManual).sameRevision(oldManual.merge(marked)), "current-phase manual completion survives a larger stale clock");
        var merged = olderSource.merge(marked).merge(oldManual);
        require(merged.sameRevision(marked.merge(oldManual.merge(olderSource))) && get(merged).completion().equals(futureManual),
                "concurrent merges respect the official observation chronology and the manual phase");
        var unknownFuture = write(base, SOURCE, item(new SyncState.Completion(SyncState.Status.SUBMITTED, 1000L), null, null));
        require(get(unknownFuture.merge(merged)).courseOutcome().equals(REWORK), "legacy timestamps cannot replace verified course observations");
        var resubmitted = new SyncState.CourseOutcome(SyncState.CourseStatus.SUBMITTED, 200);
        var secondRework = new SyncState.CourseOutcome(SyncState.CourseStatus.REWORK, 230);
        var completed = write(marked, SOURCE, item(futureManual, resubmitted, REWORK.checkedAt()));
        require(get(completed).completion().status() == SyncState.Status.SUBMITTED
                && get(write(completed, SOURCE, item(futureManual, secondRework, REWORK.checkedAt()))).completion().equals(OPEN),
                "subsequent course submissions and rework establish a new phase");
    }

    private static void localObservationAndReopen() throws Exception {
        var authority = observe(LocalSync.open("", WORKSPACE), OPEN, null);
        var initial = authority.state();
        UUID id = authority.locations().keySet().iterator().next();
        var other = bind(LocalSync.open("", WORKSPACE), initial, id, OPEN, null);
        other = observe(other, DONE, null);
        authority = observe(authority, SUBMITTED, SUBMISSION);
        var shared = authority.state().merge(other.state());
        require(shared.items().get(id).completion().equals(SUBMITTED), "native observations preserve authoritative submission");
        other = bind(other, shared, id, SUBMITTED, null);
        other = LocalSync.open(other.encode(), WORKSPACE);
        require(observe(other, SUBMITTED, null).state().sameRevision(shared), "a restored result remains a snapshot on restart");

        authority = bind(authority, shared, id, SUBMITTED, SUBMISSION);
        authority = observe(authority, OPEN, REWORK);
        var nowOpen = authority.state();
        var open = nowOpen.items().get(id);
        require(open.completion().equals(OPEN) && open.manualCompletion().equals(DONE) && open.manualCourseBasis() == null,
                "native course rework does not manufacture a manual restore");
        other = bind(other, nowOpen, id, OPEN, null);
        var newManual = new SyncState.Completion(SyncState.Status.DONE, 180L);
        other = observe(other, newManual, null);
        var visible = other.state().items().get(id);
        require(visible.manualCourseBasis().equals(REWORK.checkedAt()) && visible.completion().equals(newManual),
                "a manual action after seeing synced rework uses the current phase");
        other = observe(other, OPEN, null);
        require(other.state().items().get(id).completion().equals(OPEN), "the user can manually restore within the current phase");
        var key = SyncEnvelope.newRecoveryKey();
        var sealed = SyncEnvelope.seal(WORKSPACE, key, other.state());
        require(SyncEnvelope.open(WORKSPACE, key, sealed).sameRevision(other.state()), "encrypted replication preserves both lanes");

        var bothAtFirstSync = observe(LocalSync.open("", WORKSPACE), newManual, REWORK).state();
        require(bothAtFirstSync.items().values().iterator().next().completion().equals(newManual),
                "verified native rework followed by local Done before first sync keeps the user action");
        var ancientDone = observe(LocalSync.open("", WORKSPACE), DONE, REWORK).state();
        require(ancientDone.items().values().iterator().next().completion().equals(OPEN),
                "a native receipt repairs pre-rework manual state without assuming it is a new action");
        authority = observe(authority, newManual, null);
        require(authority.state().items().get(id).completion().equals(newManual),
                "losing the native proof neither withdraws the known course stage nor blocks the new manual action");
    }

    private static void malformedWire() throws Exception {
        var state = write(SyncState.empty(), SOURCE, item(OPEN, SUBMISSION, null));
        require(SyncState.decode(state.encode()).sameRevision(state), "strict v17 round trip");
        rejects(() -> SyncState.decode(state.encode().put("format", 16)), "new fields in an old header");
        rejects(() -> SyncState.decode(state.encode().put("format", 18)), "unsupported future format");
        var coercion = state.encode();
        row(coercion, ITEM).getJSONArray("courseOutcome").getJSONArray(2).put(1, "120");
        rejects(() -> SyncState.decode(coercion), "string course timestamp");
        var pastClock = state.encode();
        row(pastClock, ITEM).getJSONArray("courseOutcome").put(0, 500);
        rejects(() -> SyncState.decode(pastClock), "future revision");
        var wrongKind = state.encode();
        row(wrongKind, ITEM).getJSONArray("summary").getJSONArray(2).put(0, "EVENT");
        rejects(() -> SyncState.decode(wrongKind), "non-homework course disposition");
        var previousEpoch = state.encode();
        row(previousEpoch, ITEM).getJSONArray("completion").getJSONArray(2).put(2, 999);
        rejects(() -> SyncState.decode(previousEpoch), "course phase newer than its evidence");
        var manualClaim = state.encode();
        row(manualClaim, ITEM).getJSONArray("completion").getJSONArray(2).put(0, "SUBMITTED");
        rejects(() -> SyncState.decode(manualClaim), "manual claim of submission");
        var deleted = state.edit(SOURCE, Map.of(), Set.of(ITEM), null).encode();
        row(deleted, ITEM).put("completion", row(state.encode(), ITEM).getJSONArray("completion"));
        rejects(() -> SyncState.decode(deleted), "deleted item with live completion");
    }

    private static SyncState.Item item(SyncState.Completion completion, SyncState.CourseOutcome outcome, Long basis) {
        return new SyncState.Item(SUMMARY, null, null, completion, null, Map.of(), outcome, basis);
    }

    private static SyncState write(SyncState state, UUID device, SyncState.Item value) {
        return state.edit(device, Map.of(ITEM, value), Set.of(), null);
    }

    private static SyncState.Item get(SyncState state) { return state.items().get(ITEM); }

    private static LocalSync.NativeItem nativeItem(SyncState.Completion completion, SyncState.CourseOutcome outcome) {
        return new LocalSync.NativeItem(item(completion, outcome, null), null, null, LocalSync.DeadlineOrigin.SNAPSHOT);
    }

    private static LocalSync observe(LocalSync journal, SyncState.Completion completion, SyncState.CourseOutcome outcome) {
        return journal.observe(Map.of(1L, nativeItem(completion, outcome)), id -> id, RULES, MEMORY);
    }

    private static LocalSync bind(LocalSync journal, SyncState state, UUID id,
                                  SyncState.Completion completion, SyncState.CourseOutcome outcome) {
        return journal.applied(state, Map.of(id, 1L), Map.of(1L, nativeItem(completion, outcome)), RULES, MEMORY);
    }

    private static JSONObject row(JSONObject data, UUID id) {
        var items = data.getJSONArray("items");
        for (int index = 0; index < items.length(); index++) {
            var candidate = items.getJSONObject(index);
            if (candidate.getString("id").equals(id.toString())) return candidate;
        }
        throw new AssertionError("missing fixture row");
    }

    private interface Checked { void run() throws Exception; }

    private static void rejects(Checked test, String description) throws Exception {
        try { test.run(); }
        catch (IllegalArgumentException | JSONException | SyncState.NewerVersion rejected) { return; }
        throw new AssertionError(description);
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
