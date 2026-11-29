package app.luohui.core;

import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

public final class CourseChecksCases {
    private static final CourseLinks.Provider PROVIDER = CourseLinks.Provider.UCAS;
    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8);
    private static final String WORK = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=543&clazzId=7&workId=102";
    private static final String SIGNED = WORK + "&enc=private-session-signature";
    private static final String OTHER_CLASS = WORK.replace("clazzId=7", "clazzId=8");

    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory("course-checks-");
        long first = Instant.parse("2026-11-29T01:04:00Z").toEpochMilli();
        long later = first + 60_000;
        var known = Set.of(CourseLinks.assignmentKey(WORK));

        CourseChecks.record(data, PROVIDER, known, List.of(row(SIGNED, "待提交", first), row(OTHER_CLASS, "已提交", first)), first, ZONE);
        var check = CourseChecks.detail(data, PROVIDER, WORK.replace("clazzId", "classId"), later, ZONE, CourseChecks.Condition.UNAVAILABLE);
        require(check.receipt().equals(new CourseChecks.Receipt(CourseChecks.Status.PENDING, first)), "pending receipt from the same class");
        require(check.describe(false, true, ZONE).contains("本机已处理")
                && check.describe(false, true, ZONE).contains("2026-11-29 09:04")
                && check.describe(false, true, ZONE).contains("上次未能完整读取"), "readable local state, evidence time, and retry reason");
        require(CourseChecks.detail(data, PROVIDER, OTHER_CLASS, first, ZONE, CourseChecks.Condition.WAITING).receipt() == null,
                "omit unrelated assignments even if a platform row exists");

        var conflicting = CourseBackfill.confirmed(List.of(row(WORK, "已提交", later), row(WORK, "待提交", later)),
                new CourseSubmission(Set.of()), known);
        CourseChecks.record(data, PROVIDER, known, conflicting, later, ZONE);
        require(CourseChecks.detail(data, PROVIDER, WORK, later, ZONE, CourseChecks.Condition.UNAVAILABLE).receipt().equals(check.receipt()),
                "contradictory rows preserve the last verified receipt");

        var verified = CourseBackfill.confirmed(List.of(row(SIGNED, "已提交", later)), new CourseSubmission(known), Set.of());
        CourseChecks.record(data, PROVIDER, known, verified, later, ZONE);
        CourseChecks.record(data, PROVIDER, known, List.of(row(WORK, "待提交", first)), later, ZONE);
        var confirmed = CourseChecks.detail(data, PROVIDER, WORK, later, ZONE, CourseChecks.Condition.WAITING);
        require(confirmed.receipt().equals(new CourseChecks.Receipt(CourseChecks.Status.SUBMITTED, later)), "new confirmed receipt survives stale replay");
        require(!Files.readString(data.resolve("course-checks-ucas.properties")).contains("private-session-signature"), "store only canonical identifiers");
        require(CourseChecks.detail(data, PROVIDER, WORK, Instant.parse("2027-05-01T00:00:00Z").toEpochMilli(), ZONE,
                CourseChecks.Condition.OUTSIDE).receipt() == null, "do not surface expired verification");

        var query = AgendaItemQuery.followUp("提交后更新了吗");
        require(query != null && query.fields().equals(List.of(AgendaItemQuery.Field.SUBMISSION)), "natural-language follow-up resolves locally");
        var facts = new AgendaItemQuery.Facts(null, "第二次作业", Intake.Kind.HOMEWORK, null, null, false, false,
                false, true, true, GeneralItems.Status.OPEN, WORK, List.of(), null);
        require(query.answer(facts, ZONE, null, confirmed).getFirst().text().contains("已由课程平台确认\n国科大在线核对 · 2026-11-29 09:05"),
                "answer includes both persisted item status and the exact receipt time");
        require(check.action() == CourseChecks.Action.REVIEW && confirmed.action().label(PROVIDER).equals("重新核对"), "known provider can be checked again");
        require(new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.CONNECT).action().label(PROVIDER).equals("连接国科大在线")
                && new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.LOGIN).action().label(PROVIDER).equals("登录国科大在线"), "connection and sign-in use the answer's provider");
        var reading = new CourseChecks.Detail(PROVIDER, confirmed.receipt(), CourseChecks.Condition.CHECKING);
        require(reading.action() == null && reading.describe(true, true, ZONE).contains("正在核对国科大在线")
                && new CourseChecks.Detail(PROVIDER, null, CourseChecks.Condition.OUTSIDE).action() == null, "show active reads, omit duplicate or out-of-scope requests");
        System.out.println("PASS assignment verification history, conflicts, status answers, and retention");
    }

    private static CourseBackfill.Work row(String address, String status, long time) {
        return new CourseBackfill.Work("程序设计", "第二次作业", address, status, "", time);
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
