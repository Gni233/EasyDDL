package app.easyddl.core;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Regression for the shared interaction guards: one action runs once, a preview cannot overwrite a
 * changed item, and undo is the inverse edit applied to freshly read targets.
 */
public final class ActionInteractionCases {
    public static void main(String[] args) throws Exception {
        duplicateSubmission();
        concurrentSubmission();
        staleOverwriteRefused();
        undoIsInverse();
        undoUsesFreshTargets();
        emptyTargetsAreNeverCurrent();
        System.out.println("PASS action lifecycle is single-flight, stale-checked and undoable");
    }

    private static void duplicateSubmission() {
        var guard = new ActionGuard();
        check(guard.begin("status:42"), "the first claim of an action starts it");
        check(!guard.begin("status:42"), "a second tap while running is refused");
        check(guard.running("status:42"), "the running key stays visible");
        guard.end("status:42");
        check(!guard.running("status:42"), "ending the action clears it");
        check(guard.begin("status:42"), "the action can run again after it ends");
        check(guard.begin("reminder:42"), "a different action is independent");
        check(guard.any(), "any running action is observable");
        guard.end("reminder:42");
        guard.end("status:42");
        check(!guard.any(), "all actions released leaves the guard idle");
        check(!guard.begin(null), "a missing key never starts an action");
    }

    private static void concurrentSubmission() throws Exception {
        var guard = new ActionGuard();
        var wins = new AtomicInteger();
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(2);
        for (int index = 0; index < 2; index++) {
            new Thread(() -> {
                try {
                    start.await();
                    if (guard.begin("intake:send")) wins.incrementAndGet();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        done.await();
        check(wins.get() == 1, "exactly one concurrent submission is accepted");
    }

    private static void staleOverwriteRefused() {
        var ref = new AgendaSelection.Ref(7, "evidence");
        var original = new AgendaStatus.Target(ref, Intake.Kind.HOMEWORK, "实验报告", false, null, 100, null, false);
        var edit = new AgendaStatus(true, Intake.Kind.HOMEWORK);
        check(ActionGuard.stillCurrent(List.of(original), edit::applies, target -> original),
                "an untouched preview is still current");
        var changed = new AgendaStatus.Target(ref, Intake.Kind.HOMEWORK, "实验报告", true, 150L, 151, null, false);
        check(!ActionGuard.stillCurrent(List.of(original), edit::applies, target -> changed),
                "a preview cannot overwrite an item that changed after it was shown");
        check(!ActionGuard.stillCurrent(List.of(changed), edit::applies, target -> changed),
                "an edit that no longer applies is refused");
        check(!ActionGuard.stillCurrent(List.of(), edit::applies, target -> original),
                "an empty preview has nothing to apply");
    }

    private static void undoIsInverse() {
        var handled = new AgendaStatus(true, Intake.Kind.HOMEWORK);
        var restored = handled.reverse();
        check(!restored.done() && restored.kind() == Intake.Kind.HOMEWORK, "undo flips the status and keeps the kind");
        check(restored.reverse().equals(handled), "undo twice returns the original edit");
        check(handled.undoLabel().equals("撤销"), "undo uses the shared label");
        check(handled.undoDescription().equals("恢复为待办"), "undo describes the inverse operation");
        check(handled.undoApplied(3).equals("已恢复 3 项待办"), "undo confirmation mirrors the inverse action");
        check(restored.undoApplied(2).equals("已处理 2 项"),
                "undoing a restore confirms the completed state");
    }

    private static void undoUsesFreshTargets() {
        var ref = new AgendaSelection.Ref(9, "evidence");
        var before = new AgendaStatus.Target(ref, Intake.Kind.HOMEWORK, "报告", false, null, 100, null, false);
        var edit = new AgendaStatus(true, Intake.Kind.HOMEWORK);
        var after = new AgendaStatus.Target(ref, Intake.Kind.HOMEWORK, "报告", true, 150L, 151, null, false);
        var undo = edit.reverse();
        check(!ActionGuard.stillCurrent(List.of(before), undo::applies, target -> after),
                "undo must not reuse pre-apply snapshots");
        check(ActionGuard.stillCurrent(List.of(after), undo::applies, target -> after),
                "undo projects the current targets before applying the inverse edit");
    }

    private static void emptyTargetsAreNeverCurrent() {
        check(!ActionGuard.stillCurrent(null, target -> true, target -> target),
                "a missing target list is never current");
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
