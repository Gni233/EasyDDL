package app.luohui.windows;

import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Input;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.Consumer;

final class WindowsNotifications {
    record State(String code, String detail) {}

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
