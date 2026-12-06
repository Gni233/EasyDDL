package app.easyddl.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.webkit.CookieManager;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseProgress;
import org.json.JSONException;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class CourseTargetStore {
    static final long MAX_AGE = 24 * 60 * 60_000L;
    private static final int MAX_MEMORY = 1_500;
    private static final int MAX_SAVED = 300;
    private static final String SESSION_UNAVAILABLE = "";
    private static final int MAX_PAYLOAD = 2_000_000;
    private static final int IV_LENGTH = 12;
    private static final String KEY_ALIAS = "easyddl-course-targets-v1";
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final Map<Provider, LinkedHashMap<String, Saved>> MEMORY = new EnumMap<>(Provider.class);

    record Target(String launch, String list) {}
    private record Address(String url, String session, long seen) {}
    private record Saved(Address launch, Address list) {}

    private CourseTargetStore() {}

    static synchronized Target resolve(Context app, Provider provider, String reference, long now) {
        String key = CourseLinks.assignmentKey(reference);
        if (key == null || !provider.accepts(reference)) return new Target(reference, null);
        var stored = entries(app, provider);
        var sessions = new HashMap<String, String>();
        var saved = issuedAnswer(stored, key, sessions, now);
        if (saved == null) saved = equivalent(stored, key, sessions, now);
        if (saved == null) return new Target(reference, null);
        String launch = usable(saved.launch(), sessions, now) ? saved.launch().url() : reference;
        String list = usable(saved.list(), sessions, now) ? saved.list().url() : null;
        return new Target(launch, list);
    }

    private static Saved equivalent(Map<String, Saved> stored, String reference, Map<String, String> sessions, long now) {
        var selected = stored.get(reference);
        for (var entry : stored.entrySet()) {
            var candidate = entry.getValue();
            if (CourseLinks.assignmentMatch(reference, entry.getKey()) != 2 || !usable(candidate.launch(), sessions, now)) continue;
            if (selected == null || !usable(selected.launch(), sessions, now) || candidate.launch().seen() > selected.launch().seen()) {
                selected = candidate;
            }
        }
        return selected;
    }

    private static Saved issuedAnswer(Map<String, Saved> saved, String reference, Map<String, String> sessions, long now) {
        String selectedKey = null;
        Saved selected = null;
        for (var entry : saved.entrySet()) {
            String key = entry.getKey();
            var candidate = entry.getValue();
            if (!CourseLinks.issuedAnswerOf(reference, key)
                    || candidate.launch() == null || candidate.launch().session() == null
                    || !usable(candidate.launch(), sessions, now)) continue;
            if (selectedKey != null && CourseLinks.assignmentMatch(selectedKey, key) != 2) return null;
            if (selected == null || candidate.launch().seen() >= selected.launch().seen()) {
                selectedKey = key;
                var list = candidate.list();
                selected = new Saved(candidate.launch(), list != null && CourseLinks.assignmentListFor(key, list.url()) ? list : null);
            }
        }
        return selected;
    }

    static synchronized void remember(Context app, Provider provider, Map<String, Target> targets, long now) {
        if (targets.isEmpty()) return;
        var entries = entries(app, provider);
        var sessions = new HashMap<String, String>();
        for (var target : targets.entrySet()) {
            String key = target.getKey();
            var next = target.getValue();
            var previous = entries.remove(key);
            Address launch = validLaunch(provider, key, next.launch()) ? capture(next.launch(), sessions, now)
                    : previous == null ? null : previous.launch();
            Address list = validList(provider, next.list()) ? capture(next.list(), sessions, now)
                    : previous == null ? null : previous.list();
            if (launch != null || list != null) entries.put(key, new Saved(launch, list));
        }
        entries.entrySet().removeIf(entry -> !fresh(entry.getValue().launch(), now) && !fresh(entry.getValue().list(), now));
        while (entries.size() > MAX_MEMORY) entries.remove(entries.keySet().iterator().next());
        write(app, provider, entries, now);
    }

    private static boolean validLaunch(Provider provider, String key, String url) {
        return provider.accepts(url) && CourseLinks.studyPage(url) && key.equals(CourseLinks.assignmentKey(url));
    }

    private static boolean validList(Provider provider, String url) {
        return provider.accepts(url) && CourseLinks.assignmentList(url);
    }

    private static boolean fresh(Address address, long now) {
        return address != null && address.seen() > 0 && now >= address.seen() && now - address.seen() <= MAX_AGE;
    }

    private static boolean usable(Address address, Map<String, String> sessions, long now) {
        return fresh(address, now) && !SESSION_UNAVAILABLE.equals(address.session())
                && Objects.equals(address.session(), session(address.url(), sessions));
    }

    private static Address capture(String url, Map<String, String> sessions, long now) {
        return new Address(url, session(url, sessions), now);
    }

    private static String session(String url, Map<String, String> sessions) {
        URI uri = URI.create(url);
        String scope = "https://" + uri.getHost() + uri.getRawPath();
        if (sessions.containsKey(scope)) return sessions.get(scope);
        String fingerprint = null;
        try {
            String cookies = CookieManager.getInstance().getCookie(scope);
            if (cookies != null && !cookies.isEmpty()) {
                String[] fields = cookies.split(";\\s*");
                Arrays.sort(fields);
                fingerprint = CourseProgress.hash(String.join("\n", fields));
            }
        } catch (RuntimeException unavailable) { fingerprint = SESSION_UNAVAILABLE; }
        sessions.put(scope, fingerprint);
        return fingerprint;
    }

    private static LinkedHashMap<String, Saved> entries(Context app, Provider provider) {
        var existing = MEMORY.get(provider);
        if (existing != null) return existing;
        var entries = new LinkedHashMap<String, Saved>();
        try {
            String encoded = preferences(app).getString(provider.name(), "");
            if (encoded.length() <= MAX_PAYLOAD && !encoded.isEmpty()) {
                byte[] packed = Base64.decode(encoded, Base64.NO_WRAP);
                if (packed.length <= IV_LENGTH) throw new IllegalArgumentException("Incomplete course targets");
                Cipher cipher = Cipher.getInstance(ALGORITHM);
                cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, packed, 0, IV_LENGTH));
                cipher.updateAAD(provider.name().getBytes(StandardCharsets.UTF_8));
                var saved = new JSONObject(new String(cipher.doFinal(packed, IV_LENGTH, packed.length - IV_LENGTH), StandardCharsets.UTF_8));
                var keys = saved.keys();
                while (keys.hasNext() && entries.size() < MAX_SAVED) {
                    String key = keys.next();
                    var item = saved.optJSONObject(key);
                    if (item == null) continue;
                    var launch = decode(item.optJSONObject("launch"));
                    var list = decode(item.optJSONObject("list"));
                    if (launch != null && !validLaunch(provider, key, launch.url())) launch = null;
                    if (list != null && !validList(provider, list.url())) list = null;
                    if (launch != null || list != null) entries.put(key, new Saved(launch, list));
                }
            }
        } catch (Exception unavailable) { }
        MEMORY.put(provider, entries);
        return entries;
    }

    private static Address decode(JSONObject value) {
        if (value == null || !value.optString("session").matches("[a-f0-9]{64}")) return null;
        return new Address(value.optString("url"), value.optString("session"), value.optLong("seen"));
    }

    private static void write(Context app, Provider provider, LinkedHashMap<String, Saved> entries, long now) {
        try {
            var saved = new JSONObject();
            int skip = Math.max(0, entries.size() - MAX_SAVED);
            for (var entry : entries.entrySet()) {
                if (skip > 0) { skip--; continue; }
                var fields = new JSONObject();
                encode(fields, "launch", entry.getValue().launch(), now);
                encode(fields, "list", entry.getValue().list(), now);
                if (fields.length() > 0) saved.put(entry.getKey(), fields);
            }
            var change = preferences(app).edit();
            if (saved.length() == 0) { change.remove(provider.name()).commit(); return; }
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(provider.name().getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            if (iv.length != IV_LENGTH) return;
            byte[] encrypted = cipher.doFinal(saved.toString().getBytes(StandardCharsets.UTF_8));
            byte[] packed = Arrays.copyOf(iv, iv.length + encrypted.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            String encoded = Base64.encodeToString(packed, Base64.NO_WRAP);
            if (encoded.length() <= MAX_PAYLOAD) change.putString(provider.name(), encoded).commit();
        } catch (Exception unavailable) { }
    }

    private static void encode(JSONObject fields, String key, Address address, long now) throws JSONException {
        if (!fresh(address, now) || address.session() == null || SESSION_UNAVAILABLE.equals(address.session())) return;
        fields.put(key, new JSONObject().put("url", address.url()).put("session", address.session()).put("seen", address.seen()));
    }

    private static android.content.SharedPreferences preferences(Context app) {
        return app.getSharedPreferences("course-targets", Context.MODE_PRIVATE);
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        if (!create) throw new IllegalStateException("课程地址的本机密钥暂不可用");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }
}
