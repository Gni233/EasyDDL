package app.easyddl.windows;

import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.Intake;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CourseReceiptIdentityCases {
    private static final CourseLinks.Provider PROVIDER = CourseLinks.Provider.UCAS;
    private static final String LIST = "https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=543&clazzId=7";
    private static final String WORK = LIST.replace("/worklist?", "/task?") + "&workId=102&answerId=";
    private static final String PLACEHOLDER = WORK + "0";
    private static final String FIRST = WORK + "41";
    private static final String SECOND = WORK + "42";

    public static void main(String[] args) throws Exception {
        long now = System.currentTimeMillis() - 2_000;
        var unknown = inbox();
        long placeholder = capture(unknown, PLACEHOLDER, "占位事项", now);
        var submitted = page(now + 1, new JSONArray(), new JSONArray().put(row(FIRST, "已提交")).put(row(SECOND, "已提交")),
                new JSONArray().put(FIRST).put(SECOND), new JSONArray().put(FIRST).put(SECOND));
        reconcile(unknown, submitted, now + 1);
        require(!unknown.item(placeholder).submitted() && !unknown.item(placeholder).done()
                        && ChaoxingConnect.assignmentReceipt(PLACEHOLDER, submitted, now + 1) == null,
                "a routine or targeted scan leaves the old item active when two exact answers are completed");

        var formal = inbox();
        long first = capture(formal, FIRST, "第一份答卷", now);
        long second = capture(formal, SECOND, "第二份答卷", now);
        require(first != second, "both formal items exist independently");
        reconcile(formal, submitted, now + 1);
        require(formal.item(first).submitted() && formal.item(second).submitted(), "both exact receipts are applied");

        var mixed = page(now + 2, new JSONArray().put(row(FIRST, "待重做")),
                new JSONArray().put(row(SECOND, "已提交")).put(row(PLACEHOLDER, "已提交")),
                new JSONArray().put(SECOND).put(PLACEHOLDER), new JSONArray().put(SECOND));
        reconcile(formal, mixed, now + 2);
        require(!formal.item(first).submitted() && !formal.item(first).done() && formal.item(second).submitted(),
                "an ambiguous completion cannot veto rework of the exact answer or reopen its neighbor");
        var receipt = ChaoxingConnect.assignmentReceipt(FIRST, mixed, now + 2);
        require(new CourseChecks.Receipt(CourseChecks.Status.RETRY, now + 2).equals(receipt), "targeted recheck agrees with the routine scan");
        System.out.println("PASS routine and targeted course scans keep newly issued answers separate");
    }

    private static DesktopInbox inbox() throws Exception {
        var file = Files.createTempDirectory("scan-answers-").resolve("inbox.properties");
        var inbox = new DesktopInbox(file, ZoneId.systemDefault());
        var plan = InstructionPlan.local("汇入国科大在线作业", inbox.ruleSnapshot());
        require(inbox.applyPlan(plan, plan.prepare()), "enable the official course source");
        return inbox;
    }

    private static long capture(DesktopInbox inbox, String address, String title, long time) throws Exception {
        var course = new DesktopInbox.CourseWork("chaoxing:work:" + address, title, title, "待提交", "", address);
        return inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.CHAOXING, "程序设计",
                "【程序设计】" + title + "\n待提交\n" + address, time, Intake.Kind.HOMEWORK, false, address, course)).id();
    }

    private static JSONObject page(long now, JSONArray open, JSONArray closed, JSONArray reported, JSONArray explicit) {
        return new JSONObject().put("page", LIST).put("course", "程序设计").put("capturedAt", now)
                .put("inspected", open.length() + closed.length()).put("rows", open).put("closedRows", closed)
                .put("completed", reported).put("explicitCompleted", explicit).put("pendingConflicts", new JSONArray());
    }

    private static JSONObject row(String address, String status) {
        return new JSONObject().put("url", address).put("status", status).put("title", "作业");
    }

    private static void reconcile(DesktopInbox inbox, JSONObject page, long now) throws Exception {
        var scan = ChaoxingConnect.scan(List.of(page), false, false, now);
        require(scan.covered() && !scan.partial() && scan.backfill() != null, "read the complete class list");
        inbox.reconcileCourse(scan, PROVIDER, Set.of(), false, now);
        inbox.recordCourseChecks(PROVIDER, scan.backfill(), now);
    }

    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
