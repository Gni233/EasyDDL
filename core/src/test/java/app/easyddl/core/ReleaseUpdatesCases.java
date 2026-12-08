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
        System.out.println("PASS formal release selection, package and origin isolation, progress, and checksum rejection");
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
