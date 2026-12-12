package app.easyddl.windows;

import java.awt.Dimension;
import javax.swing.JComponent;
import javax.swing.JPanel;

final class AssignmentSummaryPane extends JPanel {
    private static final int MIN_READING_WIDTH = 268;
    private static final int MIN_ANSWER_WIDTH = 240;
    private static final int MAX_ANSWER_WIDTH = 390;
    private static final int GAP = app.easyddl.core.VisualMetrics.SPACING_SMALL;

    private final JComponent reading;
    private AssignmentDraftForm answer;

    AssignmentSummaryPane(JComponent reading) {
        super(null);
        this.reading = reading;
        setBackground(Theme.PAPER);
        add(reading);
    }

    void showAnswer(AssignmentDraftForm form) {
        if (answer == form) return;
        if (answer != null) remove(answer);
        answer = form;
        if (form != null) add(form);
        revalidate();
        repaint();
    }

    @Override public Dimension getPreferredSize() { return reading.getPreferredSize(); }

    @Override public void doLayout() {
        int width = getWidth();
        int height = getHeight();
        if (answer == null) {
            reading.setBounds(0, 0, width, height);
            return;
        }
        if (width >= MIN_READING_WIDTH + MIN_ANSWER_WIDTH + GAP) {
            int max = Math.min(MAX_ANSWER_WIDTH, width - MIN_READING_WIDTH - GAP);
            int answerWidth = Math.clamp(Math.round(width * .38f), MIN_ANSWER_WIDTH, max);
            reading.setBounds(0, 0, width - answerWidth - GAP, height);
            answer.setBounds(width - answerWidth, 0, answerWidth, height);
        } else {
            int answerHeight = Math.min(176, height - Math.min(82, height / 3));
            int divider = Math.min(GAP, height - answerHeight);
            reading.setBounds(0, 0, width, height - answerHeight - divider);
            answer.setBounds(0, height - answerHeight, width, answerHeight);
        }
    }
}
