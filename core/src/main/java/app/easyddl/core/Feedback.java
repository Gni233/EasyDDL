package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public final class Feedback {
    public static final String DEFAULT_URL = "https://easyddl-feedback.feedback-repo.workers.dev/feedback";
    public static final String INVITATION = "遇到问题？欢迎反馈";
    public static final int MAX_TEXT = 4_000;
    public static final int MAX_IMAGES = 3;
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    public static final String IMAGE_LIMIT = "最多 3 张图片，每张不超过 2 MB。";

    public record Image(byte[] bytes, String format) {}

    private Feedback() {}

    public static URI endpoint(String configured) {
        if (configured == null || configured.isBlank()) return null;
        try {
            var address = URI.create(configured.trim());
            if ("https".equalsIgnoreCase(address.getScheme()) && address.getHost() != null
                    && address.getUserInfo() == null && address.getFragment() == null && address.getRawQuery() == null) return address;
        } catch (IllegalArgumentException invalid) { }
        return null;
    }

    public static Image readImage(InputStream input) throws IOException {
        if (input == null) throw new IOException("无法读取图片。");
        var bytes = new java.io.ByteArrayOutputStream();
        var buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1; ) {
            if (bytes.size() + count > MAX_IMAGE_BYTES) throw new IOException("单张图片不能超过 2 MB。");
            bytes.write(buffer, 0, count);
        }
        byte[] file = bytes.toByteArray();
        String format = format(file);
        if (format == null) throw new IOException("请选择 PNG、JPEG、WebP 或 GIF 图片。");
        return new Image(file, format);
    }

    private static String format(byte[] file) {
        if (file.length < 12) return null;
        if (starts(file, 0, "89504e470d0a1a0a")) return "png";
        if (starts(file, 0, "ffd8ff")) return "jpg";
        if (starts(file, 0, "52494646") && starts(file, 8, "57454250")) return "webp";
        return starts(file, 0, "474946383761") || starts(file, 0, "474946383961") ? "gif" : null;
    }

    private static boolean starts(byte[] bytes, int offset, String hex) {
        for (int i = 0; i < hex.length(); i += 2) {
            if ((bytes[offset + i / 2] & 0xff) != Integer.parseInt(hex.substring(i, i + 2), 16)) return false;
        }
        return true;
    }

    public static void send(URI endpoint, UUID id, String text, List<Image> images) throws IOException {
        if (endpoint == null) throw new IOException("反馈通道暂未开通。");
        String message = text.trim();
        if (message.isEmpty() && images.isEmpty()) throw new IOException("请填写反馈或添加图片。");
        if (message.length() > MAX_TEXT) throw new IOException("反馈文字不能超过 4000 字。");
        if (images.size() > MAX_IMAGES) throw new IOException(IMAGE_LIMIT);
        byte[] body;
        try {
            var files = new JSONArray();
            for (var image : images) {
                files.put(new JSONObject().put("format", image.format())
                        .put("data", Base64.getEncoder().encodeToString(image.bytes())));
            }
            body = new JSONObject().put("id", id.toString()).put("text", message).put("images", files)
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException invalid) { throw new IOException("无法整理反馈。", invalid); }
        var connection = (HttpURLConnection) endpoint.toURL().openConnection();
        try {
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(25_000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (var output = connection.getOutputStream()) { output.write(body); }
            int status = connection.getResponseCode();
            if (status == 429) throw new IOException("发送过于频繁，请稍后再试。");
            if (status != 200 && status != 201) throw new IOException("反馈暂未送达，请稍后重试。");
            byte[] answer = new byte[512];
            int size = 0;
            try (var input = connection.getInputStream()) {
                for (int count; size < answer.length && (count = input.read(answer, size, answer.length - size)) != -1; ) size += count;
            }
            try {
                var confirmed = new JSONObject(new String(answer, 0, size, StandardCharsets.UTF_8));
                if (id.toString().equals(confirmed.optString("id")) && confirmed.optBoolean("received")) return;
            } catch (JSONException invalid) { }
            throw new IOException("暂未收到反馈回执，请重试。");
        } finally { connection.disconnect(); }
    }
}
