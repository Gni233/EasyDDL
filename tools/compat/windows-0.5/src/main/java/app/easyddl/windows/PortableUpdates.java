package app.easyddl.windows;

import app.easyddl.core.ReleaseUpdates;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.zip.ZipInputStream;

/** Installs portable builds alongside the original copy so it can always be started again. */
final class PortableUpdates {
    private static final String EXE = "EasyDdl.exe";
    private static final String POINTER = "active-portable-version";
    private static final long UNPACK_LIMIT = 300L * 1024 * 1024;

    private PortableUpdates() {}

    static Path launcher() {
        return ProcessHandle.current().info().command().map(Path::of).orElse(null);
    }

    static boolean packaged() { return WindowsLoginLaunch.packaged(launcher()); }

    static boolean installedBySetup(Path launcher) {
        return launcher != null && EXE.equalsIgnoreCase(launcher.getFileName().toString())
                && Files.isRegularFile(launcher.resolveSibling("unins000.exe"), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(launcher.resolveSibling("unins000.dat"), LinkOption.NOFOLLOW_LINKS);
    }

    static Path prepare(Path data, Path archive, ReleaseUpdates.Release release) throws IOException {
        Path versions = data.resolve("portable-versions");
        Files.createDirectories(versions);
        Path installed = versions.resolve(release.version());
        if (Files.exists(installed, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isRegularFile(installed.resolve("verified-sha256"), LinkOption.NOFOLLOW_LINKS)
                    && Files.readString(installed.resolve("verified-sha256")).equals(release.digest()))
                return checkedLauncher(installed, release.version());
            throw new IOException("A different copy of this version is already present");
        }
        Path staging = Files.createTempDirectory(versions, "unpack-");
        try {
            unpack(archive, staging);
            checkedLauncher(staging, release.version());
            Files.writeString(staging.resolve("verified-sha256"), release.digest(), StandardOpenOption.CREATE_NEW);
            Files.move(staging, installed, StandardCopyOption.ATOMIC_MOVE);
            return checkedLauncher(installed, release.version());
        } finally {
            if (Files.exists(staging)) {
                try (var paths = Files.walk(staging)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }

    static void open(Path executable) throws IOException { launch(executable, false); }

    static void recordStarted(Path data, String version) {
        Path from = launcher();
        if (from == null || !ReleaseUpdates.validVersion(version)) return;
        try {
            Path current = data.resolve(POINTER);
            Path expected = checkedLauncher(data.resolve("portable-versions").resolve(version), version);
            if (!Files.isSameFile(from, expected)) return;
            if (Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS) && Files.size(current) <= 32) {
                String active = Files.readString(current).strip();
                if (active.equals(version) || ReleaseUpdates.newer(active, version)) return;
            }
            Path pointer = Files.createTempFile(data, "portable-version-", ".tmp");
            try {
                Files.writeString(pointer, version);
                Files.move(pointer, current, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(pointer); }
        } catch (IOException unavailable) {
            // An original copy or unsuccessful activation remains independently launchable.
        }
    }

    static boolean forward(Path data, String version, boolean background) {
        Path from = launcher();
        if (from == null || !EXE.equalsIgnoreCase(from.getFileName().toString()) || packaged() || installedBySetup(from)) return false;
        Path pointer = data.resolve(POINTER);
        try {
            if (!Files.isRegularFile(pointer, LinkOption.NOFOLLOW_LINKS) || Files.size(pointer) > 32) return false;
            String active = Files.readString(pointer).strip();
            if (!ReleaseUpdates.newer(active, version)) return false;
            var target = checkedLauncher(data.resolve("portable-versions").resolve(active), active);
            if (Files.isSameFile(from, target)) return false;
            launch(target, background);
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private static void launch(Path executable, boolean background) throws IOException {
        var process = new ProcessBuilder(executable.toString());
        if (background) process.command().add("--background");
        process.directory(executable.getParent().toFile());
        process.start();
    }

    private static Path checkedLauncher(Path versionDirectory, String version) throws IOException {
        Path root = versionDirectory.resolve("EasyDdl");
        var executable = root.resolve(EXE);
        var configuration = root.resolve("app/EasyDdl.cfg");
        if (!Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(configuration, LinkOption.NOFOLLOW_LINKS) || Files.size(configuration) > 16000
                || !Files.isRegularFile(root.resolve("runtime/bin/server/jvm.dll"), LinkOption.NOFOLLOW_LINKS)
                || !Files.readAllLines(configuration).contains("java-options=-Deasyddl.version=" + version)) {
            throw new IOException("The portable package has an unexpected layout or version");
        }
        return executable;
    }

    private static void unpack(Path archive, Path staging) throws IOException {
        try (var zip = new ZipInputStream(Files.newInputStream(archive))) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int entries = 0;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (++entries > 6000 || !name.startsWith("EasyDdl/") || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                        || name.contains("/../") || name.endsWith("/..") || name.contains("/./") || name.endsWith("/."))
                    throw new IOException("Unexpected portable package entry");
                Path target = staging.resolve(name).normalize();
                if (!target.startsWith(staging.resolve("EasyDdl"))) throw new IOException("Unexpected portable package path");
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    for (int count; (count = zip.read(buffer)) != -1;) {
                        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                        total += count;
                        if (total > UNPACK_LIMIT) throw new IOException("Portable package is too large");
                        output.write(buffer, 0, count);
                    }
                }
            }
        }
    }
}
