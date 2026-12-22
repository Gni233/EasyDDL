package app.easyddl.android;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Coalesces the one delayed retained-chat retry without carrying work across listener bindings. */
final class RetainedNotificationRetry<S> {
    @FunctionalInterface interface Replay<S> {
        void run(long connection, Map<S, String> scopes);
    }

    private final Consumer<Runnable> delay;
    private final Replay<S> replay;
    private final Map<S, String> pending = new LinkedHashMap<>();
    private long connection;
    private boolean scheduled;

    RetainedNotificationRetry(Consumer<Runnable> delay, Replay<S> replay) {
        this.delay = delay;
        this.replay = replay;
    }

    synchronized long connection() { return connection; }

    synchronized boolean current(long expected) { return connection == expected; }

    synchronized void reset() {
        connection++;
        scheduled = false;
        pending.clear();
    }

    synchronized void update(long expected, Collection<S> checked, Map<S, String> empty) {
        if (connection != expected) return;
        // A newer successful, disabled, or differently-scoped check supersedes an old empty result.
        checked.forEach(pending::remove);
        pending.putAll(empty);
        if (scheduled || pending.isEmpty()) return;
        scheduled = true;
        try { delay.accept(() -> run(expected)); }
        catch (RejectedExecutionException disconnected) {
            scheduled = false;
            pending.clear();
        }
    }

    private void run(long expected) {
        Map<S, String> scopes;
        synchronized (this) {
            if (connection != expected) return;
            scheduled = false;
            if (pending.isEmpty()) return;
            scopes = Map.copyOf(pending);
            pending.clear();
        }
        // Replay checks this generation again when reading the snapshot and before saving.
        replay.run(expected, scopes);
    }
}
