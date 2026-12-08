package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class ReleaseUpdatesCases {
    public static void main(String[] args) throws Exception {
        var portable = ReleaseUpdates.Kind.WINDOWS_PORTABLE;
        byte[] file = "versioned fixture".getBytes(StandardCharsets.UTF_8);
        var hash = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
        var expected = new ReleaseUpdates.Release("0.5.162", portable, file.length, hash);
        var android = new ReleaseUpdates.Release("0.5.163", ReleaseUpdates.Kind.ANDROID, file.length, hash);
        var old = new ReleaseUpdates.Release("0.5.99", portable, file.length, hash);
        var catalog = new JSONArray().put(record(old)).put(record(android)).put(record(expected))
                .put(record(new ReleaseUpdates.Release("5.0.0", portable, file.length, hash)).put("draft", true))
                .put(record(new ReleaseUpdates.Release("5.1.0", portable, file.length, hash)).put("prerelease", true));
        require(expected.equals(ReleaseUpdates.select(catalog.toString(), portable, "0.5.100")), "formal updates use numeric versions and the current package");
        require(android.equals(ReleaseUpdates.select(catalog.toString(), android.kind(), "0.5.100")), "Android selects only its APK");
        require(ReleaseUpdates.select(catalog.toString(), portable, "0.5.162") == null, "an equal version is never offered");
        var outside = record(expected);
        outside.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.org/fake.zip");
        require(ReleaseUpdates.select(new JSONArray().put(outside).toString(), portable, "0.5.100") == null, "a mismatched asset origin is ignored");
        require(CourseLinks.ucasCourseHome("https://mooc.ucas.edu.cn/portal/") &&
                !CourseLinks.ucasCourseHome("https://sep.ucas.ac.cn/portal") &&
                !CourseLinks.ucasCourseHome("https://mooc.ucas.edu.cn.example.com/portal"), "only the official course home can install the personal-space navigation");

        var temporary = Files.createTempFile("easyddl-release-", ".part");
        try {
            var reported = new ArrayList<Long>();
            ReleaseUpdates.save(new ByteArrayInputStream(file), temporary, expected, reported::add);
            require(ReleaseUpdates.verified(temporary, expected) && reported.getLast() == file.length, "progress ends at the verified size");
            try {
                ReleaseUpdates.save(new ByteArrayInputStream(new byte[file.length]), temporary, expected, bytes -> {});
                throw new AssertionError("A wrong checksum must fail");
            } catch (IOException mismatch) {
                require(!ReleaseUpdates.verified(temporary, expected), "a corrupted package cannot be installed");
            }
        } finally { Files.deleteIfExists(temporary); }
        automaticNotice(catalog, expected, android);
        System.out.println("PASS formal releases, package isolation and checksum, and persistent automatic notices");
    }

    private static void automaticNotice(JSONArray catalog, ReleaseUpdates.Release expected, ReleaseUpdates.Release android) throws Exception {
        var directory = Files.createTempDirectory("easyddl-release-notice-");
        var cache = directory.resolve("release-list.json");
        var notice = directory.resolve("update-notice-windows_portable.txt");
        try {
            Files.writeString(cache, catalog.toString());
            var completed = new LinkedBlockingQueue<UpdateSession.Screen>();
            try (var session = new UpdateSession(directory, expected.kind(), "0.5.100", Runnable::run, completed::add)) {
                session.check(true);
                require(completed.poll(5, TimeUnit.SECONDS).phase() == UpdateSession.Phase.CHECKING, "automatic check starts");
                require(completed.poll(5, TimeUnit.SECONDS).phase() == UpdateSession.Phase.AVAILABLE, "a newer stable release is available");
                require(!Files.exists(notice), "no notice is consumed until the UI can show it");
                require(expected.equals(session.takeNotice(directory)) && session.takeNotice(directory) == null,
                        "foreground consumes the notice once");
            }
            try (var session = new UpdateSession(directory, expected.kind(), "0.5.100", Runnable::run, completed::add)) {
                session.check(true);
                completed.poll(5, TimeUnit.SECONDS);
                require(completed.poll(5, TimeUnit.SECONDS).phase() == UpdateSession.Phase.AVAILABLE
                        && session.takeNotice(directory) == null, "returning to the same release does not repeat a popup");
            }
            try (var session = new UpdateSession(directory, android.kind(), android.version(), Runnable::run, completed::add)) {
                session.check(true);
                completed.poll(5, TimeUnit.SECONDS);
                require(completed.poll(5, TimeUnit.SECONDS).phase() == UpdateSession.Phase.CURRENT
                        && session.takeNotice(directory) == null, "the current release has no popup");
            }
        } finally {
            Files.deleteIfExists(notice);
            Files.deleteIfExists(cache);
            Files.deleteIfExists(directory);
        }
    }

    private static JSONObject record(ReleaseUpdates.Release release) {
        return new JSONObject().put("tag_name", "v" + release.version()).put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(new JSONObject().put("name", release.fileName()).put("size", release.bytes())
                        .put("state", "uploaded").put("digest", release.digest()).put("browser_download_url", release.download().toString())));
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
