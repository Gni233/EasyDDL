package app.luohui.windows;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

final class FloatingNavigation extends JPanel {
    private static final int CIRCLE = 31;
    private final NavigationButton sources;

    FloatingNavigation(Runnable showItems, Runnable intake, Runnable showSources) {
        super(new FlowLayout(FlowLayout.CENTER, 0, 0));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        getAccessibleContext().setAccessibleName("主导航");

        var dock = new JPanel(new GridLayout(1, 0, 6, 0)) {
            @Override protected void paintComponent(Graphics canvas) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(Theme.EDGE);
                g.fillRoundRect(0, 3, getWidth(), getHeight() - 3, 25, 25);
                g.setColor(Theme.SURFACE);
                g.fillRoundRect(0, 0, getWidth(), getHeight() - 3, 25, 25);
                g.setColor(Theme.EDGE);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 4, 25, 25);
                g.dispose();
            }
        };
        dock.setOpaque(false);
        dock.setBorder(BorderFactory.createEmptyBorder(5, 10, 8, 10));
        var items = new NavigationButton(Destination.ITEMS, showItems);
        items.setSelected(true);
        dock.add(items);
        dock.add(new NavigationButton(Destination.INTAKE, intake));
        sources = new NavigationButton(Destination.SOURCES, showSources);
        dock.add(sources);
        add(dock);
        unread(0);
    }

    void unread(int count) {
        sources.badge = count;
        var summary = count == 0 ? "汇入状态" : "汇入状态 · " + count + " 条未读更新";
        sources.getAccessibleContext().setAccessibleDescription(summary);
        sources.setToolTipText(summary);
        sources.repaint();
    }

    private enum Destination {
        ITEMS("事项"), INTAKE("汇入"), SOURCES("来源");
        private final String title;
        Destination(String title) { this.title = title; }
    }

    private static final class NavigationButton extends JButton {
        private int badge;

        NavigationButton(Destination destination, Runnable action) {
            super(destination.title, new Glyph(destination));
            setPreferredSize(new Dimension(59, 51));
            setFont(Theme.font(11, false));
            setForeground(Theme.INK);
            setVerticalTextPosition(SwingConstants.BOTTOM);
            setHorizontalTextPosition(SwingConstants.CENTER);
            setIconTextGap(3);
            setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
            setOpaque(false);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setToolTipText(destination.title);
            addActionListener(event -> action.run());
        }

        @Override protected void paintComponent(Graphics canvas) {
            super.paintComponent(canvas);
            if (!hasFocus() && badge == 0) return;
            var g = (Graphics2D) canvas.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (hasFocus()) {
                g.setColor(Theme.INK);
                g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 13, 13);
            }
            if (badge > 0) {
                String text = badge > 99 ? "99+" : Integer.toString(badge);
                g.setFont(Theme.font(9, true));
                int textWidth = g.getFontMetrics().stringWidth(text);
                int width = Math.max(15, textWidth + 8);
                int x = Math.min(getWidth() - width - 3, (getWidth() + CIRCLE) / 2 - 7);
                g.setColor(Theme.SURFACE);
                g.fillRoundRect(x - 1, 0, width + 2, 17, 17, 17);
                g.setColor(Theme.INK);
                g.fillRoundRect(x, 1, width, 15, 15, 15);
                g.setColor(Theme.SURFACE);
                g.drawString(text, x + (width - textWidth) / 2, 11);
            }
            g.dispose();
        }
    }

    private record Glyph(Destination destination) implements Icon {
        @Override public int getIconWidth() { return CIRCLE; }
        @Override public int getIconHeight() { return CIRCLE; }

        @Override public void paintIcon(Component component, Graphics canvas, int x, int y) {
            var g = (Graphics2D) canvas.create();
            var model = ((JButton) component).getModel();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(model.isSelected() ? Theme.INK
                    : model.isPressed() || model.isRollover() ? Theme.SELECTED : Theme.RAIL);
            g.fillOval(x, y, CIRCLE, CIRCLE);
            g.translate(x + 6, y + 6);
            g.setColor(model.isSelected() ? Theme.SURFACE : Theme.INK);
            g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (destination) {
                case ITEMS -> {
                    g.drawRoundRect(3, 2, 13, 15, 3, 3);
                    line(g, 6, 6, 13, 6);
                    line(g, 6, 9, 13, 9);
                    line(g, 6, 12, 11, 12);
                }
                case INTAKE -> {
                    line(g, 3, 10, 3, 16, 16, 16, 16, 10);
                    line(g, 9, 2, 9, 12);
                    line(g, 6, 9, 9, 12, 12, 9);
                }
                case SOURCES -> {
                    line(g, 4, 12, 4, 7, 14, 7, 14, 12);
                    g.drawOval(7, 2, 4, 4);
                    g.drawOval(2, 12, 4, 4);
                    g.drawOval(12, 12, 4, 4);
                    g.drawLine(9, 6, 9, 7);
                }
            }
            g.dispose();
        }
    }

    private static void line(Graphics2D g, int... coordinates) {
        var path = new Path2D.Float();
        path.moveTo(coordinates[0], coordinates[1]);
        for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i + 1]);
        g.draw(path);
    }
}
