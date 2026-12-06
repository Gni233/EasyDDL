package app.easyddl.windows;

import javax.swing.JSlider;
import javax.swing.plaf.basic.BasicSliderUI;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

import static app.easyddl.windows.Theme.*;

final class ReplyToneSlider extends BasicSliderUI {
    ReplyToneSlider(JSlider slider) { super(slider); }

    @Override protected Dimension getThumbSize() { return new Dimension(20, 20); }
    @Override protected int getTickLength() { return 0; }
    @Override public void paintTicks(Graphics graphics) {}
    @Override public void paintFocus(Graphics graphics) {}

    @Override public void paintTrack(Graphics graphics) {
        var paint = (Graphics2D) graphics.create();
        try {
            paint.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int last = xPositionForValue(slider.getMaximum());
            int first = xPositionForValue(slider.getMinimum());
            int center = trackRect.y + trackRect.height / 2;
            paint.setColor(EDGE);
            paint.fillRoundRect(first - 7, center - 6, last - first + 14, 12, 12, 12);
            paint.setColor(ACCENT_TEXT);
            paint.fillRoundRect(first - 7, center - 6, xPositionForValue(slider.getValue()) - first + 14, 12, 12, 12);
            for (int value = slider.getMinimum(); value <= slider.getMaximum(); value++) {
                int x = xPositionForValue(value);
                paint.setColor(value <= slider.getValue() ? SURFACE : AXIS_LINE);
                paint.fillOval(x - 2, center - 2, 4, 4);
            }
        } finally { paint.dispose(); }
    }

    @Override public void paintThumb(Graphics graphics) {
        var paint = (Graphics2D) graphics.create();
        try {
            paint.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int x = thumbRect.x + 1, y = thumbRect.y + 1, size = thumbRect.width - 2;
            paint.setColor(ACCENT_TEXT);
            paint.fillOval(x, y, size, size);
            paint.setColor(SURFACE);
            paint.fillOval(x + 2, y + 2, size - 4, size - 4);
            if (slider.isFocusOwner()) {
                paint.setColor(INK);
                paint.drawOval(x, y, size, size);
            }
        } finally { paint.dispose(); }
    }
}
