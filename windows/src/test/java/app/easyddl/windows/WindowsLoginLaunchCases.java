package app.easyddl.windows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Queue;

/** Login launch is opt-in, portable-only and testable without touching the registry. */
public final class WindowsLoginLaunchCases {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("easyddl-login-launch-");
        Path executable = Files.createDirectory(root.resolve("Portable EasyDDL")).resolve("EasyDdl.exe");
        Files.write(executable, new byte[] { 0 });

        var commands = new Commands();
        var launch = new WindowsLoginLaunch(executable, false, commands);
        check(launch.available(), "a real portable EasyDdl.exe is supported");
        check(commands.calls.isEmpty(), "construction and availability do not change startup state");

        commands.results.add(new WindowsLoginLaunch.CommandResult(1,
                "ERROR: The system was unable to find the specified registry key or value."));
        check(!launch.isEnabled(), "a missing per-user value means login launch is off by default");

        commands.results.add(new WindowsLoginLaunch.CommandResult(0, "The operation completed successfully."));
        launch.setEnabled(true);
        var add = commands.calls.get(1);
        check(add.contains("add") && add.contains("HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"),
                "enabling writes only the current-user Run key");
        check(!add.toString().contains("HKLM"), "enabling never writes HKLM");
        check(add.get(add.indexOf("/d") + 1).equals('"' + executable.toString() + "\" --background"),
                "the executable path is quoted and starts in background mode");
        assertProcessArgument(launch.launchCommand());
        var special = root.resolve("Portable & 100% [测试]").resolve("EasyDdl.exe");
        assertProcessArgument(new WindowsLoginLaunch(special, false, commands).launchCommand());

        commands.results.add(new WindowsLoginLaunch.CommandResult(0, registryValue(launch.launchCommand())));
        check(launch.isEnabled(), "the exact current portable command is recognized after restart");

        commands.results.add(new WindowsLoginLaunch.CommandResult(0, registryValue("\"C:\\Old\\EasyDdl.exe\" --background")));
        check(!launch.isEnabled(), "a stale command is not reported as the current setting");

        commands.results.add(new WindowsLoginLaunch.CommandResult(0, "The operation completed successfully."));
        launch.setEnabled(false);
        var delete = commands.calls.get(4);
        check(delete.contains("delete") && delete.contains("EasyDDL") && delete.contains("/f"),
                "disabling removes only EasyDDL's own value");
        check(!delete.toString().contains("HKLM"), "disabling never touches HKLM");

        commands.results.add(new WindowsLoginLaunch.CommandResult(1, "错误: 系统找不到指定的注册表项或值。"));
        launch.setEnabled(false);
        check(true, "removing an already missing value is idempotent");

        commands.results.add(new WindowsLoginLaunch.CommandResult(1, "ERROR: Access is denied."));
        expectFailure(() -> launch.setEnabled(true), "a registry add failure is reported");
        commands.results.add(new WindowsLoginLaunch.CommandResult(1, "ERROR: Access is denied."));
        expectFailure(launch::isEnabled, "a registry query failure is not treated as disabled");
        commands.results.add(new WindowsLoginLaunch.CommandResult(1, "ERROR: Access is denied."));
        expectFailure(() -> launch.setEnabled(false), "a registry delete failure is not treated as success");

        var packagedCommands = new Commands();
        var packaged = new WindowsLoginLaunch(executable, true, packagedCommands);
        check(!packaged.available(), "MSIX is disabled while no reliable StartupTask is declared");
        check(WindowsLoginLaunch.packaged(Path.of("C:\\Program Files\\WindowsApps\\EasyDDL_1.0\\EasyDdl\\EasyDdl.exe")),
                "the real MSIX install location is detected without writing a WindowsApps Run entry");
        check(!WindowsLoginLaunch.packaged(executable), "a portable path is not mistaken for MSIX");
        check(packaged.unavailableReason().contains("MSIX"), "the package limitation is explained");
        expectFailure(() -> packaged.setEnabled(true), "MSIX cannot create an invalid Run entry");
        check(packagedCommands.calls.isEmpty(), "MSIX never invokes registry writes");

        Path java = Files.write(root.resolve("java.exe"), new byte[] { 0 });
        check(!new WindowsLoginLaunch(java, false, new Commands()).available(),
                "a development Java runtime is not a portable EasyDDL launcher");

        check(WindowsLoginLaunch.backgroundRequested(new String[] { "--background" }),
                "the login launcher argument is recognized");
        check(!WindowsLoginLaunch.backgroundRequested(new String[] { "--background", "extra" }),
                "background mode rejects unexpected arguments");
        check(!WindowsLoginLaunch.backgroundRequested(new String[] { "--write-icon", "icon.ico" }),
                "existing icon generation arguments are unaffected");
        check(!WindowsLoginLaunch.shouldShowWindow(true, false, true),
                "an existing install with a tray can start without showing the main window");
        check(WindowsLoginLaunch.shouldShowWindow(true, true, true), "first run always has a visible guide");
        check(WindowsLoginLaunch.shouldShowWindow(true, false, false), "no tray falls back to a visible main window");
        check(WindowsLoginLaunch.shouldShowWindow(false, false, true), "ordinary launch remains visible");

        System.out.println("PASS Windows login launch: opt-in HKCU, native quoting, failures, MSIX and background policy");
    }

    private static void assertProcessArgument(String expected) throws IOException, InterruptedException {
        String executable = System.getProperty("os.name", "").startsWith("Windows") ? "java.exe" : "java";
        var command = List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", System.getProperty("java.class.path"), ArgumentProbe.class.getName(), expected);
        var result = WindowsLoginLaunch.execute(command);
        var output = result.output().lines().toList();
        check(result.exitCode() == 0 && output.size() >= 2 && output.getFirst().equals("1"),
                "the quoted registry data reaches a native child as one argument: " + result.output());
        String actual = new String(Base64.getDecoder().decode(output.get(1)), StandardCharsets.UTF_8);
        check(actual.equals(expected), "Windows process serialization preserves quotes, spaces and path characters");
    }

    public static final class ArgumentProbe {
        public static void main(String[] args) {
            System.out.println(args.length);
            for (String argument : args) {
                System.out.println(Base64.getEncoder().encodeToString(argument.getBytes(StandardCharsets.UTF_8)));
            }
        }
    }

    private static String registryValue(String command) {
        return "\r\nHKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Run\r\n"
                + "    EasyDDL    REG_SZ    " + command + "\r\n";
    }

    private static void expectFailure(ThrowingRunnable action, String description) {
        try {
            action.run();
            throw new AssertionError(description);
        } catch (IOException expected) {
            // Expected: the caller must show the failure instead of pretending the setting changed.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(description, interrupted);
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    @FunctionalInterface
    private interface ThrowingRunnable { void run() throws IOException, InterruptedException; }

    private static final class Commands implements WindowsLoginLaunch.CommandRunner {
        private final List<List<String>> calls = new ArrayList<>();
        private final Queue<WindowsLoginLaunch.CommandResult> results = new ArrayDeque<>();

        @Override public WindowsLoginLaunch.CommandResult run(List<String> command) {
            calls.add(List.copyOf(command));
            return results.remove();
        }
    }
}
