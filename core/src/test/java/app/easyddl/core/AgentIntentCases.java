package app.easyddl.core;

import org.json.JSONObject;

import java.nio.file.Files;

/** The Agent may only turn the user's own words into a change proposal. */
public final class AgentIntentCases {
    public static void main(String[] args) throws Exception {
        deadlineCue();
        itemActionCue();
        ruleCue();
        appearanceCue();
        System.out.println("PASS Agent proposals require an explicit request in the user's own instruction");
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
