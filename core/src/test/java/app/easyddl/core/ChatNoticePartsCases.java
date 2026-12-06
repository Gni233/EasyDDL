package app.easyddl.core;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import app.easyddl.core.Intake.Kind;
import app.easyddl.core.Intake.Source;

public final class ChatNoticePartsCases {
    public static final String ROOM = "园区信息群";
    public static final String FORM = "https://forms.example.edu/apply/135";
    public static final String MEETING = "https://meeting.tencent.com/dm/meeting183";
    public static final String MANUAL = "https://docs.example.edu/handbook.pdf";
    public static final String SIGNUP = "报名：校园开放日\n报名截止：明天 20:00\n报名入口：" + FORM;
    public static final String SCHEDULE = "会议：课题组周会\n会议时间：后天 14:30\n参会链接：" + MEETING;
    public static final String REFERENCE = "资料：实验室参观手册\n下载：" + MANUAL;
    public static final String BODY = "【园区学生会】本周安排如下：\n1. " + SIGNUP + "\n2. " + SCHEDULE + "\n3. " + REFERENCE;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime SENT = LocalDateTime.of(2026, 11, 30, 9, 0);
    private static final long TIME = SENT.atZone(ZONE).toInstant().toEpochMilli();

    public static void main(String[] args) {
        for (var source : List.of(Source.QQ, Source.WECHAT)) {
            var parts = ChatNoticeParts.split(source, ROOM, BODY, TIME, ZONE);
            require(parts.size() == 3, "independent sections are detected");
            Map<Kind, Intake.Candidate> candidates = parts.stream().collect(Collectors.toMap(ChatNoticeParts.Part::kind,
                    part -> Intake.parse(source, ROOM, part.body(), TIME, ZONE, null)));
            check(candidates.get(Kind.EVENT), "校园开放日", FORM, due(1, 20, 0));
            check(candidates.get(Kind.SCHEDULE), "课题组周会", MEETING, due(2, 14, 30));
            check(candidates.get(Kind.REFERENCE), "实验室参观手册", MANUAL, null);
        }
        require(split(SCHEDULE + "\n会议：高压实验组会\n会议时间：明天 15:00\n参会链接：" + MEETING).size() == 2,
                "two explicit sessions may use the same reusable meeting room");
        require(split(SIGNUP + "\n会议：课题组周会\n会议时间：后天 14:30").size() == 2, "a day and time identify a linkless meeting");
        require(split(SIGNUP + "\n资料：操作流程\n下载：" + MANUAL).get(1).kind() == Kind.REFERENCE,
                "the explicit resource heading can supply the type");
        require(split(SIGNUP + "\n" + REFERENCE + "\n备用地址：https://docs.example.edu/other.pdf").isEmpty(),
                "competing links do not establish a single entry point");
        require(split(SIGNUP + "\n" + REFERENCE.replace(MANUAL, FORM)).isEmpty(), "one form cannot own two unrelated actions");
        require(split(SIGNUP + "\n报名截止：后天 20:00\n" + SCHEDULE).isEmpty(), "conflicting cutoffs do not become events");
        require(split(SIGNUP + "\n" + SCHEDULE + "\n以上各项统一取消").isEmpty(), "shared changes are handled as one notice");
        require(split(SIGNUP + "\n资料：自带证件").isEmpty(), "prerequisites without an action do not become references");
        require(split(SIGNUP + "\n资料：" + MANUAL).isEmpty(), "an unnamed download is not an independent reference");
        require(split(SIGNUP + "\n" + SCHEDULE.replace("后天", "暂定后天")).isEmpty(), "a tentative start is not split");
        require(split(SIGNUP + "\n" + SCHEDULE.replace("后天", "明天或后天")).isEmpty(), "alternative dates do not resolve to one start");
        var withLearned = "【园区学生会】本周安排如下：\n发布时间：2026-11-29 18:00\n1. 报名：校园开放日\n"
                + "活动开始：后天 14:30\n报名窗口关闭：明晚八点\n报名入口：" + FORM + "\n2. " + SCHEDULE;
        var independent = split(withLearned);
        require(independent.size() == 2 && independent.get(0).kind() == Kind.EVENT
                        && !independent.get(0).body().contains("发布时间") && !independent.get(0).body().contains("课题组周会")
                        && parse(independent.get(0).body()).due() == null && parse(independent.get(1).body()).due().equals(due(2, 14, 30)),
                "a learned-field signup and subsequent meeting stay separate, with original time kept for later interpretation");
        var noCutoff = "校园开放日报名通知\n报名截止：\n开场：后天 14:30\n报名入口：" + FORM;
        require(parse(noCutoff).due() == null && parse(noCutoff.replace("截止：\n", "截止：")).due() == null,
                "empty cutoff never inherits a date from an opening-time field");
        require(parse(noCutoff.replace("开场：后天 14:30", "明晚八点\n开场：后天 14:30")).due().equals(due(1, 20, 0)),
                "a bare date on the line after a cutoff label still works");
        var revision = "校园开放日报名延期通知\n报名截止时间延期至明晚八点\n活动开始：后天 14:30\n报名入口：" + FORM;
        require(parse(revision).due().equals(due(1, 20, 0)), "an amendment reads only its own cutoff clause");
        legacySignup(noCutoff);
        var homework = split("第1次作业：截止明天 20:00\n第2次作业：截止后天 21:00");
        require(homework.size() == 2 && homework.stream().allMatch(part -> part.kind() == Kind.HOMEWORK), "homework uses the same entry");
        require(homework.get(0).body().startsWith("第1次作业") && homework.get(1).body().startsWith("第2次作业"),
                "homework notification sections stay in the source order");
        require(ChatNoticeParts.split(Source.IMPORT, ROOM, BODY, TIME, ZONE).isEmpty(), "ordinary manual text keeps its behavior");
        System.out.println("PASS mixed notification sections, precise actions, competing evidence and homework compatibility");
    }

    private static void legacySignup(String message) {
        var clock = due(2, 14, 30);
        var state = new GeneralItems.State("", "", TIME, GeneralItems.Status.OPEN);
        var item = new GeneralItems.Item(clock, FORM, false, false, null, state);
        var raw = new HomeworkDates.Evidence(message, TIME, ItemRules.Source.QQ, "", "original");
        require(SignupDeadlineRepair.usedWrongField(item, List.of(raw), ZONE), "exact legacy reading of the opening field can be withdrawn");
        var duplicate = new HomeworkDates.Evidence(message, TIME + 60000L, ItemRules.Source.WECHAT, "", "copy");
        require(SignupDeadlineRepair.usedWrongField(item, List.of(duplicate, raw), ZONE), "later identical copy does not hide the actual original");
        require(!SignupDeadlineRepair.usedWrongField(item, List.of(duplicate), ZONE), "arrival time must match the source of the saved clock");
        var authority = new GeneralItems.Item(clock, FORM, false, false, null,
                new GeneralItems.State("notice", "https://faculty.example.org", TIME, GeneralItems.Status.OPEN, true));
        require(!SignupDeadlineRepair.usedWrongField(authority, List.of(raw), ZONE), "publisher's clock is independent");
        var revised = new GeneralItems.Item(clock, FORM, false, false, null,
                new GeneralItems.State("", "", TIME, GeneralItems.Status.RESCHEDULED));
        require(!SignupDeadlineRepair.usedWrongField(revised, List.of(raw), ZONE), "an actual reschedule is protected");
        var supported = new HomeworkDates.Evidence(message.replace("截止：\n", "截止：后天 14:30\n"), TIME + 1000L, ItemRules.Source.QQ);
        var dayOnly = new HomeworkDates.Evidence(message.replace("截止：\n", "截止：后天\n"), TIME + 1000L, ItemRules.Source.QQ);
        var unrelated = new HomeworkDates.Evidence(message.replace("开场：", ""), TIME, ItemRules.Source.QQ);
        require(!SignupDeadlineRepair.usedWrongField(item, List.of(raw, supported), ZONE)
                        && !SignupDeadlineRepair.usedWrongField(item, List.of(raw, dayOnly), ZONE)
                        && !SignupDeadlineRepair.usedWrongField(item, List.of(unrelated), ZONE),
                "independently supported and unattributed times are not removed");
    }

    private static void check(Intake.Candidate candidate, String title, String link, Long due) {
        require(candidate != null && candidate.title().equals(title) && link.equals(candidate.link()) && Objects.equals(candidate.due(), due),
                "correct title, link and time for " + title);
    }

    private static long due(int days, int hour, int minute) {
        return SENT.plusDays(days).withHour(hour).withMinute(minute).atZone(ZONE).toInstant().toEpochMilli();
    }

    private static List<ChatNoticeParts.Part> split(String body) { return ChatNoticeParts.split(Source.QQ, ROOM, body, TIME, ZONE); }

    private static Intake.Candidate parse(String body) { return Intake.parse(Source.QQ, ROOM, body, TIME, ZONE, null); }

    private static void require(boolean check, String problem) {
        if (!check) throw new AssertionError(problem);
    }
}
