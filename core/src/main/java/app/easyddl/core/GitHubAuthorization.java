package app.easyddl.core;

import org.json.JSONException;
import org.json.JSONObject;

import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/** GitHub App device authorization for installed clients with no embedded secret. */
public final class GitHubAuthorization {
    public static final URI VERIFY = URI.create("https://github.com/login/device");
    private static final String DEVICE = "/login/device/code";
    private static final String TOKEN = "/login/oauth/access_token";
    private static final int MAX_RESPONSE = 16_384;

    public record App(String clientId, String slug) {
        public App {
            if (clientId == null || !clientId.matches("[A-Za-z0-9._-]{8,120}")
                    || slug == null || !slug.matches("[a-z0-9][a-z0-9-]{0,99}")) {
                throw new IllegalArgumentException("GitHub 同步应用配置无效。");
            }
        }

        public URI installPage() { return URI.create("https://github.com/apps/" + slug + "/installations/new"); }
    }

    public static final class Challenge {
        private final String deviceCode, userCode;
        private final long expiresAt, interval;

        private Challenge(String deviceCode, String userCode, long expiresAt, long interval) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.expiresAt = expiresAt;
            this.interval = interval;
        }

        public String userCode() { return userCode; }
    }

    public record Token(String access, String refresh, long expiresAt, long refreshExpiresAt) {
        public Token {
            if (!GitHubSync.validToken(access) || refresh == null || !refresh.matches("ghr_[A-Za-z0-9_]{20,252}")
                    || expiresAt <= 0 || refreshExpiresAt < expiresAt) {
                throw new IllegalArgumentException("GitHub 授权凭据格式无效。");
            }
        }

        @Override public String toString() { return "GitHub authorization"; }
    }

    @FunctionalInterface interface Transport {
        JSONObject post(String path, Map<String, String> form) throws IOException;
    }

    @FunctionalInterface interface Pause { void sleep(long millis) throws InterruptedException; }

    private final App app;
    private final Transport transport;
    private final LongSupplier now;
    private final Pause pause;

    public GitHubAuthorization(App app) {
        this(app, GitHubSync::openDefault);
    }

    public GitHubAuthorization(App app, GitHubSync.Connections connections) {
        this(app, (path, form) -> request(connections, path, form), System::currentTimeMillis, Thread::sleep);
    }

    GitHubAuthorization(App app, Transport transport, LongSupplier now, Pause pause) {
        this.app = Objects.requireNonNull(app);
        this.transport = transport;
        this.now = now;
        this.pause = pause;
    }

    public Challenge begin() throws IOException {
        var reply = post(DEVICE, Map.of("scope", "offline_access"));
        if (reply.has("error")) throw failure(reply.optString("error"));
        try {
            String code = reply.getString("device_code");
            String user = reply.getString("user_code");
            int interval = reply.getInt("interval");
            if (!code.matches("[A-Za-z0-9_-]{20,400}") || !user.matches("[A-Z0-9]{4}-[A-Z0-9]{4}")
                    || !VERIFY.toString().equals(reply.getString("verification_uri")) || interval < 1 || interval > 60) {
                throw new IOException("GitHub 返回的设备授权信息无效。");
            }
            return new Challenge(code, user, expiry(reply, "expires_in", 3600), interval * 1000L);
        } catch (JSONException malformed) {
            throw new IOException("GitHub 返回的设备授权信息不完整。");
        }
    }

    public Token await(Challenge challenge) throws IOException, InterruptedException {
        var fields = Map.of("device_code", challenge.deviceCode, "grant_type", "urn:ietf:params:oauth:grant-type:device_code");
        long minimum = challenge.interval;
        long delay = minimum;
        while (now.getAsLong() + delay < challenge.expiresAt) {
            pause.sleep(delay);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (now.getAsLong() >= challenge.expiresAt) break;
            JSONObject reply;
            try { reply = post(TOKEN, fields); }
            catch (SocketTimeoutException | SocketException | UnknownHostException unavailable) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                delay = Math.max(delay + 5000L, Math.min(60_000L, delay * 2));
                continue;
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String error = reply.optString("error");
            if (error.isEmpty()) return parseToken(reply);
            if (error.equals("slow_down")) {
                minimum = Math.max(minimum + 5000L, Math.min(3600, reply.optInt("interval")) * 1000L);
                delay = Math.max(minimum, delay);
            } else if (error.equals("authorization_pending")) delay = minimum;
            else throw failure(error);
        }
        throw failure("expired_token");
    }

    public Token refresh(Token token) throws IOException {
        if (now.getAsLong() >= token.refreshExpiresAt) throw new GitHubSync.SignInRequired();
        var reply = post(TOKEN, Map.of("grant_type", "refresh_token", "refresh_token", token.refresh));
        if (reply.has("error")) throw failure(reply.optString("error"));
        return parseToken(reply);
    }

    private Token parseToken(JSONObject reply) throws IOException {
        try {
            if (!"bearer".equalsIgnoreCase(reply.getString("token_type"))) throw new IllegalArgumentException();
            return new Token(reply.getString("access_token"), reply.getString("refresh_token"),
                    expiry(reply, "expires_in", 86_400), expiry(reply, "refresh_token_expires_in", 31_536_000));
        } catch (JSONException | IllegalArgumentException malformed) {
            throw new IOException("GitHub 未提供可更新的授权，请联系应用发布者核对授权配置。");
        }
    }

    private long expiry(JSONObject reply, String field, int max) throws IOException, JSONException {
        int seconds = reply.getInt(field);
        if (seconds < 1 || seconds > max) throw new IOException("GitHub 授权有效期无效。");
        return now.getAsLong() + seconds * 1000L;
    }

    private JSONObject post(String path, Map<String, String> fields) throws IOException {
        var form = new LinkedHashMap<>(fields);
        form.put("client_id", app.clientId);
        return transport.post(path, form);
    }

    private static IOException failure(String error) {
        return switch (error) {
            case "bad_refresh_token", "invalid_grant" -> new GitHubSync.SignInRequired();
            case "access_denied" -> new IOException("GitHub 授权已取消。");
            case "expired_token", "token_expired", "bad_verification_code", "incorrect_device_code" -> new IOException("GitHub 验证码已失效，请重新连接。");
            case "device_flow_disabled", "incorrect_client_credentials" -> new IOException("此版本的 GitHub 授权尚未启用。");
            case "unverified_user_email" -> new IOException("请先在 GitHub 验证账号的邮箱。");
            default -> new IOException("GitHub 暂时无法完成授权。");
        };
    }

    private static JSONObject request(GitHubSync.Connections connections, String path, Map<String, String> form) throws IOException {
        var connection = connections.open(VERIFY.resolve(path));
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(12_000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] body = form.entrySet().stream().map(field -> escape(field.getKey()) + "=" + escape(field.getValue()))
                    .collect(Collectors.joining("&")).getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (var output = connection.getOutputStream()) { output.write(body); }
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) throw new IOException("GitHub 授权地址发生跳转。");
            var stream = status < 300 ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) throw new IOException("GitHub 授权服务暂不可用。");
            try (stream) {
                var result = new ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                for (int count; (count = stream.read(buffer)) != -1;) {
                    if (result.size() + count > MAX_RESPONSE) throw new IOException("GitHub 授权响应过大。");
                    result.write(buffer, 0, count);
                }
                var reply = new JSONObject(new String(result.toByteArray(), StandardCharsets.UTF_8));
                if (status >= 400 && !reply.has("error")) throw new IOException("GitHub 授权请求未获接受。");
                return reply;
            } catch (JSONException invalid) {
                throw new IOException("GitHub 授权响应无法读取。");
            }
        } finally { connection.disconnect(); }
    }

    private static String escape(String value) {
        try { return URLEncoder.encode(value, StandardCharsets.UTF_8.name()); }
        catch (UnsupportedEncodingException unavailable) { throw new AssertionError(unavailable); }
    }
}
