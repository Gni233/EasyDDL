package app.easyddl.windows;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

public final class AssignmentLayoutCases {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var reading = new JScrollPane(new JTextArea("题目\n".repeat(100)));
            var workspace = new AssignmentSummaryPane(reading);
            var draft = new AssignmentDraftForm();
            workspace.showAnswer(draft);
            workspace.setSize(735, 340);
            layout(workspace);

            var submit = button(draft, "提交");
            check(reading.getY() == draft.getY() && reading.getX() + reading.getWidth() < draft.getX(),
                    "the question and composer are side by side");
            var start = SwingUtilities.convertPoint(submit, new Point(), workspace);
            reading.getVerticalScrollBar().setValue(1200);
            check(reading.getViewport().getViewPosition().y > 0
                    && start.equals(SwingUtilities.convertPoint(submit, new Point(), workspace)),
                    "scrolling the question does not move Submit");
            check(visible(workspace, submit), "Submit fits below the answer without scrolling");

            draft.restore(new AssignmentDraftForm.Draft("草稿", IntStream.range(0, 12).mapToObj(n -> "附件" + n + ".pdf").toList()));
            workspace.setSize(438, 255);
            layout(workspace);
            check(draft.getY() > reading.getY() && visible(workspace, submit)
                    && visible(workspace, button(draft, "添加附件")) && draft.draft().text().equals("草稿"),
                    "the narrow view pins Submit and keeps the draft even with a long attachment list");

            workspace.showAnswer(null);
            layout(workspace);
            check(reading.getWidth() == workspace.getWidth() && draft.getParent() == null,
                    "read-only items use the entire detail width");
        });
        checkLocalAnswersBeforeExit();
        System.out.println("PASS assignment split, visible actions and unsent answers before exit");
    }

    private static void checkLocalAnswersBeforeExit() throws Exception {
        var directory = Files.createTempDirectory("easyddl-draft-exit");
        try {
            SwingUtilities.invokeAndWait(() -> {
                var pane = new InlineAssignmentPane(new JScrollPane(), directory, ZoneId.of("Asia/Shanghai"), ignored -> {});
                try {
                    String link = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=8";
                    pane.followSelection(link);
                    var local = pane.localDraft(link, ignored -> { throw new AssertionError("unexpected send"); }, () -> {});
                    check(!pane.hasUnconfirmedAnswer() && pane.canStandby(), "empty editor must not prevent exit or standby");
                    local.restore(new AssignmentDraftForm.Draft("draft", List.of()));
                    check(pane.hasUnconfirmedAnswer() && !pane.canStandby(), "text is unsent even without an open platform");
                    local.restore(new AssignmentDraftForm.Draft("", List.of("exercise.pdf")));
                    pane.followSelection(null);
                    check(pane.hasUnconfirmedAnswer() && !pane.canStandby(), "an attachment on another item also needs confirmation");
                    local.restore(new AssignmentDraftForm.Draft("", List.of()));
                    check(!pane.hasUnconfirmedAnswer() && pane.canStandby(), "empty retired draft must not prompt");
                } finally {
                    pane.close();
                }
            });
        } finally {
            Files.deleteIfExists(directory);
        }
    }

    private static void layout(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) if (child instanceof Container nested) layout(nested);
    }

    private static JButton button(Container parent, String title) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JButton button && title.equals(button.getText())) return button;
            if (child instanceof Container nested) {
                var found = button(nested, title);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean visible(AssignmentSummaryPane pane, JButton button) {
        var bounds = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), pane);
        return bounds.width > 0 && bounds.height > 0 && pane.getBounds().contains(bounds);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
