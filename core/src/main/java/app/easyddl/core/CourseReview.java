package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.TreeSet;

/** Limits status checks to recent local assignments with course or assignment evidence. */
public final class CourseReview {
    private CourseReview() {}

    public static long cutoff(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    public static String target(CourseLinks.Provider provider, String link, long collected, Long due, long cutoff) {
        if (collected < cutoff && (due == null || due < cutoff) || !provider.accepts(link)) return null;
        return CourseLinks.assignmentCourseTarget(link);
    }

    public static void addCurrentTargets(Set<String> tracked, Set<String> classes) {
        for (String course : classes) if (!tracked.contains(course)) tracked.add("@" + course);
    }

    public static boolean currentOnly(String target) { return target.startsWith("@"); }

    public static boolean exactClass(String target) {
        return target != null && target.matches("[a-zA-Z0-9_-]{1,100}/[a-zA-Z0-9_-]{1,100}");
    }

    /** A class can be omitted in older links or cards. Two known classes must agree. */
    public static boolean matches(String target, String observed) {
        if (target != null && currentOnly(target)) return target.substring(1).equals(observed);
        return target != null && observed != null && (target.equals(observed)
                || target.indexOf('/') < 0 && observed.startsWith(target + '/')
                || observed.indexOf('/') < 0 && target.startsWith(observed + '/'));
    }

    public static boolean includes(Set<String> targets, String observed) {
        return observed != null && targets.stream().anyMatch(target -> matches(target, observed));
    }

    public static String scope(Intake.Rule rule, CourseLinks.Provider provider, Set<String> courses) {
        String base = CourseProgress.scope(rule, provider);
        return courses.isEmpty() ? base : base + "\n核对已收录作业\n" + String.join("\n", new TreeSet<>(courses));
    }

    /** A current-term class keeps its place in the plan once its first official assignment is linked. */
    public static String retryScope(Intake.Rule rule, CourseLinks.Provider provider, Set<String> courses) {
        return "saved-class-v1\n" + scope(rule, provider, withoutCurrentMarker(courses));
    }

    /** Use requested exact classes when a trusted current-term catalog leaves some of them unresolved. */
    public static String retryCatalog(CourseLinks.Provider provider, String term, Set<String> requested) {
        if (term.isBlank() || requested.isEmpty()) return null;
        var classes = withoutCurrentMarker(requested);
        if (!classes.stream().allMatch(CourseReview::exactClass)) return null;
        return CourseProgress.hash("review-plan-v1\n" + provider.name() + '\n' + term + '\n' + String.join("\n", classes));
    }

    private static Set<String> withoutCurrentMarker(Set<String> courses) {
        var classes = new TreeSet<String>();
        for (String course : courses) classes.add(currentOnly(course) ? course.substring(1) : course);
        return classes;
    }
}
