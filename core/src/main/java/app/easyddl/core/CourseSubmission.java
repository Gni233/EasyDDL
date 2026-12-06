package app.easyddl.core;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Explicit receipts may reconcile compatible links only when the scan is complete. */
public record CourseSubmission(Set<String> compatible, Set<String> exact, Set<String> pending, Set<String> observed) {
    public enum Status { SUBMITTED, REOPENED, PENDING, UNKNOWN }

    public CourseSubmission {
        compatible = Set.copyOf(compatible);
        exact = Set.copyOf(exact);
        pending = Set.copyOf(pending);
        observed = identities(compatible, exact, pending, observed);
    }

    public CourseSubmission(Set<String> compatible) { this(compatible, Set.of(), Set.of(), Set.of()); }

    public CourseSubmission(Set<String> compatible, Set<String> exact, Set<String> pending) {
        this(compatible, exact, pending, Set.of());
    }

    public static CourseSubmission from(Set<String> completed, Set<String> explicit, Set<String> pending,
                                        boolean complete, boolean allPagesAccountedFor) {
        return from(completed, explicit, pending, complete, allPagesAccountedFor, List.of());
    }

    public static CourseSubmission from(Set<String> completed, Set<String> explicit, Set<String> pending,
                                        boolean complete, boolean allPagesAccountedFor, List<CourseBackfill.Work> rows) {
        var observed = identities(completed, explicit, pending, CourseBackfill.assignmentKeys(rows));
        if (!allPagesAccountedFor) return new CourseSubmission(Set.of());
        var unopposed = explicit.stream().filter(completed::contains)
                .filter(key -> !CourseLinks.ambiguousAssignment(key, observed))
                .filter(key -> !CourseLinks.matchesUnambiguousAssignment(key, pending, observed))
                .filter(key -> complete || CourseLinks.fullAssignmentIdentity(key)).collect(Collectors.toSet());
        return complete ? new CourseSubmission(unopposed, Set.of(), pending, observed)
                : new CourseSubmission(Set.of(), unopposed, pending, observed);
    }

    private static Set<String> identities(Set<String> first, Set<String> second, Set<String> third, Set<String> fourth) {
        var keys = new HashSet<>(first);
        keys.addAll(second);
        keys.addAll(third);
        keys.addAll(fourth);
        return Set.copyOf(keys);
    }

    public boolean isEmpty() { return compatible.isEmpty() && exact.isEmpty(); }

    public boolean matches(String key) {
        return !CourseLinks.ambiguousAssignment(key, observed)
                && !CourseLinks.matchesUnambiguousAssignment(key, pending, observed) && matchesConfirmed(key);
    }

    public boolean canReopen(String key, Set<String> reopened) {
        return CourseLinks.matchesUnambiguousAssignment(key, reopened, observed)
                && !(CourseLinks.matchesUnambiguousAssignment(key, pending, observed) && matchesConfirmed(key));
    }

    private boolean matchesConfirmed(String key) {
        return CourseLinks.matchesUnambiguousAssignment(key, compatible, observed)
                || CourseLinks.fullAssignmentIdentity(key) && exact.stream().anyMatch(observed -> CourseLinks.assignmentMatch(key, observed) == 2);
    }

    public boolean reportsCompletion(String key, Set<String> reported) {
        return CourseLinks.matchesUnambiguousAssignment(key, reported, observed);
    }

    public Status status(String key, Set<String> reportedCompleted, Set<String> pending, Set<String> reopened,
                         boolean complete, boolean covered) {
        if (!covered || CourseLinks.ambiguousAssignment(key, observed)) return Status.UNKNOWN;
        if (!CourseLinks.matchesUnambiguousAssignment(key, pending, observed)) return matches(key) ? Status.SUBMITTED : Status.UNKNOWN;
        if (reportsCompletion(key, reportedCompleted)) return Status.UNKNOWN;
        boolean confirmedReopen = complete ? CourseLinks.matchesUnambiguousAssignment(key, reopened, observed)
                : CourseLinks.fullAssignmentIdentity(key) && reopened.stream().anyMatch(observed -> CourseLinks.assignmentMatch(key, observed) == 2);
        return confirmedReopen ? Status.REOPENED : Status.PENDING;
    }
}
