package app.luohui.core;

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
        try {
            InstructionPlan.local("汇入日历", empty);
            throw new AssertionError("a lone calendar still asks for an address");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains("HTTPS"), "help identifies the missing input");
        }
        System.out.println("CalendarIntakeCases passed");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
