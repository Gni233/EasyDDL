package app.luohui.android;

import app.luohui.core.Intake;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

final class ModelClient {
    private static final String KEY_ALIAS = "luohui-model-key";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final Pattern KEYWORD_SEPARATOR = Pattern.compile("[、，,\\r\\n]");
    private static final String INSTRUCTIONS = """
            Convert the user's instruction into a subscription draft for a personal information inbox.
            Return one JSON object only with sources, kinds, reminderHours, notifyChanges, and keywords.
            sources must be a nonempty subset of ["QQ","WECHAT","CHAOXING","IMPORT"].
            kinds must be a nonempty subset of ["HOMEWORK","EVENT","REFERENCE","OTHER"].
            reminderHours is an integer from 0 to 168, where 0 turns off deadline reminders.
            notifyChanges is a boolean. keywords is an array of up to eight strings to match literally in a conversation title or message.
            Use keywords for explicit topic or group restrictions. The filters accept any one keyword. An empty array means unrestricted.
            Keep current settings for aspects the user did not mention.
            The app will show this draft for confirmation. Do not add tools, URLs, credentials, or any other outputs.
            """;

    record Configuration(String url, String model) {}

    private final SharedPreferences store;

    ModelClient(Context context) {
        store = context.getSharedPreferences("model", Context.MODE_PRIVATE);
    }

    Configuration configuration() {
        return new Configuration(store.getString("url", ""), store.getString("model", ""));
    }

    boolean hasKey() {
        return store.contains("encrypted");
    }

    void configure(String url, String model, String suppliedKey) throws Exception {
        URI endpoint = endpoint(url);
        String name = model.trim();
        if (name.isEmpty() || name.length() > 160) throw new IllegalArgumentException("请输入模型名称。");
        if (suppliedKey.length() > 2_048 || suppliedKey.indexOf('\n') >= 0 || suppliedKey.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("API Key 格式无效。");
        }
        Configuration old = configuration();
        SharedPreferences.Editor editor = store.edit().putString("url", endpoint.toString()).putString("model", name);
        // Never forward an existing provider credential to a newly configured origin.
        if (!old.url().equals(endpoint.toString())) editor.remove("encrypted").remove("iv");
        if (!suppliedKey.trim().isEmpty()) {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            String ciphertext = Base64.encodeToString(cipher.doFinal(suppliedKey.trim().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            editor.putString("encrypted", ciphertext).putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
        }
        editor.apply();
    }

    void clear() {
        store.edit().clear().apply();
    }

    Intake.Rule draft(String instruction, Intake.Rule current) throws Exception {
        Configuration settings = configuration();
        if (settings.url().isEmpty()) throw new IllegalStateException("请先配置模型。");
        URI endpoint = endpoint(settings.url());
        JSONObject base = new JSONObject();
        base.put("sources", enumArray(current.sources()));
        base.put("kinds", enumArray(current.kinds()));
        base.put("reminderHours", current.reminderHours());
        base.put("notifyChanges", current.notifyChanges());
        base.put("keywords", new JSONArray(current.keywords()));
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", INSTRUCTIONS + "\nCurrent subscription: " + base));
        messages.put(new JSONObject().put("role", "user").put("content", instruction));
        byte[] payload = new JSONObject().put("model", settings.model()).put("messages", messages)
                .toString().getBytes(StandardCharsets.UTF_8);
        String secret = readKey();
        HttpsURLConnection connection = (HttpsURLConnection) endpoint.toURL().openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(30_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (!secret.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + secret);
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(payload.length);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IllegalStateException("模型接口返回 HTTP " + status + "。");
            try (InputStream input = connection.getInputStream()) {
                JSONObject response = new JSONObject(readBounded(input));
                String text = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                return validate(text);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static Intake.Rule validate(String response) throws Exception {
        String plain = response.trim().replaceFirst("^\\x60{3}(?:json)?\\s*", "").replaceFirst("\\s*\\x60{3}$", "");
        JSONObject values = new JSONObject(plain);
        EnumSet<Intake.Source> sources = enumSet(values.getJSONArray("sources"), Intake.Source.class);
        EnumSet<Intake.Kind> kinds = enumSet(values.getJSONArray("kinds"), Intake.Kind.class);
        Object offset = values.get("reminderHours");
        Object change = values.get("notifyChanges");
        if (!(offset instanceof Integer) || !(change instanceof Boolean) || sources.isEmpty() || kinds.isEmpty()) {
            throw new IllegalArgumentException("模型未返回可用的订阅草案。");
        }
        int hours = (int) offset;
        if (hours < 0 || hours > 168) throw new IllegalArgumentException("模型返回的提醒时间超出范围。");
        JSONArray tokens = values.getJSONArray("keywords");
        ArrayList<String> keywords = new ArrayList<>();
        if (tokens.length() > 8) throw new IllegalArgumentException("模型返回的关键词过多。");
        for (int i = 0; i < tokens.length(); i++) {
            Object item = tokens.get(i);
            if (!(item instanceof String word) || word.trim().isEmpty() || word.length() > 40 || KEYWORD_SEPARATOR.matcher(word).find()) {
                throw new IllegalArgumentException("模型返回了无效关键词。");
            }
            keywords.add(word.trim());
        }
        return new Intake.Rule(sources, kinds, hours, (boolean) change, keywords);
    }

    private static URI endpoint(String raw) {
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("请输入有效的 HTTPS 模型地址。");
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

    private static String readBounded(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4_096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > 128_000) throw new IllegalStateException("模型回复过长。");
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONArray enumArray(EnumSet<?> set) {
        JSONArray array = new JSONArray();
        for (Enum<?> value : set) array.put(value.name());
        return array;
    }

    private static <T extends Enum<T>> EnumSet<T> enumSet(JSONArray array, Class<T> type) throws Exception {
        EnumSet<T> set = EnumSet.noneOf(type);
        for (int i = 0; i < array.length(); i++) set.add(Enum.valueOf(type, array.getString(i)));
        return set;
    }
}
