package app.easyddl.windows;

import app.easyddl.core.PaperColors;
import app.easyddl.core.UcasLecturePortal;

import java.awt.Color;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

final class WindowsBridge {
    enum ChatOpen { STARTED, NOT_FOUND, FAILED }
    record CampusRead(boolean login, UcasLecturePortal.Page pages) {}

    private WindowsBridge() {}

    static Process start(String... args) throws IOException {
        Path program = program();
        if (!Files.isRegularFile(program)) throw new IOException("缺少EasyDDL Windows 接入组件。");
        String[] command = new String[args.length + 1];
        command[0] = program.toString();
        System.arraycopy(args, 0, command, 1, args.length);
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        boolean dark = new Color(PaperColors.DARK.paper()).equals(Theme.PAPER);
        process.environment().put("EASYDDL_APPEARANCE", dark ? "dark" : "light");
        return process.start();
    }

    static CampusRead readLectures(Path directory, boolean interactive, UcasLecturePortal.Request request) throws InterruptedException {
        Process process = null;
        try {
            var reader = start("ucas-lectures", directory.resolve("chaoxing-webview").toString(), interactive ? "login" : "background",
                    request.humanities() ? "humanities" : "science", request.checkSchedule() ? "schedule" : "list");
            process = reader;
            var read = new FutureTask<>(() -> {
                try (var output = reader.getInputStream()) {
                    return new String(output.readNBytes(2_900_000), StandardCharsets.US_ASCII).lines().toList();
                }
            });
            Thread.ofVirtual().start(read);
            var lines = read.get(interactive ? 190 : 30, TimeUnit.SECONDS);
            if (!lines.isEmpty() && lines.getFirst().equals("CAMPUS_LOGIN")) return new CampusRead(true, null);
            if (lines.size() == 3 && lines.getFirst().equals("CAMPUS_OK")) {
                var base64 = java.util.Base64.getDecoder();
                return new CampusRead(false, new UcasLecturePortal.Page(
                        new String(base64.decode(lines.get(1)), StandardCharsets.UTF_8),
                        new String(base64.decode(lines.get(2)), StandardCharsets.UTF_8)));
            }
        } catch (IOException | java.util.concurrent.TimeoutException | ExecutionException | IllegalArgumentException unavailable) {
            // The caller can offer an interactive login or retry without using an unverified page.
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
        return new CampusRead(false, null);
    }

    static ChatOpen openChat(DesktopInbox.Channel chat) throws IOException, InterruptedException {
        Process launch = start("chat-open", chat.name());
        try {
            launch.getOutputStream().close();
            if (!launch.waitFor(8, TimeUnit.SECONDS)) return ChatOpen.FAILED;
            return switch (launch.exitValue()) {
                case 0 -> ChatOpen.STARTED;
                case 3 -> ChatOpen.NOT_FOUND;
                default -> ChatOpen.FAILED;
            };
        } finally {
            if (launch.isAlive()) launch.destroyForcibly();
        }
    }

    static boolean animationsEnabled() {
        Process process = null;
        try {
            process = start("ui-animations");
            process.getOutputStream().close();
            if (!process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) return false;
            try (var output = process.getInputStream()) {
                return output.read() == '1';
            }
        } catch (IOException unavailable) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static String readKey(Path file) throws IOException, InterruptedException {
        if (!Files.isRegularFile(file)) return "";
        Process process = start("key-read", file.toString());
        try {
            process.getOutputStream().close();
            byte[] content = result(process);
            try {
                return new String(content, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(content, (byte) 0);
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static void writeKey(Path file, char[] key) throws IOException, InterruptedException {
        Process process = start("key-write", file.toString());
        byte[] content = new String(key).getBytes(StandardCharsets.UTF_8);
        try {
            try (var input = process.getOutputStream()) {
                input.write(content);
            }
            result(process);
        } finally {
            Arrays.fill(content, (byte) 0);
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static String readDraft(Path file) throws IOException, InterruptedException {
        return draftCommand("", "draft-read", file.toString());
    }

    static void writeDraft(Path file, String value) throws IOException, InterruptedException {
        draftCommand(value, "draft-write", file.toString());
    }

    static String readEditorDrafts(Path directory, String key) throws IOException, InterruptedException {
        return draftCommand("", "editor-drafts-read", directory.toString(), key);
    }

    private static String draftCommand(String value, String... arguments) throws IOException, InterruptedException {
        var process = start(arguments);
        var written = new FutureTask<Void>(() -> {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            try (var input = process.getOutputStream()) { input.write(bytes); }
            finally { Arrays.fill(bytes, (byte) 0); }
            return null;
        });
        var received = new FutureTask<String>(() -> {
            try (var output = process.getInputStream()) {
                byte[] bytes = output.readAllBytes();
                try { return new String(bytes, StandardCharsets.UTF_8); }
                finally { Arrays.fill(bytes, (byte) 0); }
            }
        });
        try {
            Thread.startVirtualThread(written);
            Thread.startVirtualThread(received);
            if (!process.waitFor(8, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("Windows 暂时无法访问本机作答草稿。");
            }
            written.get();
            return received.get();
        } catch (ExecutionException unavailable) {
            throw new IOException("Windows 暂时无法访问本机作答草稿。", unavailable.getCause());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static byte[] result(Process process) throws IOException, InterruptedException {
        if (!process.waitFor(6, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IOException("Windows 无法读取或保护本机模型密钥。");
        }
        try (var output = process.getInputStream()) {
            return output.readNBytes(8192);
        }
    }

    static Path program() throws IOException {
        String override = System.getProperty("easyddl.bridge");
        if (override != null && !override.isBlank()) return Path.of(override);
        try {
            Path jar = Path.of(WindowsBridge.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.getParent().getParent().resolve("EasyDdlBridge.exe");
        } catch (URISyntaxException | RuntimeException invalid) {
            throw new IOException("无法定位EasyDDL Windows 接入组件。");
        }
    }
}
