package app.easyddl.core;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static app.easyddl.core.ItemRules.Source.APP;

public final class AppDeadlineLearningCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    private static final long NOW = millis(TODAY, 12);
    private static final long EARLIER = millis(TODAY.minusDays(1), 10);
    private static final long LATER = millis(TODAY, 8);
    private static final String MARKER = "有效期至";
    private static final String TOPIC = "签到";
    private static final AgendaSource CHECKIN = new AgendaSource(APP, AgendaSource.applicationKey("test.checkin"), "工作台");
    private static final AgendaSource FOREIGN = new AgendaSource(APP, AgendaSource.applicationKey("test.foreign"), "工作台");

    public static void main(String[] args) {
        findsExactLiteralAndMinimalEvidence();
        rejectsUnverifiedOrUncertainMessages();
        requiresIndependentValuesAndObservations();
        holdsOnConflictsAndAmbiguity();
        checksFourLocalCalendarMonths();
        preparesOnlyTheRequestedApplicationRule();
        System.out.println("PASS application deadline suggestions, scoped original evidence, exact independence, conflicts and local four-month boundary");
    }

    private static void findsExactLiteralAndMinimalEvidence() {
        var first = sample("first", "brief-a", "培训签到\n内部说明不要展示\n- 有效期至：12月2日 19:00\n发送时间：12月1日 10:00", EARLIER);
        var second = sample("second", "brief-b", "体测签到\n有效期至 2026-12-03 20:00\n开始时间：2026-12-03 09:00", LATER);
        var suggestion = learn(first, second);
        check(suggestion != null && suggestion.marker().equals(MARKER), "same literal on exact native originals");
        check(suggestion.previews().equals(List.of(
                new AppDeadlineLearning.Preview("second", "brief-b", "有效期至：2026-12-03 20:00", millis(TODAY.plusDays(1), 20)),
                new AppDeadlineLearning.Preview("first", "brief-a", "有效期至：12月2日 19:00", millis(TODAY, 19)))),
                "preview exposes two fields only with stable selection and exact timestamps");
        check(suggestion.equals(learn(second, first)), "source iteration order does not change the preview");
    }

    private static void rejectsUnverifiedOrUncertainMessages() {
        var first = first();
        check(learn(first, sample("second", "brief-b", "培训资料\n有效期至：12月3日 20:00", LATER)) == null,
                "topic must occur in the original with the cutoff");
        for (String body : List.of("培训签到\n转发消息：\n有效期至：12月3日 20:00",
                "培训签到\n【引用原文】\n有效期至：12月3日 20:00",
                "培训签到\n转发自办公室\n有效期至：12月3日 20:00",
                "培训签到\n转发的通知\n有效期至：12月3日 20:00",
                "培训签到\n> 有效期至：12月3日 20:00",
                "培训签到\n查看前往地址\nForwarded message:\n有效期至：12月3日 20:00",
                "培训签到\n有效期至：12月3日 20:00？", "培训签到\n有效期至：12月3日 20:00\n暂定",
                "培训签到\n有效期至：12月3日 20:00\n请问这个时间还会改吗",
                "培训签到\n有效期至：12月3日\n有效期至：明天 20:00", "培训签到\n有效期至：明天 20:00",
                "培训签到\n有效期至：12月3日", "培训签到\n有效期至：12月32日 20:00",
                "培训签到\n有效期至：12月3日 20:00\n延后至12月4日 21:00",
                "培训签到\n提醒时间：12月3日 20:00", "培训签到\n开始截止时间：12月3日 20:00",
                "培训签到\n提交截止提醒：12月3日 20:00", "培训签到\n原截止时间：12月3日 20:00")) {
            check(learn(first, sample("second", "brief-b", body, LATER)) == null, "unsafe or incomplete raw field: " + body);
        }
        var second = second();
        var original = second.receipt().original();
        check(learn(first, new AppDeadlineLearning.Example(second.itemId(), new HomeworkDates.ApplicationEvidence(FOREIGN.key(), original))) == null,
                "same display name from another exact application is excluded");
        var typedImport = new HomeworkDates.Evidence(original.body(), original.observedAt(), ItemRules.Source.IMPORT, "", original.key());
        check(learn(first, new AppDeadlineLearning.Example(second.itemId(), new HomeworkDates.ApplicationEvidence(CHECKIN.key(), typedImport))) == null,
                "an import cannot be attributed using a matching label");
        check(AppDeadlineLearning.suggest(CHECKIN.applicationIntent(), TOPIC, List.of(first, second), NOW, ZONE) == null,
                "a portable intent cannot resolve native proofs");
        check(AppDeadlineLearning.suggest(CHECKIN, "\u00a0", List.of(first, second), NOW, ZONE) == null,
                "a typographically blank topic cannot match every original");
    }

    private static void requiresIndependentValuesAndObservations() {
        var first = first();
        check(learn(first) == null, "requires two native items");
        check(learn(first, sample("another", "copy", first.receipt().original().body().replace("：", ":") + " ", LATER)) == null,
                "normalization still identifies copies as one observation");
        check(learn(first, sample("another", "same-time", "体测签到\n有效期至：12月2日 19:00", LATER)) == null,
                "one cutoff shared by multiple items is insufficient");
        check(learn(first, sample("another", "same-observation", "体测签到\n有效期至：12月3日 20:00", EARLIER)) == null,
                "two notices at the same observation clock do not meet independence");
        var pivot = sample("pivot", "pivot-key", "考勤签到\n有效期至：12月2日 19:00", LATER);
        check(learn(pivot, first, second()) != null, "a valid pair can exist even if one row shares a date or observation with both");
    }

    private static void holdsOnConflictsAndAmbiguity() {
        var first = first();
        var second = second();
        check(learn(first, second, sample("first", "changed", "培训签到\n有效期至：12月4日 20:00", LATER)) == null,
                "another original of one item with an incompatible cutoff vetoes the suggestion");
        check(learn(first, second, sample("first", "day-only", "培训签到\n有效期至：12月4日", LATER)) == null,
                "a date-only value can veto a conflicting exact value without teaching a marker");
        check(learn(first, second, sample("first", "compact-relative", "培训签到\n有效期至明天 20:00", EARLIER)) == null,
                "an unseparated relative value can veto a rule without teaching it");
        check(learn(first, second, sample("third", "ambiguous", "会议签到\n有效期至：12月3日 09:00\n有效期至：12月3日 10:00", EARLIER)) == null,
                "two different fields of one original veto the suggestion");
        check(learn(first, second, sample("third", "other-field", "会议签到\n最晚签到：12月5日 21:00", EARLIER)) == null,
                "does not choose between two credible labels for the same application topic");
    }

    private static void checksFourLocalCalendarMonths() {
        long boundary = millis(TODAY.minusMonths(4), 0);
        var body = "夏季签到\n有效期至：2026-08-03 19:00";
        check(learn(sample("boundary", "on-boundary", body, boundary), second()) != null,
                "four-month cutoff includes the full boundary day");
        check(learn(sample("older", "before-boundary", body, boundary - 1), second()) == null,
                "one millisecond before the local boundary is excluded");
        check(learn(sample("future", "after-now", body, NOW + 1), second()) == null,
                "future observation is excluded");
    }

    private static void preparesOnlyTheRequestedApplicationRule() {
        String input = "请从工作台的签到通知中学习截止提示语";
        var names = Map.of("test.checkin", "工作台");
        var request = AppDeadlineRequest.read(input, names);
        check(request != null && request.application().equals(CHECKIN) && request.topic().equals(TOPIC),
                "understands the natural request against a single connected application");
        check(AppDeadlineRequest.read("学习工作台签到的截止提示语", names).equals(request),
                "understands the direct learning form");
        check(AppDeadlineRequest.read("工作台签到通知中的「有效期至」后是截止时间", names) == null,
                "does not intercept manually specified fields");
        check(AppDeadlineRequest.read("查查工作台的签到期限", names) == null, "does not intercept ordinary date queries");
        rejects(() -> AppDeadlineRequest.read(input, Map.of("test.checkin", "工作台", "test.foreign", "工作台")),
                "same name does not select an arbitrary application");
        rejects(() -> AppDeadlineRequest.read("从工作台通知中学习截止提示语", names), "requires an explicit topic");
        rejects(() -> AppDeadlineRequest.read(input + "，同时把所有事项排在前面", names), "rejects a multi-action request");

        var before = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(),
                InstructionMemory.empty(), false, List.of(), names);
        var suggestion = learn(first(), second());
        var plan = request.plan(before, suggestion, input);
        check(plan.changesItems() && plan.prepare() == null, "the suggestion only prepares an item rule");
        check(plan.items().applicationDeadlineMarkers(Intake.Kind.OTHER, CHECKIN.key(),
                "培训签到\n有效期至：12月2日 19:00").size() == 1, "stores the learned literal in the existing exact scope");
        check(plan.items().applicationDeadlineMarkers(Intake.Kind.OTHER, FOREIGN.key(),
                "培训签到\n有效期至：12月2日 19:00").isEmpty(), "does not add a rule for another application");
        check(request.preview(suggestion).contains("有效期至：12月2日 19:00")
                && !request.preview(suggestion).contains("培训签到"), "preview displays only relevant fields");
        rejects(() -> request.requireNewRule(plan.items()), "does not replace an existing rule");
    }

    private static void rejects(Runnable action, String detail) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError(detail);
    }

    private static AppDeadlineLearning.Example first() {
        return sample("first", "a", "培训签到\n有效期至：12月2日 19:00", EARLIER);
    }

    private static AppDeadlineLearning.Example second() {
        return sample("second", "b", "体测签到\n有效期至：12月3日 20:00", LATER);
    }

    private static AppDeadlineLearning.Example sample(String id, String original, String body, long observedAt) {
        var evidence = new HomeworkDates.Evidence(body, observedAt, APP, "", original);
        return new AppDeadlineLearning.Example(id, new HomeworkDates.ApplicationEvidence(CHECKIN.key(), evidence));
    }

    private static AppDeadlineLearning.Suggestion learn(AppDeadlineLearning.Example... examples) {
        return AppDeadlineLearning.suggest(CHECKIN, TOPIC, List.of(examples), NOW, ZONE);
    }

    private static long millis(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(ZONE).toInstant().toEpochMilli();
    }

    private static void check(boolean passed, String detail) {
        if (!passed) throw new AssertionError(detail);
    }
}
