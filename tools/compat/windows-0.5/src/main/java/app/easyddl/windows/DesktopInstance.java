package app.easyddl.windows;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static java.nio.file.StandardWatchEventKinds.*;

/** The original lock remains authoritative across upgrades. A normal launch
 * requests focus. During an overlapping wake the resident can also name a
 * card slot from the current one-time lease. No inbox contents are shared. */
final class DesktopInstance implements AutoCloseable {
    private static final String SIGNAL = "activate.request";
    private final FileChannel channel;
    private final WatchService watcher;
    private final Path signal;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean listening = new AtomicBoolean();

    static DesktopInstance acquire(Path directory, boolean background) throws IOException {
        Files.createDirectories(directory);
        var lock = FileChannel.open(directory.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            boolean owner;
            try { owner = lock.tryLock() != null; }
            catch (OverlappingFileLockException running) { owner = false; }
            if (owner) return new DesktopInstance(directory, lock);
        } catch (IOException | RuntimeException failure) {
            lock.close();
            throw failure;
        }
        lock.close();
        if (!background) {
            // CREATE_NEW avoids following an existing file or link. Bursts coalesce.
            signal(directory);
        }
        return null;
    }

    static void signal(Path directory) throws IOException {
        try { Files.createFile(directory.resolve(SIGNAL)); }
        catch (FileAlreadyExistsException queued) { /* handled by the first launch */ }
    }

    private DesktopInstance(Path directory, FileChannel lock) throws IOException {
        channel = lock;
        signal = directory.resolve(SIGNAL);
        watcher = directory.getFileSystem().newWatchService();
        try { directory.register(watcher, ENTRY_CREATE); }
        catch (IOException | RuntimeException failure) { watcher.close(); throw failure; }
    }

    private String[] takeRequest() throws IOException {
        if (!Files.exists(signal, LinkOption.NOFOLLOW_LINKS)) return null;
        // Claim this burst before reading so a later click has its own request.
        Path claimed = signal.resolveSibling("activate-" + java.util.UUID.randomUUID() + ".tmp");
        try { Files.move(signal, claimed, StandardCopyOption.ATOMIC_MOVE); }
        catch (NoSuchFileException gone) { return null; }
        catch (AtomicMoveNotSupportedException unsupported) {
            return Files.deleteIfExists(signal) ? new String[0] : null;
        }
        try {
            if (Files.isRegularFile(claimed, LinkOption.NOFOLLOW_LINKS)) {
                try (var input = Files.newInputStream(claimed, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] bytes = input.readNBytes(97);
                    if (bytes.length > 0 && bytes.length <= 96)
                        return new String(bytes, StandardCharsets.US_ASCII).split(" ", -1);
                }
            }
            return new String[0];
        } finally { Files.deleteIfExists(claimed); }
    }

    void listen(Consumer<String[]> activate) {
        if (!listening.compareAndSet(false, true)) throw new IllegalStateException("Already watching for launches");
        Thread.ofPlatform().daemon().name("EasyDDL-activate").start(() -> {
            try {
                // A launch can arrive before the first frame even exists.
                while (listening.get()) {
                    var request = takeRequest();
                    if (request != null) {
                        if (listening.get()) activate.accept(request);
                        else signal(signal.getParent());
                    }
                    WatchKey key = watcher.take();
                    key.pollEvents();
                    if (!key.reset()) break;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (ClosedWatchServiceException | IOException unavailable) {
                // Watcher closed on exit. Tray activation remains independent.
            }
        });
    }

    /** Let the resident consume any new activation while we still own the inbox lock. */
    void stopListening() {
        listening.set(false);
        try { watcher.close(); } catch (IOException ignored) {}
    }

    @Override public void close() throws IOException {
        if (!closed.compareAndSet(false, true)) return;
        listening.set(false);
        try { watcher.close(); } finally { channel.close(); }
    }
}
