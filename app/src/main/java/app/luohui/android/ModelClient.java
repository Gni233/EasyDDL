package app.luohui.android;

import app.luohui.core.AgentPrompt;
import app.luohui.core.ModelConnection;
import app.luohui.core.ModelUsage;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.InstructionPlan;
import app.luohui.core.AgendaQuery;
import app.luohui.core.AppAgenda;
import app.luohui.core.AppNotice;
import app.luohui.core.ApplicationIntake;
import app.luohui.core.AgendaAction;
import app.luohui.core.AgendaItemAction;
import app.luohui.core.AgendaItemQuery;
import app.luohui.core.SubmissionQuestion;
import app.luohui.core.DeadlineEdit;
import app.luohui.core.ScopeAdjustment;
import org.json.JSONObject;
import java.time.ZoneId;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

final class ModelClient {
    private static final Object MODEL_SETTINGS = new Object();
    private static final String KEY_ALIAS = "luohui-model-key";
    private static final String CIPHER = "AES/GCM/NoPadding";

    record Configuration(String url, String model) {}
    record TrainingConfiguration(Configuration model, String revision) {
        boolean configured() { return !model.url().isEmpty(); }
    }

    private final Context context;
    private final SharedPreferences store;
    private final ModelUsage usage;

    ModelClient(Context context) {
        this.context = context.getApplicationContext();
        store = context.getSharedPreferences("model", Context.MODE_PRIVATE);
        usage = new ModelUsage(context.getFilesDir().toPath());
    }

    ModelUsage.Snapshot usage() { return usage.snapshot(); }

    Configuration configuration() {
        synchronized (MODEL_SETTINGS) {
            return new Configuration(store.getString("url", ""), store.getString("model", ""));
        }
    }

    TrainingConfiguration trainingConfiguration() {
        synchronized (MODEL_SETTINGS) { return new TrainingConfiguration(configuration(), store.getString("revision", "")); }
    }

    boolean withTrainingConfiguration(TrainingConfiguration expected, java.util.concurrent.Callable<Boolean> action) throws Exception {
        synchronized (MODEL_SETTINGS) { return expected.equals(trainingConfiguration()) && action.call(); }
    }

    boolean hasKey() {
        return store.contains("encrypted");
    }

    boolean usesSavedKey(String address) {
        try {
            String requested = endpoint(address).toString();
            synchronized (MODEL_SETTINGS) { return hasKey() && configuration().url().equals(requested); }
        } catch (IllegalArgumentException invalid) { return false; }
    }

    void configure(String url, String model, String suppliedKey) throws Exception {
        var draft = draft(url, model);
        String secret = pastedKey(suppliedKey);
        synchronized (MODEL_SETTINGS) {
            Configuration old = configuration();
            SharedPreferences.Editor editor = store.edit().putString("url", draft.url()).putString("model", draft.model())
                    .putString("revision", java.util.UUID.randomUUID().toString());
            if (!old.url().equals(draft.url())) editor.remove("encrypted").remove("iv");
            if (!secret.isEmpty()) {
                Cipher cipher = Cipher.getInstance(CIPHER);
                cipher.init(Cipher.ENCRYPT_MODE, key(true));
                String ciphertext = Base64.encodeToString(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
                editor.putString("encrypted", ciphertext).putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
            }
            editor.apply();
        }
        HomeworkLearningJob.request(context);
    }

    void clear() {
        synchronized (MODEL_SETTINGS) { store.edit().clear().putString("revision", java.util.UUID.randomUUID().toString()).apply(); }
        HomeworkLearningJob.request(context);
    }

    void testConnection(String url, String model, String suppliedKey) throws Exception {
        var draft = draft(url, model);
        var endpoint = URI.create(draft.url());
        ModelConnection.checkTestReply(complete(endpoint, ModelConnection.testRequest(draft.model()).toString(),
                requestSecret(endpoint, suppliedKey), 4_000, 10_000));
    }

    List<String> listModels(String url, String suppliedKey) throws Exception {
        var endpoint = endpoint(url);
        return fetchModels(ModelConnection.modelsEndpoint(endpoint), requestSecret(endpoint, suppliedKey));
    }

    private String requestSecret(URI endpoint, String suppliedKey) throws ModelConnection.Failure {
        String secret = pastedKey(suppliedKey);
        if (secret.isEmpty()) synchronized (MODEL_SETTINGS) {
            if (configuration().url().equals(endpoint.toString())) secret = readSecret();
        }
        return secret;
    }

    private static List<String> fetchModels(URI endpoint, String secret) throws Exception {
        var connection = connection(endpoint, secret, 4_000, 10_000);
        try {
            connection.setRequestMethod("GET");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw ModelConnection.modelListHttp(status);
            try (InputStream input = connection.getInputStream()) {
                return ModelConnection.modelIds(readBounded(input, 1_048_576));
            }
        } catch (IOException failure) {
            throw ModelConnection.network(endpoint, failure);
        } finally {
            connection.disconnect();
        }
    }

    private static Configuration draft(String url, String model) {
        URI endpoint = endpoint(url);
        String name = model.trim();
        if (name.isEmpty() || name.length() > 160) throw new IllegalArgumentException("请输入模型名称。");
        return new Configuration(endpoint.toString(), name);
    }

    static String pastedKey(String value) {
        int first = 0;
        int end = value.length();
        while (first < end && pastePadding(value.charAt(first))) first++;
        while (end > first && pastePadding(value.charAt(end - 1))) end--;
        String secret = value.substring(first, end);
        if (secret.length() > 2_048) throw new IllegalArgumentException("API Key 超出可保存长度。");
        if (secret.chars().anyMatch(c -> Character.isISOControl(c) || pastePadding(c))) {
            throw new IllegalArgumentException("API Key 含空格、换行或不可见字符，请只粘贴密钥。");
        }
        return secret;
    }

    private static boolean pastePadding(int character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character) || character == '\ufeff' || character == '\u200b';
    }

    HomeworkPatterns.Rules learnHomework(TrainingConfiguration expected, HomeworkPatterns.Corpus corpus) throws Exception {
        var settings = expected.model();
        var endpoint = endpoint(settings.url());
        String request = HomeworkPatterns.request(settings.model(), corpus).toString();
        String secret;
        synchronized (MODEL_SETTINGS) {
            if (!expected.configured() || !expected.equals(trainingConfiguration())) throw ModelConnection.settingsChanged();
            secret = readSecret();
        }
        return HomeworkPatterns.response(complete(endpoint, request, secret, 10_000, 30_000), corpus);
    }

    InstructionPlan instructionPlan(String instruction, InstructionPlan.Snapshot before, AgendaQuery previous) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return InstructionPlan.model(settings.model(), instruction, before, previous, request -> complete(settings, request));
    }

    InstructionPlan adjustScope(InstructionPlan.Snapshot before, ScopeAdjustment.Target target, String text) throws Exception {
        var settings = configuration();
        return ScopeAdjustment.model(settings.model(), before, target, text, request -> complete(settings, request));
    }

    app.luohui.core.Intake.Scope appNoticeScope(String requirement, app.luohui.core.Intake.Scope existing,
                                              app.luohui.core.InstructionMemory memory) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return AppNotice.modelScope(settings.model(), requirement, existing, memory,
                request -> complete(settings, request));
    }

    List<AppNotice.Request> applicationIntake(ApplicationIntake.Input input) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return input.model(settings.model(), request -> complete(settings, request));
    }

    AgendaQuery applicationQuery(AppAgenda.Request query, java.time.LocalDate today,
                                 app.luohui.core.InstructionMemory memory) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return query.model(settings.model(), today, memory, request -> complete(settings, request));
    }

    DeadlineEdit deadline(String instruction, long now, ZoneId zone) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return DeadlineEdit.model(settings.model(), instruction, now, zone, request -> complete(settings, request));
    }

    AgendaAction itemAction(AgendaItemAction action) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return action.model(settings.model(), request -> complete(settings, request));
    }

    AgendaItemQuery itemQuestion(String question, List<AgendaItemQuery.Field> previousFields) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return AgendaItemQuery.modelFollowUp(settings.model(), question, previousFields, request -> complete(settings, request));
    }

    app.luohui.core.DuplicateQuestion duplicateQuestion(String text, boolean scoped) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return app.luohui.core.DuplicateQuestion.model(settings.model(), text, scoped, request -> complete(settings, request));
    }

    SubmissionQuestion submissionQuestion(String question) throws Exception {
        var settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        return SubmissionQuestion.model(settings.model(), question, request -> complete(settings, request));
    }

    app.luohui.core.CustomAppearance appearance(Configuration settings, app.luohui.core.CustomAppearance current, String text)
            throws Exception {
        return app.luohui.core.CustomAppearance.reply(complete(settings, current.request(settings.model(), text)));
    }

    private String complete(Configuration settings, JSONObject request) throws Exception {
        URI endpoint = endpoint(settings.url());
        AgentPrompt.applyToStructuredRequest(request, AgentPrompt.effective(context.getFilesDir().toPath(), AgentPrompt.ANDROID));
        String secret;
        synchronized (MODEL_SETTINGS) {
            if (!configuration().equals(settings)) throw ModelConnection.settingsChanged();
            secret = readSecret();
        }
        return complete(endpoint, request.toString(), secret, 10_000, 30_000);
    }

    private String readSecret() throws ModelConnection.Failure {
        try { return readKey(); }
        catch (Exception unavailable) { throw ModelConnection.keyUnavailable(); }
    }

    private String complete(URI endpoint, String request, String secret, int connectTimeout, int readTimeout) throws Exception {
        byte[] payload = request.getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection = connection(endpoint, secret, connectTimeout, readTimeout);
        try {
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw ModelConnection.http(status);
            ModelUsage.Tokens measured = null;
            try (InputStream input = connection.getInputStream()) {
                String raw = readBounded(input, 128_000);
                measured = ModelUsage.tokens(raw);
                return ModelConnection.content(raw);
            } finally {
                usage.record(measured);
            }
        } catch (IOException failure) {
            throw ModelConnection.network(endpoint, failure);
        } finally {
            connection.disconnect();
        }
    }

    private static HttpsURLConnection connection(URI endpoint, String secret, int connectTimeout, int readTimeout) throws IOException {
        if (secret.chars().anyMatch(Character::isISOControl)) throw ModelConnection.keyUnavailable();
        var connection = (HttpsURLConnection) endpoint.toURL().openConnection();
        connection.setConnectTimeout(connectTimeout);
        connection.setReadTimeout(readTimeout);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (!secret.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + secret);
        return connection;
    }

    private static URI endpoint(String raw) {
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("请输入有效的 HTTPS 模型地址。");
        }
        if ("http".equalsIgnoreCase(uri.getScheme()) && ModelConnection.loopback(uri)) {
            throw new IllegalArgumentException("此地址指向当前 Android 设备。请填写这台设备可访问的 HTTPS 模型地址。");
        }
        if ("http".equalsIgnoreCase(uri.getScheme()) && ModelConnection.tailscaleAddress(uri.getHost())) {
            throw new IllegalArgumentException("此地址使用 Tailscale 的 HTTP。请在模型电脑运行 tailscale serve status，复制完整的 HTTPS 地址（含端口）。尚未配置时，请先启用 Tailscale Serve。");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null ||
                uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("模型地址应为 HTTPS，且不应包含账号、查询参数或锚点。");
        }
        String address = raw.trim().replaceFirst("/+$", "");
        if (address.endsWith("/chat/completions")) return URI.create(address);
        return URI.create(address + (uri.getPath().isEmpty() || uri.getPath().equals("/") ? "/v1" : "") + "/chat/completions");
    }

    private String readKey() throws Exception {
        String ciphertext = store.getString("encrypted", "");
        if (ciphertext.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, Base64.decode(store.getString("iv", ""), Base64.NO_WRAP)));
        byte[] plain = cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP));
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static synchronized SecretKey key(boolean create) throws Exception {
        KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
        keystore.load(null);
        if (keystore.containsAlias(KEY_ALIAS)) return (SecretKey) keystore.getKey(KEY_ALIAS, null);
        if (!create) throw new IllegalStateException("无法读取 API Key，请重新输入。");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }

    private static String readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4_096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > limit) throw ModelConnection.tooLong();
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

}
