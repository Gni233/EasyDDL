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
    private static final String INBOX = "inbox.properties";

    private final Path directory;

    OnboardingState(Path directory) {
        this.directory = directory;
    }

    Path marker() {
        return directory.resolve(MARKER);
    }

    boolean completed() {
        return Files.exists(marker());
    }

    /**
     * A brand-new installation is a directory with neither a completion marker nor an existing
     * inbox. Upgraded users always keep their inbox, even when they predate the marker.
     */
    boolean shouldShow(boolean inboxExisted) {
        return !inboxExisted && !completed() && Files.notExists(directory.resolve(INBOX));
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
