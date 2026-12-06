package app.easyddl.core;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class AppAgendaCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final String PRIMARY = "fixture.notices.approval";
    private static final String OTHER = "fixture.notices.other";
    private static final Map<String, String> APPS = Map.of(PRIMARY, "钉钉", OTHER, "飞书");

    public static void main(String[] args) throws Exception {
        var recent = local("钉钉最近有哪些审批");
        require(recent.usesApplicationTargets() && recent.target().key().equals(AgendaSource.applicationKey(PRIMARY)),
                "application target uses the exact platform identity");
        require(recent.dateBy() == AgendaQuery.DateBy.RECEIVED && recent.status() == AgendaQuery.Status.ALL
                && recent.period() == AgendaQuery.Period.LAST_7_DAYS, "recent includes completed notices and uses receipt date");
        require(recent.equals(local("查一下钉钉最近的审批"))
                && recent.equals(local("最近钉钉的审批有哪些？")), "alternative phrasings compile to the same filter");
        require(local("查一下钉钉的审批").keywords().equals(List.of("审批")), "application possessive queries");
        require(local("查一下钉钉的「采购和报销通知」").keywords().equals(List.of("采购和报销通知")), "quotes preserve the literal topic");
        require(local("钉钉最近有什么通知？").keywords().isEmpty(), "generic notices need no keyword");
        require(local("查看钉钉的全部通知").keywords().isEmpty(), "all notices need no keyword");
        require(local("钉钉本周有哪些截止的事项").dateBy() == AgendaQuery.DateBy.DEADLINE, "explicit deadline");
        require(AppAgenda.read("汇入钉钉的审批通知", APPS) == null, "intake instructions continue to the intake planner");
        var yesterday = AgendaQuery.followUp("昨天呢", recent);
        require(yesterday.target().equals(recent.target()) && yesterday.dateBy() == AgendaQuery.DateBy.RECEIVED,
                "date follow-up preserves app scope and receipt basis");
        require(AgendaQuery.stored(recent.json().toString()).equals(recent), "stored result can be reopened");

        var actual = fact(1, true, origin(PRIMARY, "报销审批", -1), origin(OTHER, "培训课程", 0));
        var other = fact(2, false, origin(PRIMARY, "系统通知", 0), origin(OTHER, "报销审批", 0));
        var old = fact(3, false, origin(PRIMARY, "旧审批", -10), origin(PRIMARY, "系统通知", 0));
        var repeated = fact(4, false, origin(PRIMARY, "旧审批", -10), origin(PRIMARY, "新审批", 0));
        require(recent.find(List.of(actual, other, old, repeated), at(0), ZONE).equals(List.of(actual, repeated)),
                "topic and date must both be supported by the selected app's same notification");
        require(yesterday.find(List.of(actual, repeated), at(0), ZONE).equals(List.of(actual)), "follow-up uses matching receipt day");
        require(recent.find(List.of(fact(5, false, new AgendaQuery.Origin(ItemRules.Source.APP, "钉钉", at(0),
                Map.of(), "审批"))), at(0), ZONE).isEmpty(), "display name alone cannot prove an application");

        try {
            AppAgenda.read("钉钉最近有哪些审批", Map.of(PRIMARY, "钉钉", OTHER, "钉钉"));
            throw new AssertionError("ambiguous app name was accepted");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("同名应用"), "ambiguous name explains the alternatives");
        }
        var byId = AppAgenda.read("查一下 " + PRIMARY + " 的审批", Map.of(PRIMARY, "钉钉", OTHER, "钉钉"));
        require(byId.local().target().equals(recent.target()), "exact identity resolves duplicate labels");
        require(AppAgenda.read("查一下 " + PRIMARY + " 的审批", Map.of(PRIMARY, PRIMARY)) != null, "identity and label may be equal");

        var compound = AppAgenda.read("钉钉最近有哪些审批和报销", APPS);
        var modeled = compound.model("test", TODAY, InstructionMemory.empty(), request -> {
            String text = request.toString();
            require(text.contains("审批和报销") && !text.contains(PRIMARY) && !text.contains("报销审批"), "model sees request only");
            return "{\"kinds\":[],\"sources\":[],\"keywords\":[\"审批\",\"报销\"],\"status\":\"ALL\",\"period\":\"LAST_7_DAYS\",\"dateBy\":\"RECEIVED\"}";
        });
        var separate = fact(6, false, origin(PRIMARY, "报销", 0), origin(PRIMARY, "审批", 0));
        require(modeled.find(List.of(actual, other, separate), at(0), ZONE).equals(List.of(actual)),
                "modeled filters still inspect the same target notification");
        System.out.println("PASS application identity, notice dates and originals, query follow-up, model scope");
    }

    private static AgendaQuery local(String phrase) { return AppAgenda.read(phrase, APPS).local(); }

    private static AgendaQuery.Origin origin(String app, String text, int day) {
        return new AgendaQuery.Origin(ItemRules.Source.APP, "same label", at(day),
                Map.of(AgendaSource.applicationKey(app), at(day)), text);
    }

    private static AgendaQuery.Fact fact(long id, boolean done, AgendaQuery.Origin... origins) {
        var item = new ItemRules.Facts(Intake.Kind.OTHER, "审批", "", Set.of(ItemRules.Source.APP), null);
        return new AgendaQuery.Fact(id, item, "审批", List.of(origins), null, null, done, false, false, false);
    }

    private static long at(int day) { return TODAY.plusDays(day).atTime(12, 0).atZone(ZONE).toInstant().toEpochMilli(); }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
