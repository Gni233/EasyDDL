package app.easyddl.core;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Minimal shared guards for the two things the Windows and Android surfaces already do twice:
 * stopping a one-shot action from being submitted more than once, and refusing to overwrite an
 * item that changed after the action was previewed.
 *
 * <p>This is intentionally <em>not</em> a state machine for agenda items. Item state stays in
 * {@link AgendaStatus} / {@link AgendaSelection}; this class only guards the moment of applying
 * an action. Visual pressed/hover/focus/disabled states, motion and scrolling stay in the
 * platform components.
 */
public final class ActionGuard {
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /**
     * Claims {@code key} once. Returns {@code false} while the same key is still running so a
     * second tap, resend or overlapping background call is ignored instead of submitting twice.
     */
    public boolean begin(String key) {
        return key != null && running.add(key);
    }

    /** Releases {@code key}; a later {@link #begin(String)} succeeds again. */
    public void end(String key) {
        if (key != null) running.remove(key);
    }

    public boolean running(String key) {
        return key != null && running.contains(key);
    }

    /** True while any action is still running; callers use this to disable a shared control. */
    public boolean any() {
        return !running.isEmpty();
    }

    /**
     * Compare-before-commit shared by both stores: every target must be present, still apply and
     * still equal the caller's freshly read projection. An empty list is never current, matching
     * the stores' existing "nothing to apply" result.
     *
     * <p>Because a status apply also moves {@code updated}/{@code completedAt}, a preview's old
     * targets intentionally fail this check. Undo must project the current targets again and
     * apply {@link AgendaStatus#reverse()}; reusing the pre-apply snapshots is refused.
     */
    public static <T> boolean stillCurrent(List<T> targets, Predicate<T> applies, Function<T, T> current) {
        if (targets == null || targets.isEmpty()) return false;
        for (T target : targets) {
            if (target == null || !applies.test(target) || !target.equals(current.apply(target))) return false;
        }
        return true;
    }
}
