package app.easyddl.windows;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.InputMethodEvent;

import static app.easyddl.windows.Theme.*;

final class AgendaSearch extends JTextField {
    private int widthLimit = Integer.MAX_VALUE;

    private String committed = "";
    private boolean updating;
    private Runnable listener = () -> {};

    AgendaSearch() {
        super(14);
        setFont(font(14, false));
        setBackground(SURFACE);
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(9, 12, 9, 12));
        getAccessibleContext().setAccessibleName("搜索事项");
        getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { changed(); }
            @Override public void removeUpdate(DocumentEvent event) { changed(); }
            @Override public void changedUpdate(DocumentEvent event) { changed(); }
        });
    }

    String query() { return committed; }
    void onChange(Runnable action) { listener = action; }

    private void changed() {
        if (updating || committed.equals(getText())) return;
        committed = getText();
        listener.run();
    }

    @Override protected void processInputMethodEvent(InputMethodEvent event) {
        if (event.getID() != InputMethodEvent.INPUT_METHOD_TEXT_CHANGED) {
            super.processInputMethodEvent(event);
            return;
        }
        // Swing removes the previous pre-edit range and inserts the next one.
        // Neither the temporary gap nor the composing syllables are a new query.
        var text = event.getText();
        boolean composing = text != null &&
                text.getEndIndex() - text.getBeginIndex() > event.getCommittedCharacterCount();
        boolean previous = updating;
        updating = true;
        try { super.processInputMethodEvent(event); }
        finally { updating = previous; }
        if (!composing) changed();
    }

    void reset() {
        updating = true;
        try {
            if (isShowing() && getInputContext() != null) getInputContext().endComposition();
            setText("");
            committed = "";
        } finally { updating = false; }
    }

    void fitWidth(int space) {
        var insets = getInsets();
        int minimum = getFontMetrics(getFont()).stringWidth("搜索事项") + insets.left + insets.right;
        int width = Math.min(super.getPreferredSize().width, Math.max(minimum, space));
        if (width == getPreferredSize().width) return;
        widthLimit = width;
        revalidate();
    }

    @Override public Dimension getPreferredSize() {
        var natural = super.getPreferredSize();
        return new Dimension(Math.min(natural.width, widthLimit), natural.height);
    }

    @Override protected void paintComponent(Graphics canvas) {
        var g = inputGraphics(canvas);
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(getBackground());
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            g.setColor(hasFocus() ? MUTED : EDGE);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
            super.paintComponent(g);
            if (!getText().isEmpty()) return;
            g.setColor(MUTED);
            g.setFont(getFont());
            var metrics = g.getFontMetrics();
            g.drawString("搜索事项", getInsets().left, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
        } finally { g.dispose(); }
    }
}
