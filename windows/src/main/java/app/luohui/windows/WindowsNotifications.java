package app.luohui.windows;

import app.luohui.core.Intake;
import app.luohui.core.NotificationReplay;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Input;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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
    record Snapshot(List<Input> messages, Set<Intake.Source> partial, boolean available) {
        static final Snapshot UNAVAILABLE = new Snapshot(List.of(), Set.of(), false);
    }

    private Process process;

    synchronized boolean running() {
        return process != null && process.isAlive();
    }

    synchronized void start(boolean ask, Consumer<State> status, Consumer<Input> intake) throws IOException {
        if (running()) return;
        Process current = WindowsBridge.start("watch", Long.toString(ProcessHandle.current().pid()), ask ? "ask" : "quiet");
        process = current;
        current.getOutputStream().close();
        Thread.ofVirtual().name("luohui-windows-notifications").start(() -> read(current, status, intake));
    }

    synchronized void stop() {
        Process current = process;
        process = null;
        if (current != null && current.isAlive()) current.destroy();
    }

    static Snapshot snapshot(Set<Intake.Source> sources) throws IOException, InterruptedException {
        if (sources.isEmpty()) return Snapshot.UNAVAILABLE;
        String request = sources.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(","));
        Process current = WindowsBridge.start("notification-snapshot", request);
        current.onExit().orTimeout(15, TimeUnit.SECONDS).exceptionally(failed -> {
            if (current.isAlive()) current.destroyForcibly();
            return null;
        });
        current.getOutputStream().close();
        try (var readers = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            var decoded = readSnapshot(readers, sources);
            return current.waitFor() == 0 ? decoded : Snapshot.UNAVAILABLE;
        } finally {
            if (current.isAlive()) current.destroyForcibly();
        }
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

    private void read(Process current, Consumer<State> status, Consumer<Input> intake) {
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
