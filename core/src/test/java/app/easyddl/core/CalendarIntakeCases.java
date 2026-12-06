package app.easyddl.core;

import java.util.List;
import java.util.Set;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicInteger;

public final class CalendarIntakeCases {
    private static final String CAL = "https://calendar.example.org/share?access=fixture-secret";
    private static final String SECOND = "https://calendar.example.net/archive.ics";
    private static final String WEB = "https://example.org/registration.atom";

    public static void main(String[] args) throws Exception {
        var rule = new Intake.Rule(EnumSet.noneOf(Intake.Source.class), EnumSet.noneOf(Intake.Kind.class), 24, true, List.of());
        var empty = new InstructionPlan.Snapshot(rule, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var pure = InstructionPlan.local("汇入日历 " + CAL + "，" + SECOND, empty).prepare();
        require(pure.feeds().equals(List.of(CAL, SECOND)) && !pure.connections().notifications()
                && pure.rule().calendarFeed(CAL) && pure.rule().calendarFeed(SECOND), "standalone calendar input retains both calendars");

        var combinedPlan = InstructionPlan.local("汇入 QQ 作业并同步日历 " + CAL + "，微信报名", empty);
        var combined = combinedPlan.prepare();
        require(combined.rule().forSource(Intake.Source.QQ).kinds().equals(Set.of(Intake.Kind.HOMEWORK))
                && combined.rule().forSource(Intake.Source.WECHAT).kinds().equals(Set.of(Intake.Kind.EVENT))
                && combined.rule().calendarFeed(CAL) && combined.connections().notifications() && combined.connections().web(),
                "calendar, QQ homework and WeChat registrations are configured together");
        var sharedVerb = InstructionPlan.local("汇入 QQ 作业和日历 " + CAL, empty).prepare();
        require(sharedVerb.rule().calendarFeed(CAL) && sharedVerb.rule().usesSource(Intake.Source.QQ),
                "both scopes remain when they share a verb");
        var next = new InstructionPlan.Snapshot(combined.rule(), combined.feeds(), combined.pending(), empty.items(), combinedPlan.remember(combined));
        var missing = InstructionPlan.local("汇入网页报名 " + WEB + "，同时接入日历", next).prepare();
        require(missing.rule().calendarFeed(CAL) && !missing.rule().calendarFeed(WEB) && missing.feeds().equals(List.of(CAL, WEB))
                && missing.connections().needsCalendarAddress() && missing.connections().web(),
                "unresolved calendar keeps existing calendar and allows a new independent feed");
        require(!missing.connections().feedPreview().contains("fixture-secret"), "private calendar address is absent from preview");
        var course = InstructionPlan.local("汇入国科大在线作业，同时接入日历 " + CAL, empty).prepare();
        require(course.connections().course() == IntakeConnections.Course.UCAS && course.rule().courseHomework(CourseLinks.Provider.UCAS)
                && course.rule().calendarFeed(CAL) && course.connections().web(), "course connection can proceed separately");

        var calls = new AtomicInteger();
        var model = InstructionPlan.model("fixture", "汇入 QQ 群「课程一班」发布的作业，再接入日历 " + CAL, empty, request -> {
            require(!request.toString().contains("fixture-secret") && !request.toString().contains("calendar.example.org"),
                    "calendar credentials are absent from model requests");
            if (calls.getAndIncrement() == 0) return "{\"routes\":[\"INTAKE\"]}";
            return """
                    {"sources":["QQ"],"kinds":["HOMEWORK"],"reminderHours":24,"notifyChanges":true,"keywords":[],
                     "chatGroups":{"QQ":["课程一班"]}}
                    """;
        });
        var planned = model.prepare();
        require(calls.get() == 2 && planned.rule().groups(Intake.Source.QQ).equals(List.of("课程一班"))
                && planned.rule().calendarFeed(CAL) && planned.connections().feedPreview().equals("日历 · calendar.example.org")
                && !model.remember(planned).encoded().contains("fixture-secret"), "model handles remaining requirements and remembers both locally");
        var only = InstructionPlan.model("fixture", "汇入日历 " + CAL, empty, request -> {
            throw new AssertionError("calendar alone stays local");
        }).prepare();
        require(only.rule().calendarFeed(CAL) && only.feeds().size() == 1, "calendar alone still works");
        pendingAddress(empty, next);
        campusLectureConflicts();
        campusLectureModelRoute(empty);
        System.out.println("CalendarIntakeCases passed");
    }

    private static void campusLectureModelRoute(InstructionPlan.Snapshot snapshot) throws Exception {
        var reply = """
                {"routes":["CAMPUS_LECTURES"],"campusLectures":{"series":"science_iii","checkSchedule":false,"from":"2026-12-05"}}
                """;
        var plan = InstructionPlan.model("fixture", "查询科沿三讲座", snapshot, sent -> {
            require(sent.getJSONArray("messages").getJSONObject(0).getString("content").contains("CAMPUS_LECTURES"),
                    "the planner is told the official lecture capability exists");
            return reply;
        });
        require(plan.action() instanceof UcasLecturePortal.Request lookup && lookup.series().equals("science_iii")
                        && !lookup.checkSchedule() && !lookup.importItems() && lookup.from().toString().equals("2026-12-05")
                        && plan.query() == null, "the model can call the live source instead of searching saved items");
        require(UcasLecturePortal.local("查询已汇入的科沿三讲座") == null, "an explicit local records request stays local");
        var readOnly = UcasLecturePortal.request(new org.json.JSONObject().put("series", "science_iii")
                .put("checkSchedule", true).put("importItems", true), "核对科沿三讲座和课表，不需要汇入");
        require(readOnly.checkSchedule() && !readOnly.importItems(), "the model cannot override a user's explicit read-only request");
    }

    private static void campusLectureConflicts() throws Exception {
        String classes = """
                BEGIN:VCALENDAR
                VERSION:2.0
                BEGIN:VEVENT
                UID:class
                DTSTART:20261205T140000Z
                DTEND:20261205T150000Z
                SUMMARY:课程
                END:VEVENT
                END:VCALENDAR
                """;
        String lectures = """
                BEGIN:VCALENDAR
                VERSION:2.0
                BEGIN:VEVENT
                UID:collides
                DTSTART:20261205T143000Z
                DTEND:20261205T153000Z
                SUMMARY:重叠讲座
                END:VEVENT
                BEGIN:VEVENT
                UID:touches
                DTSTART:20261205T150000Z
                DTEND:20261205T160000Z
                SUMMARY:可参加讲座
                END:VEVENT
                BEGIN:VEVENT
                UID:missing-time
                DTSTART:20261205T150000Z
                SUMMARY:须核实时间
                END:VEVENT
                END:VCALENDAR
                """;
        var time = java.time.Instant.parse("2026-12-04T12:00:00Z").toEpochMilli();
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        var compared = CampusLectures.compare(classes, lectures, time, zone);
        require(compared.toImport().messages().size() == 1
                && compared.free().getFirst().candidate().title().equals("可参加讲座")
                && compared.overlaps() == 1 && compared.unverified() == 1,
                "touching intervals do not overlap, and unknown durations stay unverified");
        require(CampusLectures.compare(classes.replace("DTEND:20261205T150000Z\n", ""), lectures, time, zone).free().isEmpty(),
                "an incomplete timetable cannot establish availability");
        StringBuilder grid = new StringBuilder("<table><tr><th>节次</th>");
        for (char day : "一二三四五六日".toCharArray()) grid.append("<th>星期").append(day).append("</th>");
        grid.append("</tr>");
        for (int section = 1; section <= 12; section++) {
            grid.append("<tr><th>").append(section).append("</th>");
            for (int day = 1; day <= 7; day++) grid.append(section == 10 && day == 6 ? "<td>数学</td>" : "<td></td>");
            grid.append("</tr>");
        }
        grid.append("</table>");
        String listing = """
                <table>
                <tr><th>主题</th><th>讲座名称</th><th>报告人</th><th>讲座时间</th></tr>
                <tr><td>科学前沿进展名家系列讲座III</td><td>可参加场次</td><td>教师</td><td>2026-12-05 16:00~17:00</td></tr>
                <tr><td>科学前沿进展名家系列讲座III</td><td>可能占用场次</td><td>教师</td><td>2026-12-05 19:00--20:00</td></tr>
                <tr><td>科学前沿进展名家系列讲座II</td><td>其他系列</td><td>教师</td><td>2026-12-05 16:00~17:00</td></tr>
                <tr><td>科学前沿进展名家系列讲座Ⅲ</td><td>结束待定</td><td>教师</td><td>2026-12-05 18:00</td></tr>
                </table>
                """;
        var portal = UcasLecturePortal.compare(new UcasLecturePortal.Page(grid.toString(), listing), "汇入不撞课的科沿三讲座", time);
        require(portal.timetableAvailable() && portal.listingsAvailable() && portal.result().free().size() == 1
                        && portal.result().free().getFirst().candidate().title().equals("可参加场次") && portal.result().unverified() == 2,
                "the official tables keep known free slots, exclude another series, and flag a pending time and a potential class");
        require(UcasLecturePortal.compare(new UcasLecturePortal.Page("<table></table>", listing), "汇入不撞课的科沿三讲座", time)
                .result().free().isEmpty(), "an unrecognized timetable never counts as available");
        var lookup = UcasLecturePortal.local("查询科沿三讲座");
        var answer = UcasLecturePortal.answer(new UcasLecturePortal.Page("", listing), lookup, time);
        require(!lookup.checkSchedule() && answer.contains("3 场") && answer.contains("12月5日 18:00")
                        && answer.contains("可能占用场次") && !answer.contains("其他系列"),
                "a read-only lookup shows the official schedule including listings without an end time");
        require(UcasLecturePortal.lectures(true).endsWith("/subject/humanityLecture")
                        && UcasLecturePortal.onSite("https://xkcts.ucas.ac.cn:8443/main", UcasLecturePortal.SCHEDULE)
                        .equals("https://xkcts.ucas.ac.cn:8443/course/personSchedule"), "retain the selected official school host through sign-in");
    }

    private static void pendingAddress(InstructionPlan.Snapshot empty, InstructionPlan.Snapshot previous) throws Exception {
        var deferred = InstructionPlan.local("汇入日历", empty);
        var preview = deferred.prepare();
        require(deferred.calendarAddressPendingAfter() && preview.feeds().isEmpty() && preview.connections().needsCalendarAddress()
                && deferred.calendarPreview(preview).equals(InstructionPlan.CALENDAR_WAITING), "standalone request can wait for its address");
        var plan = InstructionPlan.local("汇入网页报名 " + WEB + " 和我的日历", previous);
        var mixed = snapshotAfter(plan);
        require(mixed.calendarAddressPending() && mixed.feeds().equals(List.of(CAL, WEB)), "mixed request can wait without blocking the website");

        var changed = snapshotAfter(InstructionPlan.local("再收 QQ 群「项目组」的会议", mixed));
        require(changed.calendarAddressPending() && changed.intake().chatRoutes(Intake.Source.QQ, "项目组").size() == 1,
                "later unrelated edits keep the pending address");
        require(SourceCoverage.calendars(changed.intake(), List.of(), "将在后台检查", String::valueOf, true)
                .equals(List.of(InstructionPlan.CALENDAR_WAITING)), "coverage can tell a deferred source from a missing one");

        for (String invalid : List.of("", "http://calendar.example.net/calendar.ics", WEB)) {
            try {
                InstructionPlan.resumeCalendar(invalid, changed);
                throw new AssertionError("empty, insecure and already assigned website addresses must be rejected");
            } catch (IllegalArgumentException expected) { require(!expected.getMessage().isBlank(), "input has an explanation"); }
        }
        String opaque = "https://calendar.example.net/share?access=FiXtUrE+token";
        var filled = InstructionPlan.model("fixture", "这个日历的共享地址是：" + opaque, changed, request -> {
            throw new AssertionError("a resumed private calendar stays local");
        });
        var connected = snapshotAfter(filled);
        require(!connected.calendarAddressPending() && connected.feeds().equals(List.of(CAL, WEB, opaque))
                && connected.intake().calendarFeed(opaque) && connected.intake().forWeb(WEB).equals(changed.intake().forWeb(WEB))
                && connected.intake().chatRoutes(Intake.Source.QQ, "项目组").equals(changed.intake().chatRoutes(Intake.Source.QQ, "项目组")),
                "completion connects exactly the calendar while other routes are unchanged");
        require(!connected.memory().encoded().contains("FiXtUrE") && !filled.calendarPreview(filled.prepare()).contains("FiXtUrE"),
                "address secret does not appear in instruction memory or preview");
        var pasted = snapshotAfter(InstructionPlan.local(SECOND, changed));
        require(pasted.intake().calendarFeed(SECOND) && !pasted.calendarAddressPending(), "a literal iCalendar link can resume the pending source");
        var cancelled = snapshotAfter(InstructionPlan.local("取消待接入的日历。", changed));
        require(!cancelled.calendarAddressPending() && cancelled.feeds().equals(changed.feeds()) && cancelled.intake().equals(changed.intake()),
                "cancellation only clears the unsupplied address request");
        try {
            InstructionPlan.resumeCalendar(SECOND, cancelled);
            throw new AssertionError("a stale input cannot attach after cancellation");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("没有等待"), "the requested follow-up is gone");
        }
    }

    private static InstructionPlan.Snapshot snapshotAfter(InstructionPlan plan) {
        var setup = plan.prepare();
        return new InstructionPlan.Snapshot(setup.rule(), setup.feeds(), setup.pending(), plan.before().items(),
                plan.remember(setup), plan.calendarAddressPendingAfter());
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
