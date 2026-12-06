package app.easyddl.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

public final class PastedNoticePartsCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final long NOW = time(TODAY.atTime(18, 0));
    private static final String SENT = "2026-11-29 09:00";
    private static final long SENT_AT = time(TODAY.minusDays(1).atTime(9, 0));
    private static final String RECORD = "微信聊天记录：" + ChatNoticePartsCases.ROOM + "\n" + SENT + "\n" + ChatNoticePartsCases.BODY;

    public static void main(String[] args) {
        var prepared = prepare(RECORD, null);
        var messages = prepared.messages();
        require(prepared.dated() && prepared.source() == Intake.Source.WECHAT && prepared.origin().equals(ChatNoticePartsCases.ROOM)
                && messages.size() == 3 && messages.stream().allMatch(message -> message.time() == SENT_AT), "all sections keep the source and sent time");
        require(messages.stream().map(message -> message.candidate().kind()).toList()
                .equals(List.of(Intake.Kind.EVENT, Intake.Kind.SCHEDULE, Intake.Kind.REFERENCE)), "three original categories");
        require(Objects.equals(messages.get(0).candidate().due(), time(TODAY.atTime(20, 0)))
                && Objects.equals(messages.get(1).candidate().due(), time(TODAY.plusDays(1).atTime(14, 30)))
                && ChatNoticePartsCases.MANUAL.equals(messages.get(2).candidate().link()), "dates use the original day and actions stay independent");

        var selected = prepare(RECORD, Intake.Kind.REFERENCE);
        require(selected.ignored() == 2 && selected.messages().size() == 1
                && selected.messages().get(0).candidate().kind() == Intake.Kind.REFERENCE, "selected category filters already identified sections");

        var older = prepare("QQ 聊天记录：算法群\n2026-06-19 09:00\n第1次作业：截止明天 20:00\n第2次作业：截止后天 21:00", null);
        require(older.messages().isEmpty() && older.tooOld() == 2, "each old assignment remains outside the four-month interval");
        var homework = prepare("QQ 聊天记录：算法群\n" + SENT + "\n第1次作业：截止明天 20:00\n第2次作业：截止后天 21:00", null);
        require(homework.messages().size() == 2 && homework.messages().stream().allMatch(message -> message.candidate().kind() == Intake.Kind.HOMEWORK),
                "one recovered message can contain several numbered assignments");
        var ordered = prepare(RECORD + "\n\n2026-11-28 09:00\n资料：入组操作手册\n下载：https://docs.example.edu/template.pdf", null);
        require(ordered.messages().size() == 4 && ordered.messages().get(0).time() < SENT_AT, "older messages preserve chronological order");

        var legacy = PastedMessages.prepare(RECORD, Intake.Source.IMPORT, "", null, NOW, ZONE, Intake.Rule.defaults(),
                HomeworkPatterns.Rules.empty(), (source, origin, body, at) -> source == Intake.Source.WECHAT && at == SENT_AT
                        && origin.equals(ChatNoticePartsCases.ROOM) && body.equals(ChatNoticePartsCases.BODY));
        require(legacy.messages().size() == 1 && legacy.messages().get(0).body().equals(ChatNoticePartsCases.BODY),
                "an existing whole-body import still follows its original evidence key");
        var ordinary = prepare(ChatNoticePartsCases.BODY, null);
        require(!ordinary.dated() && ordinary.messages().size() == 1, "ordinary paste preserves its original path");
        System.out.println("PASS dated chat recovery, independent dates and categories, history limit and legacy evidence");
    }

    private static PastedMessages.Prepared prepare(String input, Intake.Kind chosen) {
        return PastedMessages.prepare(input, Intake.Source.IMPORT, "", chosen, NOW, ZONE, Intake.Rule.defaults(),
                HomeworkPatterns.Rules.empty());
    }

    private static long time(LocalDateTime value) { return value.atZone(ZONE).toInstant().toEpochMilli(); }

    private static void require(boolean okay, String detail) {
        if (!okay) throw new AssertionError(detail);
    }
}
