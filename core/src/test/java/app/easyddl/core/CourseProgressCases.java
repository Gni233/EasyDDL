package app.easyddl.core;

import java.nio.file.Files;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CourseProgressCases {
    public static void main(String[] args) throws Exception {
        var provider = CourseLinks.Provider.UCAS;
        var beforeBinding = Set.of("@882/49", "882/50");
        var afterBinding = Set.of("882/49", "882/50");
        var rule = rule("C语言");
        String scope = CourseReview.retryScope(rule, provider, beforeBinding);
        require(!CourseReview.scope(rule, provider, beforeBinding).equals(CourseReview.scope(rule, provider, afterBinding)),
                "only retry progress normalizes the current-term marker");
        require(scope.equals(CourseReview.retryScope(rule, provider, afterBinding)), "same class after binding");
        require(!scope.equals(CourseReview.retryScope(rule("光学"), provider, afterBinding)), "changed chat authorization");

        String term = "2026-2027 秋季学期";
        String key = CourseReview.retryCatalog(provider, term, beforeBinding);
        require(key.equals(CourseReview.retryCatalog(provider, term, afterBinding)), "same plan across partial catalog and retry");
        require(!key.equals(CourseReview.retryCatalog(provider, "下一学期", afterBinding))
                && !key.equals(CourseReview.retryCatalog(provider, term, Set.of("882/49", "882/51")))
                && !key.equals(CourseReview.retryCatalog(CourseLinks.Provider.CHAOXING, term, afterBinding)),
                "new plan for term, class or provider changes");
        require(CourseReview.retryCatalog(provider, term, Set.of("882", "882/51")) == null
                && CourseReview.retryCatalog(provider, "", afterBinding) == null, "plan requires exact classes and a term");

        var dir = Files.createTempDirectory("easyddl-course-progress-");
        var journal = new CourseProgress(dir, provider.name());
        long now = 2_000_000_000_000L;
        String first = CourseProgress.hash("first"), second = CourseProgress.hash("second");
        try {
            journal.remember(scope, key, Set.of(first), now);
            require(journal.read(scope, now + 1).checked().equals(Set.of(first)), "first durable batch visible");
            journal.remember(scope, key, Set.of(second), now + 2);
            var resumed = new CourseProgress(dir, provider.name()).read(scope, now + 3);
            require(resumed.checked().equals(Set.of(first, second)) && resumed.started() == now
                    && resumed.wire().lines().count() == 3, "later batch merges without extending the retry window");
            require(journal.read(scope, now + 2 * 60 * 60_000L) == null, "expired progress discarded");
            require(journal.read(CourseReview.retryScope(rule("光学"), provider, afterBinding), now + 3) == null,
                    "changed group cannot reuse previous progress");
            journal.clear();
            require(journal.read(scope, now + 4) == null, "completion can clear progress");
        } finally {
            journal.clear();
            Files.delete(dir);
        }
        System.out.println("CourseProgressCases passed");
    }

    private static Intake.Rule rule(String group) {
        return new Intake.Rule(EnumSet.of(Intake.Source.QQ), EnumSet.of(Intake.Kind.HOMEWORK), 12, true,
                List.of(), Map.of(), Map.of(Intake.Source.QQ, List.of(group)), Map.of(), Set.of(), false);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
