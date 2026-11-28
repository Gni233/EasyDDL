package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public record InstructionMemory(List<InstructionMemory.Turn> turns) {
    private static final int LIMIT = 8;
    private static final Pattern WEB_ADDRESS = Pattern.compile("https?://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREDENTIAL = Pattern.compile("(?i)(?:\\bbearer\\s+[\\w.\\-]+|\\b(?:wbk_|sk[-_])[\\w\\-]{12,})");

    public record Turn(String requirement, String applied) {}

    public InstructionMemory {
        turns = Collections.unmodifiableList(new ArrayList<>(turns.subList(Math.max(0, turns.size() - LIMIT), turns.size())));
    }

    public static InstructionMemory empty() { return new InstructionMemory(Collections.emptyList()); }
    public boolean isEmpty() { return turns.isEmpty(); }

    public InstructionMemory remember(String requirement, String applied) {
        String text = cleaned(requirement, 550);
        if (text.isEmpty()) return this;
        var next = new ArrayList<>(turns);
        var turn = new Turn(text, cleaned(applied, 650));
        if (!next.isEmpty() && next.get(next.size() - 1).equals(turn)) return this;
        next.add(turn);
        return new InstructionMemory(next);
    }

    public JSONArray json() throws Exception {
        var array = new JSONArray();
        for (var entry : turns) {
            array.put(new JSONObject().put("requirement", entry.requirement()).put("applied", entry.applied()));
        }
        return array;
    }

    public static InstructionMemory stored(String raw) {
        if (raw.isBlank() || raw.length() > 24_000) return empty();
        try {
            var array = new JSONArray(raw);
            var result = empty();
            for (int i = Math.max(0, array.length() - LIMIT); i < array.length(); i++) {
                JSONObject turn = array.getJSONObject(i);
                result = result.remember(turn.getString("requirement"), turn.getString("applied"));
            }
            return result;
        } catch (Exception invalid) { return empty(); }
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

    private static String cleaned(String value, int max) {
        String text = CREDENTIAL.matcher(WEB_ADDRESS.matcher(value).replaceAll("〈网址〉")).replaceAll("〈凭据〉")
                .replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").trim();
        return text.codePointCount(0, text.length()) > max ? text.substring(0, text.offsetByCodePoints(0, max)) : text;
    }
}
