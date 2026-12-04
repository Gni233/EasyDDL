package app.luohui.windows;

import app.luohui.core.DeadlineEdit;
import java.time.ZoneId;

import app.luohui.core.InstructionPlan;
import app.luohui.core.AgendaQuery;
import app.luohui.core.AppAgenda;
import app.luohui.core.AppNotice;
import app.luohui.core.ApplicationIntake;
import app.luohui.core.AgendaAction;
import app.luohui.core.AgendaItemAction;
import app.luohui.core.AgendaItemQuery;
import app.luohui.core.SubmissionQuestion;

import app.luohui.core.Intake;
import app.luohui.core.ModelRules;
import app.luohui.core.ModelConnection;
import app.luohui.core.ModelUsage;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.ScopeAdjustment;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

final class DesktopModel {
    private static final int MODEL_LIST_LIMIT = 1_048_576;

    record Configuration(String endpoint, String model) {
        boolean configured() {
            return !endpoint.isBlank() && !model.isBlank();
        }

        boolean matchesAddress(String address) {
            try { return endpoint.equals(DesktopModel.endpoint(address).toString()); }
            catch (IllegalArgumentException invalid) { return false; }
        }
    }
    record SearchTerms(List<String> homework, List<String> general) {}

    private final Path directory;
    private final ModelUsage usage;

    DesktopModel(Path directory) {
        this.directory = directory;
        usage = new ModelUsage(directory);
    }

    ModelUsage.Snapshot usage() { return usage.snapshot(); }

    Configuration configuration() throws IOException {
        Properties values = new Properties();
        Path path = directory.resolve("model.properties");
        if (Files.isRegularFile(path)) {
            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                values.load(reader);
            }
        }
        return new Configuration(values.getProperty("endpoint", ""), values.getProperty("model", "cn:deepseek-v4.1-flash"));
    }

    void configure(String input, String model, char[] key, boolean clearKey) throws Exception {
        var draft = draft(input, model, key);
        URI target = URI.create(draft.endpoint());
        Path protectedKey = keyFile(target);
        if (key.length != 0) WindowsBridge.writeKey(protectedKey, key);
        else if (clearKey) Files.deleteIfExists(protectedKey);
        Properties values = new Properties();
        values.put("endpoint", target.toString());
        values.put("model", draft.model());
        Files.createDirectories(directory);
        Path pending = Files.createTempFile(directory, "model-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(pending, StandardCharsets.UTF_8)) {
                values.store(writer, "Luohui model settings");
            }
            Path config = directory.resolve("model.properties");
            try {
                Files.move(pending, config, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(pending, config, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    void testConnection(String address, String model, char[] typed, boolean clearKey) throws Exception {
        var draft = draft(address, model, typed);
        var endpoint = URI.create(draft.endpoint());
        ModelConnection.checkTestReply(complete(endpoint, ModelConnection.testRequest(draft.model()),
                draftSecret(endpoint, typed, clearKey), 4_000, 10_000));
    }

    List<String> listModels(String address, char[] typed, boolean clearKey) throws Exception {
        var endpoint = endpoint(address);
        validateKey(typed);
        var models = ModelConnection.modelsEndpoint(endpoint, true);
        var connection = connection(models, draftSecret(endpoint, typed, clearKey), 4_000, 10_000);
        try {
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw ModelConnection.modelListHttp(status);
            try (var input = connection.getInputStream()) {
                byte[] reply = input.readNBytes(MODEL_LIST_LIMIT + 1);
                if (reply.length > MODEL_LIST_LIMIT) throw ModelConnection.tooLong();
                return ModelConnection.modelIds(new String(reply, StandardCharsets.UTF_8));
            }
        } catch (IOException failure) {
            throw ModelConnection.network(models, failure);
        } finally {
            connection.disconnect();
        }
    }

    private String draftSecret(URI endpoint, char[] typed, boolean clearKey) throws Exception {
        if (typed.length != 0) return new String(typed);
        if (clearKey) return "";
        var confirmed = configuration();
        return confirmed.configured() && confirmed.endpoint().equals(endpoint.toString()) ? secret(endpoint) : "";
    }

    private static Configuration draft(String address, String model, char[] key) {
        URI endpoint = endpoint(address);
        String name = model.trim();
        if (name.isBlank() || name.length() > 160) throw new IllegalArgumentException("请输入有效的模型名称。");
        validateKey(key);
        return new Configuration(endpoint.toString(), name);
    }

    private static void validateKey(char[] key) {
        if (key.length > 2048) throw new IllegalArgumentException("API Key 超出可保存长度。");
        for (char value : key) if (Character.isISOControl(value)) throw new IllegalArgumentException("API Key 格式无效。");
    }

    boolean hasKey(Configuration config) {
        try {
            return config.configured() && Files.exists(keyFile(endpoint(config.endpoint())));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    SearchTerms chatSearchTerms(Configuration config, String service, Intake.Rule rule, String course) throws Exception {
        var scope = new JSONObject().put("类型", rule.kinds().stream().map(kind -> kind.label).toList()).put("指定词", rule.keywords());
        if (!rule.excludedKeywords().isEmpty()) scope.put("排除词", rule.excludedKeywords());
        if (!rule.topicKeywords().isEmpty()) scope.put("其他主题", rule.topicKeywords());
        if (!course.isBlank()) scope.put("用户指定的当前学期作业课程", course);
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content",
                "为" + service + "聊天记录生成能搜到实际公告的中文用词。每个词最多十字，每类一到三个。"
                        + "homework 只包含作业、实验报告、补交等作业通知用词。general 用于报名、资料及其他主题公告。"
                        + "同一个词可能适用于两类，例如截止。按要求涉及的类型生成，未涉及的一组返回空数组。"
                        + "关键词用于搜索正文。排除词仅用于应用筛选，不要用它们作为搜索词。课程和群名称由应用单独匹配。"
                        + "只返回形如 {\"homework\":[\"实验报告\"],\"general\":[\"名额\"]} 的 JSON。"))
                .put(new JSONObject().put("role", "user").put("content", scope.toString()));
        var reply = ModelRules.object(complete(config, ModelRules.jsonRequest(config.model(), messages, 800)));
        return new SearchTerms(searchWords(reply.optJSONArray("homework")), searchWords(reply.optJSONArray("general")));
    }

    private static List<String> searchWords(JSONArray words) {
        var result = new ArrayList<String>();
        if (words != null) for (int i = 0; i < Math.min(3, words.length()); i++) {
            if (words.opt(i) instanceof String text) result.add(text.strip());
        }
        return List.copyOf(result);
    }

    HomeworkPatterns.Rules learnHomework(Configuration config, HomeworkPatterns.Corpus corpus) throws Exception {
        return HomeworkPatterns.response(complete(config, HomeworkPatterns.request(config.model(), corpus)), corpus);
    }

    InstructionPlan instructionPlan(Configuration config, String text, InstructionPlan.Snapshot before, AgendaQuery previous) throws Exception {
        return InstructionPlan.model(config.model(), text, before, previous, request -> complete(config, request));
    }

    InstructionPlan adjustScope(Configuration config, InstructionPlan.Snapshot before, ScopeAdjustment.Target target, String text) throws Exception {
        return ScopeAdjustment.model(config.model(), before, target, text, request -> complete(config, request));
    }

    Intake.Scope appNoticeScope(Configuration config, String text, Intake.Scope existing,
                                 app.luohui.core.InstructionMemory memory) throws Exception {
        return AppNotice.modelScope(config.model(), text, existing, memory, request -> complete(config, request));
    }

    List<AppNotice.Request> applicationIntake(Configuration config, ApplicationIntake.Input input) throws Exception {
        return input.model(config.model(), request -> complete(config, request));
    }

    AgendaQuery applicationQuery(Configuration config, AppAgenda.Request query, java.time.LocalDate today,
                                 app.luohui.core.InstructionMemory memory) throws Exception {
        return query.model(config.model(), today, memory, request -> complete(config, request));
    }

    DeadlineEdit deadline(Configuration config, String text, long now, ZoneId zone) throws Exception {
        return DeadlineEdit.model(config.model(), text, now, zone, request -> complete(config, request));
    }

    AgendaAction itemAction(Configuration config, AgendaItemAction action) throws Exception {
        return action.model(config.model(), request -> complete(config, request));
    }

    AgendaItemQuery itemQuestion(Configuration config, String question, List<AgendaItemQuery.Field> previousFields) throws Exception {
        return AgendaItemQuery.modelFollowUp(config.model(), question, previousFields, request -> complete(config, request));
    }

    app.luohui.core.DuplicateQuestion duplicateQuestion(Configuration config, String text, boolean scoped) throws Exception {
        return app.luohui.core.DuplicateQuestion.model(config.model(), text, scoped, request -> complete(config, request));
    }

    SubmissionQuestion submissionQuestion(Configuration config, String question) throws Exception {
        return SubmissionQuestion.model(config.model(), question, request -> complete(config, request));
    }

    app.luohui.core.CustomAppearance appearance(Configuration config, app.luohui.core.CustomAppearance current, String text)
            throws Exception {
        return app.luohui.core.CustomAppearance.reply(complete(config, current.request(config.model(), text)));
    }

    private String complete(Configuration config, JSONObject request) throws Exception {
        URI endpoint = endpoint(config.endpoint());
        return complete(endpoint, request, secret(endpoint), 8_000, 90_000);
    }

    private String secret(URI endpoint) throws Exception {
        try { return WindowsBridge.readKey(keyFile(endpoint)); }
        catch (IOException unavailable) { throw ModelConnection.keyUnavailable(); }
    }

    private static HttpURLConnection connection(URI endpoint, String secret, int connectTimeout, int readTimeout) throws IOException {
        if (secret.chars().anyMatch(Character::isISOControl)) throw ModelConnection.keyUnavailable();
        var url = endpoint.toURL();
        var connection = (HttpURLConnection) (ModelConnection.loopback(endpoint) ? url.openConnection(Proxy.NO_PROXY) : url.openConnection());
        connection.setConnectTimeout(connectTimeout);
        connection.setReadTimeout(readTimeout);
        connection.setInstanceFollowRedirects(false);
        if (!secret.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + secret);
        return connection;
    }

    private String complete(URI endpoint, JSONObject request, String secret, int connectTimeout, int readTimeout) throws Exception {
        boolean streaming = request.optBoolean("stream", true);
        byte[] payload = request.put("stream", streaming).put("max_tokens", request.optInt("max_tokens", 800)).toString().getBytes(StandardCharsets.UTF_8);
        var connection = connection(endpoint, secret, connectTimeout, readTimeout);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        connection.setRequestProperty("Accept", streaming ? "text/event-stream, application/json" : "application/json");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(payload.length);
        try {
            try (var output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw ModelConnection.http(status);
            var measured = new java.util.concurrent.atomic.AtomicReference<ModelUsage.Tokens>();
            try (var input = connection.getInputStream()) {
                String format = connection.getContentType();
                if (format != null && format.toLowerCase(Locale.ROOT).startsWith("text/event-stream")) {
                    try { return streamContent(input, measured::set); }
                    catch (IOException failure) { throw failure; }
                    catch (Exception invalid) { throw ModelConnection.format(); }
                }
                byte[] reply = input.readNBytes(128_001);
                if (reply.length > 128_000) throw ModelConnection.tooLong();
                String raw = new String(reply, StandardCharsets.UTF_8);
                measured.set(ModelUsage.tokens(raw));
                return ModelConnection.content(raw);
            } finally {
                usage.record(measured.get());
            }
        } catch (IOException failure) {
            throw ModelConnection.network(endpoint, failure);
        } finally {
            connection.disconnect();
        }
    }

    /** Sends one non-streaming request and returns the raw response, so callers can read tool calls. */
    JSONObject toolRequest(Configuration config, JSONObject request) throws Exception {
        URI endpoint = endpoint(config.endpoint());
        byte[] payload = request.put("stream", false).put("max_tokens", request.optInt("max_tokens", 1200))
                .toString().getBytes(StandardCharsets.UTF_8);
        var connection = connection(endpoint, secret(endpoint), 8_000, 90_000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        connection.setRequestProperty("Accept", "application/json");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(payload.length);
        var measured = new java.util.concurrent.atomic.AtomicReference<ModelUsage.Tokens>();
        try {
            try (var output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                if ((status == 400 || status == 422 || status == 501) && request.has("tools") && rejectsTools(connection)) {
                    throw new app.luohui.core.harness.Transport.ToolsUnsupported();
                }
                throw ModelConnection.http(status);
            }
            try (var input = connection.getInputStream()) {
                byte[] reply = input.readNBytes(128_001);
                if (reply.length > 128_000) throw ModelConnection.tooLong();
                String raw = new String(reply, StandardCharsets.UTF_8);
                measured.set(ModelUsage.tokens(raw));
                try {
                    return new JSONObject(raw);
                } catch (Exception invalid) {
                    throw ModelConnection.format();
                }
            }
        } catch (IOException failure) {
            throw ModelConnection.network(endpoint, failure);
        } finally {
            usage.record(measured.get());
            connection.disconnect();
        }
    }

    private static boolean rejectsTools(HttpURLConnection connection) {
        try (var error = connection.getErrorStream()) {
            if (error == null) return false;
            String detail = new String(error.readNBytes(4096), StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
            return detail.matches("(?s).*(?:\\btools?\\b|tool_choice|tool.call|function.call).*")
                    && detail.matches("(?s).*(?:unsupported|not supported|does not support|unrecognized|unknown parameter|not allowed).*");
        } catch (IOException unavailable) { return false; }
    }

    private static String streamContent(InputStream input, java.util.function.Consumer<ModelUsage.Tokens> measured) throws Exception {
        StringBuilder text = new StringBuilder();
        StringBuilder event = new StringBuilder();
        try (var reader = new BufferedReader(new InputStreamReader(new BoundedStream(input), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.isEmpty()) {
                    if (applyEvent(event, text, measured)) break;
                    event.setLength(0);
                } else if (line.startsWith("data:")) {
                    if (!event.isEmpty()) event.append('\n');
                    String data = line.substring(5);
                    event.append(data.startsWith(" ") ? data.substring(1) : data);
                }
            }
            if (!event.isEmpty()) applyEvent(event, text, measured);
        }
        String content = text.toString();
        if (content.isBlank()) throw ModelConnection.format();
        return content;
    }

    private static boolean applyEvent(StringBuilder event, StringBuilder text, java.util.function.Consumer<ModelUsage.Tokens> measured) throws Exception {
        if (event.isEmpty()) return false;
        if ("[DONE]".contentEquals(event)) return true;
        JSONObject update = new JSONObject(event.toString());
        var usage = ModelUsage.tokens(update);
        if (usage != null) measured.accept(usage);
        if (update.has("error")) throw ModelConnection.format();
        var options = update.optJSONArray("choices");
        if (options == null || options.isEmpty()) return false;
        JSONObject change = options.getJSONObject(0).optJSONObject("delta");
        if (change != null && change.opt("content") instanceof String token) {
            if (text.length() + token.length() > 128_000) throw ModelConnection.tooLong();
            text.append(token);
        }
        return false;
    }

    private static final class BoundedStream extends FilterInputStream {
        private int remaining = 512_000;

        BoundedStream(InputStream input) {
            super(input);
        }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0 && --remaining < 0) throw ModelConnection.tooLong();
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, Math.min(remaining + 1, length));
            if (count > 0 && (remaining -= count) < 0) throw ModelConnection.tooLong();
            return count;
        }
    }

    static URI endpoint(String value) {
        URI parsed;
        try {
            parsed = URI.create(value.strip());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("请输入有效的模型接口地址。");
        }
        if (parsed.getHost() == null || parsed.getRawUserInfo() != null || parsed.getRawQuery() != null ||
                parsed.getRawFragment() != null || !("https".equalsIgnoreCase(parsed.getScheme()) ||
                "http".equalsIgnoreCase(parsed.getScheme()) && ModelConnection.loopback(parsed))) {
            throw new IllegalArgumentException("本机可用 HTTP，其它地址须使用 HTTPS。地址不要包含凭据或查询参数。");
        }
        String path = parsed.getRawPath();
        String withoutTrailing = parsed.toString().replaceFirst("/+$", "");
        if (withoutTrailing.endsWith("/chat/completions")) return URI.create(withoutTrailing);
        return URI.create(withoutTrailing + (path.isEmpty() || path.equals("/") ? "/v1" : "") + "/chat/completions");
    }

    Path keyFile(URI endpoint) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(endpoint.toString().getBytes(StandardCharsets.UTF_8));
            return directory.resolve("model-" + HexFormat.of().formatHex(digest, 0, 16) + ".dpapi");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
