package app.easyddl.core;

import java.time.Instant;
import java.util.List;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Real chat notices often state "date + 前发送/提交" or only a date. They still need a usable deadline. */
public final class HomeworkDeadlineFallbackCases {
    private static final String NOTICE = """
            期末论文作业
            保留纸质版，电子版在12月15日前发送至课程指定邮箱。
            课堂展示日期分别为11月17日、11月24日和12月1日。
            """;

    public static void main(String[] args) {
        var zone = ZoneId.of("Asia/Shanghai");
        long received = LocalDateTime.of(2026, 10, 13, 12, 0).atZone(zone).toInstant().toEpochMilli();

        var parsed = Intake.parse(Intake.Source.WECHAT, "马克思主义基本原理", NOTICE, received, zone, null);
        require(parsed != null && parsed.kind() == Intake.Kind.HOMEWORK, "the notice is recognised as homework");
        require(parsed.due() == null, "the intake candidate must never gain an invented exact time");
        var basis = HomeworkDates.resolve(List.of(new HomeworkDates.Evidence(NOTICE, received, ItemRules.Source.WECHAT, "fixture")),
                null, received, zone, List.of());
        require(basis != null && basis.day().equals(LocalDate.of(2026, 12, 15)) && basis.exactTime() == null,
                "the agenda can place the task on December 15 without creating an exact reminder");

        var notice = HomeworkDates.noticeDeadline(NOTICE, received, zone);
        require(notice != null && notice.day().equals(LocalDate.of(2026, 12, 15)) && notice.time() == null,
                "the notice date is kept as date-only, not guessed from the unrelated presentation dates");

        var explicit = HomeworkDates.noticeDeadline("请于12月20日23:00前提交纸质版", received, zone);
        require(explicit != null && explicit.day().equals(LocalDate.of(2026, 12, 20))
                && explicit.time() != null && Instant.ofEpochMilli(explicit.time()).atZone(zone).getHour() == 23,
                "an explicit clock is preserved");

        require(HomeworkDates.noticeDeadline("请大家11月10日来教室上课", received, zone) == null,
                "a bare date without submission or cutoff wording is not treated as a deadline");

        require(HomeworkDates.noticeDeadline("作业12月15日20:00截止，12月16日20:00前上交", received, zone) == null,
                "conflicting submission dates remain unresolved");

        System.out.println("PASS recover “date + 前发送/提交” and date-only deadlines without inventing a time");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
