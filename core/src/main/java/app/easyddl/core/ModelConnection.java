package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public final class ModelConnection {
    public static final String TEST = "测试连接";
    public static final String TEST_HINT = "测试会发送一条固定样例。";
    public static final String TESTING = "正在测试模型连接…";
    public static final String READY = "连接可用，模型返回了可读取的 JSON。";
    private static final String COMPLETIONS = "/chat/completions";

    public static final class Failure extends IOException {
        private Failure(String message) { super(message); }
    }

    public static final class SetupRequired extends IllegalArgumentException {
        SetupRequired(String message) { super(message); }
    }

    private ModelConnection() {}

    public static JSONObject testRequest(String model) throws Exception {
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content",
                "This is a connection test. Return only this JSON object: {\"ok\":true}."))
                .put(new JSONObject().put("role", "user").put("content", "Test the JSON reply."));
        return ModelRules.jsonRequest(model, messages, 96).put("stream", false).put("max_tokens", 96);
    }

    public static void checkTestReply(String reply) throws Failure {
        try {
            if (Boolean.TRUE.equals(ModelRules.object(reply).opt("ok"))) return;
        } catch (Exception invalid) {
            throw testFormat();
        }
        throw testFormat();
    }

    private static Failure testFormat() {
        return new Failure("模型已响应，但回复无法通过 JSON 测试。请检查模型标识和 JSON 输出支持。");
    }

    public static URI modelsEndpoint(URI completions) {
        return modelsEndpoint(completions, false);
    }

    public static URI modelsEndpoint(URI completions, boolean allowLoopbackHttp) {
        String path = completions.getRawPath();
        boolean secure = "https".equalsIgnoreCase(completions.getScheme());
        boolean local = allowLoopbackHttp && "http".equalsIgnoreCase(completions.getScheme()) && loopback(completions);
        if ((!secure && !local) || completions.getHost() == null
                || completions.getRawUserInfo() != null || completions.getRawQuery() != null
                || completions.getRawFragment() != null || path == null || !path.endsWith(COMPLETIONS)) {
            throw new IllegalArgumentException("请输入有效的 HTTPS 模型地址。");
        }
        String address = completions.toString();
        return URI.create(address.substring(0, address.length() - COMPLETIONS.length()) + "/models");
    }

    public static List<String> modelIds(String response) throws Failure {
        JSONArray rows;
        try { rows = new JSONObject(response).optJSONArray("data"); }
        catch (Exception invalid) { throw modelListFormat(); }
        if (rows == null) throw modelListFormat();
        var ids = new LinkedHashSet<String>();
        for (int i = 0; i < rows.length() && ids.size() < 512; i++) {
            var row = rows.optJSONObject(i);
            if (row != null && row.opt("id") instanceof String id && !id.isEmpty() && id.length() <= 160
                    && id.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)
                            || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) throw new Failure("服务未列出可选模型。可以手动填写模型名称并测试连接。");
        return List.copyOf(ids);
    }

    private static Failure modelListFormat() {
        return new Failure("未读到模型列表。可以手动填写模型名称并测试连接。");
    }

    public static Failure modelListHttp(int status) {
        if (status == 404 || status == 405 || status == 501) {
            return new Failure("此服务未提供模型列表。可以手动填写模型名称并测试连接。");
        }
        if (status == 400 || status == 422) return modelListFormat();
        return http(status);
    }

    public static Failure http(int status) {
        String detail = switch (status) {
            case 401, 403 -> "验证失败，请检查 API Key 及该模型的访问权限。";
            case 404, 405 -> "找不到此模型或 Chat Completions 接口，请核对地址和模型标识。";
            case 400, 422 -> "服务拒绝请求，请核对模型标识和 JSON 输出支持。";
            case 429 -> "请求受限，请检查服务额度或稍后重试。";
            default -> status >= 500 ? "模型服务暂时出错，请稍后重试。"
                    : status >= 300 && status < 400 ? "服务返回了跳转，请填写最终 API 地址。" : "请检查模型服务设置。";
        };
        return new Failure("模型接口返回 HTTP " + status + "。" + detail);
    }

    public static Failure network(URI endpoint, IOException error) {
        if (error instanceof Failure failure) return failure;
        if (error instanceof SSLException) return new Failure(tailscaleAddress(endpoint.getHost())
                ? "私网模型的 HTTPS 验证失败。请使用 Tailscale Serve 显示的完整域名和端口，并核对设备时间。"
                : "模型服务的 HTTPS 验证失败，请检查证书和设备时间。");
        if (error instanceof SocketTimeoutException) return new Failure("模型请求超时，请检查服务是否忙碌，或稍后重试。");
        String host = endpoint.getHost();
        if (tailscaleAddress(host)) {
            if (error instanceof UnknownHostException) {
                return new Failure("找不到私网模型域名。请确认设备与模型电脑连接了同一个 Tailscale 网络，且分流设置允许EasyDDL使用该网络。");
            }
            if (error instanceof ConnectException || error instanceof NoRouteToHostException) {
                return new Failure("无法连接私网模型端口。请确认模型电脑在线，并核对 Tailscale Serve 的 HTTPS 端口。");
            }
        }
        if (error instanceof UnknownHostException) return new Failure("找不到模型服务域名，请检查地址和网络。");
        if (error instanceof ConnectException && loopback(endpoint)) {
            return new Failure("当前设备无法连到本机模型端口，请启动模型服务并核对端口。");
        }
        return new Failure("无法连接模型服务，请检查接口地址、网络和服务状态。");
    }

    public static boolean tailscaleAddress(String host) {
        if (host == null) return false;
        String name = host.toLowerCase(Locale.ROOT);
        return name.endsWith(".ts.net") || name.endsWith(".ts.net.") || name.startsWith("[fd7a:115c:a1e0:")
                || name.matches("100\\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])(?:\\.\\d{1,3}){2}");
    }

    public static boolean loopback(URI endpoint) {
        String host = endpoint.getHost();
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
    }

    public static Failure format() { return new Failure("服务已响应，但未返回可读取的模型内容。请核对 Chat Completions 接口。"); }
    public static String content(String response) throws Failure {
        try {
            String result = ModelRules.completionText(response);
            if (!result.isBlank()) return result;
        } catch (Exception invalid) {
            throw format();
        }
        throw format();
    }

    public static Failure tooLong() { return new Failure("模型回复过长。"); }
    public static Failure keyUnavailable() { return new Failure("无法读取本机保存的 API Key，请在模型配置中重新输入。"); }
    public static Failure settingsChanged() { return new Failure("模型设置已变化，请重新确认后再试。"); }
}
