package app.easyddl.core.harness;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded conversation context used in requests to the configured model. */
public final class Transcript {
    private final JSONArray messages;
    private int turns;
    private long spentTokens;
    private boolean promptOnly;

    public Transcript() {
        this(new JSONArray());
    }

    public Transcript(JSONArray stored) {
        try { messages = stored == null ? new JSONArray() : new JSONArray(stored.toString()); }
        catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
    }

    public static Transcript of(JSONArray stored) { return new Transcript(stored); }

    public JSONArray messages() { return messages; }

    public void append(JSONObject message) {
        if (message != null) messages.put(message);
    }

    public JSONArray json() { return new Transcript(messages).messages; }

    public Transcript copy() {
        var copy = new Transcript(messages);
        copy.promptOnly = promptOnly;
        return copy;
    }

    void beginRun() {
        if (messages.length() > 36 || messages.toString().length() > 24_000) clearMessages();
        turns = 0;
        spentTokens = 0;
    }

    public int size() { return messages.length(); }
    public int turns() { return turns; }
    public long spentTokens() { return spentTokens; }

    public void turn() { turns++; }

    /** Remembers that this endpoint needs the prompt-only protocol, so later turns skip the probe. */
    public boolean promptOnly() { return promptOnly; }
    public void promptOnly(boolean value) { promptOnly = value; }

    public void charge(long tokens) {
        if (tokens > 0) spentTokens += tokens;
    }

    public void reset() {
        clearMessages();
        turns = 0;
        spentTokens = 0;
        promptOnly = false;
    }
    void switchToPrompt(String instruction) throws JSONException {
        clearMessages();
        promptOnly = true;
        append(new JSONObject().put("role", "user").put("content", instruction));
    }

    private void clearMessages() {
        while (messages.length() > 0) messages.remove(messages.length() - 1);
    }
}
