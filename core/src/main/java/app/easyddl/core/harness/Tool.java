package app.easyddl.core.harness;

import org.json.JSONObject;
import org.json.JSONException;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One capability exposed to the model. Read tools run immediately; propose tools return an
 * {@link Outcome} carrying a {@link Proposal} and must not mutate any state.
 */
public final class Tool {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,40}");

    public enum Mode { READ, PROPOSE }

    public record Outcome(JSONObject observation, Proposal proposal) {
        public Outcome {
            observation = Objects.requireNonNull(observation, "observation");
        }

        public static Outcome read(JSONObject observation) { return new Outcome(observation, null); }

        public static Outcome propose(JSONObject observation, Proposal proposal) {
            return new Outcome(observation, Objects.requireNonNull(proposal, "proposal"));
        }
    }

    @FunctionalInterface
    public interface Handler { Outcome run(JSONObject arguments) throws Exception; }

    private final String name;
    private final String description;
    private final JSONObject parameters;
    private final Mode mode;
    private final Handler handler;

    public Tool(String name, String description, JSONObject parameters, Mode mode, Handler handler) {
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("无效的工具名。");
        this.name = name;
        this.description = description == null ? "" : description;
        this.parameters = Objects.requireNonNull(parameters, "parameters");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public String name() { return name; }
    public String description() { return description; }
    public JSONObject parameters() { return parameters; }
    public Mode mode() { return mode; }

    public Outcome run(JSONObject arguments) throws Exception {
        return handler.run(arguments == null ? new JSONObject() : arguments);
    }

    /** OpenAI function-tool schema. */
    public JSONObject schema() throws JSONException {
        return new JSONObject().put("type", "function").put("function", new JSONObject()
                .put("name", name).put("description", description).put("parameters", parameters));
    }
}
