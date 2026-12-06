package app.easyddl.windows;

import app.easyddl.core.InstructionPlan;
import app.easyddl.core.Intake;
import app.easyddl.core.UcasLecturePortal;
import org.json.JSONObject;

import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;

public final class HarnessWorkspaceCases {
    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("easyddl-assistant-cases-");
        try {
            var zone = ZoneId.of("Asia/Shanghai");
            var inbox = new DesktopInbox(root.resolve("inbox.properties"), zone);
            var plan = InstructionPlan.local("汇入微信群「实验课程」的作业", inbox.ruleSnapshot());
            require(inbox.applyPlan(plan, plan.prepare()), "configure an exact chat scope");
            var route = inbox.rule().chatRoutes(Intake.Source.WECHAT).getFirst();
            long received = LocalDateTime.of(2026, 12, 4, 10, 0).atZone(zone).toInstant().toEpochMilli();
            String original = "实验三作业\n电子版请于12月15日前发送至课程邮箱。\n仅本地查看：fixture@example.test";
            var saved = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.WECHAT, "实验课程", original, received,
                    Intake.Kind.HOMEWORK, false, "fixture-homework").withChatRoute(route));
            require(saved.id() > 0, "capture an assignment with a date-only cutoff");

            var workspace = new HarnessWorkspace(inbox, zone, "请补查微信群「实验课程」的作业");
            var tools = workspace.tools();
            var lectures = tools.stream().filter(tool -> tool.name().equals(UcasLecturePortal.TOOL_NAME)).findFirst().orElseThrow();
            var lectureRequest = lectures.run(new JSONObject().put("series", "science_iii").put("importItems", true)).proposal().edit();
            require(lectureRequest instanceof UcasLecturePortal.Request requestForLecture && !requestForLecture.checkSchedule()
                            && !requestForLecture.importItems() && requestForLecture.label().equals("科沿三讲座"),
                    "Agent selects an official lookup with no timetable read or item change by default");
            require(tools.stream().noneMatch(tool -> tool.name().equals("scan_chat")), "the model cannot execute a scan");
            var detail = tools.stream().filter(tool -> tool.name().equals("read_item")).findFirst().orElseThrow();
            var summary = detail.run(new JSONObject().put("id", saved.id())).observation();
            require(summary.optString("day").equals("2026-12-15") && summary.isNull("due")
                    && !summary.toString().contains("fixture@example.test") && !summary.has("link"),
                    "the model sees the recovered due day and a summary with no original message or links");
            var check = tools.stream().filter(tool -> tool.name().equals("propose_chat_check")).findFirst().orElseThrow();
            var request = new JSONObject().put("source", "微信").put("group", "实验课程");
            var proposal = check.run(request).proposal();
            require(proposal != null && proposal.edit().equals(route)
                            && !Files.exists(ChatHistory.historyFile(root, Intake.Source.WECHAT)),
                    "an exact scan proposal does not change scan state or launch a client");
            String missed = "查找10月17日微信群布置的马克思主义原理论文，之前没有汇入";
            require(HarnessWorkspace.missingDatedChatNotice(missed) == Intake.Source.WECHAT, "a dated missing notice has a recovery source");
            var recovery = new HarnessWorkspace(inbox, zone, missed).tools().stream()
                    .filter(tool -> tool.name().equals("propose_chat_check")).findFirst().orElseThrow();
            require(recovery.run(new JSONObject().put("source", "微信")).proposal().edit().equals(route),
                    "a dated missed paper can be proposed for confirmation without a magic keyword");
            require(HarnessWorkspace.missingDatedChatNotice("只查看微信10月17日的扫描覆盖") == null,
                    "a coverage question does not request a history scan");
            var unauthorized = new HarnessWorkspace(inbox, zone, "不要补查微信，只查看覆盖");
            var denied = unauthorized.tools().stream().filter(tool -> tool.name().equals("propose_chat_check")).findFirst().orElseThrow();
            try {
                denied.run(request);
                throw new AssertionError("a negated request must not open a scan confirmation");
            } catch (IllegalArgumentException expected) { }
            var coverage = tools.stream().filter(tool -> tool.name().equals("intake_coverage")).findFirst().orElseThrow();
            require(coverage.run(new JSONObject()).observation().getJSONArray("sources").length() == 3,
                    "coverage includes UCAS, WeChat and QQ");
            var rules = tools.stream().filter(tool -> tool.name().equals("propose_rule_plan")).findFirst().orElseThrow();
            var beforeRules = inbox.ruleSnapshot();
            require(rules.run(new JSONObject()).proposal() != null && inbox.ruleSnapshot().equals(beforeRules),
                    "a broad rule proposal hands off to a preview without changing the saved rules");
            require(tools.stream().noneMatch(tool -> tool.name().equals("request_reasoning_effort"))
                    && !AgentEffort.depthRequested("不要深入排查"),
                    "ordinary or explicitly declined requests do not offer an effort change");
            var depth = new HarnessWorkspace(inbox, zone, "请深入排查为什么作业没有汇入");
            var effort = depth.tools().stream().filter(tool -> tool.name().equals("request_reasoning_effort")).findFirst().orElseThrow();
            for (var level : AgentEffort.values()) {
                require(effort.run(new JSONObject().put("effort", level.parameter())).proposal().edit() == level,
                        "each supported effort is offered only as a proposal");
            }
            System.out.println("PASS Agent summaries, rule planning, coverage and confirmation-only actions");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
