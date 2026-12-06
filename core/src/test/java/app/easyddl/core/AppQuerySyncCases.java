package app.easyddl.core;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class AppQuerySyncCases {
    private static final UUID WORKSPACE = UUID.fromString("f4ab39e9-188c-4aad-8b46-61f08ba6ec64");
    private static final String WIN = "fixture.office_w4w4!tasks";
    private static final String ANDROID = "fixture.office.approval";
    private static final String OTHER = "fixture.other.name";
    private static final String APP = "审批样例";
    private static final String QUERY = "工作清点";
    private static final SyncRules RULES = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
    private static final InstructionMemory EMPTY = InstructionMemory.empty();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final long NOW = TODAY.atTime(15, 30).atZone(ZONE).toInstant().toEpochMilli();

    public static void main(String[] args) throws Exception {
        var snapshot = new InstructionPlan.Snapshot(RULES.intake(), List.of(), List.of(), ItemRules.empty(), EMPTY);
        var exact = AppAgenda.read("今天有哪些审批样例的审批和 QQ 的作业", snapshot, Map.of(WIN, APP)).local();
        var original = new SavedAgendaQuery(QUERY, exact);
        var originalMemory = EMPTY.editSavedQuery(null, original);
        var pristine = LocalSync.open(null, WORKSPACE);
        require(observe(pristine, originalMemory).state().sameRevision(SyncState.empty()), "previous local app queries keep their original privacy");
        require(AppAgenda.shareable(exact, Map.of(OTHER, APP)) == null
                && AppAgenda.shareable(exact, Map.of(WIN, APP, OTHER, APP)) == null, "share only from an exact confirmed and unambiguous device binding");
        var otherScope = new AgendaSource(ItemRules.Source.QQ, AgendaSource.groupKey(Intake.Source.QQ, "本机群聊"), "本机群聊");
        require(AppAgenda.shareable(AgendaQuery.union(List.of(exact.alternatives().get(0), exact.alternatives().get(1).scoped(otherScope))),
                Map.of(WIN, APP)) == null, "mixed queries with an exact group remain device-local");

        var shared = new SavedAgendaQuery(QUERY, AppAgenda.shareable(exact, Map.of(WIN, APP)));
        var journal = observe(pristine, EMPTY.editSavedQuery(null, shared));
        var plain = journal.state().encode();
        require(plain.getInt("format") == 6 && !plain.toString().contains(WIN)
                && !plain.toString().contains(AgendaSource.applicationKey(WIN)), "encrypted payload contains portable names and conditions, without device app identifiers");
        var key = SyncEnvelope.newRecoveryKey();
        var incoming = SyncEnvelope.open(WORKSPACE, key, SyncEnvelope.seal(WORKSPACE, key, journal.state()));
        require(incoming.restoreMemory(originalMemory).savedQuery(QUERY).equals(original), "an existing local override has priority");
        var receiving = incoming.restoreMemory(EMPTY);
        var restored = receiving.savedQuery(QUERY).query();
        require(restored.equals(shared.query()), "receiver restores confirmed query intent");

        var missing = AppAgenda.resolve(restored, Map.of());
        var ambiguous = AppAgenda.resolve(restored, Map.of(ANDROID, APP, OTHER, APP));
        var connected = AppAgenda.resolve(restored, Map.of(ANDROID, APP, OTHER, "另一应用"));
        var quiet = fact(1, Intake.Kind.OTHER, ItemRules.Source.APP, AgendaSource.applicationKey(ANDROID), "设备报销审批");
        var wrong = fact(2, Intake.Kind.OTHER, ItemRules.Source.APP, AgendaSource.applicationKey(OTHER), "其他审批");
        var homework = fact(3, Intake.Kind.HOMEWORK, ItemRules.Source.QQ, "", "程序设计作业");
        var spoof = fact(4, Intake.Kind.OTHER, ItemRules.Source.APP, missing.query().alternatives().get(0).target().key(), "冒用审批");
        var items = List.of(quiet, wrong, homework, spoof);
        require(missing.missing().equals(List.of(APP)) && missing.query().find(items, NOW, ZONE).equals(List.of(homework)),
                "unconnected source skips even an item with an identical display label or placeholder receipt");
        require(ambiguous.ambiguous().equals(List.of(APP)) && ambiguous.query().find(items, NOW, ZONE).equals(List.of(homework)),
                "same-name app receipts are left unresolved");
        require(connected.note().isEmpty() && connected.query().find(items, NOW, ZONE).equals(List.of(quiet, homework)),
                "receiver connects using its confirmed identity and finds both groups");
        var focused = AppAgenda.followUp("只看审批样例", Map.of(ANDROID, APP), restored);
        require(AppAgenda.resolve(focused, Map.of(ANDROID, APP)).query().find(items, NOW, ZONE).equals(List.of(quiet)),
                "portable query follow-up narrows to the receiving device");
        verifyDeviceLinks(restored, items, quiet, homework);

        var staged = pristine.applied(incoming, Map.of(), Map.of(), RULES, EMPTY).stageAgendaMemory(receiving);
        var restarted = LocalSync.open(staged.encode(), WORKSPACE).acknowledgeAgendaMemory(staged.agendaReceipt());
        require(observe(restarted, receiving).state().sameRevision(incoming), "reopening the receiver does not publish an identity or a duplicate revision");
        var deleted = observe(restarted, receiving.editSavedQuery(shared, null)).state().merge(incoming);
        require(deleted.restoreMemory(receiving).savedQuery(QUERY) == null && deleted.restoreMemory(originalMemory).savedQuery(QUERY).equals(original),
                "shared deletion converges and keeps the local override");
        var dishonest = incoming.encode();
        var target = dishonest.getJSONObject("savedQueries").getJSONArray(SavedAgendaQuery.key(QUERY))
                .getJSONObject(2).getJSONObject("query").getJSONArray("anyOf").getJSONObject(0).getJSONObject("target");
        target.put("key", AgendaSource.applicationKey(WIN)).remove("applicationIntent");
        try {
            SyncState.decode(dishonest);
            throw new AssertionError("device-specific source leaked into shared format");
        } catch (IllegalArgumentException expected) { }
        System.out.println("PASS encrypted app-query intents, local opt-in, exact receiver, missing and ambiguous sources, local overrides, deletion and restart");
    }

    private static void verifyDeviceLinks(AgendaQuery query, List<AgendaQuery.Fact> items, AgendaQuery.Fact own, AgendaQuery.Fact homework)
            throws Exception {
        var intent = AppAgenda.resolve(query, Map.of()).intents().get(0);
        var names = Map.of(ANDROID, "移动审批", OTHER, APP);
        var links = AppAgenda.changeLink(Map.of(), intent, ANDROID, names);
        var reopened = AppAgenda.storedLinks(new org.json.JSONObject(links).toString());
        require(reopened.equals(links), "device links survive local serialization");
        var mapped = AppAgenda.resolve(query, names, reopened);
        require(mapped.note().isEmpty() && mapped.query().find(items, NOW, ZONE).equals(List.of(own, homework)), "explicit device link overrides same-name default");
        require(AppAgenda.resolve(query, Map.of(ANDROID, APP, OTHER, APP), reopened).query().find(items, NOW, ZONE)
                .equals(List.of(own, homework)), "specific choice resolves duplicate approved app names");
        var focused = AppAgenda.followUp("只看审批样例", names, reopened, query);
        require(focused.target().equals(intent) && AppAgenda.resolve(focused, names, reopened).query().find(items, NOW, ZONE).equals(List.of(own)),
                "portable source name follows durable mapping across different local labels");
        var missing = AppAgenda.resolve(query, Map.of(OTHER, APP), reopened);
        require(missing.missing().equals(List.of(APP)) && missing.query().find(items, NOW, ZONE).equals(List.of(homework)),
                "removed device binding must not fall back to a different same-name app");
        require(AppAgenda.changeLink(reopened, intent, "", names).isEmpty(), "clearing an explicit link restores automatic matching");
        try {
            AppAgenda.changeLink(reopened, intent, "fixture.unconfirmed", names);
            throw new AssertionError("unconfirmed app could be linked");
        } catch (IllegalArgumentException expected) { }
    }

    private static LocalSync observe(LocalSync journal, InstructionMemory memory) {
        return journal.observe(Map.of(), id -> id, RULES, memory);
    }

    private static AgendaQuery.Fact fact(long id, Intake.Kind kind, ItemRules.Source source, String receipt, String text) {
        var fields = new ItemRules.Facts(kind, text, "", Set.of(source), kind == Intake.Kind.HOMEWORK ? TODAY : null);
        var origin = new AgendaQuery.Origin(source, APP, NOW, receipt.isEmpty() ? Map.of() : Map.of(receipt, NOW), text);
        return new AgendaQuery.Fact(id, fields, text, List.of(origin), null, null, false, false, false, false);
    }

    private static void require(boolean passes, String message) { if (!passes) throw new AssertionError(message); }
}
