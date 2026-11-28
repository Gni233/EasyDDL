package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public record InstructionMemory(List<InstructionMemory.Turn> turns) {
    public static final String CLEAR_PROMPT = "删除保存在本机的要求记忆、最近查询、打开和问答记录？已应用的规则会保留。";
    private static final int LIMIT = 8;
    private static final Pattern WEB_ADDRESS = Pattern.compile("https?://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREDENTIAL = Pattern.compile("(?i)(?:\\bbearer\\s+[\\w.\\-]+|\\b(?:wbk_|sk[-_])[\\w\\-]{12,})");

    public record Turn(String requirement, String applied, List<String> websiteIds, List<String> chatIds) {}

    public InstructionMemory {
        turns = Collections.unmodifiableList(new ArrayList<>(turns.subList(Math.max(0, turns.size() - LIMIT), turns.size())));
    }

    public static InstructionMemory empty() { return new InstructionMemory(Collections.emptyList()); }
    public boolean isEmpty() { return turns.isEmpty(); }

    public InstructionMemory remember(String requirement, String applied) {
        return remember(requirement, applied, List.of(), List.of());
    }

    InstructionMemory remember(String requirement, String applied, List<String> websiteIds, List<String> chatIds) {
        String text = cleaned(requirement, 550);
        if (text.isEmpty()) return this;
        var next = new ArrayList<>(turns);
        var turn = new Turn(text, cleaned(applied, 650), identities(websiteIds), identities(chatIds));
        if (!next.isEmpty() && next.get(next.size() - 1).equals(turn)) return this;
        next.add(turn);
        return new InstructionMemory(next);
    }

    private static List<String> identities(List<String> values) {
        return Collections.unmodifiableList(values.stream().filter(id -> id.matches("[a-f0-9]{64}")).distinct().limit(32)
                .collect(java.util.stream.Collectors.toList()));
    }

    public JSONArray json() throws Exception {
        return encode(true);
    }

    JSONArray modelHistory() throws Exception {
        return encode(false);
    }

    private JSONArray encode(boolean local) throws Exception {
        var array = new JSONArray();
        for (var entry : turns) {
            var row = new JSONObject().put("requirement", entry.requirement()).put("applied", entry.applied());
            if (local && !entry.websiteIds().isEmpty()) row.put("websiteIds", new JSONArray(entry.websiteIds()));
            if (local && !entry.chatIds().isEmpty()) row.put("chatIds", new JSONArray(entry.chatIds()));
            array.put(row);
        }
        return array;
    }

    public static InstructionMemory stored(String raw) {
        if (raw.isBlank() || raw.length() > 48_000) return empty();
        try {
            var array = new JSONArray(raw);
            var result = empty();
            for (int i = Math.max(0, array.length() - LIMIT); i < array.length(); i++) {
                JSONObject turn = array.getJSONObject(i);
                result = result.remember(turn.getString("requirement"), turn.getString("applied"),
                        storedIds(turn.optJSONArray("websiteIds")), storedIds(turn.optJSONArray("chatIds")));
            }
            return result;
        } catch (Exception invalid) { return empty(); }
    }

    private static List<String> storedIds(JSONArray values) {
        var ids = new ArrayList<String>();
        if (values != null) for (int i = 0; i < Math.min(values.length(), 32); i++) ids.add(values.optString(i));
        return ids;
    }

    public String summary() {
        if (turns.isEmpty()) return "应用规则后，轻松汇会记住最近确认的要求。";
        var lines = new ArrayList<String>();
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            lines.add(turn.requirement() + "\n" + turn.applied());
        }
        return String.join("\n\n", lines);
    }

    public String summary(AgendaQuery query, String opened, String discussed) {
        var entries = new ArrayList<String>();
        if (!discussed.isBlank()) entries.add("上次问答 · " + discussed);
        if (!opened.isBlank()) entries.add("最近打开 · " + opened);
        if (query != null) entries.add("最近查询 · " + query.summary());
        if (entries.isEmpty() || !isEmpty()) entries.add(summary());
        return String.join("\n\n", entries);
    }

    private static String cleaned(String value, int max) {
        String text = CREDENTIAL.matcher(WEB_ADDRESS.matcher(value).replaceAll("〈网址〉")).replaceAll("〈凭据〉")
                .replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").trim();
        return text.codePointCount(0, text.length()) > max ? text.substring(0, text.offsetByCodePoints(0, max)) : text;
    }
}
