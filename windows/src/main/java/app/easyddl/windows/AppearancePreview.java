package app.easyddl.windows;

import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.PaperColors;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JPanel;

final class AppearancePreview extends JPanel {
    private final InterfaceStyle pending;
    private final PaperColors.Palette colors;

    AppearancePreview(InterfaceStyle pending, PaperColors.Palette base) {
        this.pending = pending;
        colors = pending.palette(base);
        setBackground(new Color(colors.paper()));
        setPreferredSize(new Dimension(340, 156));
        getAccessibleContext().setAccessibleName("外观布局示意");
    }

    @Override protected void paintComponent(Graphics canvas) {
        super.paintComponent(canvas);
        var g = (Graphics2D) canvas.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(Theme.font(12, false).deriveFont(pending.font(12)));
            for (var block : pending.sample(true)) {
                var shape = new RoundRectangle2D.Float(block.x() * getWidth(), block.y() * getHeight(),
                        block.width() * getWidth(), block.height() * getHeight(), pending.radius(8), pending.radius(8));
                boolean navigation = block.role().equals("导航");
                g.setColor(new Color(navigation ? colors.accent() : colors.selected()));
                g.fill(shape);
                g.setColor(new Color(navigation ? colors.onAccent() : colors.ink()));
                var metrics = g.getFontMetrics();
                if (shape.width > metrics.stringWidth(block.role()) + 4 && shape.height >= metrics.getHeight()) {
                    g.drawString(block.role(), (float) (shape.getCenterX() - metrics.stringWidth(block.role()) / 2f),
                            (float) (shape.getCenterY() + (metrics.getAscent() - metrics.getDescent()) / 2f));
                }
            }
        } finally {
            g.dispose();
        }
    }
}
