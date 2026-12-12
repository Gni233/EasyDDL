package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.WidgetAgenda;
import javax.swing.SwingUtilities;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Only the event thread changes the snapshot or acknowledges delivery. A lost
 * connection never consumes a reminder. The native shell cannot edit the inbox. */
final class ResidentTray implements AutoCloseable {
    interface Events {
        void ready();
        void disconnected();
        void activate();
        void exit();
        void check();
        void open(AgendaSelection.Ref ref);
    }

    private final Events events;
    private final Process process;
    private final ArrayBlockingQueue<String> commands = new ArrayBlockingQueue<>(128);
    private final Map<Long, Runnable> callbacks = new HashMap<>();
    private long generation, sequence;
    private List<WidgetAgenda.Row> rows = List.of();
    private boolean active;
    private String pending;
    private Runnable whenArmed;
    private boolean handedOff;
    private volatile boolean stopped;
    private Thread writer;

    static ResidentTray connect(Path directory, Events events) {
        String app = System.getProperty("jpackage.app-path", ProcessHandle.current().info().command().orElse(""));
        if (app.isEmpty()) return null;
        var executable = Path.of(app);
        var override = System.getProperty("easyddl.resident");
        if (override == null && !executable.getFileName().toString().equalsIgnoreCase("EasyDDL.exe")) return null;
        var helper = override == null ? executable.resolveSibling("EasyDDLResident.exe") : Path.of(override);
        if (!Files.isRegularFile(helper)) return null;
        try {
            var process = new ProcessBuilder(helper.toAbsolutePath().toString(), "--tray",
                    Long.toString(ProcessHandle.current().pid()), app, directory.toAbsolutePath().toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return new ResidentTray(process, events);
        } catch (IOException unavailable) { return null; }
    }

    private ResidentTray(Process process, Events events) {
        this.events = events;
        this.process = process;
        writer = Thread.ofPlatform().daemon().name("EasyDDL-tray-send").start(this::send);
        Thread.ofPlatform().daemon().name("EasyDDL-tray-read").start(this::receive);
        CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS).execute(() ->
                SwingUtilities.invokeLater(() -> { if (!active && !stopped) failed(); }));
    }

    private void send() {
        try (var out = process.outputWriter(StandardCharsets.UTF_8)) {
            while (!stopped) {
                var line = commands.take();
                out.write(line);
                out.write('\n');
                out.flush();
            }
        } catch (InterruptedException exit) {
            Thread.currentThread().interrupt();
        } catch (IOException broken) { SwingUtilities.invokeLater(this::failed); }
    }

    private void receive() {
        try (var in = process.inputReader(StandardCharsets.UTF_8)) {
            for (String line; (line = in.readLine()) != null;) {
                String event = line;
                SwingUtilities.invokeLater(() -> handle(event));
            }
        } catch (IOException broken) {
            // EOF and I/O errors both switch back to the built-in tray.
        } finally { SwingUtilities.invokeLater(this::failed); }
    }

    boolean active() { return active; }

    private void handle(String event) {
        if (stopped) return;
        if (event.equals("ready") && !active) {
            active = true;
            events.ready();
            return;
        }
        if (!active) return;
        var fields = event.split("\t");
        try {
            switch (fields[0]) {
                case "open" -> events.activate();
                case "exit" -> events.exit();
                case "tick" -> events.check();
                case "armed", "unavailable" -> {
                    if (fields.length != 2 || !fields[1].equals(pending)) return;
                    var action = whenArmed;
                    pending = null;
                    whenArmed = null;
                    if (fields[0].equals("armed")) {
                        if (callbacks.isEmpty() && process.isAlive()) action.run();
                        if (!stopped) commands.offer("unpark");
                    }
                }
                case "row" -> {
                    if (fields.length != 3) return;
                    int index = Integer.parseInt(fields[2]);
                    if (Long.parseLong(fields[1]) == generation && index >= 0 && index < rows.size())
                        events.open(rows.get(index).ref());
                    else events.activate();
                }
                case "ok", "failed" -> {
                    if (fields.length != 2) return;
                    long id = Long.parseLong(fields[1]);
                    Runnable accepted = callbacks.remove(id);
                    if (id != 0 && fields[0].equals("failed")) failed();
                    else if (accepted != null) accepted.run();
                }
            }
        } catch (NumberFormatException malformed) { failed(); }
    }

    static String clean(String value, int length) {
        String line = value.replace('\n',' ').replace('\r',' ').replace('\t',' ').replace('\0',' ').strip();
        if (line.length() <= length) return line;
        int cut = Character.isHighSurrogate(line.charAt(length-2)) ? length-2 : length-1;
        return line.substring(0, cut) + "…";
    }

    void publish(List<WidgetAgenda.Row> snapshot) {
        if (!active || snapshot.equals(rows)) return;
        rows = List.copyOf(snapshot);
        StringBuilder line = new StringBuilder("agenda\t").append(++generation);
        for (var row : rows) line.append('\t').append(clean(row.deadlineLabel() + "   " + row.title(), 55));
        if (!commands.offer(line.toString())) failed();
    }

    boolean notify(String title, String text, Runnable accepted) {
        if (!active) return false;
        long id = accepted == null ? 0 : ++sequence;
        if (!commands.offer("notice\t" + id + "\t" + clean(title, 63) + "\t" + clean(text, 255))) {
            failed();
            return false;
        }
        if (accepted != null) {
            callbacks.put(id, accepted);
            CompletableFuture.delayedExecutor(15, TimeUnit.SECONDS).execute(() ->
                    SwingUtilities.invokeLater(() -> { if (callbacks.containsKey(id)) failed(); }));
        }
        return true;
    }

    void prepareStandby(String token, long wake, String card, Runnable ready) {
        if (!active || pending != null || !callbacks.isEmpty()) return;
        if (!commands.offer("park\t" + token + "\t" + wake + (card.isEmpty() ? "" : "\t" + card))) return;
        pending = token;
        whenArmed = ready;
        CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS).execute(() ->
                SwingUtilities.invokeLater(() -> {
                    if (!token.equals(pending)) return;
                    pending = null;
                    whenArmed = null;
                    if (!stopped) commands.offer("unpark");
                }));
    }

    void handOff() {
        handedOff = true;
        close();
    }

    private void failed() {
        if (stopped) return;
        close();
        events.disconnected();
    }

    @Override public void close() {
        if (stopped) return;
        stopped = true;
        active = false;
        callbacks.clear();
        pending = null;
        whenArmed = null;
        writer.interrupt(); // Pipe EOF commits only a fully prepared handoff.
        if (handedOff) return;
        CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(() -> {
            if (process.isAlive()) process.destroy();
        });
    }
}
