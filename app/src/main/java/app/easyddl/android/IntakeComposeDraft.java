package app.easyddl.android;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One local, unsent composer field. Presence is distinct from explicitly clearing the field. */
final class IntakeComposeDraft {
    private final Supplier<String> read;
    private final Consumer<String> write;

    IntakeComposeDraft(Supplier<String> read, Consumer<String> write) {
        this.read = read;
        this.write = write;
    }

    String restore(String initial) {
        String stored = read.get();
        return stored == null ? initial : stored;
    }

    /** Restore the text from an old provisional preview, but never recreate its action. */
    String recoverPreview(String current, String legacySubmittedText) {
        String stored = read.get();
        return stored != null ? stored : current.isBlank() ? legacySubmittedText : current;
    }

    static boolean canApplyPreview(Object active, Object requested, String currentText, String sourceText) {
        return active != null && active == requested && Objects.equals(currentText, sourceText);
    }

    void edited(String text) {
        if (!Objects.equals(read.get(), text)) write.accept(text);
    }

    void discard() {
        edited("");
    }
}
