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
            var ruleWorkspace = new HarnessWorkspace(inbox, zone, "所有作业提前两小时提醒");
            var rules = ruleWorkspace.tools().stream().filter(tool -> tool.name().equals("propose_rule_plan")).findFirst().orElseThrow();
            var beforeRules = inbox.ruleSnapshot();
            require(rules.run(new JSONObject()).proposal() != null && inbox.ruleSnapshot().equals(beforeRules),
                    "a broad rule proposal hands off to a preview without changing the saved rules");
            readOnlyInstructionsProduceNoProposals(inbox, zone, saved.id());
            statedInstructionsStillPropose(inbox, zone, saved.id());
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

    private static void readOnlyInstructionsProduceNoProposals(DesktopInbox inbox, ZoneId zone, long id) {
        var tools = new HarnessWorkspace(inbox, zone, "这周有什么作业？").tools();
        denied(tools, "propose_deadline", new JSONObject().put("id", id).put("date", "2026-12-20"));
        denied(tools, "propose_status", new JSONObject().put("id", id).put("done", true));
        denied(tools, "propose_reminder", new JSONObject().put("id", id).put("minutes", 60));
        denied(tools, "propose_rule_plan", new JSONObject());
        denied(tools, "compose_interface", new JSONObject().put("text", 110));
    }

    private static void statedInstructionsStillPropose(DesktopInbox inbox, ZoneId zone, long id) throws Exception {
        require(tool(new HarnessWorkspace(inbox, zone, "帮我把它的截止时间改到12月20日"), "propose_deadline")
                        .run(new JSONObject().put("id", id).put("date", "2026-12-20")).proposal() != null,
                "an explicit deadline request still proposes");
        require(tool(new HarnessWorkspace(inbox, zone, "把这条标记为已处理"), "propose_status")
                        .run(new JSONObject().put("id", id).put("done", true)).proposal() != null,
                "an explicit status request still proposes");
        require(tool(new HarnessWorkspace(inbox, zone, "所有作业提前两小时提醒"), "propose_rule_plan")
                        .run(new JSONObject()).proposal() != null,
                "an explicit rule request still proposes");
        require(tool(new HarnessWorkspace(inbox, zone, "把界面字号调大一些"), "compose_interface")
                        .run(new JSONObject().put("text", 110)).proposal() != null,
                "an explicit appearance request still proposes");
        appearanceGuardrails(inbox, zone);

        // The reminder action intentionally rejects past deadlines. Keep this
        // eligibility fixture future-dated without changing the historical parser case.
        var now = java.time.ZonedDateTime.now(zone);
        var day = now.toLocalDate().plusDays(10);
        long received = now.toInstant().toEpochMilli();
        String deadline = "%d年%d月%d日 20:00".formatted(day.getYear(), day.getMonthValue(), day.getDayOfMonth());
        var route = inbox.rule().chatRoutes(Intake.Source.WECHAT).getFirst();
        var clock = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.WECHAT, "实验课程",
                "实验四作业\n请于" + deadline + "前提交。", received, Intake.Kind.HOMEWORK, false, "fixture-clock").withChatRoute(route));
        var target = inbox.reminderTarget(clock.id(), received);
        require(target != null && target.due() == day.atTime(20, 0).atZone(zone).toInstant().toEpochMilli(),
                "the eligible fixture parses the exact future instant");
        require(tool(new HarnessWorkspace(inbox, zone, "给这条提前两小时提醒"), "propose_reminder")
                        .run(new JSONObject().put("id", clock.id()).put("minutes", 120)).proposal() != null,
                "an explicit reminder request still proposes");
    }

    private static void appearanceGuardrails(DesktopInbox inbox, ZoneId zone) throws Exception {
        var restyle = tool(new HarnessWorkspace(inbox, zone, "把界面调得更紧凑一些"), "compose_interface");
        require(restyle.run(new JSONObject().put("spacing", 90).put("corners", 80)).proposal() != null,
                "density changes still propose a preview");
        deniedTool(restyle, new JSONObject().put("text", 90), "100%");
        deniedTool(restyle, new JSONObject().put("sources", "hidden"), "来源");
        deniedTool(restyle, new JSONObject().put("primaryAction", "删除"), "主操作");
        deniedTool(restyle, new JSONObject().put("statusLabel", "已完成"), "状态文案");
        deniedTool(restyle, new JSONObject().put("nearestPriority", false), "最近截止");
        deniedTool(restyle, new JSONObject().put("urgentText", "#00FF00"), "语义色");
        deniedTool(restyle, new JSONObject().put("touchTarget", 40), "48dp");
        deniedTool(restyle, new JSONObject().put("timeline", "hidden"), "隐藏时间轴");

        var hide = tool(new HarnessWorkspace(inbox, zone, "把时间轴隐藏起来"), "compose_interface");
        require(hide.run(new JSONObject().put("timeline", "hidden")).proposal() != null,
                "hiding the timeline still proposes when the user explicitly asks");

        var recolor = tool(new HarnessWorkspace(inbox, zone, "把界面配色换成清爽的蓝色"), "compose_interface");
        var colored = recolor.run(new JSONObject().put("colors",
                new JSONObject().put("paper", "#F7F7F7").put("primary", "#1E4FD3").put("secondary", "#DCE6FF")))
                .proposal().edit();
        require(colored instanceof app.easyddl.core.InterfaceStyle.Change change
                        && !change.notes().isEmpty(),
                "an Agent colour proposal explains the automatic contrast correction");
    }

    private static void deniedTool(app.easyddl.core.harness.Tool tool, JSONObject arguments, String expected) {
        try {
            tool.run(arguments);
            throw new AssertionError("must refuse " + arguments);
        } catch (IllegalArgumentException refusal) {
            require(refusal.getMessage() != null && refusal.getMessage().contains(expected),
                    "refusal should explain " + expected + ", got " + refusal.getMessage());
        } catch (Exception unexpected) {
            throw new AssertionError("unexpected failure for " + arguments, unexpected);
        }
    }

    private static app.easyddl.core.harness.Tool tool(HarnessWorkspace workspace, String name) {
        return workspace.tools().stream().filter(value -> value.name().equals(name)).findFirst().orElseThrow();
    }

    private static void denied(java.util.List<app.easyddl.core.harness.Tool> tools, String name, JSONObject arguments) {
        var tool = tools.stream().filter(value -> value.name().equals(name)).findFirst().orElseThrow();
        try {
            tool.run(arguments);
            throw new AssertionError(name + " must not propose without the user's own request");
        } catch (IllegalArgumentException expected) { }
        catch (Exception unexpected) { throw new AssertionError(name + " failed unexpectedly", unexpected); }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
