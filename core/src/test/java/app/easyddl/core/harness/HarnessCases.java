package app.easyddl.core.harness;

import app.easyddl.core.AgentPrompt;
import app.easyddl.core.AgentMarkdown;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Shared regression suite for the lightweight harness loop. */
public final class HarnessCases {
    private HarnessCases() {}

    public static void main(String[] args) throws Exception {
        nativeToolThenFinal();
        promptFallback();
        promptModeIsRemembered();
        unknownToolIsReported();
        proposalStopsTheLoop();
        budgetStopsTheLoop();
        concurrentCallsEndWithValidHistory();
        connectionFailureDoesNotRetry();
        transcriptRoundTrips();
        customPromptIsUsedAfterSaving();
        markdownRepliesRenderWithoutLoadingImages();
        System.out.println("PASS harness cases");
    }

    private static void customPromptIsUsedAfterSaving() throws Exception {
        var data = Files.createTempDirectory("easyddl-prompt-test-");
        try {
            require(AgentPrompt.read(data, AgentPrompt.WINDOWS).equals(AgentPrompt.WINDOWS), "default guidance is available");
            var defaultSystem = new JSONObject().put("role", "system").put("content", "使用既定的 JSON 结构");
            var defaultRequest = new JSONObject().put("messages", new JSONArray().put(defaultSystem));
            AgentPrompt.applyToStructuredRequest(defaultRequest, AgentPrompt.effective(data, AgentPrompt.ANDROID));
            require(defaultSystem.getString("content").contains("65/100"), "the Android default request uses a liveliness of 65");
            AgentPrompt.saveTone(data, AgentPrompt.Tone.DEFAULT);
            require(AgentPrompt.effective(data, AgentPrompt.WINDOWS).equals(AgentPrompt.WINDOWS),
                    "neutral tone adds no style guidance");
            String guidance = "先给结论。\n使用简短的中文。";
            AgentPrompt.save(data, guidance, AgentPrompt.WINDOWS);
            String saved = AgentPrompt.read(data, AgentPrompt.WINDOWS);
            var transport = new Scripted(new Transport.ToolsUnsupported(), plainAnswer("{\"final\":\"这里是结论。\"}", 10));
            new Harness(transport, "test-model", new FakeWorkspace(), new Transcript(), Harness.Config.defaults(), saved)
                    .run("查一下作业");
            for (var request : transport.requests) {
                String system = request.getJSONArray("messages").getJSONObject(0).getString("content");
                require(system.startsWith(guidance) && system.contains("由用户确认") && !system.contains("65/100"),
                        "both transport modes must use guidance and retain the confirmation rule");
            }
            var user = new JSONObject().put("role", "user").put("content", "英文作业");
            var system = new JSONObject().put("role", "system").put("content", "使用既定的 JSON 结构");
            var structured = new JSONObject().put("messages", new JSONArray().put(system).put(user));
            AgentPrompt.applyToStructuredRequest(structured, saved);
            require(system.getString("content").startsWith(guidance) && system.getString("content").endsWith("使用既定的 JSON 结构"),
                    "structured clients must retain the app format instructions");
            require(user.getString("content").equals("英文作业"), "custom guidance must not change the user message");
            AgentPrompt.saveTone(data, AgentPrompt.Tone.TOOL);
            require(AgentPrompt.effective(data, AgentPrompt.WINDOWS).startsWith(guidance)
                            && AgentPrompt.effective(data, AgentPrompt.WINDOWS).contains("用表格"),
                    "tool tone applies in addition to the editable prompt");
            AgentPrompt.saveTone(data, AgentPrompt.Tone.BRISK);
            require(AgentPrompt.effective(data, AgentPrompt.ANDROID).contains("65/100"), "brisk mode restores the chosen level");
        } finally {
            AgentPrompt.save(data, AgentPrompt.WINDOWS, AgentPrompt.WINDOWS);
            require(AgentPrompt.read(data, AgentPrompt.ANDROID).equals(AgentPrompt.ANDROID), "restore uses the current platform default");
            Files.deleteIfExists(data.resolve("agent-tone.txt"));
            Files.delete(data);
        }
    }

    private static void markdownRepliesRenderWithoutLoadingImages() {
        String text = """
                在 **12 月 6 日** 截止。

                | 学科 | 截止 |
                | --- | --- |
                | 英语 | `17:00` |

                ![图片](https://example.test/pixel) [学校](https://example.test/) [执行](javascript:alert)
                """;
        String wide = AgentMarkdown.html(text);
        String narrow = AgentMarkdown.narrowHtml(text);
        require(wide.contains("<strong>12 月 6 日</strong>") && wide.contains("<table>") && wide.contains("<tt>17:00</tt>"),
                "desktop replies render bold, tables, and code");
        require(narrow.contains("<strong>学科</strong>") && narrow.contains("英语") && !narrow.contains("<table>"),
                "the compact layout preserves table labels and values");
        require(!wide.contains("<img") && !wide.contains("javascript:") && wide.contains("href=\"https://example.test/\""),
                "images never trigger automatic downloads and only web links are retained");
    }

    private static void nativeToolThenFinal() throws Exception {
        var workspace = new FakeWorkspace();
        var call = toolCall("call-1", "list_items", "{\"status\":\"todo\"}");
        call.getJSONArray("choices").getJSONObject(0).getJSONObject("message").put("reasoning_content", "provider continuation");
        var transport = new Scripted(call, finalAnswer("这周有两项作业。", 30));
        var result = new Harness(transport, "test-model", workspace, new Transcript(), Harness.Config.defaults())
                .run("这周还有哪些作业");
        require(result.stopReason().equals("final"), "native run should finish");
        require(result.answer().equals("这周有两项作业。"), "native answer");
        require(workspace.reads == 1, "read tool should run exactly once");
        require(transport.requests.size() == 2, "two model calls");
        require(transport.requests.getFirst().has("tools"), "native request advertises tools");
        var system = transport.requests.getFirst().getJSONArray("messages").getJSONObject(0).getString("content");
        require(system.contains("DDL 管理助手") && system.contains("随和") && system.contains("propose_rule_plan"),
                "the agent is grounded in the app identity and persistent rule capability");
        require(system.contains("65/100"), "the Windows default request uses a liveliness of 65");
        require(transport.requests.get(1).getJSONArray("messages").getJSONObject(2).optString("reasoning_content").equals("provider continuation"),
                "provider reasoning is replayed for its native tool call and stays outside the answer");
        require(result.transcript().size() == 4, "user, assistant, tool, assistant");
        require(result.transcript().spentTokens() == 30, "usage is charged");
    }

    private static void promptFallback() throws Exception {
        var workspace = new FakeWorkspace();
        var transport = new Scripted(
                new Transport.ToolsUnsupported(),
                plainAnswer("{\"tool\":\"list_items\",\"arguments\":{}}", 10),
                plainAnswer("{\"final\":\"本周有三项作业。\"}", 10));
        var result = new Harness(transport, "test-model", workspace, new Transcript(), Harness.Config.defaults())
                .run("本周作业");
        require(result.stopReason().equals("final"), "prompt run should finish");
        require(result.answer().equals("本周有三项作业。"), "prompt answer");
        require(workspace.reads == 1, "prompt tool should run");
        require(transport.requests.size() == 3, "native failure then two prompt calls");
        require(!transport.requests.get(1).has("tools"), "prompt request omits tools");
    }

    private static void promptModeIsRemembered() throws Exception {
        var workspace = new FakeWorkspace();
        var transcript = new Transcript();
        new Harness(new Scripted(new Transport.ToolsUnsupported(),
                plainAnswer("{\"final\":\"第一次。\"}", 10)), "test-model", workspace, transcript,
                Harness.Config.defaults()).run("第一次");
        require(transcript.promptOnly(), "prompt-only mode is remembered");

        var second = new Scripted(plainAnswer("{\"final\":\"第二次。\"}", 10));
        var result = new Harness(second, "test-model", workspace, transcript, Harness.Config.defaults())
                .run("第二次");
        require(result.answer().equals("第二次。"), "second run answers");
        require(second.requests.size() == 1, "second run makes one call");
        require(!second.requests.getFirst().has("tools"), "second run skips the native probe");
    }

    private static void unknownToolIsReported() throws Exception {
        var workspace = new FakeWorkspace();
        var transport = new Scripted(
                toolCall("call-1", "delete_everything", "{}"),
                finalAnswer("没有可执行的操作。", 5));
        var result = new Harness(transport, "test-model", workspace, new Transcript(), Harness.Config.defaults())
                .run("删除所有事项");
        require(result.stopReason().equals("final"), "unknown tool should not stop the loop");
        require(workspace.reads == 0, "unknown tool has no side effect");
        var tool = result.transcript().messages().optJSONObject(2);
        require(tool != null && tool.optString("content", "").contains("未知工具"), "error observation");
    }

    private static void proposalStopsTheLoop() throws Exception {
        var workspace = new FakeWorkspace();
        var transport = new Scripted(
                toolCall("call-1", "propose_deadline", "{\"id\":7,\"date\":\"2026-12-05\"}"));
        var result = new Harness(transport, "test-model", workspace, new Transcript(), Harness.Config.defaults())
                .run("把它改到周五");
        require(result.stopReason().equals("proposal"), "proposal stops the loop");
        require(result.proposal() != null, "proposal returned");
        require(result.proposal().tool().equals("propose_deadline"), "proposal tool name");
        require(workspace.proposed == 1, "propose tool was consulted");
        require(workspace.reads == 0, "proposal should not read");
        require(transport.requests.size() == 1, "no further model call after proposal");
    }

    private static void budgetStopsTheLoop() throws Exception {
        var workspace = new FakeWorkspace();
        var expensiveTool = toolCall("call-1", "list_items", "{}");
        expensiveTool.put("usage", new JSONObject().put("prompt_tokens", 250)
                .put("completion_tokens", 250).put("total_tokens", 500));
        var transport = new Scripted(expensiveTool, finalAnswer("不应到达。", 500));
        var result = new Harness(transport, "test-model", workspace, new Transcript(), new Harness.Config(4, 100))
                .run("列出作业");
        require(result.stopReason().equals("budget"), "budget stop reason");
        require(transport.requests.size() == 1, "stops before another model call");
    }

    private static void concurrentCallsEndWithValidHistory() throws Exception {
        var workspace = new FakeWorkspace();
        var response = toolCall("edit", "propose_deadline", "{\"id\":7}");
        var message = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        message.getJSONArray("tool_calls").put(new JSONObject().put("id", "read").put("type", "function")
                .put("function", new JSONObject().put("name", "list_items").put("arguments", "{}")));
        var transcript = new Transcript();
        var result = new Harness(new Scripted(response), "test-model", workspace, transcript, Harness.Config.defaults()).run("校正日期");
        require(result.proposal() != null && workspace.reads == 0 && transcript.size() == 4,
                "pending proposals answer every tool call without running later calls");
        var next = new Scripted(finalAnswer("日期尚未改动。", 24));
        var follow = new Harness(next, "test-model", workspace, transcript, Harness.Config.defaults()).run("改了吗？");
        require(follow.transcript().spentTokens() == 24 && follow.transcript().turns() == 1, "token counters reset on the next request");
    }

    private static void connectionFailureDoesNotRetry() throws Exception {
        var transport = new Scripted(new java.io.IOException("failed"), finalAnswer("unused", 1));
        try {
            new Harness(transport, "test-model", new FakeWorkspace(), new Transcript(), Harness.Config.defaults()).run("查询");
            throw new AssertionError("expected connection error");
        } catch (java.io.IOException expected) {
            require(transport.requests.size() == 1, "only explicit tool incompatibility retries the request");
        }
    }

    private static void transcriptRoundTrips() throws Exception {
        var transcript = new Transcript();
        transcript.append(new JSONObject().put("role", "user").put("content", "你好"));
        transcript.turn();
        transcript.charge(12);
        var copy = Transcript.of(transcript.json());
        require(copy.size() == 1, "messages survive a round trip");
        require(copy.turns() == 0, "counters are not stored in the message array");
        require(copy.messages().getJSONObject(0).getString("content").equals("你好"), "content survives");
    }

    private static final class FakeWorkspace implements Workspace {
        int reads;
        int proposed;

        @Override public List<Tool> tools() {
            var list = new Tool("list_items", "列出本机事项", new JSONObject()
                    .put("type", "object").put("properties", new JSONObject()
                            .put("status", new JSONObject().put("type", "string"))),
                    Tool.Mode.READ, arguments -> {
                        reads++;
                        return Tool.Outcome.read(new JSONObject().put("items", new JSONArray()
                                .put(new JSONObject().put("id", 7).put("title", "作业 7"))));
                    });
            var propose = new Tool("propose_deadline", "提出截止时间校正", new JSONObject()
                    .put("type", "object").put("properties", new JSONObject()
                            .put("id", new JSONObject().put("type", "integer"))
                            .put("date", new JSONObject().put("type", "string"))),
                    Tool.Mode.PROPOSE, arguments -> {
                        proposed++;
                        var proposal = new Proposal("propose_deadline", "将作业 7 改到 2026-12-05",
                                arguments, new Object(), new Object());
                        return Tool.Outcome.propose(new JSONObject().put("ok", true), proposal);
                    });
            return List.of(list, propose);
        }

        @Override public JSONObject context() { return new JSONObject().put("today", "2026-12-04"); }
    }

    private static final class Scripted implements Transport {
        private final Deque<Object> steps = new ArrayDeque<>();
        final List<JSONObject> requests = new ArrayList<>();

        Scripted(Object... steps) {
            for (Object step : steps) this.steps.add(step);
        }

        @Override public JSONObject complete(JSONObject request) throws Exception {
            requests.add(request);
            Object next = steps.poll();
            if (next instanceof Exception failure) throw failure;
            if (next == null) throw new IllegalStateException("script exhausted");
            return (JSONObject) next;
        }
    }

    private static JSONObject toolCall(String id, String name, String arguments) {
        return new JSONObject().put("choices", new JSONArray().put(new JSONObject().put("message",
                new JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
                        .put("tool_calls", new JSONArray().put(new JSONObject()
                                .put("id", id).put("type", "function")
                                .put("function", new JSONObject().put("name", name).put("arguments", arguments)))))));
    }

    private static JSONObject finalAnswer(String text, int tokens) {
        int input = tokens / 2;
        return new JSONObject().put("choices", new JSONArray().put(new JSONObject().put("message",
                new JSONObject().put("role", "assistant").put("content", text))))
                .put("usage", new JSONObject().put("prompt_tokens", input)
                        .put("completion_tokens", tokens - input).put("total_tokens", tokens));
    }

    private static JSONObject plainAnswer(String content, int tokens) {
        return finalAnswer(content, tokens);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
