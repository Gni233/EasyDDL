package app.luohui.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.TreeSet;

/** Limits status checks to recent local assignments with official course and assignment identifiers. */
public final class CourseReview {
    private CourseReview() {}

    public static long cutoff(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    public static String course(CourseLinks.Provider provider, String link, long collected, Long due, long cutoff) {
        if (collected < cutoff && (due == null || due < cutoff) || !provider.accepts(link)) return null;
        return CourseLinks.assignmentCourse(link);
    }

    public static String scope(Intake.Rule rule, CourseLinks.Provider provider, Set<String> courses) {
        String base = CourseProgress.scope(rule, provider);
        return courses.isEmpty() ? base : base + "\n核对已收录作业\n" + String.join("\n", new TreeSet<>(courses));
    }
}
