package app.luohui.core;

import java.util.Set;
import java.util.stream.Collectors;

/** A complete scan can reconcile known link variants. A noisy list requires an exact, explicit confirmation. */
public record CourseSubmission(Set<String> compatible, Set<String> exact) {
    public CourseSubmission {
        compatible = Set.copyOf(compatible);
        exact = Set.copyOf(exact);
    }

    public CourseSubmission(Set<String> compatible) { this(compatible, Set.of()); }

    public static CourseSubmission from(Set<String> completed, Set<String> explicit, Set<String> pending,
                                        boolean complete, boolean allPagesAccountedFor) {
        if (!allPagesAccountedFor) return new CourseSubmission(Set.of());
        var accepted = complete ? completed : explicit;
        var unopposed = accepted.stream().filter(key -> !CourseLinks.matchesAssignment(key, pending))
                .filter(key -> complete || completed.contains(key) && CourseLinks.fullAssignmentIdentity(key)).collect(Collectors.toSet());
        return complete ? new CourseSubmission(unopposed) : new CourseSubmission(Set.of(), unopposed);
    }

    public boolean isEmpty() { return compatible.isEmpty() && exact.isEmpty(); }

    public boolean matches(String key) {
        return CourseLinks.matchesAssignment(key, compatible)
                || CourseLinks.fullAssignmentIdentity(key) && exact.stream().anyMatch(observed -> CourseLinks.assignmentMatch(key, observed) == 2);
    }
}
