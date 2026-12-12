package app.easyddl.core;

import java.util.ArrayList;
import java.util.List;

/** Ephemeral display history for the intake page. Rule previews remain owned by the platform. */
public final class IntakeConversation {
    private static final int MAX_TURNS = 12;
    private final ArrayList<Turn> turns = new ArrayList<>();

    public record Turn(String message, String reply) {}

    public List<Turn> turns() { return List.copyOf(turns); }

    public boolean isEmpty() { return turns.isEmpty(); }
    public void clear() { turns.clear(); }

    public String latestMessage() { return isEmpty() ? "" : turns.get(turns.size() - 1).message(); }

    /** The message belongs in the draft again when a pending preview is withdrawn. */
    public void withdrawPreview(String placeholder) {
        if (!isEmpty() && turns.get(turns.size() - 1).reply().equals(placeholder)) turns.remove(turns.size() - 1);
    }

    public void send(String message) {
        if (message == null || message.isBlank()) return;
        if (turns.size() == MAX_TURNS) turns.remove(0);
        turns.add(new Turn(message.strip(), ""));
    }

    public void reply(String text) {
        if (isEmpty() || text == null || text.isBlank()) return;
        turns.set(turns.size() - 1, new Turn(latestMessage(), text.strip()));
    }
}
