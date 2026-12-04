package app.luohui.core;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class WorkAttachments {
    public static final int LIMIT = 16_000;
    private static final String PREFIX = "easyddl-files:1\n";
    private static final Pattern TYPE = Pattern.compile("\\.([A-Za-z0-9]{1,8})$");
    private static final Pattern SIZE = Pattern.compile("(?i)[0-9]{1,14}(?:\\.[0-9]{1,3})?\\s*(?:bytes?|[KMGT]i?B|B)");

    private WorkAttachments() {}

    public record File(String name, String size, String href) {
        public String metadata() {
            var extension = TYPE.matcher(name);
            String type = extension.find() ? extension.group(1).toUpperCase(Locale.ROOT) : "";
            return type.isEmpty() ? size : size.isEmpty() ? type : type + " · " + size;
        }
    }

    public static boolean legacy(String stored) { return !stored.isBlank() && !stored.startsWith(PREFIX); }

    public static String prefer(String first, String fallback) {
        return first.isBlank() || legacy(first) && !fallback.isBlank() && !legacy(fallback) ? fallback : first;
    }

    public static List<File> read(String stored) {
        if (stored.startsWith(PREFIX)) {
            try { return records(new JSONArray(stored.substring(PREFIX.length()))); }
            catch (JSONException invalid) { return List.of(); }
        }
        return Pattern.compile("\\R").splitAsStream(stored).map(String::strip).filter(name -> !name.isEmpty())
                .distinct().limit(24).map(name -> new File(name, "", "")).collect(java.util.stream.Collectors.toList());
    }

    static String fromPage(JSONObject page, String legacy) {
        var files = page.optJSONArray("files");
        if (files == null) return legacy;
        var validated = records(files);
        if (validated.isEmpty()) return legacy;
        var encoded = new JSONArray();
        int length = PREFIX.length() + 2;
        for (var file : validated) {
            try {
                var record = new JSONObject().put("name", file.name()).put("size", file.size()).put("href", file.href());
                int chars = record.toString().length() + 1;
                if (length + chars <= LIMIT) {
                    encoded.put(record);
                    length += chars;
                }
            } catch (JSONException invalid) { }
        }
        return encoded.length() == 0 ? legacy : PREFIX + encoded;
    }

    private static List<File> records(JSONArray raw) {
        var files = new LinkedHashMap<String, File>();
        for (int index = 0; index < Math.min(raw.length(), 24); index++) {
            var row = raw.optJSONObject(index);
            if (row == null) continue;
            String name = row.optString("name").replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip();
            if (name.isEmpty() || name.length() > 240) continue;
            String size = row.optString("size").strip();
            String href = safeUrl(row.optString("href"));
            var file = new File(name, SIZE.matcher(size).matches() ? size : "", href);
            files.merge(name, file, (first, next) -> first.href().isEmpty() ? next : first);
        }
        return List.copyOf(files.values());
    }

    private static String safeUrl(String value) {
        if (value.isBlank() || value.length() > 2048 || !CourseLinks.studyPage(value)) return "";
        URI url = URI.create(value);
        return url.getPort() == -1 || url.getPort() == 443 ? value : "";
    }
}
