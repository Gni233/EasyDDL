package app.easyddl.windows;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Opt-in per-user login launch for the portable Windows app image. */
final class WindowsLoginLaunch {
    private static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String VALUE_NAME = "EasyDDL";
    private static final Pattern VALUE = Pattern.compile("^EasyDDL\\s+REG_SZ\\s+(.*)$", Pattern.CASE_INSENSITIVE);

    @FunctionalInterface
    interface CommandRunner {
        CommandResult run(List<String> command) throws IOException, InterruptedException;
    }

    record CommandResult(int exitCode, String output) {}

    private final Path executable;
    private final boolean packaged;
    private final CommandRunner runner;

    WindowsLoginLaunch(Path executable, boolean packaged, CommandRunner runner) {
        this.executable = executable;
        this.packaged = packaged;
        this.runner = runner;
    }

    static WindowsLoginLaunch current() {
        Path executable = ProcessHandle.current().info().command().map(Path::of).map(path -> {
            try {
                return path.toRealPath();
            } catch (IOException unavailable) {
                return path.toAbsolutePath().normalize();
            }
        }).orElse(null);
        return new WindowsLoginLaunch(executable, packaged(executable), WindowsLoginLaunch::execute);
    }

    boolean available() {
        return executable != null && !packaged && Files.isRegularFile(executable)
                && executable.getFileName().toString().equalsIgnoreCase("EasyDdl.exe");
    }

    String unavailableReason() {
        return packaged ? "当前 MSIX 安装暂不支持登录 Windows 后自动运行。"
                : "只有便携版 EasyDdl.exe 支持登录 Windows 后自动运行。";
    }

    String launchCommand() {
        if (executable == null) throw new IllegalStateException("无法定位 EasyDdl.exe。");
        return "\"" + executable + "\" --background";
    }

    boolean isEnabled() throws IOException, InterruptedException {
        if (!available()) return false;
        return launchCommand().equals(readValue());
    }

    void setEnabled(boolean enabled) throws IOException, InterruptedException {
        if (!enabled) {
            var result = run("delete", RUN_KEY, "/v", VALUE_NAME, "/f");
            if (result.exitCode() != 0 && !missingValue(result)) throw failure("更新", result);
            return;
        }
        if (!available()) throw new IOException(unavailableReason());
        var result = run("add", RUN_KEY, "/v", VALUE_NAME, "/t", "REG_SZ", "/d", launchCommand(), "/f");
        if (result.exitCode() != 0) throw failure("更新", result);
    }

    private String readValue() throws IOException, InterruptedException {
        var result = run("query", RUN_KEY, "/v", VALUE_NAME);
        if (result.exitCode() != 0) {
            if (missingValue(result)) return null;
            throw failure("读取", result);
        }
        for (String line : result.output().lines().toList()) {
            var value = VALUE.matcher(line.strip());
            if (value.matches()) return value.group(1);
        }
        return null;
    }

    private static boolean missingValue(CommandResult result) {
        if (result.exitCode() != 1) return false;
        String output = result.output().toLowerCase(Locale.ROOT);
        return output.contains("unable to find the specified registry key or value")
                || output.contains("找不到指定的注册表项或值");
    }

    private static IOException failure(String operation, CommandResult result) {
        String detail = result.output() == null ? "" : result.output().strip();
        return new IOException("无法" + operation + " Windows 登录启动设置。" + (detail.isEmpty() ? "" : "\n" + detail));
    }

    private CommandResult run(String... arguments) throws IOException, InterruptedException {
        var command = new ArrayList<String>();
        command.add(registryProgram());
        command.addAll(List.of(arguments));
        return runner.run(command);
    }

    private static String registryProgram() {
        String windows = System.getenv("SystemRoot");
        return windows == null ? "reg.exe" : Path.of(windows, "System32", "reg.exe").toString();
    }

    static CommandResult execute(List<String> command) throws IOException, InterruptedException {
        // JDK's Windows command-line builder needs literal quotes escaped to keep a spaced /d value together.
        var escaped = command.stream().map(argument -> argument.replace("\"", "\\\"")).toList();
        Process process = new ProcessBuilder(escaped).redirectErrorStream(true).start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Windows 登录启动设置未响应。");
            String encoding = System.getProperty("native.encoding", Charset.defaultCharset().name());
            String output = new String(process.getInputStream().readAllBytes(), Charset.forName(encoding));
            return new CommandResult(process.exitValue(), output);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static boolean packaged(Path executable) {
        if (executable == null) return false;
        String path = executable.toAbsolutePath().normalize().toString().replace('/', '\\').toLowerCase(Locale.ROOT);
        return path.contains("\\windowsapps\\");
    }

    static boolean backgroundRequested(String[] args) {
        return args.length == 1 && args[0].equals("--background");
    }

    static boolean shouldShowWindow(boolean background, boolean firstRun, boolean trayInstalled) {
        return !background || firstRun || !trayInstalled;
    }
}
