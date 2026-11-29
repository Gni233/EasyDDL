package app.luohui.core;

import java.util.Set;
import java.util.stream.Collectors;

/** A complete scan can reconcile known link variants. A noisy list requires an exact, explicit confirmation. */
public record CourseSubmission(Set<String> compatible, Set<String> exact, Set<String> pending) {
    public enum Status { SUBMITTED, REOPENED, PENDING, UNKNOWN }

    public CourseSubmission {
        compatible = Set.copyOf(compatible);
        exact = Set.copyOf(exact);
        pending = Set.copyOf(pending);
    }

    public CourseSubmission(Set<String> compatible) { this(compatible, Set.of(), Set.of()); }

    public static CourseSubmission from(Set<String> completed, Set<String> explicit, Set<String> pending,
                                        boolean complete, boolean allPagesAccountedFor) {
        if (!allPagesAccountedFor) return new CourseSubmission(Set.of());
        var accepted = complete ? completed : explicit;
        var unopposed = accepted.stream().filter(key -> !CourseLinks.matchesAssignment(key, pending))
                .filter(key -> complete || completed.contains(key) && CourseLinks.fullAssignmentIdentity(key)).collect(Collectors.toSet());
        return complete ? new CourseSubmission(unopposed, Set.of(), pending) : new CourseSubmission(Set.of(), unopposed, pending);
    }

    public boolean isEmpty() { return compatible.isEmpty() && exact.isEmpty(); }

    public boolean matches(String key) {
        return !CourseLinks.matchesAssignment(key, pending) && matchesConfirmed(key);
    }

    public boolean canReopen(String key, Set<String> reopened) {
        return CourseLinks.matchesAssignment(key, reopened)
                && !(CourseLinks.matchesAssignment(key, pending) && matchesConfirmed(key));
    }

    private boolean matchesConfirmed(String key) {
        return CourseLinks.matchesAssignment(key, compatible)
                || CourseLinks.fullAssignmentIdentity(key) && exact.stream().anyMatch(observed -> CourseLinks.assignmentMatch(key, observed) == 2);
    }

    public Status status(String key, Set<String> reportedCompleted, Set<String> pending, Set<String> reopened,
                         boolean complete, boolean covered) {
        if (!covered) return Status.UNKNOWN;
        if (!CourseLinks.matchesAssignment(key, pending)) return matches(key) ? Status.SUBMITTED : Status.UNKNOWN;
        if (CourseLinks.matchesAssignment(key, reportedCompleted)) return Status.UNKNOWN;
        boolean confirmedReopen = complete ? CourseLinks.matchesAssignment(key, reopened)
                : CourseLinks.fullAssignmentIdentity(key) && reopened.stream().anyMatch(observed -> CourseLinks.assignmentMatch(key, observed) == 2);
        return confirmedReopen ? Status.REOPENED : Status.PENDING;
    }
}
