package app.luohui.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static app.luohui.core.DeadlineBasis.Kind.*;
import static app.luohui.core.ItemRules.Source.*;

public final class DeadlineBasisCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long FIRST = time("2026-11-25T12:00");
    private static final long NEXT = time("2026-11-26T12:00");
    private static final long LATER = time("2026-11-27T12:00");
    private static final String TITLE = "第八次作业";

    public static void main(String[] args) throws Exception {
        var course = original(TITLE + "\n截止时间 2026-12-01", FIRST, CHAOXING, "course-date");
        var group = original(TITLE + "\n截止时间：12月1日 20:00", NEXT, QQ, "group-clock");
        var merged = explain(course, group);
        check(merged.date().exactTime().equals(time("2026-12-01T20:00"))
                && merged.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"), proof(NOTICE, QQ, "group-clock"))),
                "same-day date and clock point to separate originals");
        var differentDay = explain(course, original(TITLE + "\n截止时间：12月2日 20:00", NEXT, QQ, "other-day"));
        check(differentDay.date().time() == null && differentDay.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"))),
                "an unrelated day cannot supply a time");

        var later = original(TITLE + "\n截止时间由12月1日 20:00调整到12月2日 21:00", NEXT, WECHAT, "extension");
        var same = original(TITLE + "\n截止时间 2026-12-01", LATER, CHAOXING, "unchanged-list");
        var revised = explain(course, later, same);
        check(revised.date().exactTime().equals(time("2026-12-02T21:00")) &&
                revised.proofs().equals(List.of(proof(REVISION, WECHAT, "extension"))),
                "the old platform time reappearing does not replace the amendment");
        var official = original(TITLE + "\n截止时间 2026-12-03 22:00", LATER, CHAOXING, "new-list");
        check(explain(course, later, official).proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "new-list"))),
                "an actual later platform change supersedes the amendment");
        var competing = original(TITLE + "\n延期到12月3日 21:00", NEXT, QQ, "competing-extension");
        check(explain(group, later, competing).date() == null &&
                explain(group, later, competing).proofs().equals(List.of(proof(CONFLICT, null, null))),
                "competing revisions have no supported clock or source link");

        var clock = original(TITLE + "\n剩余 2小时20分钟(抓取时)", FIRST, CHAOXING, "countdown");
        var estimate = explain(clock);
        check(estimate.date().time().equals(time("2026-11-25T14:20")) && estimate.date().exactTime() == null
                && estimate.proofs().equals(List.of(proof(COUNTDOWN, CHAOXING, "countdown"))), "countdown stays an estimate");
        var dayGuess = explain(original(TITLE + "\n剩余 2天(抓取时)", FIRST, CHAOXING, "day-guess"));
        check(dayGuess.date().approximate() && dayGuess.date().time() == null, "rough countdown may only establish a day");
        var details = HomeworkDates.explain(List.of(course), "截止时间 2026-12-02 18:00", FIRST, ZONE, List.of(), Set.of());
        check(details.date().exactTime().equals(time("2026-12-02T18:00")) &&
                details.proofs().equals(List.of(proof(COURSE_DETAIL, CHAOXING, null))), "detail is distinct from the list");

        var saved = DeadlineBasis.explain(null, revised.date().time(), ZONE, false, () -> revised);
        check(saved.equals(revised), "persistent numeric value can still point at its original");
        var fallback = DeadlineBasis.explain(null, revised.date().time(), ZONE, false, () -> differentDay);
        check(fallback.date().equals(revised.date()) && fallback.proofs().equals(List.of(proof(STORED, null, null))),
                "stale evidence cannot explain the stored value");
        var restored = DeadlineBasis.explain(null, revised.date().time(), ZONE, true, DeadlineBasis::empty);
        check(restored.date().equals(revised.date()) && restored.proofs().equals(List.of(proof(SYNCED, null, null))),
                "an imported summary carries time without local evidence");
        var newSource = DeadlineBasis.explain(null, restored.date().time(), ZONE, false, () -> revised);
        check(newSource.equals(revised), "reconnecting exact evidence replaces the sync-only explanation");

        var manual = new DeadlineEdit(LocalDate.parse("2026-12-04"), null).confirm(null, LATER);
        var corrected = DeadlineBasis.explain(DeadlineEdit.corrected(manual), revised.date().time(), ZONE, false, () -> {
            throw new AssertionError("a manual choice does not need to read originals");
        });
        check(corrected.date().time() == null && corrected.date().day().equals(LocalDate.parse("2026-12-04"))
                && corrected.proofs().equals(List.of(proof(MANUAL, null, null))), "date-only correction also overrides an exact source");
        var reset = new DeadlineEdit(null, null).confirm(manual, LATER + 1);
        check(DeadlineBasis.explain(DeadlineEdit.corrected(reset), revised.date().time(), ZONE, false, () -> revised).equals(revised),
                "restoring uses the newest available source");

        String verifiedGroup = "a".repeat(64);
        var rule = new HomeworkTiming.Rule(verifiedGroup, "作答关门时间");
        var learned = new HomeworkDates.Evidence(TITLE + "\n作答关门时间：12月1日 21:00", NEXT, QQ, verifiedGroup, "learned");
        var learnedBasis = HomeworkDates.explain(List.of(course, learned), null, FIRST, ZONE, List.of(), Set.of(rule));
        check(learnedBasis.date().exactTime().equals(time("2026-12-01T21:00"))
                && learnedBasis.proofs().equals(List.of(proof(COURSE_LIST, CHAOXING, "course-date"), proof(LEARNED_NOTICE, QQ, "learned"))),
                "learned label cites the group post that supplied the time");
        var marker = HomeworkDates.explainMarked(List.of(original("本校实验室预约\n预约关门：12月1日 19:00", NEXT, WECHAT, "rule")),
                ZONE, List.of(new ItemRules.DeadlineMarker(WECHAT, "预约关门")));
        check(marker.date().exactTime().equals(time("2026-12-01T19:00")) && marker.proofs().equals(List.of(proof(RULE, WECHAT, "rule"))),
                "a non-homework deadline can point to a configured notice field");
        questions(merged, revised, corrected, restored, estimate, details);
        System.out.println("PASS deadline basis for source priority, amendments, estimates, manual corrections, sync-only dates and learned rules");
    }

    private static void questions(DeadlineBasis merged, DeadlineBasis revised, DeadlineBasis corrected, DeadlineBasis restored,
                                  DeadlineBasis estimate, DeadlineBasis details) throws Exception {
        var question = AgendaItemQuery.read("刚才那条为什么是周五截止？");
        check(question != null && !question.reference().query() && question.asksTimeBasis(), "why phrasing uses the recent record");
        var second = AgendaItemQuery.read("为什么第二条作业是周五晚上八点截止？");
        check(second != null && second.reference().query() && second.reference().ordinal() == 2 && second.asksTimeBasis(),
                "why-first phrasing can target the second result");
        var combined = AgendaItemQuery.read("第二条什么时候截止以及截止依据");
        check(combined.fields().equals(List.of(AgendaItemQuery.Field.TIME, AgendaItemQuery.Field.TIME_BASIS)), "combined read-only intent");
        check(AgendaItemQuery.discussionQuestion("那截止时间是怎么定的？") != null
                && AgendaItemQuery.followUp("那这条作业的日期从哪来的？").asksTimeBasis(), "current conversation understands source wording");
        check(AgendaItemQuery.read("刚才那条截止时间改到周五") == null
                && AgendaItemQuery.followUp("为什么有人没交？") == null, "mutations and unrelated why questions stay outside time basis");
        var prior = List.of(AgendaItemQuery.Field.TIME);
        var inferred = AgendaItemQuery.modelFollowUp("fixture", "我想知道它使用这天的理由", prior, request -> {
            var message = request.getJSONArray("messages").getJSONObject(1).getString("content");
            var inputs = new org.json.JSONObject(message);
            check(inputs.length() == 2 && inputs.getJSONArray("lastAnswered").getString(0).equals("TIME")
                    && inputs.getString("question").equals("我想知道它使用这天的理由"), "model receives a question and field names");
            return "{\"fields\":[\"TIME_BASIS\"]}";
        });
        check(inferred.asksTimeBasis(), "model path can choose time basis");

        var ref = new AgendaSelection.Ref(8, "a".repeat(64));
        var discussion = new AgendaItemQuery.Discussion(new AgendaSelection.Opened(ref, FIRST), inferred.fields());
        var recalled = AgendaItemQuery.Discussion.stored(discussion.encoded());
        check(discussion.equals(recalled) && AgendaItemQuery.followUp("再说一遍", recalled.fields()).asksTimeBasis(),
                "continuing after restart retains the type of question");
        var answers = combined.answer(facts(ref, merged), ZONE);
        check(answers.size() == 3 && answers.get(0).text().contains("2026-12-01 20:00")
                && answers.get(1).text().contains("国科大在线的作业列表") && answers.get(1).evidence().label().equals("查看日期原文")
                && answers.get(2).text().contains("QQ") && answers.get(2).evidence().proof().evidenceKey().equals("group-clock"),
                "time appears once, with separately addressable proof for date and clock");
        var amendments = question.answer(facts(ref, revised), ZONE);
        check(amendments.get(1).text().contains("微信") && amendments.get(1).evidence().proof().evidenceKey().equals("extension"),
                "latest amendment has its own evidence");
        check(question.answer(facts(ref, corrected), ZONE).get(0).text().contains("时刻待确认")
                && question.answer(facts(ref, corrected), ZONE).get(1).evidence() == null, "manual date-only correction does not invent an original");
        check(question.answer(facts(ref, restored), ZONE).get(1).text().contains("本机尚无可核对的原文")
                && question.answer(facts(ref, restored), ZONE).get(1).evidence() == null, "sync-only time only claims portable metadata");
        check(question.answer(facts(ref, estimate), ZONE).get(0).text().contains("约 ")
                && question.answer(facts(ref, estimate), ZONE).get(1).text().contains("剩余时间估算"), "approximate time is explained");
        check(question.answer(facts(ref, details), ZONE).get(1).evidence().label().equals("查看作业说明"),
                "deadline parsed from the official detail opens that section");
    }

    private static AgendaItemQuery.Facts facts(AgendaSelection.Ref ref, DeadlineBasis basis) {
        boolean corrected = basis.proofs().get(0).kind() == MANUAL;
        return new AgendaItemQuery.Facts(ref, TITLE, Intake.Kind.HOMEWORK, basis.date(), null, corrected, false,
                false, false, false, GeneralItems.Status.OPEN, "https://mooc.mooc.ucas.edu.cn/work/task?courseId=42&clazzId=1&workId=8",
                List.of(), WorkBrief.EMPTY, null, basis);
    }

    private static HomeworkDates.Evidence original(String body, long at, ItemRules.Source source, String key) {
        return new HomeworkDates.Evidence(body, at, source, "", key);
    }

    private static DeadlineBasis explain(HomeworkDates.Evidence... originals) {
        return HomeworkDates.explain(List.of(originals), null, FIRST, ZONE, List.of(), Set.of());
    }

    private static DeadlineBasis.Proof proof(DeadlineBasis.Kind kind, ItemRules.Source source, String key) {
        return new DeadlineBasis.Proof(kind, source, key);
    }

    private static long time(String value) { return LocalDateTime.parse(value).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
