package app.easyddl.windows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Records whether the single-screen first-run guide has been completed. */
final class OnboardingState {
    static final String MARKER = "onboarding.completed";
    static final String IN_PROGRESS = "onboarding.inprogress";
    private static final String INBOX = "inbox.properties";

    private final Path directory;

    OnboardingState(Path directory) {
        this.directory = directory;
    }

    Path marker() {
        return directory.resolve(MARKER);
    }

    Path inProgressMarker() {
        return directory.resolve(IN_PROGRESS);
    }

    boolean completed() {
        return Files.exists(marker());
    }

    /**
     * A brand-new installation is a directory with neither a completion marker nor an existing
     * inbox. An unfinished guide keeps resuming even after the first homework created an inbox,
     * and upgraded users always keep their inbox.
     */
    boolean shouldShow(boolean inboxExisted) {
        return !completed() && (Files.exists(inProgressMarker())
                || !inboxExisted && Files.notExists(directory.resolve(INBOX)));
    }

    /** Durable "the guide is on screen" flag so a process kill mid-guide resumes its step. */
    void markStarted() throws IOException {
        Files.createDirectories(directory);
        Files.writeString(inProgressMarker(), "true\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
    }

    void clearStarted() {
        try {
            Files.deleteIfExists(inProgressMarker());
        } catch (IOException ignored) {
            // The completion marker already suppresses the guide; a stale flag is harmless.
        }
    }

    /** Writes the marker before any downstream action so a cancelled dialog cannot loop back. */
    void markComplete() throws IOException {
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "onboarding-", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(temporary, "true\n", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temporary, marker(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, marker(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
    }
}
