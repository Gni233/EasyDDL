package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.Intake;
import app.easyddl.core.WidgetAgenda;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** One-time card discovery state, detail/arrow routing and next-item fill. */
public final class DesktopCardCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("desktop-card-cases-");
        discoveryPreferences(root);
        discoveryEligibility();
        arrowSubmissionRouting();
        nextThreeFillsAfterCompletion();
        SwingUtilities.invokeAndWait(DesktopCardCases::countdownRollover);
        System.out.println("PASS desktop card discovery preferences, one-time eligibility, arrow submission routing, next-item fill and countdown rollover");
    }

    private static void countdownRollover() {
        var card = new JPanel();
        var label = new JLabel("1h");
        card.add(label);
        card.setSize(314, 88);
        check(!DesktopDeadlineCard.validateForSnapshot(card), "do not capture a card without a peer");
        card.addNotify();
        try {
            card.validate();
            int oldWidth = label.getWidth();
            label.setText("1 day 23 hours");
            card.invalidate();
            check(DesktopDeadlineCard.validateForSnapshot(card), "revalidate a displayed card on countdown change");
            check(label.getWidth() > oldWidth, "capture the updated label bounds");
        } finally {
            card.removeNotify();
        }
        check(!DesktopDeadlineCard.validateForSnapshot(card), "do not capture a disposed card");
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

    private static void arrowSubmissionRouting() {
        check(DesktopDeadlineCard.submissionAvailable(true, false, false, false, "https://example.test/work/1"),
                "an arrow submits a live item that still has a link");
        check(!DesktopDeadlineCard.submissionAvailable(false, false, false, false, "https://example.test/work/1"),
                "a stale or removed ref falls back to details");
        check(!DesktopDeadlineCard.submissionAvailable(true, false, false, false, null),
                "an item without a link falls back to details");
        check(!DesktopDeadlineCard.submissionAvailable(true, false, false, false, "  "),
                "a blank link also falls back to details");
        check(!DesktopDeadlineCard.submissionAvailable(true, true, false, false, "https://example.test/work/1"),
                "an already handled item falls back to details");
        check(!DesktopDeadlineCard.submissionAvailable(true, false, true, false, "https://example.test/work/1"),
                "a submitted item falls back to details");
        check(!DesktopDeadlineCard.submissionAvailable(true, false, false, true, "https://example.test/work/1"),
                "a source-closed item falls back to details");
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
