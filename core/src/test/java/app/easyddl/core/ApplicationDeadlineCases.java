package app.easyddl.core;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ApplicationDeadlineCases {
    private static final Intake.Kind OTHER = Intake.Kind.OTHER;
    private static final ItemRules.Source APP = ItemRules.Source.APP;
    private static final String ID = "fixture.approval";
    private static final AgendaSource APPLICATION = new AgendaSource(APP, AgendaSource.applicationKey(ID), "审批样例");
    private static final AgendaSource NEIGHBOR = new AgendaSource(APP, AgendaSource.applicationKey("fixture.other"), "协作样例");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    private static final long OBSERVED = TODAY.atTime(13, 30).toInstant(ZoneOffset.UTC).toEpochMilli();
    private static final String MARKER = "最晚送签";
    private static final ItemRules.OriginalText FILTER = new ItemRules.OriginalText(List.of("校内", "竞赛"), List.of("广告"));
    private static final Set<HomeworkTiming.Label> LABELS = Set.of(new HomeworkTiming.Label(Intake.Kind.EVENT, "报名窗口关闭"));
    private static final UUID DEVICE = UUID.fromString("1171fd3b-027b-45af-9d07-f275d3e0f9cc");

    public static void main(String[] args) throws Exception {
        matchesOneOriginal();
        preservesExistingActions();
        keepsSyncFormats();
        System.out.println("PASS application literal deadline, original proof, action preservation and sync formats 12–15");
    }

    private static void matchesOneOriginal() throws Exception {
        var rules = ItemRules.empty().withApplicationDeadlineMarker(APPLICATION, "审批", MARKER, FILTER);
        var clean = original(APPLICATION.key(), APP, "selected", "审批面向校内竞赛\n最晚送签：明天 19:05");
        var other = original(NEIGHBOR.key(), APP, "other", "审批面向校内竞赛\n最晚送签：后天 21:15");
        var split = original(APPLICATION.key(), APP, "split", "审批面向校内\n最晚送签：明天 13:00");
        var keywordOnly = original(APPLICATION.key(), APP, "word", "审批竞赛");
        var labelOnly = original(APPLICATION.key(), APP, "label", "最晚送签：后天 08:05");
        var promotion = original(APPLICATION.key(), APP, "ad", "审批面向校内竞赛的广告\n最晚送签：明天 06:10");
        var unknown = original("", APP, "unknown", "审批面向校内竞赛\n最晚送签：明天 06:10");
        var nonApp = original(APPLICATION.key(), ItemRules.Source.QQ, "chat", "审批面向校内竞赛\n最晚送签：明天 06:10");

        require(rules.applicationDeadlineMarkers(OTHER, APPLICATION.key(), clean.original().body())
                        .equals(List.of(new ItemRules.DeadlineMarker(APP, MARKER))),
                "a verified original gets only its application's literal marker");
        require(rules.applicationDeadlineMarkers(OTHER, NEIGHBOR.key(), clean.original().body()).isEmpty(),
                "a raw match cannot authorize a different application");
        require(rules.deadlineMarkers(new ItemRules.Facts(OTHER, "审批", "", Set.of(APP), TODAY,
                        Map.of(APPLICATION.key(), List.of(clean.original().body())))).isEmpty(),
                "an application-bound marker is excluded from the old item-wide path");
        require(marked(rules, other, split, keywordOnly, labelOnly, promotion, unknown, nonApp).proofs().isEmpty(),
                "foreign app, title-only, merged originals, ad and unverified receipts cannot supply a cutoff");
        require(marked(rules, original(APPLICATION.key(), APP, "question", "请问校内竞赛审批\n最晚送签：明天 19:05？")).proofs().isEmpty(),
                "a question alone cannot create a deadline");

        var found = marked(rules, clean, other, promotion, split);
        var tomorrow = TODAY.plusDays(1);
        long exact = tomorrow.atTime(19, 5).toInstant(ZoneOffset.UTC).toEpochMilli();
        require(found.date().day().equals(tomorrow) && found.date().exactTime() == exact
                        && found.proofs().equals(List.of(new DeadlineBasis.Proof(DeadlineBasis.Kind.RULE, APP, "selected"))),
                "relative clock follows the matching original's observed date and proof");
        var dateOnly = original(APPLICATION.key(), APP, "day", "审批面向校内竞赛\n最晚送签：明天");
        require(marked(rules, dateOnly).date().exactTime() == null && marked(rules, dateOnly, clean).equals(found),
                "date-only stays date-only unless compatible exact evidence exists");
        var conflict = original(APPLICATION.key(), APP, "conflict", "审批面向校内竞赛\n最晚送签：明天 18:05");
        var ambiguous = marked(rules, clean, conflict);
        require(ambiguous.date() == null && ambiguous.proofs().equals(List.of(
                new DeadlineBasis.Proof(DeadlineBasis.Kind.CONFLICT, APP, "selected"),
                new DeadlineBasis.Proof(DeadlineBasis.Kind.CONFLICT, APP, "conflict"))),
                "incompatible trusted dates stay unresolved and show both originals");
        require(ambiguous.applicationConflict() && !found.applicationConflict() && !DeadlineBasis.empty().applicationConflict()
                        && !DeadlineBasis.conflict().applicationConflict(),
                "only an application conflict with original proof needs the application's unresolved state");
        var oneConflict = original(APPLICATION.key(), APP, "same", "校内竞赛审批\n最晚送签：明天 10:05\n最晚送签：后天 13:05");
        require(marked(rules, oneConflict).proofs().equals(List.of(new DeadlineBasis.Proof(DeadlineBasis.Kind.CONFLICT, APP, "same"))),
                "two contradictory fields in one original stay unresolved");
        require(HomeworkDates.explainApplicationMarked(List.of(clean), ZoneOffset.UTC, rules, Intake.Kind.HOMEWORK)
                        .proofs().isEmpty(), "old homework routes are unchanged");

        long official = tomorrow.atTime(17, 0).toInstant(ZoneOffset.UTC).toEpochMilli();
        var manual = new HomeworkDates.Date(TODAY.plusDays(3), null, false);
        require(DeadlineBasis.source(official, ZoneOffset.UTC, () -> found.date()).exactTime() == official
                && DeadlineBasis.explain(manual, official, ZoneOffset.UTC, false, () -> found).date().equals(manual),
                "shared deadline precedence keeps the official field or local correction");
        require(!DeadlineBasis.explain(manual, null, ZoneOffset.UTC, false, () -> ambiguous).applicationConflict(),
                "a confirmed correction remains the effective date for an item with contradictory originals");
    }

    private static void preservesExistingActions() throws Exception {
        var row = new ItemRules.Rule(OTHER, APP, "审批", null, "", ItemRules.Priority.HIGH, MARKER, 30, APPLICATION, FILTER);
        var other = new ItemRules.Rule(OTHER, APP, "采购", null, "", ItemRules.Priority.LOW, "", null, NEIGHBOR);
        var original = new ItemRules(List.of(row, other));
        var updated = original.withApplicationDeadlineMarker(APPLICATION, "审批", "签批到期",
                new ItemRules.OriginalText(List.of("竞赛", "校内"), List.of("广告")));
        require(updated.rules().size() == 2 && updated.rules().get(0).deadlineMarker().equals("签批到期")
                        && updated.rules().get(0).priority() == ItemRules.Priority.HIGH && updated.rules().get(0).reminderMinutes() == 30
                        && updated.rules().get(1).equals(other),
                "replace one marker in its exact scope without moving existing actions");
        require(ItemRules.stored(updated.json().toString()).equals(updated), "bound app marker and conditions persist");

        var projection = updated.forApplication(ID);
        require(!projection.json().toString().contains("deadlineMarker") && projection.rules().get(0).reminderMinutes() == 30,
                "existing date is not sent to a scoped model edit");
        var dropProjected = updated.withApplication(APPLICATION, ItemRules.empty());
        require(dropProjected.rules().get(0).deadlineMarker().equals("签批到期")
                        && dropProjected.rules().get(0).reminderMinutes() == null && dropProjected.rules().get(1).equals(other),
                "changing only projected actions cannot remove or move a date");
        require(updated.withApplication(APPLICATION, projection).equals(updated), "an unrelated app edit round-trip is stable");

        reject(() -> ItemRules.applicationResponse("{\"rules\":[{\"kind\":\"OTHER\",\"deadlineMarker\":\"最晚送签\"}]}"));
        reject(() -> new ItemRules.Rule(Intake.Kind.SCHEDULE, APP, "", null, "", null, MARKER, null, APPLICATION));
        reject(() -> new ItemRules.Rule(Intake.Kind.HOMEWORK, APP, "", null, "", null, MARKER, null, APPLICATION));
        reject(() -> new ItemRules.Rule(OTHER, APP, "", ItemRules.Timing.DATED, "", null, MARKER, null, APPLICATION));
        reject(() -> new ItemRules.Rule(OTHER, APP, "", null, "", null, MARKER, null));
    }

    private static void keepsSyncFormats() throws Exception {
        var priority = new ItemRules.Rule(OTHER, APP, "审批", null, "", ItemRules.Priority.HIGH, "", null, APPLICATION);
        var compound = new ItemRules.Rule(OTHER, APP, "审批", null, "", ItemRules.Priority.HIGH, "", null, APPLICATION, FILTER);
        var base = ItemRules.empty();
        var ordinary = new ItemRules(List.of(priority));
        var withConditions = new ItemRules(List.of(compound));
        var marker = ordinary.withApplicationDeadlineMarker(APPLICATION, "采购", MARKER, null);
        var conditionalMarker = withConditions.withApplicationDeadlineMarker(APPLICATION, "审批", MARKER, FILTER);
        verifyFormat(12, base);
        verifyFormat(13, ordinary);
        verifyFormat(14, withConditions);
        verifyFormat(15, marker);
        verifyFormat(15, conditionalMarker);
        reject(() -> SyncState.decode(state(conditionalMarker).encode().put("format", 14)));
        reject(() -> SyncState.decode(state(marker).encode().put("format", 13)));
        reject(() -> SyncState.decode(state(withConditions).encode().put("format", 15)));
    }

    private static void verifyFormat(int expected, ItemRules rules) throws Exception {
        var state = state(rules);
        var encoded = state.encode();
        var restored = SyncState.decode(encoded);
        require(encoded.getInt("format") == expected && restored.rules().items().equals(rules)
                && restored.cutoffLabels().equals(LABELS), "format " + expected + " round-trips original conditions and cutoff labels");
    }

    private static SyncState state(ItemRules rules) {
        return SyncState.empty().edit(DEVICE, Map.of(), Set.of(), new SyncRules(Intake.Rule.defaults(), rules)).withCutoffLabels(LABELS);
    }

    private static HomeworkDates.ApplicationEvidence original(String appKey, ItemRules.Source source, String key, String body) {
        return new HomeworkDates.ApplicationEvidence(appKey, new HomeworkDates.Evidence(body, OBSERVED, source, "", key));
    }

    private static DeadlineBasis marked(ItemRules rules, HomeworkDates.ApplicationEvidence... originals) {
        return HomeworkDates.explainApplicationMarked(List.of(originals), ZoneOffset.UTC, rules, OTHER);
    }

    private static void reject(Checked action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (IllegalArgumentException expected) { }
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
