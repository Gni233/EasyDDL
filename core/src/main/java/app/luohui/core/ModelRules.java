package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class ModelRules {
    private static final Pattern SEPARATOR = Pattern.compile("[、，,\\r\\n]");
    private static final String INSTRUCTIONS = """
            Convert the user's instruction into a subscription draft for a personal information inbox.
            Return a JSON object with sources, kinds, reminderHours, notifyChanges, keywords, scopes, and chatGroups.
            sources is a nonempty subset of ["QQ","WECHAT","CHAOXING","IMPORT"]; IMPORT includes manually imported content and web feeds.
            kinds is a nonempty subset of ["HOMEWORK","EVENT","REFERENCE","OTHER"].
            网页、网站 and 网页源 refer to IMPORT. 公开资料、指南 and 文档 refer to REFERENCE.
            A request for general public announcements (通知公告) can include homework, signup notices and reference items. Apply any requested type restriction.
            Named public sources supplied below by the app use IMPORT when requested. A publisher or repository name identifies the source and is not a keyword.
            A repository's release announcements use REFERENCE. When the user names a public source without a topic filter, use empty keywords for that source.
            If the user says 只 or 仅 to restrict sources or kinds, omit the other sources or kinds from the draft.
            reminderHours is an integer from 0 to 168; 0 disables deadline reminders. notifyChanges is a boolean.
            keywords is an array of up to eight strings to match literally in a conversation title or message.
            Use keywords for topics inside content. The filters accept any one keyword. Empty means any topic.
            The app replaces URLs it will connect to with 网页源. This is a source marker, not a topic keyword.
            scopes is an object keyed by selected source. Each entry has its own nonempty kinds array and keywords array.
            An entry replaces the common kinds and keywords for its source. The top-level kinds must include every scoped kind.
            For "QQ assignments and WeChat event registrations", set scopes.QQ kinds to HOMEWORK and scopes.WECHAT kinds to EVENT.
            For common rules, use an empty scopes object. If an existing source scope is unaffected, keep it.
            chatGroups is an object with optional QQ and WECHAT keys, each with an array of up to eight group names.
            Add or replace a key when the user explicitly names a group or the course used to identify that group. Copy the exact words from the instruction without adding "group" or a semester. For "只收 QQ 的 C 语言课程群作业", use chatGroups.QQ ["C 语言"] and empty topic keywords. For "只收微信里摄影主题的报名", use topic keywords and omit chatGroups.WECHAT.
            Omit a key when that group restriction is unchanged. Use [] for a source only when the user explicitly requests all its groups.
            Keep current settings for aspects the user did not mention.
            The app will show the JSON draft for confirmation. Output one complete JSON object as the final answer.
            Example final answer for "只收 QQ 的 C 语言课程群作业，另收微信摄影社群的报名":
            {"sources":["QQ","WECHAT"],"kinds":["HOMEWORK","EVENT"],"reminderHours":24,"notifyChanges":true,"keywords":[],"scopes":{"QQ":{"kinds":["HOMEWORK"],"keywords":[]},"WECHAT":{"kinds":["EVENT"],"keywords":[]}},"chatGroups":{"QQ":["C 语言"],"WECHAT":["摄影社"]}}
            For "只汇入网页的公开资料，跟进网页源", use sources ["IMPORT"], kinds ["REFERENCE"], and no topic keywords.
            Do not output links, tools, credentials, or commentary.
            """;

    private ModelRules() {}

    public static JSONObject request(String model, String instruction, Intake.Rule current) throws Exception {
        JSONObject base = new JSONObject();
        base.put("sources", enumArray(current.sources()));
        base.put("kinds", enumArray(current.kinds()));
        base.put("reminderHours", current.reminderHours());
        base.put("notifyChanges", current.notifyChanges());
        base.put("keywords", new JSONArray(current.keywords()));
        base.put("scopes", scopeObject(current.scopes()));
        base.put("chatGroups", groupObject(current));
        JSONArray messages = new JSONArray();
        var namedFeeds = new ArrayList<String>();
        for (var target : PublicSources.requested(instruction)) {
            if (!target.label().isEmpty()) namedFeeds.add(target.label());
        }
        String known = namedFeeds.isEmpty() ? "" : "\nPublic sources explicitly named in this request: " + new JSONArray(namedFeeds);
        messages.put(new JSONObject().put("role", "system").put("content", INSTRUCTIONS + known + "\nCurrent subscription: " + base));
        messages.put(new JSONObject().put("role", "user").put("content", FeedReader.modelInstruction(instruction)));
        return jsonRequest(model, messages, 1400);
    }

    public static JSONObject jsonRequest(String model, JSONArray messages, int limit) throws Exception {
        var request = new JSONObject().put("model", model).put("messages", messages).put("max_tokens", limit);
        String name = model.toLowerCase(Locale.ROOT);
        if (name.startsWith("cn:deepseek") || name.startsWith("deepseek-") || name.equals("deepseek")) {
            request.put("thinking", new JSONObject().put("type", "disabled"));
            request.put("response_format", new JSONObject().put("type", "json_object"));
            request.put("max_tokens", Math.max(2400, limit));
        }
        return request;
    }

    public static String completionText(String raw) throws Exception {
        JSONObject response = new JSONObject(raw);
        return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
    }

    public static List<String> keywordResponse(String content) throws Exception {
        return keywords(new JSONObject(objectText(content)).getJSONArray("keywords"));
    }

    public static JSONObject object(String content) throws Exception { return new JSONObject(objectText(content)); }

    public static Intake.Rule content(String content, Intake.Rule current, String instruction) throws Exception {
        JSONObject values = draftObject(content);
        EnumSet<Intake.Source> sources = enumSet(values.getJSONArray("sources"), Intake.Source.class);
        EnumSet<Intake.Kind> kinds = enumSet(values.getJSONArray("kinds"), Intake.Kind.class);
        Object offset = values.get("reminderHours");
        Object change = values.get("notifyChanges");
        if (!(offset instanceof Integer) || !(change instanceof Boolean) || sources.isEmpty() || kinds.isEmpty()) {
            throw new IllegalArgumentException("模型未返回可用的汇入规则。");
        }
        int hours = (int) offset;
        if (hours < 0 || hours > 168) throw new IllegalArgumentException("模型返回的提醒时间超出范围。");
        var scopes = values.has("scopes") ? scopeMap(values.getJSONObject("scopes")) : current.scopes();
        var changes = ChatGroups.localChanges(instruction);
        if (values.has("chatGroups")) {
            for (var entry : groups(values.getJSONObject("chatGroups")).entrySet()) {
                var source = entry.getKey();
                var names = entry.getValue();
                if (names.isEmpty()) {
                    if (ChatGroups.allGroups(source, instruction)) changes.put(source, names);
                } else if (names.stream().allMatch(name -> ChatGroups.mentioned(source, name, instruction))) {
                    changes.put(source, names);
                } else if (!names.equals(current.groups(source))) {
                    throw new IllegalArgumentException("请用汇入要求中的群名生成规则。");
                }
            }
        }
        return new Intake.Rule(sources, kinds, hours, (boolean) change, keywords(values.getJSONArray("keywords")), scopes,
                current.updatedGroups(sources, changes));
    }

    private static JSONObject draftObject(String content) throws Exception {
        String answer = finalAnswer(content);
        JSONObject draft = null;
        for (int start = answer.indexOf('{'); start >= 0; start = answer.indexOf('{', start + 1)) {
            int end = objectEnd(answer, start);
            if (end < 0) break;
            try {
                JSONObject candidate = new JSONObject(answer.substring(start, end));
                if (candidate.has("sources") && candidate.has("kinds") && candidate.has("reminderHours")
                        && candidate.has("notifyChanges") && candidate.has("keywords")) draft = candidate;
            } catch (org.json.JSONException ignored) {
                // Some compatibility endpoints include a preface with JSON-like examples.
            }
            start = end - 1;
        }
        if (draft == null) throw new IllegalArgumentException("模型没有返回完整的 JSON 汇入规则。");
        return draft;
    }

    public static String encodeGroups(Intake.Rule rule) {
        if (rule.chatGroups().isEmpty()) return "";
        try { return groupObject(rule).toString(); }
        catch (Exception invalid) { throw new IllegalArgumentException("无法保存群聊范围。", invalid); }
    }

    private static JSONObject groupObject(Intake.Rule rule) throws Exception {
        var values = new JSONObject();
        for (var entry : rule.chatGroups().entrySet()) values.put(entry.getKey().name(), new JSONArray(entry.getValue()));
        return values;
    }

    public static Map<Intake.Source, List<String>> decodeGroups(String stored) {
        if (stored.trim().isEmpty()) return Collections.emptyMap();
        try { return groups(new JSONObject(stored)); }
        catch (Exception invalid) { throw new IllegalArgumentException("无法读取群聊范围。", invalid); }
    }

    private static Map<Intake.Source, List<String>> groups(JSONObject values) throws Exception {
        var groups = new EnumMap<Intake.Source, List<String>>(Intake.Source.class);
        for (var keys = values.keys(); keys.hasNext(); ) {
            String key = keys.next();
            Intake.Source source = Intake.Source.valueOf(key);
            if (!ChatGroups.supports(source)) throw new IllegalArgumentException("仅 QQ 和微信支持群聊范围。");
            var array = values.getJSONArray(key);
            var names = new ArrayList<String>();
            for (int i = 0; i < array.length(); i++) names.add(array.getString(i));
            groups.put(source, ChatGroups.names(names));
        }
        return groups;
    }

    public static String encodeScopes(Intake.Rule rule) {
        if (rule.scopes().isEmpty()) return "";
        try { return scopeObject(rule.scopes()).toString(); }
        catch (Exception invalid) { throw new IllegalArgumentException("无法保存来源专属规则。", invalid); }
    }

    public static Map<Intake.Source, Intake.Scope> decodeScopes(String stored) {
        if (stored.trim().isEmpty()) return Collections.emptyMap();
        try { return scopeMap(new JSONObject(stored)); }
        catch (Exception invalid) { throw new IllegalArgumentException("无法读取来源专属规则。", invalid); }
    }

    private static JSONObject scopeObject(Map<Intake.Source, Intake.Scope> scopes) throws Exception {
        JSONObject object = new JSONObject();
        for (var entry : scopes.entrySet()) {
            var scope = entry.getValue();
            object.put(entry.getKey().name(), new JSONObject().put("kinds", enumArray(scope.kinds()))
                    .put("keywords", new JSONArray(scope.keywords())));
        }
        return object;
    }

    private static Map<Intake.Source, Intake.Scope> scopeMap(JSONObject values) throws Exception {
        var scopes = new EnumMap<Intake.Source, Intake.Scope>(Intake.Source.class);
        for (var keys = values.keys(); keys.hasNext(); ) {
            String key = keys.next();
            var scope = values.getJSONObject(key);
            scopes.put(Intake.Source.valueOf(key), new Intake.Scope(enumSet(scope.getJSONArray("kinds"), Intake.Kind.class),
                    keywords(scope.getJSONArray("keywords"))));
        }
        return scopes;
    }

    private static List<String> keywords(JSONArray tokens) throws Exception {
        ArrayList<String> keywords = new ArrayList<>();
        if (tokens.length() > 8) throw new IllegalArgumentException("模型返回的关键词过多。");
        for (int i = 0; i < tokens.length(); i++) {
            Object item = tokens.get(i);
            if (!(item instanceof String word) || word.trim().isEmpty() || word.length() > 40 || SEPARATOR.matcher(word).find()) {
                throw new IllegalArgumentException("模型返回了无效关键词。");
            }
            keywords.add(word.trim());
        }
        return keywords;
    }

    private static String objectText(String content) {
        String plain = finalAnswer(content);
        int start = plain.indexOf('{');
        if (start < 0) throw new IllegalArgumentException("模型没有返回 JSON 汇入规则。");
        int end = objectEnd(plain, start);
        if (end < 0) throw new IllegalArgumentException("模型返回了未完成的汇入规则。");
        return plain.substring(start, end);
    }

    private static String finalAnswer(String content) {
        return content.replaceFirst("(?is)^.*?</think>\\s*", "").trim();
    }

    private static int objectEnd(String plain, int start) {
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int index = start; index < plain.length(); index++) {
            char token = plain.charAt(index);
            if (quoted) {
                if (escaped) escaped = false;
                else if (token == '\\') escaped = true;
                else if (token == '"') quoted = false;
            } else if (token == '"') {
                quoted = true;
            } else if (token == '{') {
                depth++;
            } else if (token == '}' && --depth == 0) {
                return index + 1;
            }
        }
        return -1;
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
