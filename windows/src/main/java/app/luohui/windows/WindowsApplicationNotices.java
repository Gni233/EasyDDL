package app.luohui.windows;

import app.luohui.core.AppNotice;
import app.luohui.core.AppAgenda;
import app.luohui.core.AgendaSource;
import app.luohui.core.Intake;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Device-local application identities and their confirmed notification ranges. */
final class WindowsApplicationNotices {
    private static final int CATALOG_LIMIT = 512 * 1024;
    private static final String CATALOG = """
            $ErrorActionPreference='Stop'
            [Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
            ConvertTo-Json -InputObject @(Get-StartApps | Select-Object Name,AppID) -Compress
            """;
    record App(String identity, String name) {}

    private final Path file;
    private final Path namesFile;
    private final Path queryLinksFile;
    private Map<String, AppNotice.Binding> bindings;

    WindowsApplicationNotices(Path directory) {
        file = directory.resolve("application-notifications.json");
        namesFile = directory.resolve("application-notice-names.json");
        queryLinksFile = directory.resolve("application-query-links.json");
        try { bindings = read(); }
        catch (Exception unreadable) { bindings = Map.of(); }
    }

    Map<String, AppNotice.Binding> bindings() { return bindings; }

    Map<String, String> knownNames() {
        String remembered = "";
        try { if (Files.exists(namesFile)) remembered = Files.readString(namesFile); }
        catch (IOException unavailable) { }
        return AppNotice.names(remembered, bindings);
    }

    Map<String, String> queryLinks() {
        try { return Files.exists(queryLinksFile) ? AppAgenda.storedLinks(Files.readString(queryLinksFile)) : Map.of(); }
        catch (IOException unavailable) { return Map.of(); }
    }

    void linkQuerySource(AgendaSource source, String identity) throws IOException {
        var next = AppAgenda.changeLink(queryLinks(), source, identity, knownNames());
        write(queryLinksFile, new JSONObject(next).toString());
    }

    static String key(String id) { return id.toLowerCase(Locale.ROOT); }

    boolean change(AppNotice.Binding before, AppNotice.Binding after) throws Exception {
        if (!read().equals(bindings)) throw new IOException("本机应用通知设置已变化，请重开轻松汇后再试。");
        String identity = after == null ? before.identity() : after.identity();
        if (!Objects.equals(bindings.get(identity), before)) return false;
        var updated = new LinkedHashMap<>(bindings);
        var names = new LinkedHashMap<>(knownNames());
        if (after != null) names.put(identity, after.label());
        if (after == null) updated.remove(identity); else updated.put(identity, after);
        write(namesFile, new JSONObject(names).toString());
        write(file, AppNotice.encode(updated));
        bindings = Map.copyOf(updated);
        return true;
    }

    private static void write(Path target, String contents) throws IOException {
        var temporary = Files.createTempFile(target.getParent(), "app-notices-", ".tmp");
        try {
            Files.writeString(temporary, contents);
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private Map<String, AppNotice.Binding> read() throws Exception {
        return Files.notExists(file) ? Map.of() : AppNotice.decode(Files.readString(file));
    }

    static boolean builtIn(String name) {
        return Intake.normalize(name).matches("qq|tim|微信|wechat|weixin|超星学习通|学习通|国科大在线|超星|轻松汇");
    }

    static List<App> matching(String requested) throws Exception {
        String root = System.getenv("SystemRoot");
        if (root == null) throw new IOException("无法读取开始菜单的应用。");
        var powershell = Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        String encoded = Base64.getEncoder().encodeToString(CATALOG.getBytes(StandardCharsets.UTF_16LE));
        var process = new ProcessBuilder(powershell.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-EncodedCommand", encoded).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.onExit().orTimeout(8, TimeUnit.SECONDS).exceptionally(failure -> { process.destroyForcibly(); return null; });
        try (var input = process.getInputStream()) {
            process.getOutputStream().close();
            var bytes = input.readNBytes(CATALOG_LIMIT + 1);
            if (bytes.length > CATALOG_LIMIT || process.waitFor() != 0) throw new IOException("无法读取开始菜单的应用。");
            return matching(new JSONArray(new String(bytes, StandardCharsets.UTF_8)), requested);
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    static List<App> matching(JSONArray catalog, String requested) throws Exception {
        var possible = new LinkedHashMap<String, App>();
        var name = Intake.normalize(requested);
        var id = key(requested.strip());
        for (int index = 0; index < catalog.length(); index++) {
            var entry = catalog.getJSONObject(index);
            String identity = key(entry.optString("AppID", ""));
            String label = entry.optString("Name", "").strip();
            if (!AppNotice.validIdentity(identity) || label.isBlank() || label.length() > 120
                    || label.codePoints().anyMatch(Character::isISOControl) || builtIn(label) || identity.startsWith("luohui.workbench_")) continue;
            if (identity.equals(id) || Intake.normalize(label).equals(name)) possible.putIfAbsent(identity, new App(identity, label));
        }
        var exact = possible.get(id);
        return exact == null ? List.copyOf(possible.values()) : List.of(exact);
    }
}
