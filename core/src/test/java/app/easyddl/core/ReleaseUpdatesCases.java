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
        var setup = new ReleaseUpdates.Release("0.5.162", ReleaseUpdates.Kind.WINDOWS_SETUP, file.length, hash);
        var android = new ReleaseUpdates.Release("0.5.163", ReleaseUpdates.Kind.ANDROID, file.length, hash);
        var old = new ReleaseUpdates.Release("0.5.99", portable, file.length, hash);
        var catalog = new JSONArray().put(record(old)).put(record(android)).put(record(expected)).put(record(setup))
                .put(record(new ReleaseUpdates.Release("5.0.0", portable, file.length, hash)).put("draft", true))
                .put(record(new ReleaseUpdates.Release("5.1.0", portable, file.length, hash)).put("prerelease", true));
        require(expected.equals(ReleaseUpdates.select(catalog.toString(), portable, "0.5.100")), "formal updates use numeric versions and the current package");
        require(android.equals(ReleaseUpdates.select(catalog.toString(), android.kind(), "0.5.100")), "Android selects only its APK");
        require(setup.equals(ReleaseUpdates.select(catalog.toString(), setup.kind(), "0.5.100")), "installed Windows builds select the EXE setup");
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
        automaticNotice(catalog, expected, android, file);
        System.out.println("PASS formal releases, package isolation, verified update actions, and version-specific ignore");
    }

    private static void automaticNotice(JSONArray catalog, ReleaseUpdates.Release expected, ReleaseUpdates.Release android,
                                        byte[] file) throws Exception {
        var directory = Files.createTempDirectory("easyddl-release-notice-");
        var cache = directory.resolve("release-list.json");
        var oldNotice = directory.resolve("update-notice-windows_portable.txt");
        var ignored = directory.resolve("update-muted-windows_portable.txt");
        var download = directory.resolve(expected.fileName());
        try {
            Files.writeString(cache, catalog.toString());
            Files.writeString(oldNotice, expected.version());
            var completed = new LinkedBlockingQueue<UpdateSession.Screen>();
            try (var session = new UpdateSession(directory, directory, expected.kind(), "0.5.100", Runnable::run, completed::add)) {
                session.check(true);
                await(completed, UpdateSession.Phase.AVAILABLE);
                require(expected.equals(session.takeNotice()) && session.takeNotice() == null,
                        "one notice per opening even if the legacy dialog previously appeared");
                session.reopen();
                await(completed, UpdateSession.Phase.AVAILABLE);
                require(expected.equals(session.takeNotice()), "reopening the window restores its notice");
                require(!Files.exists(ignored), "auto-dismiss does not persist an ignore decision");
                Files.write(download, file);
                session.download();
                await(completed, UpdateSession.Phase.READY);
                require(!session.screen().busy(), "download only leaves an installable package");
            }
            Files.delete(download);
            try (var session = new UpdateSession(directory, directory, expected.kind(), "0.5.100", Runnable::run, completed::add)) {
                session.check(true);
                await(completed, UpdateSession.Phase.AVAILABLE);
                require(expected.equals(session.takeNotice()), "a new process can announce the same available release");
                session.muteNotice(expected);
                Files.write(download, file);
                var installer = new LinkedBlockingQueue<ReleaseUpdates.Release>();
                session.downloadAndInstall((path, release) -> {
                    require(ReleaseUpdates.verified(path, release), "combined action verifies before handing off installation");
                    return () -> installer.add(release);
                });
                require(expected.equals(installer.poll(5, TimeUnit.SECONDS)), "combined action hands off installation after download");
            }
            completed.clear();
            try (var session = new UpdateSession(directory, directory, expected.kind(), "0.5.100", Runnable::run, completed::add)) {
                session.check(true);
                await(completed, UpdateSession.Phase.READY);
                require(session.takeNotice() == null, "ignoring survives app restarts without hiding the settings update");
                var newer = new ReleaseUpdates.Release("0.5.164", expected.kind(), expected.bytes(), expected.digest());
                Files.writeString(cache, catalog.put(record(newer)).toString());
                session.reopen();
                await(completed, UpdateSession.Phase.AVAILABLE);
                require(newer.equals(session.takeNotice()), "a newer version is still announced");
            }
            try (var session = new UpdateSession(directory, directory, android.kind(), android.version(), Runnable::run, completed::add)) {
                session.check(true);
                await(completed, UpdateSession.Phase.CURRENT);
                require(session.takeNotice() == null, "the current release has no popup");
            }
        } finally {
            Files.deleteIfExists(download);
            Files.deleteIfExists(ignored);
            Files.deleteIfExists(oldNotice);
            Files.deleteIfExists(cache);
            Files.deleteIfExists(directory);
        }
    }

    private static void await(LinkedBlockingQueue<UpdateSession.Screen> states, UpdateSession.Phase phase) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var observed = states.poll(100, TimeUnit.MILLISECONDS);
            if (observed != null && observed.phase() == phase) return;
        }
        throw new AssertionError("Update did not reach " + phase);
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
