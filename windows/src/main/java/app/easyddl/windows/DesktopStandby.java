package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.WidgetAgenda;

import java.awt.Point;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/**
 * A short-lived handoff between two desktop sessions. Store only view coordinates
 * and hashed item references. Titles, answers, settings and inbox data stay out of
 * this file. A new Java owner must acquire instance.lock before consuming it.
 */
final class DesktopStandby {
    static final String FILE = "standby.view";
    static final long LEAD_MS = 8_000;
    static final long MIN_IDLE_MS = 90_000;

    record Resume(String token, LocalDate date, Rectangle bounds, int state,
                  Workbench.AgendaPosition position, List<AgendaSelection.Ref> rows) {
        AgendaSelection.Ref requestedRow(String[] args) {
            if (args.length != 3 || !(args[0].equals("--resident-row") || args[0].equals("--resident-answer"))
                    || !token.equals(args[1]) || !args[2].matches("[0-2]")) return null;
            int index = args[2].charAt(0) - '0';
            return index < rows.size() ? rows.get(index) : null;
        }

        boolean closeCard(String[] args) {
            return args.length == 2 && args[0].equals("--resident-close") && args[1].equals(token);
        }

        Point movedCard(String[] args) {
            if (args.length != 4 || !args[0].equals("--resident-move") || !args[1].equals(token)) return null;
            try { return new Point(num(args[2]), num(args[3])); }
            catch (IllegalArgumentException invalid) { return null; }
        }
    }

    static boolean backgroundAction(String[] args) {
        return args.length == 2 && args[0].equals("--resident-close")
                || args.length == 4 && args[0].equals("--resident-move");
    }

    static long wake(long now, long deadline) {
        if (deadline == Long.MAX_VALUE) return 0; // no time-based work
        return deadline < now + MIN_IDLE_MS + LEAD_MS ? -1 : deadline - LEAD_MS;
    }

    static String nonce() { return UUID.randomUUID().toString().replace("-", ""); }

    static void save(Path directory, String token, LocalDate day, Rectangle bounds, int state,
                     Workbench.AgendaPosition position, List<WidgetAgenda.Row> rows) throws IOException {
        if (!token.matches("[a-f0-9]{32}")) throw new IOException("Invalid handoff");
        var data = new StringBuilder(token).append('\n').append(day).append('\n')
                .append(bounds.x).append(' ').append(bounds.y).append(' ')
                .append(bounds.width).append(' ').append(bounds.height).append(' ').append(state).append('\n')
                .append(position.day() == null ? "-" : position.day()).append('\n')
                .append(ref(position.item())).append('\n')
                .append(position.openedFromAxis() ? 1 : 0).append(' ')
                .append(position.selected() >= 0 && position.originals() == position.selected() ? 1 : 0).append('\n');
        for (var p : List.of(position.axis(), position.list(), position.detail()))
            data.append(p.x).append(' ').append(p.y).append('\n');
        for (var row : rows.stream().limit(3).toList()) data.append(ref(row.ref())).append('\n');
        var temp = Files.createTempFile(directory, "standby-", ".tmp");
        try {
            Files.writeString(temp, data, StandardCharsets.US_ASCII);
            Files.move(temp, directory.resolve(FILE), ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temp); }
    }

    private static String ref(AgendaSelection.Ref item) throws IOException {
        if (item == null) return "-";
        if (item.id() <= 0 || item.evidenceKey() == null || !item.evidenceKey().matches("[a-f0-9]{64}"))
            throw new IOException("Invalid selection");
        return item.id() + " " + item.evidenceKey();
    }

    static Resume read(Path directory) {
        var path = directory.resolve(FILE);
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
            byte[] bytes;
            try (var input = Files.newInputStream(path)) { bytes = input.readNBytes(1025); }
            if (bytes.length > 1024) return null;
            String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\n");
            if (lines.length < 9 || lines.length > 12 || !lines[0].matches("[a-f0-9]{32}")) return null;
            var fields = lines[2].split(" ");
            var bounds = new Rectangle(num(fields[0]), num(fields[1]), num(fields[2]), num(fields[3]));
            if (bounds.width < 840 || bounds.height < 575 || bounds.width > 16384 || bounds.height > 16384) return null;
            var selected = parse(lines[4]);
            long id = selected == null ? -1 : selected.id();
            var flags = lines[5].split(" ");
            var position = new Workbench.AgendaPosition(lines[3].equals("-") ? null : LocalDate.parse(lines[3]),
                    id, selected, flags[0].equals("1"), flags[1].equals("1") ? id : -1,
                    point(lines[6]), point(lines[7]), point(lines[8]));
            var rows = new ArrayList<AgendaSelection.Ref>();
            for (int i = 9; i < lines.length; i++) rows.add(parse(lines[i]));
            return new Resume(lines[0], LocalDate.parse(lines[1]), bounds,
                    num(fields[4]) & java.awt.Frame.MAXIMIZED_BOTH, position, List.copyOf(rows));
        } catch (RuntimeException | IOException corrupt) { return null; }
    }

    private static int num(String value) {
        int n = Integer.parseInt(value);
        if (n < -1_000_000 || n > 1_000_000) throw new IllegalArgumentException();
        return n;
    }

    private static Point point(String line) {
        var fields = line.split(" ");
        return new Point(Math.max(0, num(fields[0])), Math.max(0, num(fields[1])));
    }

    private static AgendaSelection.Ref parse(String line) throws IOException {
        if (line.equals("-")) return null;
        var fields = line.split(" ");
        var item = new AgendaSelection.Ref(Long.parseLong(fields[0]), fields[1]);
        if (!ref(item).equals(line)) throw new IOException("Invalid item");
        return item;
    }

    static void clear(Path directory) {
        try { Files.deleteIfExists(directory.resolve(FILE)); }
        catch (IOException ignored) { /* a failed handoff keeps the Java process running */ }
    }
}
