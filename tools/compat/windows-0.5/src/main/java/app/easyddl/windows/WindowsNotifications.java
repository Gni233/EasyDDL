package app.easyddl.windows;

import app.easyddl.core.Intake;
import app.easyddl.core.AppNotice;
import app.easyddl.core.NotificationReplay;
import app.easyddl.windows.DesktopInbox.Channel;
import app.easyddl.windows.DesktopInbox.Input;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class WindowsNotifications {
    record State(String code, String detail) {}
    record AppToast(String identity, String title, String body, long time) {}
    record Snapshot(List<Input> messages, Set<Intake.Source> partial, boolean available) {
        static final Snapshot UNAVAILABLE = new Snapshot(List.of(), Set.of(), false);
    }
    record AppSnapshot(List<AppToast> messages, boolean partial, boolean available) {
        static final AppSnapshot UNAVAILABLE = new AppSnapshot(List.of(), false, false);
    }

    @FunctionalInterface
    private interface SnapshotReader<T> {
        T read(BufferedReader reader) throws IOException;
    }

    private Process process;

    synchronized boolean running() {
        return process != null && process.isAlive();
    }

    synchronized void start(boolean ask, boolean includeRetained, Set<String> apps, Consumer<State> status, Consumer<Input> intake,
                            Consumer<AppToast> application) throws IOException {
        if (running()) return;
        String parent = Long.toString(ProcessHandle.current().pid());
        String permission = (ask ? "ask" : "quiet") + (includeRetained ? "" : "-live");
        Process current = apps.isEmpty() ? WindowsBridge.start("watch", parent, permission)
                : WindowsBridge.start("watch", parent, permission, "apps");
        try (var identifiers = new OutputStreamWriter(current.getOutputStream(), StandardCharsets.UTF_8)) {
            for (var app : apps) identifiers.write(Base64.getEncoder().encodeToString(app.getBytes(StandardCharsets.UTF_8)) + "\n");
        } catch (IOException unavailable) {
            current.destroy();
            throw unavailable;
        }
        process = current;
        Thread.ofVirtual().name("easyddl-windows-notifications").start(() -> read(current, status, intake, application));
    }

    synchronized void stop() {
        Process current = process;
        process = null;
        if (current != null && current.isAlive()) current.destroy();
    }

    static Snapshot snapshot(Set<Intake.Source> sources) throws IOException, InterruptedException {
        if (sources.isEmpty()) return Snapshot.UNAVAILABLE;
        String request = sources.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(","));
        return readSnapshot(WindowsBridge.start("notification-snapshot", request), "", reader -> readSnapshot(reader, sources), Snapshot.UNAVAILABLE);
    }

    static AppSnapshot snapshotApplication(String identity) throws IOException, InterruptedException {
        if (!AppNotice.validIdentity(identity)) return AppSnapshot.UNAVAILABLE;
        String encoded = Base64.getEncoder().encodeToString(identity.getBytes(StandardCharsets.UTF_8));
        return readSnapshot(WindowsBridge.start("notification-app-snapshot"), encoded + "\n",
                reader -> readApplicationSnapshot(reader, WindowsApplicationNotices.key(identity)), AppSnapshot.UNAVAILABLE);
    }

    private static <T> T readSnapshot(Process current, String request, SnapshotReader<T> decode, T unavailable)
            throws IOException, InterruptedException {
        current.onExit().orTimeout(15, TimeUnit.SECONDS).exceptionally(failed -> {
            if (current.isAlive()) current.destroyForcibly();
            return null;
        });
        try (var readers = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            try (var input = new OutputStreamWriter(current.getOutputStream(), StandardCharsets.UTF_8)) { input.write(request); }
            var decoded = decode.read(readers);
            return current.waitFor() == 0 ? decoded : unavailable;
        } finally {
            if (current.isAlive()) current.destroyForcibly();
        }
    }

    static AppSnapshot readApplicationSnapshot(BufferedReader reader, String identity) throws IOException {
        var messages = new LinkedHashSet<AppToast>();
        boolean allowed = false;
        boolean done = false;
        boolean partial = false;
        for (String line; (line = reader.readLine()) != null; ) {
            if (done) return AppSnapshot.UNAVAILABLE;
            if (line.equals("STATE\tALLOWED\t") && !allowed) allowed = true;
            else if (allowed && (line.equals("STATE\tDONE\t") || line.equals("STATE\tDONE\tAPP"))) {
                done = true;
                partial |= line.endsWith("APP");
            } else if (allowed && line.startsWith("APPTOAST\t")) {
                var toast = decodeAppToast(line);
                if (toast == null || !identity.equals(WindowsApplicationNotices.key(toast.identity()))) partial = true;
                else if (messages.size() < NotificationReplay.MAX_MESSAGES_PER_SOURCE) messages.add(toast);
                else if (!messages.contains(toast)) partial = true;
            } else return AppSnapshot.UNAVAILABLE;
        }
        return done ? new AppSnapshot(List.copyOf(messages), partial, true) : AppSnapshot.UNAVAILABLE;
    }

    static Snapshot readSnapshot(BufferedReader reader, Set<Intake.Source> sources) throws IOException {
        var messages = new LinkedHashSet<Input>();
        var partial = EnumSet.noneOf(Intake.Source.class);
        var counts = new EnumMap<Intake.Source, Integer>(Intake.Source.class);
        boolean allowed = false;
        boolean done = false;
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.startsWith("STATE\t")) {
                var fields = line.split("\t", -1);
                if (fields.length != 3 || done) return Snapshot.UNAVAILABLE;
                if (fields[1].equals("ALLOWED") && !allowed) allowed = true;
                else if (fields[1].equals("DONE") && allowed) {
                    done = true;
                    if (!fields[2].isEmpty()) for (var code : fields[2].split(",")) {
                        try {
                            var source = Intake.Source.valueOf(code);
                            if (!sources.contains(source)) return Snapshot.UNAVAILABLE;
                            partial.add(source);
                        } catch (IllegalArgumentException invalid) { return Snapshot.UNAVAILABLE; }
                    }
                } else return Snapshot.UNAVAILABLE;
            } else if (line.startsWith("TOAST\t")) {
                if (!allowed || done) return Snapshot.UNAVAILABLE;
                var decoded = decode(line);
                if (decoded == null) partial.addAll(sources);
                else if (sources.contains(decoded.channel().source) && !messages.contains(decoded)) {
                    var source = decoded.channel().source;
                    int count = counts.merge(source, 1, Integer::sum);
                    if (count <= NotificationReplay.MAX_MESSAGES_PER_SOURCE) messages.add(decoded); else partial.add(source);
                }
            }
        }
        return done ? new Snapshot(List.copyOf(messages), Set.copyOf(partial), true) : Snapshot.UNAVAILABLE;
    }

    private void read(Process current, Consumer<State> status, Consumer<Input> intake, Consumer<AppToast> application) {
        String lastState = "";
        try (var reader = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (!owns(current)) return;
                if (line.startsWith("STATE\t")) {
                    String[] fields = line.split("\t", 3);
                    if (fields.length == 3) {
                        lastState = fields[1];
                        status.accept(new State(lastState, fields[2]));
                    }
                } else if (line.startsWith("TOAST\t")) {
                    Input decoded = decode(line);
                    if (decoded != null) intake.accept(decoded);
                } else if (line.startsWith("APPTOAST\t")) {
                    var decoded = decodeAppToast(line);
                    if (decoded != null) application.accept(decoded);
                }
            }
        } catch (IOException disconnected) {
            // The same recovery action handles a closed pipe and an ordinary process exit.
        } finally {
            boolean ended;
            synchronized (this) {
                ended = process == current;
                if (ended) process = null;
            }
            if (ended && (lastState.isEmpty() || lastState.equals("ALLOWED"))) status.accept(new State("DISCONNECTED", ""));
        }
    }

    static AppToast decodeAppToast(String line) {
        if (line.length() > 75_000) return null;
        var fields = line.split("\t", -1);
        if (fields.length != 5 || !fields[0].equals("APPTOAST")) return null;
        try {
            long at = Long.parseLong(fields[1]);
            String identity = text(fields[2]);
            String body = text(fields[4]);
            return at > 0 && AppNotice.validIdentity(identity) && !body.isBlank() ? new AppToast(identity, text(fields[3]), body, at) : null;
        } catch (IllegalArgumentException malformed) { return null; }
    }

    private synchronized boolean owns(Process current) {
        return process == current;
    }

    static Input decode(String line) {
        String[] fields = line.split("\t", 6);
        if (fields.length != 6 || !"TOAST".equals(fields[0]) || line.length() > 75_000) return null;
        try {
            Channel channel = Channel.valueOf(fields[1]);
            if (channel != Channel.QQ && channel != Channel.WECHAT && channel != Channel.CHAOXING) return null;
            long stamp = Long.parseLong(fields[2]);
            String origin = text(fields[3]);
            String body = text(fields[4]);
            String identity = text(fields[5]);
            if (body.isBlank() || identity.isBlank() || stamp <= 0) return null;
            return new Input(channel, origin, body, stamp, null, false, "windows-notification:" + identity);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String text(String field) {
        return new String(Base64.getDecoder().decode(field), StandardCharsets.UTF_8);
    }
}
