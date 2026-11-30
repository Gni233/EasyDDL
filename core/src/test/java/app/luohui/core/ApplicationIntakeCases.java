package app.luohui.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ApplicationIntakeCases {
    public static void main(String[] args) throws Exception {
        String approval = "帮我留意钉钉里的采购审批，排除转发";
        String meeting = "飞书有新的项目例会就收进来";
        String homework = "QQ 群「飞书程序设计」发的新作业也一起收进来";
        String text = approval + "，" + meeting + "，" + homework;
        var input = ApplicationIntake.input(text, List.of("钉钉", "飞书", "com.fixture.unrelated", "未提及的本机应用"));
        require(input != null && input.needsRouting(AppNotice.requests(text)), "free-form request needs model routing");
        verifyLocal(input);
        var planned = input.model("fixture", request -> {
            var payload = new JSONObject(request.getJSONArray("messages").getJSONObject(1).getString("content"));
            require(payload.getString("instruction").equals(text) && payload.getJSONArray("candidates").length() == 3
                    && !payload.toString().contains("com.fixture.unrelated") && !payload.toString().contains("未提及的本机应用"),
                    "only quoted user mentions reach the routing model");
            return response(approval, meeting, homework);
        });
        require(planned.get(0).name().equals("钉钉") && planned.get(0).filters().contains("排除转发")
                        && planned.get(1).name().equals("飞书") && planned.get(2).dedicated(),
                "routes keep each application and its original scope separate");
        var before = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var drafts = List.of(new AppNotice.Draft("first.package", "钉钉", planned.get(0).filters(), null),
                new AppNotice.Draft("second.package", "飞书", planned.get(1).filters(), null));
        var combined = AppNotice.combined(planned, drafts, before, null, draft -> draft.identity().equals("first.package")
                ? new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of(), List.of("转发"), List.of("采购审批"))
                : new Intake.Scope(EnumSet.of(Intake.Kind.SCHEDULE), List.of("项目")));
        require(combined.apps().size() == 2 && combined.apps().get(0).after().scope().excludedKeywords().equals(List.of("转发"))
                && combined.plan().prepare(true).rule().chatRoutes(Intake.Source.QQ, "飞书程序设计").stream().anyMatch(route ->
                    route.groups(Intake.Source.QQ).contains("飞书程序设计") && route.kinds().equals(Set.of(Intake.Kind.HOMEWORK))),
                "validated spans feed the existing confirmed intake planner");

        reject(input, response(approval, meeting));
        reject(input, response("帮我留意钉钉里的采购审批", meeting, homework));
        reject(input, response(approval + "，" + meeting, meeting, homework));
        reject(input, response("帮我留意其他应用的采购审批", meeting, homework));
        require(input.model("fixture", request -> "{\"routes\":[]}").isEmpty(), "unsupported intent falls back to existing routing");

        String normal = "汇入钉钉的审批通知，飞书的会议提醒";
        require(!ApplicationIntake.input(normal, List.of("钉钉", "飞书")).needsRouting(AppNotice.requests(normal)),
                "an exact local plan avoids an extra model request");
        String partial = "汇入钉钉的审批通知，飞书有新的项目会议就收进来";
        require(ApplicationIntake.input(partial, List.of("钉钉", "飞书")).needsRouting(AppNotice.requests(partial)),
                "a partial local plan must not discard the second source");
        require(ApplicationIntake.input(partial, List.of("钉钉", "飞书")).local().size() == 2,
                "a recognized first scope can be combined with a free-form second scope locally");
        require(ApplicationIntake.input("查看钉钉以前汇入的审批还有哪些", List.of("钉钉")) == null
                && ApplicationIntake.input("帮我停止汇入钉钉的审批", List.of("钉钉")) == null
                && ApplicationIntake.input("跟进 MyAppPro 的通知", List.of("MyApp")) == null,
                "queries, stopping and approximate application names stay on the existing path");

        String calendar = "https://calendar.example.org/team.ics?token=local-only";
        var withAddress = ApplicationIntake.input("帮我留意钉钉的采购审批，日历 " + calendar, List.of("钉钉"));
        var addressPlan = withAddress.model("fixture", request -> {
            require(!request.toString().contains("local-only") && !request.toString().contains("calendar.example.org"), "addresses are kept local");
            return response("帮我留意钉钉的采购审批", "日历 【链接1】");
        });
        require(AppNotice.dedicatedInstruction(addressPlan).contains(calendar), "a validated connector restores its own local address");
        System.out.println("PASS routed application spans, source and qualifier coverage, local identity, link masking and merged intake preview");
    }

    private static void verifyLocal(ApplicationIntake.Input input) {
        var local = input.local();
        require(local.size() == 3 && local.get(0).name().equals("钉钉") && local.get(1).name().equals("飞书")
                && local.get(2).dedicated(), "natural notification requests can be fully segmented without a model");
        var before = new InstructionPlan.Snapshot(Intake.interpret("汇入微信的资料", Intake.Rule.defaults()), List.of(), List.of(),
                ItemRules.empty(), InstructionMemory.empty());
        var approval = new AppNotice.Draft("approval", "钉钉", local.get(0).filters(), null);
        var meeting = new AppNotice.Draft("meetings", "飞书", local.get(1).filters(), null);
        var combined = AppNotice.localCombined(AppNotice.dedicatedInstruction(local), before, List.of(approval, meeting));
        var approvalScope = combined.apps().get(0).after().scope();
        var meetingScope = combined.apps().get(1).after().scope();
        require(approvalScope.topicKeywords().equals(List.of("采购审批")) && approvalScope.excludedKeywords().equals(List.of("转发"))
                && meetingScope.kinds().equals(Set.of(Intake.Kind.SCHEDULE)) && meetingScope.keywords().equals(List.of("项目例会")),
                "local fallback retains literal topics, category and exclusion words");
        require(new AppNotice.Draft("approval", "钉钉", "采购审批，排除转发", null).local().equals(approvalScope),
                "directly named applications can keep the same topic and exclusions without a model");
        var updated = combined.plan().prepare(true).rule();
        require(updated.chatRoutes(Intake.Source.QQ, "飞书程序设计").stream().anyMatch(route ->
                route.groups(Intake.Source.QQ).contains("飞书程序设计") && route.kinds().equals(Set.of(Intake.Kind.HOMEWORK)))
                && updated.forSource(Intake.Source.WECHAT).equals(before.intake().forSource(Intake.Source.WECHAT)),
                "local fallback also retains named group and other source scope");
        for (String uncertain : List.of("帮我留意钉钉里的设备审批，飞书里需要负责人确认的会议也一起收进来",
                "帮我留意钉钉的采购审批，QQ 只收第八次作业", "留意钉钉的审批和会议", "帮我留意钉钉的采购审批排除历史审批",
                "帮我留意钉钉的审批，另外火鸟出新会议也跟进")) {
            var unresolved = ApplicationIntake.input(uncertain, List.of("钉钉", "飞书"));
            require(unresolved != null && unresolved.local().isEmpty(), "unclear constraints cannot produce a partial local intake");
        }
    }

    private static String response(String... parts) throws Exception {
        var routes = new JSONArray();
        for (int index = 0; index < parts.length; index++) routes.put(new JSONObject().put("source", index + 1).put("text", parts[index]));
        return new JSONObject().put("routes", routes).toString();
    }

    private static void reject(ApplicationIntake.Input input, String answer) throws Exception {
        try { input.model("fixture", ignored -> answer); }
        catch (IllegalArgumentException invalid) { return; }
        throw new AssertionError("unattributed or incomplete model result must be rejected");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
