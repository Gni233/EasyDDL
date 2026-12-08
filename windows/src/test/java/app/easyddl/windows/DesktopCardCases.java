package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.Intake;
import app.easyddl.core.WidgetAgenda;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** One-time card discovery state and per-item completion stale checks. */
public final class DesktopCardCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("desktop-card-cases-");
        discoveryPreferences(root);
        discoveryEligibility();
        completionStaleChecks(root);
        nextThreeFillsAfterCompletion();
        System.out.println("PASS desktop card discovery preferences, one-time eligibility, stale completion and next-item fill");
    }

    private static void discoveryPreferences(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("legacy"));
        Path file = directory.resolve("desktop-deadlines.properties");
        Files.writeString(file, "enabled=false\npin=true\nscreen=primary\nx=0.12\ny=0.30\n", StandardCharsets.UTF_8);
        var legacy = DesktopDeadlineCard.Settings.read(file);
        check(legacy.enabled() == false && legacy.pin() && legacy.anchor() != null
                        && !legacy.recommended() && !legacy.dismissed() && legacy.recommendationDue(),
                "an old config without discovery keys stays readable and can be recommended once");

        new DesktopDeadlineCard.Settings(false, true, null, true, false).save(directory);
        var recommended = DesktopDeadlineCard.Settings.read(file);
        check(recommended.recommended() && !recommended.dismissed() && !recommended.recommendationDue(),
                "showing the recommendation is durable and does not repeat");

        new DesktopDeadlineCard.Settings(false, true, null, true, true).save(directory);
        var dismissed = DesktopDeadlineCard.Settings.read(file);
        check(dismissed.dismissed() && !dismissed.recommendationDue(), "later declines never revive the recommendation");

        new DesktopDeadlineCard.Settings(true, true, null, true, false).save(directory);
        var enabled = DesktopDeadlineCard.Settings.read(file);
        check(enabled.enabled() && !enabled.recommendationDue(), "an enabled card never asks to be added");

        Path blocked = root.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);
        boolean failed = false;
        try {
            new DesktopDeadlineCard.Settings(false, false, null, true, false).save(blocked);
        } catch (IOException expected) {
            failed = true;
        }
        check(failed, "a failed discovery-state write is reported instead of silently succeeding");
    }

    private static void discoveryEligibility() {
        check(!DesktopDeadlineCard.recommendationAllowed(true, true, false, false, false, true),
                "the first-run guide never adds the card recommendation");
        check(!DesktopDeadlineCard.recommendationAllowed(false, false, false, false, false, true),
                "a non-agenda page does not recommend the card");
        check(!DesktopDeadlineCard.recommendationAllowed(false, true, true, false, false, true),
                "an enabled card is never recommended");
        check(!DesktopDeadlineCard.recommendationAllowed(false, true, false, true, false, true),
                "a shown recommendation is not repeated");
        check(!DesktopDeadlineCard.recommendationAllowed(false, true, false, false, true, true),
                "a declined recommendation is not repeated");
        check(!DesktopDeadlineCard.recommendationAllowed(false, true, false, false, false, false),
                "sample or otherwise ineligible rows do not trigger the recommendation");
        check(DesktopDeadlineCard.recommendationAllowed(false, true, false, false, false, true),
                "the first real eligible deadline can recommend the card once");
    }

    private static void completionStaleChecks(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("inbox"));
        var inbox = new DesktopInbox(directory.resolve("inbox.properties"), ZONE);
        long now = System.currentTimeMillis();

        var first = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.WECHAT, "实验群",
                "实验作业\n请提交实验报告。", now, Intake.Kind.HOMEWORK, false, "card-first"));
        check(first.id() > 0, "capture a real item for completion");
        var firstRef = inbox.itemRef(first.id());
        var firstTarget = inbox.statusTarget(firstRef);
        check(firstTarget != null && !firstTarget.done(), "read the live status target before confirming");

        var retitled = new AgendaStatus.Target(firstTarget.ref(), firstTarget.kind(), firstTarget.title() + "（改）",
                firstTarget.done(), firstTarget.completedAt(), firstTarget.updated(), firstTarget.due(), firstTarget.sample());
        check(!retitled.equals(firstTarget), "a title change makes the confirmation snapshot stale");

        var complete = new AgendaStatus(true, firstTarget.kind());
        check(inbox.applyStatus(List.of(firstTarget), complete), "confirming the current target marks the item handled");
        check(inbox.item(first.id()).done(), "the item is handled after the write");
        check(!inbox.applyStatus(List.of(firstTarget), complete), "a second confirm rejects the now-stale status");

        var second = inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.WECHAT, "实验群",
                "第二次作业\n请按时提交。", now + 1_000, Intake.Kind.HOMEWORK, false, "card-second"));
        var secondRef = inbox.itemRef(second.id());
        var staleDeadline = inbox.statusTarget(secondRef);
        var deadline = inbox.deadlineTarget(secondRef);
        check(staleDeadline != null && deadline != null, "read both live targets before a reschedule");
        long rescheduled = LocalDate.now(ZONE).plusDays(6).atTime(21, 0).atZone(ZONE).toInstant().toEpochMilli();
        check(inbox.applyDeadline(deadline, new DeadlineEdit(LocalDate.now(ZONE).plusDays(6), rescheduled)),
                "a background reschedule succeeds");
        var rescheduledEdit = new AgendaStatus(true, staleDeadline.kind());
        check(!inbox.applyStatus(List.of(staleDeadline), rescheduledEdit),
                "completion rejects a target whose deadline changed after it was read");
        check(!inbox.item(second.id()).done(), "a stale completion never marks the item handled");
    }

    private static void nextThreeFillsAfterCompletion() {
        long now = System.currentTimeMillis();
        var day = new HomeworkDates.Date(LocalDate.now(ZONE).plusDays(2), null, false);
        var open = GeneralItems.Status.OPEN;
        var rows = WidgetAgenda.nextThree(List.of(
                candidate(1, "第一项", day, false, open),
                candidate(2, "第二项", day, false, open),
                candidate(3, "第三项", day, false, open)), now, ZONE);
        check(rows.size() == 3, "the card keeps three upcoming items");
        var afterDone = WidgetAgenda.nextThree(List.of(
                candidate(1, "第一项", day, true, open),
                candidate(2, "第二项", day, false, open),
                candidate(3, "第三项", day, false, open),
                candidate(4, "第四项", day, false, open)), now, ZONE);
        check(afterDone.size() == 3 && afterDone.get(0).ref().id() == 2 && afterDone.get(2).ref().id() == 4,
                "a completed item is replaced by the next eligible item");
    }

    private static WidgetAgenda.Candidate candidate(long id, String title, HomeworkDates.Date day, boolean done,
                                                    GeneralItems.Status status) {
        return new WidgetAgenda.Candidate(new AgendaSelection.Ref(id, "key-" + id), title, Intake.Kind.HOMEWORK, "",
                day, status, done, false, false, false);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
