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
    private static final String PREFIX = "easyddl-files:2\n";
    private static final String OLD_PREFIX = "easyddl-files:1\n";
    private static final Pattern TYPE = Pattern.compile("\\.([A-Za-z0-9]{1,8})$");
    private static final Pattern SIZE = Pattern.compile("(?i)[0-9]{1,14}(?:\\.[0-9]{1,3})?\\s*(?:bytes?|[KMGT]i?B|B)");
    private static final Pattern EMBED_ID = Pattern.compile("[A-Za-z0-9_-]{8,96}");

    private WorkAttachments() {}

    public record File(String name, String size, String href, String embedId) {
        public String metadata() {
            var extension = TYPE.matcher(name);
            String type = extension.find() ? extension.group(1).toUpperCase(Locale.ROOT) : "";
            return type.isEmpty() ? size : size.isEmpty() ? type : type + " · " + size;
        }

    }

    public static boolean scanned(String stored) { return stored.startsWith(PREFIX); }

    public static String prefer(String first, String fallback) {
        if (first.isBlank()) return fallback;
        if (scanned(first) && !read(first).isEmpty()) return first;
        if (scanned(fallback)) return read(fallback).isEmpty() ? encode(read(first), PREFIX) : fallback;
        if (scanned(first)) return encode(read(fallback), PREFIX);
        if (!first.startsWith(OLD_PREFIX) && fallback.startsWith(OLD_PREFIX)) return fallback;
        return first;
    }

    public static List<File> read(String stored) {
        String prefix = scanned(stored) ? PREFIX : stored.startsWith(OLD_PREFIX) ? OLD_PREFIX : null;
        if (prefix != null) {
            try { return records(new JSONArray(stored.substring(prefix.length()))); }
            catch (JSONException invalid) { return List.of(); }
        }
        return Pattern.compile("\\R").splitAsStream(stored).map(String::strip).filter(name -> !name.isEmpty())
                .distinct().limit(24).map(name -> new File(name, "", "", "")).collect(java.util.stream.Collectors.toList());
    }

    static String fromPage(JSONObject page, String legacy) {
        var files = page.optJSONArray("files");
        if (files == null) return legacy;
        var validated = records(files);
        if (page.optBoolean("attachmentsScanned")) return encode(validated, PREFIX);
        return validated.isEmpty() ? legacy : encode(validated, OLD_PREFIX);
    }

    private static String encode(List<File> files, String prefix) {
        var encoded = new JSONArray();
        int length = prefix.length() + 2;
        for (var file : files) {
            try {
                var record = new JSONObject().put("name", file.name()).put("size", file.size())
                        .put("href", file.href()).put("embedId", file.embedId());
                int chars = record.toString().length() + 1;
                if (length + chars <= LIMIT) {
                    encoded.put(record);
                    length += chars;
                }
            } catch (JSONException invalid) { }
        }
        return prefix + encoded;
    }

    private static List<File> records(JSONArray raw) {
        var files = new LinkedHashMap<String, File>();
        for (int index = 0; index < Math.min(raw.length(), 24); index++) {
            var row = raw.optJSONObject(index);
            if (row == null) continue;
            String name = row.optString("name").replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip();
            if (name.isEmpty() || name.length() > 240) continue;
            String size = row.optString("size").strip();
            String id = row.optString("embedId");
            var file = new File(name, SIZE.matcher(size).matches() ? size : "",
                    safeUrl(row.optString("href")), validEmbedId(id) ? id : "");
            files.merge(name, file, (first, next) -> first.href().isEmpty() && first.embedId().isEmpty() ? next : first);
        }
        return List.copyOf(files.values());
    }

    public static boolean validEmbedId(String value) { return value != null && EMBED_ID.matcher(value).matches(); }

    private static String safeUrl(String value) {
        if (value.isBlank() || value.length() > 2048) return "";
        try {
            URI url = URI.create(value);
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getRawUserInfo() != null
                    || url.getPort() != -1 && url.getPort() != 443) return "";
            return CourseLinks.studyPage(value) || "cs.mooc.ucas.edu.cn".equalsIgnoreCase(url.getHost()) ? value : "";
        } catch (IllegalArgumentException invalid) { return ""; }
    }
}
