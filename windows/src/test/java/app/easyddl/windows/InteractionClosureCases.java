package app.easyddl.windows;

import app.easyddl.core.AgendaStatus;

import java.nio.file.Files;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Windows closed-loop checks that do not need a visible window: completion undo must project the
 * item again before applying the inverse, and keyboard arithmetic must stay on its edges.
 */
public final class InteractionClosureCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static void main(String[] args) throws Exception {
        completionUndoUsesFreshTargets();
        stalePairIsRejected();
        keyboardEdges();
        keyboardNextSelection();
        System.out.println("PASS Windows completion, fresh-target undo, stale refusal and keyboard edges");
    }

    private static void completionUndoUsesFreshTargets() throws Exception {
        var inbox = inbox();
        var before = targets(inbox, 1).getFirst();
        long id = before.ref().id();
        require(!before.done(), "pending item projects a status target");

        var complete = new AgendaStatus(true, before.kind());
        require(inbox.applyStatus(List.of(before), complete), "first completion applies");
        require(inbox.item(id).done(), "item is marked handled");
        require(!inbox.applyStatus(List.of(before), complete.reverse()),
                "reusing the pre-completion target is refused after the item changed");

        var ref = inbox.itemRef(id);
        var fresh = inbox.statusTarget(ref);
        require(fresh != null && fresh.done(), "fresh projection sees the handled state");
        require(inbox.applyStatus(List.of(fresh), complete.reverse()), "undo applies the inverse to fresh targets");
        require(!inbox.item(id).done(), "undo restores the pending state");
    }

    private static void stalePairIsRejected() throws Exception {
        var inbox = inbox();
        var targets = targets(inbox, 2);
        require(targets.size() == 2, "two distinct pending items are available");
        long first = targets.get(0).ref().id();
        long second = targets.get(1).ref().id();
        require(first != second, "the two reviewed targets are distinct");
        // A mixed sample batch is addressed by operation only; per-kind requests filter earlier.
        var complete = new AgendaStatus(true, null);
        require(inbox.applyStatus(targets, complete), "a batch completion applies");
        inbox.setDone(second, false);
        require(!inbox.applyStatus(targets, complete.reverse()),
                "a partially changed batch is refused instead of overwriting the newer edit");
        require(inbox.item(first).done() && !inbox.item(second).done(),
                "the refused batch leaves both current states untouched");
    }

    private static List<AgendaStatus.Target> targets(DesktopInbox inbox, int count) {
        var result = new ArrayList<AgendaStatus.Target>();
        for (var item : inbox.items()) {
            if (item.submitted() || item.general().status().sourceClosed()) continue;
            var ref = inbox.itemRef(item.id());
            var target = ref == null ? null : inbox.statusTarget(ref);
            if (target == null) continue;
            result.add(target);
            if (result.size() == count) break;
        }
        return result;
    }

    private static void keyboardEdges() {
        require(AgendaKeyboard.axisStep(-1, 3, 1) == 0, "right from nowhere starts at the first day");
        require(AgendaKeyboard.axisStep(-1, 3, -1) == 2, "left from nowhere starts at the last day");
        require(AgendaKeyboard.axisStep(0, 3, -1) == 0, "left stays on the first day");
        require(AgendaKeyboard.axisStep(2, 3, 1) == 2, "right stays on the last day");
        require(AgendaKeyboard.axisStep(1, 3, 1) == 2, "right advances one day");
        require(AgendaKeyboard.axisStep(0, 0, 1) == -1, "an empty axis has no focus target");
    }

    private static void keyboardNextSelection() {
        require(AgendaKeyboard.nextSelection(0, 3, false) == 1, "finishing a row selects the next row");
        require(AgendaKeyboard.nextSelection(2, 3, false) == 1, "finishing the last row falls back one row");
        require(AgendaKeyboard.nextSelection(0, 1, false) == 0, "a single row stays selected");
        require(AgendaKeyboard.nextSelection(-1, 0, false) == -1, "an empty list selects nothing");
        require(AgendaKeyboard.nextSelection(1, 3, true) == 1, "restoring keeps the same row");
    }

    private static DesktopInbox inbox() throws Exception {
        var inbox = new DesktopInbox(Files.createTempDirectory("easyddl-interaction-").resolve("inbox.properties"), ZONE);
        inbox.loadSample(System.currentTimeMillis());
        return inbox;
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
