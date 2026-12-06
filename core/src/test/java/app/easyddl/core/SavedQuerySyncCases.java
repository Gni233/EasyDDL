package app.easyddl.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class SavedQuerySyncCases {
    private static final UUID WORKSPACE = UUID.fromString("1b087963-9834-4b33-9bf5-81be3a3a2191");
    private static final SyncRules RULES = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
    private static final SavedAgendaQuery MORNING = query("晨间清单", Intake.Kind.HOMEWORK, AgendaQuery.Period.NEXT_7_DAYS);
    private static final SavedAgendaQuery SCHEDULE = query("设备日程", Intake.Kind.SCHEDULE, AgendaQuery.Period.NEXT_WEEK);

    public static void main(String[] args) throws Exception {
        var base = InstructionMemory.empty();
        var note = new InstructionMemory(List.of(), List.of("本机便笺"));
        var desktop = observe(LocalSync.open(null, WORKSPACE), note.editSavedQuery(null, MORNING)
                .withAgendaDefault(Intake.Kind.HOMEWORK, MORNING.query()));
        var mobile = observe(LocalSync.open(null, WORKSPACE), base.editSavedQuery(null, SCHEDULE));
        var merged = desktop.state().merge(mobile.state());
        var key = SyncEnvelope.newRecoveryKey();
        var restored = SyncEnvelope.open(WORKSPACE, key, SyncEnvelope.seal(WORKSPACE, key, merged));
        require(restored.sameRevision(mobile.state().merge(desktop.state()))
                && restored.encode().getInt("format") == 5, "encrypted concurrent edits converge by name");
        var current = restored.restoreMemory(note);
        require(current.savedQuery(MORNING.name()).equals(MORNING) && current.savedQuery(SCHEDULE.name()).equals(SCHEDULE)
                && current.notes().equals(note.notes()) && current.agendaDefaults().get(Intake.Kind.HOMEWORK).equals(MORNING.query())
                && restored.restoreMemory(base).notes().isEmpty(), "only eligible confirmed queries travel alongside the original defaults");

        var localOnly = new SavedAgendaQuery(MORNING.name(), MORNING.query().scoped(new AgendaSource(ItemRules.Source.QQ,
                AgendaSource.groupKey(Intake.Source.QQ, "私有群"), "私有群")));
        var scopedMemory = base.editSavedQuery(null, localOnly);
        require(observe(LocalSync.open(null, WORKSPACE), scopedMemory).state().sameRevision(SyncState.empty())
                && restored.restoreMemory(scopedMemory).savedQuery(MORNING.name()).equals(localOnly),
                "a group's query stays local and takes precedence on that device");

        var staged = mobile.applied(restored, Map.of(), Map.of(), RULES, note).stageAgendaMemory(current);
        var journal = LocalSync.open(staged.encode(), WORKSPACE);
        require(observe(journal.acknowledgeAgendaMemory("earlier"), note).state().sameRevision(restored),
                "interruption between the stores preserves the imported queries");
        var next = query(SCHEDULE.name(), Intake.Kind.SCHEDULE, AgendaQuery.Period.THIS_WEEK);
        var adjusted = current.editSavedQuery(MORNING, null).editSavedQuery(SCHEDULE, next);
        var updated = observe(journal.acknowledgeAgendaMemory(staged.agendaReceipt()), adjusted).state().merge(merged);
        var applied = SyncState.decode(updated.encode());
        require(applied.restoreMemory(current).savedQuery(MORNING.name()) == null
                && applied.restoreMemory(current).savedQuery(SCHEDULE.name()).equals(next)
                && applied.restoreMemory(scopedMemory).savedQuery(MORNING.name()).equals(localOnly),
                "removal beats an older copy, while a concurrent independent edit and local binding survive");

        var retained = observe(desktop.applied(restored, Map.of(), Map.of(), RULES, current),
                current.editSavedQuery(MORNING, localOnly)).state();
        require(retained.restoreMemory(base).savedQuery(MORNING.name()).equals(MORNING),
                "adding a local override leaves the shared version available on other devices");
        verifyCapacity(mobile.state());
        System.out.println("PASS portable saved queries, encrypted concurrent changes, removal, local overrides, capacity and restart");
    }

    private static void verifyCapacity(SyncState incoming) throws Exception {
        var full = InstructionMemory.empty();
        for (int index = 0; index < SavedAgendaQuery.LIMIT; index++) {
            full = full.editSavedQuery(null, query("清单 " + index, Intake.Kind.HOMEWORK, AgendaQuery.Period.TODAY));
        }
        var local = observe(LocalSync.open(null, WORKSPACE), full);
        var combined = local.state().merge(incoming);
        require(combined.restoreMemory(full).equals(full), "existing saved queries keep their slots");
        var resumed = local.applied(combined, Map.of(), Map.of(), RULES, full);
        var fewer = full.editSavedQuery(full.savedQueries().get(0), null);
        var next = observe(resumed, fewer).state().restoreMemory(fewer);
        require(next.savedQueries().size() == SavedAgendaQuery.LIMIT && SCHEDULE.equals(next.savedQuery(SCHEDULE.name())),
                "a shared query remains available when a local slot opens");
    }

    private static LocalSync observe(LocalSync journal, InstructionMemory memory) {
        return journal.observe(Map.of(), id -> id, RULES, memory);
    }

    private static SavedAgendaQuery query(String name, Intake.Kind kind, AgendaQuery.Period period) {
        return new SavedAgendaQuery(name, new AgendaQuery(Set.of(kind), Set.of(ItemRules.Source.QQ), List.of(),
                AgendaQuery.Status.OPEN, period, AgendaQuery.DateBy.DEADLINE, null, null));
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
