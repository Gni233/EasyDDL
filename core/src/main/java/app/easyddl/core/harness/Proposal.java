package app.easyddl.core.harness;

import org.json.JSONObject;

import java.util.Objects;

/**
 * A change the agent suggests but never applies. The platform turns the {@code target} and
 * {@code edit} into its own confirmation preview; only the user can commit it.
 */
public record Proposal(String tool, String summary, JSONObject arguments, Object target, Object edit) {
    public Proposal {
        tool = Objects.requireNonNullElse(tool, "");
        summary = Objects.requireNonNullElse(summary, "");
        arguments = arguments == null ? new JSONObject() : arguments;
    }
}
