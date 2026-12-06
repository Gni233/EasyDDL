package app.easyddl.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.Function;
import javax.net.ssl.HttpsURLConnection;

public final class CourseMedia {
    public static final long MAX_IMAGE = 12L * 1024 * 1024;
    public static final long MAX_DOWNLOAD = 512L * 1024 * 1024;

    private CourseMedia() {}

    public static boolean downloadable(WorkAttachments.File file) {
        return !file.href().isEmpty() || WorkAttachments.validEmbedId(file.embedId());
    }

    public static boolean previewable(WorkAttachments.File file) {
        String name = file.name().toLowerCase(Locale.ROOT);
        if (!downloadable(file)) return false;
        if (name.matches(".*\\.(?:png|jpe?g|gif|webp|bmp)$")) return true;
        return !file.embedId().isEmpty() && name.matches(".*\\.(?:pdf|docx?|xlsx?|pptx?|txt|csv|rtf|odt|ods|odp|mp4)$");
    }

    public static String preview(String reference, WorkAttachments.File file) {
        if (!WorkAttachments.validEmbedId(file.embedId()) || !CourseLinks.studyPage(reference)) return "";
        URI page = URI.create(reference);
        String name;
        try { name = URLEncoder.encode(file.name(), StandardCharsets.UTF_8.name()).replace("+", "%20"); }
        catch (java.io.UnsupportedEncodingException unavailable) { return ""; }
        return page.resolve("/mooc-ans/ueditorupload/read?objectId=" + file.embedId() + "&fileOriName=" + name).toString();
    }

    public static String filename(String suggested) {
        String cleaned = suggested.replaceAll("[\\p{Cntrl}<>:\"/\\\\|?*]", "_").strip().replaceAll("[. ]+$", "");
        if (cleaned.isEmpty()) return "attachment";
        if (cleaned.matches("(?i)(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")) cleaned = "_" + cleaned;
        return cleaned.length() <= 180 ? cleaned : cleaned.substring(0, 180);
    }

    public static String address(String value) {
        if (value == null || value.isBlank()) return "";
        String secure = value.startsWith("http://") ? "https://" + value.substring(7) : value;
        String official = WorkAttachments.safeUrl(secure);
        if (!official.isEmpty()) return official;
        try {
            URI url = URI.create(secure);
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getUserInfo() != null
                    || url.getPort() != -1 && url.getPort() != 443 || secure.length() > 2048) return "";
            return "pan.mooc.ucas.edu.cn".equalsIgnoreCase(url.getHost()) ? secure : "";
        } catch (IllegalArgumentException invalid) { return ""; }
    }

    public static void transfer(String source, String referer, Function<String, String> cookies, OutputStream output,
                                long limit, boolean image) throws IOException {
        String current = address(source);
        for (int redirect = 0; redirect <= 6 && !current.isEmpty(); redirect++) {
            var connection = (HttpsURLConnection) URI.create(current).toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(8_000);
                connection.setReadTimeout(12_000);
                String cookie = cookies.apply(current);
                if (cookie != null && !cookie.isBlank()) connection.setRequestProperty("Cookie", cookie);
                if (!address(referer).isEmpty()) connection.setRequestProperty("Referer", referer);
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) break;
                    current = address(URI.create(current).resolve(location).toString());
                    continue;
                }
                if (code != 200) break;
                String type = java.util.Objects.toString(connection.getContentType(), "").toLowerCase(Locale.ROOT);
                String disposition = java.util.Objects.toString(connection.getHeaderField("Content-Disposition"), "");
                long size = connection.getContentLengthLong();
                if (size > limit || image && !type.startsWith("image/")
                        || !image && type.contains("text/html") && !disposition.toLowerCase(Locale.ROOT).contains("attachment")) break;
                try (var input = connection.getInputStream()) {
                    var buffer = new byte[32 * 1024];
                    long total = 0;
                    for (int count; (count = input.read(buffer)) != -1;) {
                        total += count;
                        if (total > limit) throw new IOException("Course media limit exceeded");
                        output.write(buffer, 0, count);
                    }
                    if (total == 0 || size > 0 && size != total) throw new IOException("Incomplete course media");
                    return;
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("Course media unavailable");
    }
}
