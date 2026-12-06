package app.easyddl.core;

import org.json.JSONObject;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MixedAppAgendaCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final String DINGTALK = "fixture.notices.approved";
    private static final String FEISHU = "fixture.notices.other";
    private static final Map<String, String> APPS = Map.of(DINGTALK, "钉钉", FEISHU, "飞书");
    private static final InstructionPlan.Snapshot SNAPSHOT = new InstructionPlan.Snapshot(
            Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());

    public static void main(String[] args) throws Exception {
        var daily = read("最近钉钉的审批和本周 QQ 的作业、飞书的会议有哪些？").local();
        require(daily.alternatives().size() == 3, "known sources are independently bound");
        var approval = daily.alternatives().get(0);
        var homework = daily.alternatives().get(1);
        var meeting = daily.alternatives().get(2);
        require(approval.target().key().equals(AgendaSource.applicationKey(DINGTALK))
                && approval.keywords().equals(List.of("审批")) && approval.period() == AgendaQuery.Period.LAST_7_DAYS
                && approval.dateBy() == AgendaQuery.DateBy.RECEIVED, "app clause uses the selected app's receipt date and topic");
        require(homework.sources().equals(Set.of(ItemRules.Source.QQ)) && homework.kinds().equals(Set.of(Intake.Kind.HOMEWORK))
                && homework.period() == AgendaQuery.Period.THIS_WEEK && homework.dateBy() == AgendaQuery.DateBy.DEADLINE,
                "QQ clause keeps its own period and deadline basis");
        require(meeting.target().key().equals(AgendaSource.applicationKey(FEISHU)) && meeting.keywords().equals(List.of("会议"))
                && meeting.period() == AgendaQuery.Period.LAST_7_DAYS, "shared leading period reaches the last app clause");
        require(read("钉钉的审批和 QQ 的作业").local().alternatives().size() == 2, "shorthand is still a read-only query");
        require(read("QQ 的作业和飞书的会议有哪些").local().alternatives().get(1).keywords().equals(List.of("会议")),
                "app can be the last part, with a trailing question verb");
        require(read("查一下 QQ 的作业和钉钉的「采购和报销审批」").local().alternatives().get(1).keywords()
                .equals(List.of("采购和报销审批")), "join inside a quoted topic remains literal");
        require(AppAgenda.read("汇入钉钉的审批和 QQ 的作业", SNAPSHOT, APPS) == null, "explicit intake remains writable workflow");
        require(AppAgenda.read("查一下钉钉企业的审批和 QQ 的作业", SNAPSHOT, APPS) == null, "app name is not matched as a shorter prefix");
        verifyGroupAlias();

        var dingtalkApproval = new AgendaQuery.Origin(ItemRules.Source.APP, "通知", at(-2),
                Map.of(approval.target().key(), at(-2)), "设备采购审批");
        var feishuMeeting = new AgendaQuery.Origin(ItemRules.Source.APP, "通知", at(-1),
                Map.of(meeting.target().key(), at(-1)), "项目会议");
        var qq = new AgendaQuery.Origin(ItemRules.Source.QQ, "群聊", at(-2));
        var merged = fact(1, Intake.Kind.HOMEWORK, TODAY.plusDays(2), false, dingtalkApproval, qq);
        var closedApproval = fact(2, Intake.Kind.OTHER, null, true, dingtalkApproval);
        var openMeeting = fact(3, Intake.Kind.OTHER, null, false, feishuMeeting);
        var wrongOrigin = fact(4, Intake.Kind.OTHER, null, false, new AgendaQuery.Origin(ItemRules.Source.APP, "通知", at(-1),
                Map.of(meeting.target().key(), at(-1)), "异地审批"));
        var wrongKind = fact(5, Intake.Kind.REFERENCE, TODAY, false, qq);
        var results = daily.find(List.of(merged, closedApproval, openMeeting, wrongOrigin, wrongKind), at(0), ZONE);
        require(results.equals(List.of(merged, closedApproval, openMeeting)), "exact branches keep closed notices, exclude other topics, and deduplicate merged items");

        var restored = AgendaQuery.stored(daily.json().toString());
        require(restored.equals(daily), "all groups are preserved in persisted query");
        var focused = AppAgenda.followUp("只看钉钉", APPS, restored);
        require(focused.target().equals(approval.target())
                && focused.find(List.of(merged, closedApproval, openMeeting), at(0), ZONE).equals(List.of(merged, closedApproval)), "narrow by app name");
        var yesterday = AgendaQuery.followUp("昨天呢", restored);
        require(yesterday.alternatives().stream().allMatch(filter -> filter.period() == AgendaQuery.Period.YESTERDAY)
                && yesterday.alternatives().get(0).dateBy() == AgendaQuery.DateBy.RECEIVED
                && yesterday.alternatives().get(1).dateBy() == AgendaQuery.DateBy.DEADLINE, "date follow-up keeps each date basis");
        var session = new SavedAgendaQuery("工作清点", restored);
        require(SavedAgendaQuery.stored(new org.json.JSONArray().put(session.json())).getFirst().query().equals(daily),
                "a mixed recent query can be saved and reopened");

        verifyModel();
        System.out.println("PASS mixed Windows and Android application query planning, results and follow-up");
    }

    private static void verifyGroupAlias() throws Exception {
        String name = "程序设计课程群";
        var selections = new EnumMap<Intake.Source, List<String>>(Intake.Source.class);
        selections.put(Intake.Source.QQ, List.of(name));
        var intake = SNAPSHOT.intake().withChatSelection(SNAPSHOT.intake(), selections, "");
        var memory = SNAPSHOT.memory().edit(new InstructionMemory.NoteEdit(false, "班群指 QQ 群「" + name + "」"));
        var known = new InstructionPlan.Snapshot(intake, SNAPSHOT.feeds(), SNAPSHOT.pending(), SNAPSHOT.items(), memory);
        var pair = AppAgenda.read("查一下钉钉的审批和班群作业", known, APPS).local();
        require(pair.alternatives().get(1).target().key().equals(AgendaSource.groupKey(Intake.Source.QQ, name)),
                "installed app can be paired with a remembered chat alias");
        try {
            AppAgenda.read("查一下班群的作业和飞书的会议", known, Map.of(DINGTALK, "班群", FEISHU, "飞书"));
            throw new AssertionError("same label assigned to a group and an app is ambiguous");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("多个来源"), "conflict is reported before query compilation");
        }
    }

    private static void verifyModel() throws Exception {
        var request = read("查一下钉钉过去两周的审批和报销，以及 QQ 本周的作业");
        String app = "{\"kinds\":[],\"sources\":[],\"keywords\":[\"审批\",\"报销\"],\"status\":\"ALL\",\"period\":\"RANGE\",\"dateBy\":\"RECEIVED\","
                + "\"from\":\"2026-11-17\",\"through\":\"2026-11-30\"}";
        String qq = "{\"kinds\":[\"HOMEWORK\"],\"sources\":[\"QQ\"],\"keywords\":[],\"status\":\"OPEN\",\"period\":\"THIS_WEEK\",\"dateBy\":\"DEADLINE\"}";
        var query = request.model("fixture", TODAY, SNAPSHOT.memory(), payload -> {
            var input = new JSONObject(payload.getJSONArray("messages").getJSONObject(1).getString("content"));
            var sets = input.getJSONArray("sets");
            require(sets.length() == 2 && sets.getJSONObject(0).getString("platform").equals("APP")
                    && sets.getJSONObject(1).getString("platform").equals("QQ") && !input.toString().contains(DINGTALK)
                    && !input.toString().contains("钉钉"), "model receives filters and platform bound by the app");
            return "{\"anyOf\":[" + app + "," + qq + "]}";
        });
        require(query.alternatives().get(0).target().key().equals(AgendaSource.applicationKey(DINGTALK))
                && query.alternatives().get(1).sources().equals(Set.of(ItemRules.Source.QQ)), "model cannot choose sources");
        for (var invalid : List.of("{\"anyOf\":[" + app + "]}", "{\"anyOf\":[" + app + "," + qq.replace("QQ", "APP") + "]}")) {
            try {
                request.model("fixture", TODAY, SNAPSHOT.memory(), ignored -> invalid);
                throw new AssertionError("bad model response should be rejected");
            } catch (IllegalArgumentException expected) { }
        }
    }

    private static AppAgenda.Request read(String text) { return AppAgenda.read(text, SNAPSHOT, APPS); }

    private static AgendaQuery.Fact fact(long id, Intake.Kind kind, LocalDate due, boolean done, AgendaQuery.Origin... origins) {
        var types = java.util.Arrays.stream(origins).map(AgendaQuery.Origin::source).collect(java.util.stream.Collectors.toSet());
        var item = new ItemRules.Facts(kind, "检查事项", "", types, due);
        return new AgendaQuery.Fact(id, item, "检查事项", List.of(origins), null, null, done, false, false, false);
    }

    private static long at(int day) { return TODAY.plusDays(day).atTime(12, 0).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void require(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
