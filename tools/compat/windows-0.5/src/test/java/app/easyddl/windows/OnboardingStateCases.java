package app.easyddl.windows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** First-run detection and durable completion for the single-screen Windows guide. */
public final class OnboardingStateCases {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("onboarding-cases");

        Path fresh = Files.createDirectory(root.resolve("fresh"));
        check(new OnboardingState(fresh).shouldShow(false), "a brand-new directory shows the guide");

        Path upgraded = Files.createDirectory(root.resolve("upgraded"));
        Files.writeString(upgraded.resolve("inbox.properties"), "items=0\n", StandardCharsets.UTF_8);
        check(!new OnboardingState(upgraded).shouldShow(true), "an existing inbox never shows the guide");
        check(!new OnboardingState(upgraded).shouldShow(false), "the inbox file itself suppresses the guide");

        Path interrupted = Files.createDirectory(root.resolve("interrupted"));
        var resume = new OnboardingState(interrupted);
        resume.markStarted();
        Files.writeString(interrupted.resolve("inbox.properties"), "items=1\n", StandardCharsets.UTF_8);
        check(resume.shouldShow(true), "an unfinished guide resumes even after the first item created an inbox");
        check(new OnboardingState(interrupted).shouldShow(true), "the in-progress flag is durable across restart");
        resume.markComplete();
        resume.clearStarted();
        check(!new OnboardingState(interrupted).shouldShow(true), "finishing clears the in-progress resume");

        Path completed = Files.createDirectory(root.resolve("completed"));
        var state = new OnboardingState(completed);
        state.markComplete();
        check(state.completed(), "the marker is durable after writing");
        check(Files.isRegularFile(state.marker()), "the marker is a real file");
        check(!new OnboardingState(completed).shouldShow(false), "a completed install stays past the guide after restart");

        Path blocked = root.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);
        var unwritable = new OnboardingState(blocked);
        boolean failed = false;
        try {
            unwritable.markComplete();
        } catch (java.io.IOException expected) {
            failed = true;
        }
        check(failed, "a marker write failure is reported");
        check(!unwritable.completed(), "a failed marker write is not treated as completed");
        check(unwritable.shouldShow(false), "a failed marker write keeps the guide visible");

        System.out.println("PASS onboarding state: fresh install, upgrade, completion and write failure");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
