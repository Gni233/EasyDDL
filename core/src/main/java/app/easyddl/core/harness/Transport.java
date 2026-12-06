package app.easyddl.core.harness;

import org.json.JSONObject;

/** Sends one Chat Completions request and returns the raw response object. */
public interface Transport {
    JSONObject complete(JSONObject request) throws Exception;

    /** The service explicitly rejected the tool protocol, so a plain JSON request may be retried. */
    final class ToolsUnsupported extends Exception {
        public ToolsUnsupported() { super("模型服务不支持工具调用。"); }
    }
}
