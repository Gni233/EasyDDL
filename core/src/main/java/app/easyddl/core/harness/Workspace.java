package app.easyddl.core.harness;

import org.json.JSONObject;

import java.util.List;

/**
 * Platform adapter. The harness only sees the tools and a small read-only context; the platform
 * decides how items, evidence and confirmations map onto its own store.
 */
public interface Workspace {
    List<Tool> tools();

    /** Read-only context injected into the system prompt, e.g. today, zone and item counts. */
    JSONObject context() throws Exception;
}
