package app.easyddl.windows;

import app.easyddl.core.ReleaseUpdates;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class PortableUpdatesCases {
    public static void main(String[] args) throws Exception {
        var home = Files.createTempDirectory("easyddl-portable-");
        try {
            var answer = Files.writeString(home.resolve("inbox.properties"), "User's original data");
            var archive = bundle(home.resolve("release.zip"), Map.of("EasyDdl/EasyDdl.exe", "launcher",
                    "EasyDdl/app/EasyDdl.cfg", "java-options=-Deasyddl.version=0.5.163",
                    "EasyDdl/runtime/bin/server/jvm.dll", "runtime"));
            var release = new ReleaseUpdates.Release("0.5.163", ReleaseUpdates.Kind.WINDOWS_PORTABLE, Files.size(archive),
                    "sha256:" + "a".repeat(64));
            var launcher = PortableUpdates.prepare(home, archive, release);
            require(Files.readString(launcher).equals("launcher") && launcher.startsWith(home.resolve("portable-versions")),
                    "portable update is extracted alongside the original installation");
            require(PortableUpdates.prepare(home, archive, release).equals(launcher), "a verified staged installation can be reopened");
            require(Files.readString(answer).equals("User's original data"), "the data directory is preserved");
            var unsafe = bundle(home.resolve("bad.zip"), Map.of("EasyDdl/../../will-not-be-written.txt", "invalid"));
            try {
                PortableUpdates.prepare(home, unsafe, new ReleaseUpdates.Release("0.5.164", release.kind(), Files.size(unsafe), release.digest()));
                throw new AssertionError("Unsafe archive was accepted");
            } catch (IOException blocked) {
                require(Files.notExists(home.resolve("will-not-be-written.txt")), "blocked paths stay outside installation");
            }
        } finally {
            try (var paths = Files.walk(home)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS portable staging, retry, original data, and path validation");
    }

    private static Path bundle(Path file, Map<String, String> entries) throws IOException {
        try (var output = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return file;
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
