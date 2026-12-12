package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.GitHubSyncSession;
import app.easyddl.core.Intake;
import app.easyddl.core.WidgetAgenda;
import java.awt.Frame;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;

public final class DesktopStandbyCases {
    public static void main(String[] args) throws Exception {
        long now = 12_000_000L;
        check(DesktopStandby.wake(now, now) == -1, "no suspend at delivery");
        check(DesktopStandby.wake(now, now + 60_000) == -1, "avoid short idle cycles");
        check(DesktopStandby.wake(now, now + 180_000) == now + 172_000, "pre-wake for revalidation");
        check(DesktopStandby.wake(now, Long.MAX_VALUE) == 0, "empty inbox needs no periodic JVM");
        var linked = new GitHubSyncSession.Status(GitHubSyncSession.Phase.CONNECTED, now, true, false, false);
        check(DesktopSync.firstDelay(linked, now + 120_000, true) == 180_000, "early wake retains sync cadence");
        check(DesktopSync.firstDelay(linked, now + 299_500, true) == 5_000, "overdue work starts promptly");
        check(DesktopSync.firstDelay(linked, now - 60_000, true) == 5_000, "clock rolled back");
        check(DesktopSync.firstDelay(linked, now, false) == 5_000, "normal launch");
        check(DesktopSync.standbyCheck(linked, now + 300_000) == now + 300_000, "linked devices wake for sync");
        for (var phase : GitHubSyncSession.Phase.values()) {
            var pending = new GitHubSyncSession.Status(phase, 0, false, false, false);
            check(DesktopSync.standbyCheck(pending, now + 300_000) ==
                    (phase == GitHubSyncSession.Phase.SIGN_IN ? Long.MAX_VALUE : -1), "first sync or auth " + phase);
        }
        check(DesktopSync.standbyCheck(new GitHubSyncSession.Status(
                GitHubSyncSession.Phase.CONNECTED, now, true, true, false), now + 300_000) == -1,
                "repository access must be recovered before sleeping");

        var folder = Files.createTempDirectory("easyddl-resident-");
        var marker = folder.resolve(DesktopStandby.FILE);
        var token = DesktopStandby.nonce();
        var selected = new AgendaSelection.Ref(11, "b".repeat(64));
        var other = new AgendaSelection.Ref(24, "a".repeat(64));
        var position = new Workbench.AgendaPosition(LocalDate.parse("2026-12-12"),11,selected,true,11,
                new Point(524,0),new Point(0,28),new Point(0,500));
        var row = new WidgetAgenda.Row(other,"请勿把标题写入磁盘",Intake.Kind.HOMEWORK,"scope", null, "", false);
        var bounds = new Rectangle(-1620, 50, 1100, 850);
        try {
            check(DesktopStandby.read(folder) == null, "startup without standby");
            DesktopStandby.save(folder, token, position.day(), bounds, Frame.MAXIMIZED_BOTH, position, List.of(row));
            var result = DesktopStandby.read(folder);
            check(!Files.readString(marker).contains(row.title()), "only opaque references");
            check(result != null && position.equals(result.position()) && bounds.equals(result.bounds())
                    && result.state() == Frame.MAXIMIZED_BOTH, "resume reading on second monitor");
            check(other.equals(result.requestedRow(new String[] {"--resident-row", token, "0"})), "explicit item");
            check(other.equals(result.requestedRow(new String[] {"--resident-answer", token, "0"})), "answer view");
            check(result.closeCard(new String[]{"--resident-close", token})
                    && !result.closeCard(new String[]{"--resident-close", "old"}), "close only this card");
            check(new Point(-1100,87).equals(result.movedCard(new String[]{"--resident-move", token,"-1100","87"})),
                    "physical desktop coordinates");
            check(result.movedCard(new String[]{"--resident-move", token,"0","out"}) == null, "malformed move");
            check(new Point(-1800,80).equals(ResidentCard.logical(-1770,100,new Rectangle(-1920,0,1536,864),1.25)),
                    "card movement accounts for the monitor origin and scale");
            var deadline = app.easyddl.core.HomeworkDates.fromTime(now + 2 * 3_600_000L + 240_000L, false,
                    java.time.ZoneOffset.UTC);
            var waiting = new WidgetAgenda.Row(other, "fixture", Intake.Kind.HOMEWORK, "", deadline, "", true);
            check(ResidentCard.nextChange(List.of(waiting), now) == now + 240_001,
                    "wake at the next displayed hour, even with deadline reminders disabled");
            check(result.requestedRow(new String[] {"--resident-row", token, "1"}) == null, "out-of-range");
            check(result.requestedRow(new String[] {"--resident-row", DesktopStandby.nonce(), "0"}) == null, "stale token");
            check(result.requestedRow(new String[] {"--background"}) == null, "background wakes do not open rows");
            DesktopStandby.clear(folder);
            var blank = new Workbench.AgendaPosition(null,-1,null,false,-1,new Point(),new Point(),new Point());
            DesktopStandby.save(folder,token, position.day(), bounds,0,blank,List.of());
            check(DesktopStandby.read(folder).position().equals(blank), "empty agenda");
            Files.writeString(marker,token+"\n\n");
            check(DesktopStandby.read(folder) == null, "partial handoff ignored");
            Files.writeString(marker,"9".repeat(1200));
            check(DesktopStandby.read(folder) == null, "bounded read");
        } finally {
            DesktopStandby.clear(folder);
            Files.delete(folder);
        }
    }

    private static void check(boolean valid, String label) {
        if (!valid) throw new AssertionError(label);
    }
}
