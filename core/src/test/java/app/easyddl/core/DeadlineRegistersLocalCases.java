package app.easyddl.core;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class DeadlineRegistersLocalCases {
    private static final UUID WORKSPACE = UUID.fromString("3bbc3650-9595-4d05-9c77-bbcbb046d529");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 9);
    private static final long RECEIVED = DAY.minusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final HomeworkDates.Date FIRST = HomeworkDates.fromTime(DAY.atTime(18, 0).atZone(ZONE).toInstant().toEpochMilli(), false, ZONE);
    private static final HomeworkDates.Date NEXT = new HomeworkDates.Date(DAY.plusDays(1), null, false);
    private static final DeadlineEdit.Saved MANUAL = new DeadlineEdit.Saved(new DeadlineEdit(DAY.plusDays(2), null), RECEIVED + 10);
    private static final DeadlineEdit.Saved CLEAR = new DeadlineEdit.Saved(new DeadlineEdit(null, null), RECEIVED + 20);
    private static final SyncRules RULES = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
    private static final InstructionMemory MEMORY = InstructionMemory.empty();

    public static void main(String[] args) throws Exception {
        automaticWithdrawalAndOfflineManualSurviveTogether();
        laterSourceIsAvailableAfterRestoring();
        aSnapshotIsNotAnObservationAndHistoryDoesNotGenerateAClear();
        System.out.println("PASS deadline registers from both local stores through observation, re-open and encrypted replication");
    }

    private static void automaticWithdrawalAndOfflineManualSurviveTogether() throws Exception {
        var owner = observe(LocalSync.open("", WORKSPACE), nativeItem(FIRST, null, true, false));
        var firstState = owner.state();
        require(!owner.state().usesDeadlineRegisters(), "first ordinary observation stays backward-compatible");
        var id = owner.locations().keySet().iterator().next();
        var other = bind(LocalSync.open("", WORKSPACE), owner.state(), id, nativeItem(FIRST, null, false, false));
        other = observe(other, nativeItem(FIRST, MANUAL, false, false));
        owner = observe(owner, nativeItem(null, null, true, true));
        var shared = owner.state().merge(other.state());
        require(shared.sameRevision(other.state().merge(owner.state())) && shared.usesDeadlineRegisters(),
                "independent source and manual edits commute after activation");
        var incoming = shared.items().get(id);
        require(incoming.sourceDeadline() != null && incoming.sourceDeadline().time() == null
                && incoming.sourceDeadline().day() == null && incoming.deadline().day().equals(DAY.plusDays(2)),
                "the source was withdrawn while the pending date-only correction remains effective");
        var applied = SyncFields.apply(new LocalSync.Change(other.state().items().get(id), incoming, true), FIRST.time(),
                MANUAL, GeneralItems.State.EMPTY, false, false, null, false, ZONE, RECEIVED + 30);
        require(applied.due() == null && applied.general().deadlineDay() == null && applied.correction().equals(MANUAL),
                "the second device removes the stale source and keeps its local manual intent");
        var rest = bind(other, shared, id, nativeItem(null, applied.correction(), false, false));
        var reopened = LocalSync.open(rest.encode(), WORKSPACE);
        require(observe(reopened, nativeItem(null, MANUAL, false, false)).state().sameRevision(shared),
                "a sync-only device cannot republish a withdrawn source after reopening");
        var key = SyncEnvelope.newRecoveryKey();
        require(SyncEnvelope.open(WORKSPACE, key, SyncEnvelope.seal(WORKSPACE, key, shared)).sameRevision(shared),
                "encrypted exchange preserves independent dates");
        var repository = new ContendedRepository(key, firstState, owner.state());
        var retried = SyncExchange.exchange(WORKSPACE, key, other.state(), repository);
        require(repository.writes == 2 && retried.sameRevision(shared)
                && SyncEnvelope.open(WORKSPACE, key, repository.head.ciphertext()).sameRevision(shared),
                "a conditional-write retry keeps both simultaneous operations");
    }

    private static void laterSourceIsAvailableAfterRestoring() throws Exception {
        var owner = observe(LocalSync.open("", WORKSPACE), nativeItem(FIRST, null, true, false));
        var id = owner.locations().keySet().iterator().next();
        var other = bind(LocalSync.open("", WORKSPACE), owner.state(), id, nativeItem(FIRST, null, false, false));
        other = observe(other, nativeItem(FIRST, MANUAL, false, false));
        var shared = other.state().merge(owner.state());
        owner = bind(owner, shared, id, nativeItem(FIRST, MANUAL, true, false));
        owner = observe(owner, nativeItem(NEXT, MANUAL, true, false));
        var newer = owner.state().items().get(id);
        require(newer.sourceDeadline().day().equals(NEXT.day()) && newer.deadline().day().equals(DAY.plusDays(2)),
                "the source's newer calendar date updates under a live manual override");
        var applied = SyncFields.apply(new LocalSync.Change(shared.items().get(id), newer, true), FIRST.time(), MANUAL,
                GeneralItems.State.EMPTY, false, false, null, false, ZONE, RECEIVED + 30);
        require(applied.due() == null && applied.general().deadlineDay().equals(NEXT.day()) && applied.correction().equals(MANUAL),
                "the later source remains available on a sync-only device");
        other = bind(other, owner.state(), id, nativeItem(NEXT, MANUAL, false, false));
        other = LocalSync.open(observe(other, nativeItem(NEXT, CLEAR, false, false)).encode(), WORKSPACE);
        var reverted = other.state().items().get(id);
        require(reverted.manualDeadline() != null && reverted.manualDeadline().value() == null
                && reverted.deadline().day().equals(NEXT.day()) && !reverted.deadline().corrected(),
                "an explicit restoration clears only the correction and reveals the current source");
        var appliedClear = SyncFields.apply(new LocalSync.Change(newer, reverted, true), null, MANUAL, applied.general(), true,
                false, null, false, ZONE, RECEIVED + 40);
        require(DeadlineEdit.corrected(appliedClear.correction()) == null && appliedClear.correction() != null
                && appliedClear.general().equals(applied.general()), "the local restoration tombstone survives without overwriting originals");
    }

    private static void aSnapshotIsNotAnObservationAndHistoryDoesNotGenerateAClear() throws Exception {
        var owner = observe(LocalSync.open("", WORKSPACE), nativeItem(FIRST, null, true, false));
        var id = owner.locations().keySet().iterator().next();
        var hidden = observe(owner, nativeItem(null, null, false, false));
        require(hidden.state().sameRevision(owner.state()), "a lost local source snapshot is not a source withdrawal");
        var historical = observe(LocalSync.open("", WORKSPACE), nativeItem(FIRST, CLEAR, true, false));
        require(!historical.state().usesDeadlineRegisters(), "a historical unpaired restore does not activate the new format");
        var freshManual = observe(LocalSync.open("", WORKSPACE), nativeItem(null, MANUAL, true, false));
        var manual = freshManual.state().items().values().iterator().next();
        require(freshManual.state().usesDeadlineRegisters() && manual.sourceDeadline() == null && manual.deadline().corrected(),
                "a first manual-only edit activates protection without fabricating a source");
        require(Objects.equals(owner.state().items().get(id).deadline().time(), FIRST.time()), "the old known source remains intact");
    }

    private static LocalSync.NativeItem nativeItem(HomeworkDates.Date source, DeadlineEdit.Saved edit, boolean original, boolean withdrawn) {
        return SyncFields.project(Intake.Kind.OTHER, "隔离审批事项", RECEIVED, source, edit, original, withdrawn,
                GeneralItems.State.EMPTY, false, null, false, null, null, Map.of(), null);
    }

    private static LocalSync observe(LocalSync journal, LocalSync.NativeItem item) {
        return journal.observe(Map.of(1L, item), id -> id, RULES, MEMORY);
    }

    private static LocalSync bind(LocalSync journal, SyncState state, UUID id, LocalSync.NativeItem item) {
        return journal.applied(state, Map.of(id, 1L), Map.of(1L, item), RULES, MEMORY);
    }

    private static final class ContendedRepository implements SyncExchange.Repository {
        private final String key;
        private final SyncState competing;
        private SyncExchange.Head head;
        private int writes;

        ContendedRepository(String key, SyncState initial, SyncState competing) throws IOException {
            this.key = key;
            this.competing = competing;
            head = new SyncExchange.Head("original", SyncEnvelope.seal(WORKSPACE, key, initial));
        }

        @Override public SyncExchange.Head read() { return head; }

        @Override public boolean put(String expected, byte[] candidate) throws IOException {
            require(head.revision().equals(expected), "updates must be conditional on the head that was read");
            if (++writes == 1) {
                head = new SyncExchange.Head("competing", SyncEnvelope.seal(WORKSPACE, key, competing));
                return false;
            }
            head = new SyncExchange.Head("merged", candidate);
            return true;
        }
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
