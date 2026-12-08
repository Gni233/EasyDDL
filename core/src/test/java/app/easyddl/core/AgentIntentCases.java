package app.easyddl.core;

import app.easyddl.core.harness.Tool;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** The Agent may only turn the user's own words into a change proposal. */
public final class AgentIntentCases {
    public static void main(String[] args) throws Exception {
        deadlineCue();
        itemActionCue();
        ruleCue();
        appearanceCue();
        aestheticGuardrails();
        System.out.println("PASS Agent proposals require an explicit request and stay inside the aesthetic guardrails");
    }

    private static void deadlineCue() {
        check(DeadlineFollowUp.requested("帮我把它的截止时间改到周五"), "an explicit deadline change is accepted");
        check(DeadlineFollowUp.requested("改到明晚十点"), "a concrete new time is accepted");
        check(DeadlineFollowUp.requested("把截止时间调到明天晚上八点"), "colloquial 调到 is accepted");
        check(DeadlineFollowUp.requested("推到周五"), "colloquial 推到 is accepted");
        check(DeadlineFollowUp.requested("推至下周"), "colloquial 推至 is accepted");
        check(DeadlineFollowUp.requested("改去周日"), "colloquial 改去 is accepted");
        check(DeadlineFollowUp.requested("顺手延到周日"), "a rolling extension is accepted");
        check(DeadlineFollowUp.requested("延期到下周"), "a postponement is accepted");
        check(DeadlineFollowUp.requested("顺延到周一"), "a rolling extension is accepted");
        check(DeadlineFollowUp.requested("恢复来源时间"), "restoring the source deadline is accepted");
        check(!DeadlineFollowUp.requested("这周有什么作业？"), "a read-only query is not a deadline change");
        check(!DeadlineFollowUp.requested("它改到几号了"), "an interrogative about the new date is not a change");
        check(!DeadlineFollowUp.requested("截止时间改了吗"), "asking whether it changed is not a change");
        check(!DeadlineFollowUp.requested("上次改过的作业有哪些"), "a past-tense query is not a change");
        check(!DeadlineFollowUp.requested("它什么时候截止"), "asking about a deadline is not a change");
        check(!DeadlineFollowUp.requested("截止时间是什么"), "asking for the value is not a change");
    }

    private static void itemActionCue() {
        check(action("给这条提前两小时提醒") == AgendaItemAction.Type.REMINDER, "an explicit reminder is accepted");
        check(action("提前30分钟提醒") == AgendaItemAction.Type.REMINDER, "a numeric reminder is accepted");
        check(action("关闭提醒") == AgendaItemAction.Type.REMINDER, "turning reminders off is accepted");
        check(action("恢复默认提醒") == AgendaItemAction.Type.REMINDER, "restoring the default reminder is accepted");
        check(action("把这条标记为已处理") == AgendaItemAction.Type.STATUS, "an explicit status change is accepted");
        check(action("标为完成") == AgendaItemAction.Type.STATUS, "marking an item complete is accepted");
        check(action("恢复为待办") == AgendaItemAction.Type.STATUS, "restoring an item is accepted");
        check(action("归到已处理") == AgendaItemAction.Type.STATUS, "moving an item to handled is accepted");
        check(action("这周有什么作业？") == null, "a read-only query is not an item action");
        check(action("查看提醒记录") == null, "viewing reminders is not a reminder change");
    }

    private static void ruleCue() {
        check(InstructionPlan.requestsRulePlan("所有作业提前两小时提醒"), "a reminder rule is accepted");
        check(InstructionPlan.requestsRulePlan("把作业标题改成学科:章次"), "a title rule is accepted");
        check(!InstructionPlan.requestsRulePlan("这周有什么作业"), "a read-only query is not a rule");
        check(!InstructionPlan.requestsRulePlan("请补查微信群「实验课程」的作业"), "a one-off backfill is not a persistent rule");
    }

    private static void appearanceCue() throws Exception {
        check(CustomAppearance.requested("把界面字号调大一些"), "an explicit restyle is accepted");
        check(!CustomAppearance.requested("这周有什么作业？"), "a read-only query is not a restyle");
        var directory = Files.createTempDirectory("easyddl-agent-intent-");
        try {
            var denied = InterfaceStyle.tool(directory, PaperColors.LIGHT, "这周有什么作业？");
            try {
                denied.run(new JSONObject().put("text", 110));
                throw new AssertionError("a read-only query must not produce an appearance proposal");
            } catch (IllegalArgumentException expected) { }
            var allowed = InterfaceStyle.tool(directory, PaperColors.LIGHT, "把界面字号调大一些");
            check(allowed.run(new JSONObject().put("text", 110)).proposal() != null,
                    "an explicit restyle still proposes a preview");
        } finally {
            Files.deleteIfExists(directory);
        }
    }

    private static void aestheticGuardrails() throws Exception {
        var directory = Files.createTempDirectory("easyddl-appearance-guard-");
        try {
            var restyle = InterfaceStyle.tool(directory, PaperColors.LIGHT, "把界面整体调得舒服一些");
            var comfortable = (InterfaceStyle.Change) restyle.run(new JSONObject("""
                    {"spacing":92,"corners":120,"width":640,"timeline":"below","listShare":30,"dock":"left"}
                    """)).proposal().edit();
            check(comfortable.after().spacing() == 92 && comfortable.after().corners() == 120
                            && comfortable.after().readingWidth(720) == 640,
                    "density, spacing, corners, reading width, timeline and layout stay allowed");

            denied(restyle, "{\"sources\":\"hidden\"}", "来源");
            denied(restyle, "{\"primaryAction\":\"删除\"}", "主操作");
            denied(restyle, "{\"statusLabel\":\"已完成\"}", "状态文案");
            denied(restyle, "{\"nearestPriority\":false}", "最近截止");
            denied(restyle, "{\"urgentText\":\"#00FF00\"}", "语义色");
            denied(restyle, "{\"touchTarget\":40}", "48dp");
            denied(restyle, "{\"script\":\"run\"}", "无法识别");
            denied(restyle, "{\"text\":90}", "100%");
            denied(restyle, "{\"timeline\":\"hidden\"}", "隐藏时间轴");

            var hidden = InterfaceStyle.tool(directory, PaperColors.LIGHT, "把时间轴隐藏起来");
            check(hidden.run(new JSONObject().put("timeline", "hidden")).proposal() != null,
                    "hiding the timeline is allowed only when the user asks for it");

            var recolor = InterfaceStyle.tool(directory, PaperColors.LIGHT, "把界面配色换成清爽的蓝色");
            var colored = (InterfaceStyle.Change) recolor.run(new JSONObject("""
                    {"colors":{"paper":"#F7F7F7","primary":"#1E4FD3","secondary":"#DCE6FF"}}
                    """)).proposal().edit();
            check(colored.notes().stream().anyMatch(note -> note.contains("对比度")),
                    "colour auto-correction is explained in the preview");
            InterfaceStyle.ensureReadable(colored.after().palette(PaperColors.LIGHT));

            try {
                InterfaceStyle.ensureReadable(unreadablePalette());
                throw new AssertionError("a palette whose body copies the paper colour must be refused");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("对比度"), "contrast refusal names the failed role");
            }
            try {
                InterfaceStyle.ensureReadable(greenUrgentPalette());
                throw new AssertionError("an overdue deadline must never borrow the completion green");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("绿色"), "urgent semantics keep their own colour");
            }

            new InterfaceStyle(null, 90, 100, 100, 0, true, "above", "list-left", 25, "center").save(directory);
            var legacy = InterfaceStyle.read(directory);
            check(legacy.text() == 90, "an existing 90% style still loads");
            var adjusted = InterfaceStyle.propose(new JSONObject().put("spacing", 105), legacy,
                    PaperColors.LIGHT, false, "把界面间距调大一些");
            check(adjusted.after().text() == 90, "a partial proposal never silently rewrites the old font size");
            check(adjusted.notes().stream().anyMatch(note -> note.contains("保留现有字号")),
                    "the preview explains that the legacy font size is preserved");

            var fields = Arrays.stream(InterfaceStyle.class.getRecordComponents())
                    .map(java.lang.reflect.RecordComponent::getName).toList();
            check(fields.equals(List.of("colors", "text", "spacing", "corners", "width", "motion", "timeline", "panes",
                            "listShare", "dock")),
                    "the style contract has no channel for sources, copy, priority, semantic colors or touch targets");
            check(VisualMetrics.MIN_TOUCH_TARGET_DP >= 48, "the shared touch target baseline stays at 48dp");
            InterfaceStyle.ensureReadable(PaperColors.LIGHT);
            InterfaceStyle.ensureReadable(PaperColors.DARK);
            InterfaceStyle.ensureReadable(PaperColors.LIME);
        } finally {
            Files.deleteIfExists(directory.resolve("interface-style.json"));
            Files.deleteIfExists(directory.resolve("appearance-colors.txt"));
            Files.deleteIfExists(directory);
        }
    }

    private static void denied(Tool tool, String arguments, String expected) {
        try {
            tool.run(new JSONObject(arguments));
            throw new AssertionError("must refuse " + arguments);
        } catch (IllegalArgumentException refusal) {
            check(refusal.getMessage() != null && refusal.getMessage().contains(expected),
                    "explain refusal with " + expected + ", got " + refusal.getMessage());
        } catch (Exception unexpected) {
            throw new AssertionError("unexpected failure for " + arguments, unexpected);
        }
    }

    private static PaperColors.Palette unreadablePalette() {
        var light = PaperColors.LIGHT;
        return new PaperColors.Palette(light.paper(), light.surface(), light.rail(), light.panel(), light.selected(),
                light.edge(), light.axis(), light.past(), light.pastText(), light.ink(), light.paper(),
                light.muted(), light.accent(), light.accentText(), light.onAccent(), light.ochre(), light.green(),
                light.teal(), light.mauve(), light.urgentSurface(), light.urgentText(), light.urgentMark(),
                light.futureMark(), light.futureOutline(), light.completedMark(), light.undatedMark());
    }

    private static PaperColors.Palette greenUrgentPalette() {
        var light = PaperColors.LIGHT;
        return new PaperColors.Palette(light.paper(), light.surface(), light.rail(), light.panel(), light.selected(),
                light.edge(), light.axis(), light.past(), light.pastText(), light.ink(), light.body(),
                light.muted(), light.accent(), light.accentText(), light.onAccent(), light.ochre(), light.green(),
                light.teal(), light.mauve(), light.urgentSurface(), light.green(), light.urgentMark(),
                light.futureMark(), light.futureOutline(), light.completedMark(), light.undatedMark());
    }

    private static AgendaItemAction.Type action(String text) {
        try {
            var action = AgendaItemAction.read(text, true);
            return action == null ? null : action.type();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
