package app.easyddl.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;

/** Describes gaps in the deadlines of locally tracked assignments. */
public final class CourseDeadlineReview {
    public static final String HEADING = "截止待核对";
    public static final String CLEAR = "截止核对清单已清空。";

    public enum Reason {
        UNCONFIRMED("来源时间待确认"), MISSING("暂未收录截止日期"),
        DATE_ONLY("仅有截止日期"), ESTIMATED("仅有倒计时推算");

        public final String label;

        Reason(String label) { this.label = label; }
    }

    public record Gap(AgendaSelection.Ref ref, String title, Reason reason, String assignment) implements AgendaReference.Item {
        @Override public Intake.Kind kind() { return Intake.Kind.HOMEWORK; }
    }

    private CourseDeadlineReview() {}

    public static boolean covers(CourseLinks.Provider provider, String link, long observed, Long due, long cutoff) {
        return CourseReview.target(provider, link, observed, due, cutoff) != null
                && CourseLinks.assignedWorkIdentity(CourseLinks.assignmentKey(link));
    }

    public static Reason reason(HomeworkDates.Date date, boolean unconfirmed) {
        if (unconfirmed) return Reason.UNCONFIRMED;
        if (date == null) return Reason.MISSING;
        if (date.approximate()) return Reason.ESTIMATED;
        return date.time() == null ? Reason.DATE_ONLY : null;
    }

    public static String caption(int count) { return count + " 项" + HEADING; }

    public static List<String> previewCourses(CourseLinks.Provider provider, List<Gap> gaps, CoursePreviews.Attempts attempts,
                                              long now, Predicate<Gap> canFill) {
        var courses = new LinkedHashSet<String>();
        for (var gap : gaps) {
            if (!provider.accepts(gap.assignment())) continue;
            String target = CourseLinks.assignmentCourseTarget(gap.assignment());
            if (CourseReview.exactClass(target) && !courses.contains(target) && attempts.ready(gap.assignment(), now) && canFill.test(gap)) {
                courses.add(target);
            }
        }
        return attempts.orderCourses(provider, courses, now);
    }

    public static AgendaReference.Choices<Gap> choices(List<Gap> gaps) {
        var choices = new ArrayList<AgendaReference.Choice<Gap>>(gaps.size());
        for (var gap : gaps) choices.add(new AgendaReference.Choice<>(choices.size() + 1, gap));
        return new AgendaReference.Choices<>(choices, true);
    }
}
