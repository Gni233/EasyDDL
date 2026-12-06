package app.easyddl.core.harness;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Bridges the two wire formats the harness supports: native OpenAI tools/tool_calls, and a
 * prompt-only JSON protocol used when an endpoint does not support tool calling.
 */
final class HarnessProtocol {
    private HarnessProtocol() {}

    record Call(String id, String name, JSONObject arguments, String rawArguments) {}
    record Reply(String content, List<Call> calls, String reasoning) {
        Reply { calls = List.copyOf(calls); }
        boolean hasCalls() { return !calls.isEmpty(); }
    }

    static JSONObject nativeRequest(String model, JSONArray messages, List<Tool> tools) throws JSONException {
        var specs = new JSONArray();
        for (Tool tool : tools) specs.put(tool.schema());
        return new JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("tools", specs)
                .put("tool_choice", "auto")
                .put("stream", false)
                .put("temperature", 0)
                .put("max_tokens", 1200);
    }

    static JSONObject promptRequest(String model, JSONArray messages) throws JSONException {
        return new JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("stream", false)
                .put("temperature", 0)
                .put("max_tokens", 1200);
    }

    static String content(JSONObject response) throws Exception {
        var choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IllegalArgumentException("模型没有返回可用结果。");
        var message = choices.optJSONObject(0) == null ? null : choices.optJSONObject(0).optJSONObject("message");
        if (message == null) throw new IllegalArgumentException("模型没有返回可用结果。");
        var content = message.opt("content");
        return content instanceof String text ? text : "";
    }

    static Reply nativeReply(JSONObject response) throws Exception {
        var choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IllegalArgumentException("模型没有返回可用结果。");
        var message = choices.optJSONObject(0) == null ? null : choices.optJSONObject(0).optJSONObject("message");
        if (message == null) throw new IllegalArgumentException("模型没有返回可用结果。");
        var content = message.opt("content") instanceof String text ? text : "";
        var rawCalls = message.optJSONArray("tool_calls");
        var calls = new ArrayList<Call>();
        if (rawCalls != null) {
            if (rawCalls.length() > 8) throw new IllegalArgumentException("模型一次请求了过多操作，请缩小范围。");
            var ids = new java.util.HashSet<String>();
            for (int index = 0; index < rawCalls.length(); index++) {
                var call = rawCalls.optJSONObject(index);
                if (call == null) continue;
                var function = call.optJSONObject("function");
                if (function == null) continue;
                String name = function.optString("name", "");
                if (name.isBlank()) continue;
                var arguments = readArguments(function.opt("arguments"));
                String raw = arguments == null ? "{}" : arguments.toString();
                String id = call.optString("id", "");
                if (id.isBlank() || id.length() > 160 || !ids.add(id)) throw new IllegalArgumentException("模型工具调用标识无效。");
                calls.add(new Call(id, name, arguments, raw));
            }
        }
        return new Reply(content, calls, message.optString("reasoning_content", ""));
    }

    static Reply promptReply(String content) throws JSONException {
        JSONObject object;
        try {
            object = jsonObject(content);
        } catch (Exception natural) {
            return new Reply(content == null ? "" : content, List.of(), "");
        }
        if (object.has("final")) return new Reply(object.optString("final", ""), List.of(), "");
        String tool = object.optString("tool", "");
        if (tool.isBlank()) return new Reply(content == null ? "" : content, List.of(), "");
        var arguments = object.optJSONObject("arguments");
        if (arguments == null) arguments = readArguments(object.opt("arguments"));
        return new Reply("", List.of(new Call("call_0", tool, arguments, arguments == null ? "{}" : arguments.toString())), "");
    }

    static JSONObject readArguments(Object value) {
        if (value instanceof JSONObject object) return object.toString().length() <= 4000 ? object : null;
        if (!(value instanceof String text) || text.isBlank() || text.length() > 4000) return null;
        try { return new JSONObject(text); }
        catch (JSONException invalid) { return null; }
    }

    static JSONObject jsonObject(String raw) throws Exception {
        String text = raw == null ? "" : raw.strip();
        if (text.startsWith("```")) {
            int line = text.indexOf('\n');
            int end = text.lastIndexOf("```");
            if (line >= 0 && end > line) text = text.substring(line + 1, end).strip();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IllegalArgumentException("不是 JSON 对象。");
        return new JSONObject(text.substring(start, end + 1));
    }

    static JSONObject assistantMessage(Reply reply) throws JSONException {
        var normalized = new JSONArray();
        for (Call call : reply.calls()) {
            normalized.put(new JSONObject()
                    .put("id", call.id())
                    .put("type", "function")
                    .put("function", new JSONObject()
                            .put("name", call.name())
                            .put("arguments", call.rawArguments())));
        }
        var message = new JSONObject()
                .put("role", "assistant")
                .put("content", JSONObject.NULL)
                .put("tool_calls", normalized);
        // Thinking-enabled DeepSeek expects its original reasoning on subsequent tool turns.
        if (!reply.reasoning().isEmpty()) message.put("reasoning_content", reply.reasoning());
        return message;
    }

    static JSONObject toolMessage(Call call, JSONObject observation) throws JSONException {
        return new JSONObject()
                .put("role", "tool")
                .put("tool_call_id", call.id())
                .put("name", call.name())
                .put("content", observation.toString());
    }

    static JSONObject promptToolResult(Call call, JSONObject observation) throws JSONException {
        return new JSONObject()
                .put("tool", call.name())
                .put("result", observation);
    }
}
