package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/** Public release metadata and verified download for the current installation type. */
public final class ReleaseUpdates {
    private static final String REPO = "Gni233/EasyDDL";
    private static final URI CATALOG = URI.create("https://api.github.com/repos/" + REPO + "/releases?per_page=20");
    private static final Set<String> DOWNLOAD_HOSTS = Set.of("github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com");
    private static final Pattern VERSION = Pattern.compile("(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})");
    private static final Pattern DIGEST = Pattern.compile("sha256:[a-f0-9]{64}");
    private static final int METADATA_LIMIT = 1_000_000;
    private static final long MAX_PACKAGE = 150L * 1024 * 1024;
    private static final long CHECK_INTERVAL = Duration.ofMinutes(5).toMillis();

    public enum Kind {
        WINDOWS_PORTABLE("easyddl-win-x64-", ".zip"),
        WINDOWS_SETUP("easyddl-win-setup-x64-", ".exe"),
        WINDOWS_NOTIFICATIONS("easyddl-win-notifications-x64-", ".msix"),
        ANDROID("easyddl-android-", ".apk");

        private final String prefix;
        private final String suffix;
        Kind(String prefix, String suffix) { this.prefix = prefix; this.suffix = suffix; }
        public String fileName(String version) { return prefix + version + suffix; }
    }

    public record Release(String version, Kind kind, long bytes, String digest) {
        public Release {
            if (!validVersion(version) || kind == null || bytes < 1 || bytes > MAX_PACKAGE || digest == null
                    || !DIGEST.matcher(digest).matches()) throw new IllegalArgumentException("Invalid release asset");
        }
        public String fileName() { return kind.fileName(version); }
        public URI download() { return URI.create("https://github.com/" + REPO + "/releases/download/v" + version + "/" + fileName()); }
        public URI page() { return URI.create("https://github.com/" + REPO + "/releases/tag/v" + version); }
    }

    private ReleaseUpdates() {}

    public static boolean validVersion(String version) { return version != null && VERSION.matcher(version).matches(); }

    public static boolean newer(String candidate, String current) {
        if (!validVersion(candidate) || !validVersion(current)) return false;
        return compare(candidate, current) > 0;
    }

    private static int compare(String candidate, String current) {
        var left = candidate.split("\\.");
        var right = current.split("\\.");
        for (int part = 0; part < left.length; part++) {
            int result = Integer.compare(Integer.parseInt(left[part]), Integer.parseInt(right[part]));
            if (result != 0) return result;
        }
        return 0;
    }

    static Release select(String json, Kind kind, String current) throws IOException {
        if (!validVersion(current)) throw new IOException("当前应用版本无法检查更新。");
        try {
            var releases = new JSONArray(json);
            Release selected = null;
            for (int index = 0; index < releases.length(); index++) {
                var release = releases.optJSONObject(index);
                if (release == null || release.optBoolean("draft", true) || release.optBoolean("prerelease")) continue;
                String tag = release.optString("tag_name");
                if (!tag.startsWith("v") || !newer(tag.substring(1), current)) continue;
                String version = tag.substring(1);
                if (selected != null && !newer(version, selected.version())) continue;
                var assets = release.optJSONArray("assets");
                if (assets == null) continue;
                for (int position = 0; position < assets.length(); position++) {
                    var asset = assets.optJSONObject(position);
                    if (asset == null || !kind.fileName(version).equals(asset.optString("name"))
                            || !"uploaded".equals(asset.optString("state"))) continue;
                    try {
                        var available = new Release(version, kind, asset.optLong("size"), asset.optString("digest"));
                        if (available.download().toString().equals(asset.optString("browser_download_url"))) selected = available;
                    } catch (IllegalArgumentException invalid) {
                        // An unverified or incomplete asset cannot be installed.
                    }
                }
            }
            return selected;
        } catch (JSONException invalid) {
            throw new IOException("无法读取发布列表，请稍后重试。", invalid);
        }
    }

    public static Release check(Path directory, Kind kind, String current, boolean automatic) throws IOException {
        var cache = directory.resolve("release-list.json");
        if (automatic && Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
            try {
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(cache).toMillis();
                if (age >= 0 && age < CHECK_INTERVAL && Files.size(cache) <= METADATA_LIMIT)
                    return select(new String(Files.readAllBytes(cache), StandardCharsets.UTF_8), kind, current);
            } catch (IOException ignored) {
                // Refresh a missing or unreadable cache.
            }
        }
        HttpURLConnection connection = connect(CATALOG, Set.of("api.github.com"), "application/vnd.github+json");
        byte[] bytes;
        try (var input = connection.getInputStream(); var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (output.size() + count > METADATA_LIMIT) throw new IOException("发布列表过大，请稍后重试。");
                output.write(buffer, 0, count);
            }
            bytes = output.toByteArray();
        } finally { connection.disconnect(); }
        var release = select(new String(bytes, StandardCharsets.UTF_8), kind, current);
        try {
            Files.createDirectories(directory);
            Path pending = Files.createTempFile(directory, "release-list-", ".tmp");
            try {
                Files.write(pending, bytes);
                Files.move(pending, cache, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(pending); }
        } catch (IOException ignored) {
            // Update checks still work when the cache is temporarily unavailable.
        }
        return release;
    }

    public static Path download(Path directory, Release release, LongConsumer progress) throws IOException {
        Files.createDirectories(directory);
        Path result = directory.resolve(release.fileName());
        if (verified(result, release)) {
            progress.accept(release.bytes());
            return result;
        }
        Path temporary = Files.createTempFile(directory, "download-", ".part");
        try {
            var connection = connect(release.download(), DOWNLOAD_HOSTS, "application/octet-stream");
            try (var input = connection.getInputStream()) {
                save(input, temporary, release, progress);
            } finally { connection.disconnect(); }
            Files.move(temporary, result, StandardCopyOption.REPLACE_EXISTING);
            return result;
        } finally { Files.deleteIfExists(temporary); }
    }

    static void save(InputStream input, Path pending, Release release, LongConsumer progress) throws IOException {
        var hash = sha256();
        long received = 0;
        int shown = -1;
        try (var output = Files.newOutputStream(pending)) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1;) {
                interrupted();
                received += count;
                if (received > release.bytes()) throw new IOException("下载文件大小与发布记录不一致。");
                hash.update(buffer, 0, count);
                output.write(buffer, 0, count);
                int percent = (int) (received * 100 / release.bytes());
                if (percent != shown) {
                    progress.accept(received);
                    shown = percent;
                }
            }
        }
        if (received != release.bytes() || !matches(hash, release)) throw new IOException("安装包校验失败，请重新下载。");
    }

    public static boolean verified(Path file, Release release) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != release.bytes()) return false;
        var hash = sha256();
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1;) {
                interrupted();
                hash.update(buffer, 0, count);
            }
        }
        return matches(hash, release);
    }

    private static void interrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private static boolean matches(MessageDigest hash, Release release) {
        var result = new StringBuilder("sha256:");
        for (byte number : hash.digest()) {
            result.append(Character.forDigit((number & 0xff) >>> 4, 16));
            result.append(Character.forDigit(number & 15, 16));
        }
        return result.toString().equals(release.digest());
    }

    private static HttpURLConnection connect(URI location, Set<String> hosts, String accept) throws IOException {
        for (int step = 0; step < 6; step++) {
            if (!safeOrigin(location, hosts)) throw new IOException("更新下载地址不受信任。");
            interrupted();
            var connection = (HttpURLConnection) location.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", "EasyDDL-Updater");
            boolean opened = false;
            try {
                int status = connection.getResponseCode();
                if (status == 200) {
                    opened = true;
                    return connection;
                }
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308)
                    throw new IOException("更新服务暂不可用（" + status + "）。");
                String target = connection.getHeaderField("Location");
                if (target == null || target.isBlank()) throw new IOException("更新地址无效。");
                location = location.resolve(target);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("更新地址无效。", invalid);
            } finally {
                // Successful responses are owned by their caller.
                if (!opened) connection.disconnect();
            }
        }
        throw new IOException("更新下载跳转次数过多。");
    }

    private static boolean safeOrigin(URI location, Set<String> hosts) {
        return "https".equalsIgnoreCase(location.getScheme()) && location.getHost() != null
                && hosts.contains(location.getHost().toLowerCase(java.util.Locale.ROOT)) && location.getUserInfo() == null
                && (location.getPort() == -1 || location.getPort() == 443);
    }
}
