package app.luohui.windows;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.EnumMap;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.MouseInputAdapter;

final class FloatingNavigation extends JPanel {
    private static final int WIDTH = 224;
    private static final int MAX_WIDTH = 330;
    private static final int HEIGHT = 84;
    private static final int BUTTON_GAP = 64;
    private static final int GROWTH = 20;
    private static final int SURFACE_HEIGHT = 55;
    private static final double MAGNET_RADIUS = 106;
    private static final double RESPONSE = 19;

    private final EnumMap<Destination, NavigationButton> destinations = new EnumMap<>(Destination.class);
    private final Timer timer = new Timer(16, event -> pulse());
    private final WindowAdapter windowFocus = new WindowAdapter() {
        @Override public void windowGainedFocus(WindowEvent event) { readWindowsMotion(); }
        @Override public void windowLostFocus(WindowEvent event) { resetMotion(); }
    };
    private Window owner;
    private int motionRequest;
    private boolean windowsMotion;
    private long previousFrame;
    private double pointerX = Double.NaN;

    enum Destination {
        ITEMS("事项"), INTAKE("汇入"), SOURCES("来源");
        private final String title;
        Destination(String title) { this.title = title; }
    }

    FloatingNavigation(Runnable showItems, Runnable intake, Runnable showSources) {
        super(null);
        setOpaque(false);
        getAccessibleContext().setAccessibleName("主导航");
        var pointer = new MouseInputAdapter() {
            @Override public void mouseEntered(MouseEvent event) { follow(event); }
            @Override public void mouseMoved(MouseEvent event) { follow(event); }
            @Override public void mouseDragged(MouseEvent event) { follow(event); }
            @Override public void mouseExited(MouseEvent event) { follow(event); }
        };
        addMouseListener(pointer);
        addMouseMotionListener(pointer);
        addButton(Destination.ITEMS, showItems, pointer);
        addButton(Destination.INTAKE, intake, pointer);
        addButton(Destination.SOURCES, showSources, pointer);
        select(Destination.ITEMS);
        unread(0);
    }

    private void addButton(Destination destination, Runnable action, MouseInputAdapter pointer) {
        var button = new NavigationButton(destination, action);
        button.addMouseListener(pointer);
        button.addMouseMotionListener(pointer);
        destinations.put(destination, button);
        add(button);
    }

    void select(Destination destination) {
        destinations.forEach((key, button) -> button.setSelected(key == destination));
    }

    void unread(int count) {
        var sources = destinations.get(Destination.SOURCES);
        sources.badge = count;
        String summary = count == 0 ? "汇入状态" : "汇入状态 · " + count + " 条未读更新";
        sources.getAccessibleContext().setAccessibleDescription(summary);
        sources.setToolTipText(summary);
        sources.repaint();
    }

    @Override public Dimension getPreferredSize() { return new Dimension(MAX_WIDTH, HEIGHT); }

    @Override public void doLayout() {
        var surface = surface();
        int x = (int) Math.round(surface.getX()) + 12;
        for (var button : destinations.values()) {
            int width = button.animatedWidth();
            button.setBounds(x, 0, width, getHeight());
            x += width;
        }
    }

    @Override public void addNotify() {
        super.addNotify();
        owner = SwingUtilities.getWindowAncestor(this);
        if (owner != null) owner.addWindowFocusListener(windowFocus);
        readWindowsMotion();
    }

    @Override public void removeNotify() {
        if (owner != null) owner.removeWindowFocusListener(windowFocus);
        owner = null;
        motionRequest++;
        windowsMotion = false;
        resetMotion();
        super.removeNotify();
    }

    private void readWindowsMotion() {
        int request = ++motionRequest;
        Thread.startVirtualThread(() -> {
            boolean enabled = WindowsBridge.animationsEnabled();
            SwingUtilities.invokeLater(() -> {
                if (request != motionRequest || !isDisplayable()) return;
                windowsMotion = enabled;
                animate();
            });
        });
    }

    boolean animationsEnabled() {
        return windowsMotion && !Boolean.getBoolean("luohui.reduceMotion")
                && !Boolean.TRUE.equals(Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on"));
    }

    private void follow(MouseEvent event) {
        var position = SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), this);
        // Use the same pointer coordinates as the mouse crosses the buttons and the surface.
        pointerX = contains(position.x, position.y) ? position.x : Double.NaN;
        animate();
    }

    private void animate() {
        if (!animationsEnabled()) {
            stopAnimation();
            return;
        }
        if (!timer.isRunning()) {
            previousFrame = System.nanoTime();
            timer.start();
        }
    }

    private void pulse() {
        if (!animationsEnabled()) {
            stopAnimation();
            return;
        }
        long now = System.nanoTime();
        double seconds = Math.min(.05, (now - previousFrame) / 1_000_000_000.0);
        previousFrame = now;
        boolean moving = false;
        for (var button : destinations.values()) {
            double restCenter = getWidth() / 2.0 + (button.destination.ordinal() - 1) * BUTTON_GAP;
            double distance = Math.abs(pointerX - restCenter);
            double proximity = Double.isNaN(distance) ? 0 : Math.max(0, 1 - distance / MAGNET_RADIUS);
            moving |= button.approach(proximity * proximity * (3 - 2 * proximity), seconds);
        }
        doLayout();
        repaint();
        if (!moving) timer.stop();
    }

    private void resetMotion() {
        pointerX = Double.NaN;
        stopAnimation();
    }

    private void stopAnimation() {
        timer.stop();
        destinations.values().forEach(button -> { button.magnification = 0; button.velocity = 0; });
        doLayout();
        repaint();
    }

    private RoundRectangle2D surface() {
        int width = WIDTH - 8;
        for (var button : destinations.values()) width += button.animatedWidth() - BUTTON_GAP;
        double bias = 9 * (destinations.get(Destination.SOURCES).progress() - destinations.get(Destination.ITEMS).progress());
        double left = Math.max(0, Math.min(getWidth() - width, (getWidth() - width) / 2.0 + bias));
        return new RoundRectangle2D.Double(left, getHeight() - SURFACE_HEIGHT - 6, width, SURFACE_HEIGHT, 32, 32);
    }

    @Override public boolean contains(int x, int y) {
        if (!super.contains(x, y)) return false;
        if (surface().contains(x, y)) return true;
        for (var button : destinations.values()) {
            if (button.contains(x - button.getX(), y - button.getY())) return true;
        }
        return false;
    }

    @Override protected void paintComponent(Graphics canvas) {
        var g = (Graphics2D) canvas.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var surface = surface();
        for (int falloff = 6; falloff > 0; falloff--) {
            g.setColor(new Color(0, 0, 0, falloff <= 3 ? 7 : 3));
            g.fill(new RoundRectangle2D.Double(surface.getX() - falloff / 2.0, surface.getY() + falloff - 1,
                    surface.getWidth() + falloff, surface.getHeight(), surface.getArcWidth() + falloff, surface.getArcHeight() + falloff));
        }
        g.setColor(Theme.SURFACE);
        g.fill(surface);
        g.setColor(Theme.EDGE);
        g.draw(surface);
        g.dispose();
    }

    private static final class NavigationButton extends JButton {
        private final Destination destination;
        private int badge;
        private double magnification;
        private double velocity;

        NavigationButton(Destination destination, Runnable action) {
            super(destination.title);
            this.destination = destination;
            setFont(Theme.font(11, false));
            setBorder(BorderFactory.createEmptyBorder());
            setOpaque(false);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setRequestFocusEnabled(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(destination.title);
            addActionListener(event -> action.run());
        }

        boolean approach(double target, double seconds) {
            // Analytic critically damped spring remains stable at irregular Swing timer intervals.
            double difference = magnification - target;
            double slope = velocity + RESPONSE * difference;
            double decay = Math.exp(-RESPONSE * seconds);
            magnification = target + (difference + slope * seconds) * decay;
            velocity = (velocity - RESPONSE * slope * seconds) * decay;
            if (Math.abs(magnification - target) > .002 || Math.abs(velocity) > .025) return true;
            magnification = target;
            velocity = 0;
            return false;
        }

        double progress() { return Math.max(0, Math.min(1, magnification)); }

        int animatedWidth() { return BUTTON_GAP + (int) Math.round(GROWTH * progress()); }

        private Ellipse2D circle() {
            double progress = progress();
            double diameter = 31 + 15 * progress;
            double centerY = getHeight() - 37 - 10 * progress;
            return new Ellipse2D.Double((getWidth() - diameter) / 2, centerY - diameter / 2, diameter, diameter);
        }

        private String badgeText() { return badge > 99 ? "99+" : Integer.toString(badge); }

        private RoundRectangle2D badgeShape(Ellipse2D circle, int textWidth) {
            int width = Math.max(15, textWidth + 8);
            double x = Math.min(getWidth() - width - 2, circle.getMaxX() - 8);
            return new RoundRectangle2D.Double(x, Math.max(0, circle.getY() - 1), width, 15, 15, 15);
        }

        @Override public boolean contains(int x, int y) {
            if (!super.contains(x, y)) return false;
            var shape = circle();
            if (shape.contains(x, y)) return true;
            if (badge > 0 && badgeShape(shape, getFontMetrics(Theme.font(9, true)).stringWidth(badgeText())).contains(x, y)) return true;
            return x >= 3 && x < getWidth() - 3 && y >= getHeight() - SURFACE_HEIGHT - 5 && y < getHeight() - 7;
        }

        @Override protected void paintComponent(Graphics canvas) {
            var g = (Graphics2D) canvas.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            var circle = circle();
            var model = getModel();
            if (model.isSelected() || model.isPressed() || model.isRollover() || progress() > .12) {
                g.setColor(model.isSelected() ? Theme.INK : model.isPressed() ? Theme.SELECTED : Theme.RAIL);
                g.fill(circle);
            }
            if (hasFocus()) {
                g.setColor(Theme.ACCENT_TEXT);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(new Ellipse2D.Double(circle.getX() - 3, circle.getY() - 3, circle.getWidth() + 6, circle.getHeight() + 6));
            }
            var glyph = (Graphics2D) g.create();
            double scale = circle.getWidth() / 31;
            glyph.translate(circle.getCenterX() - 9.5 * scale, circle.getCenterY() - 9.5 * scale);
            glyph.scale(scale, scale);
            glyph.setColor(model.isSelected() ? Theme.SURFACE : Theme.INK);
            glyph.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            drawGlyph(glyph, destination);
            glyph.dispose();
            g.setColor(model.isSelected() || model.isRollover() ? Theme.INK : Theme.MUTED);
            g.setFont(model.isSelected() ? getFont().deriveFont(java.awt.Font.BOLD) : getFont());
            g.drawString(getText(), (getWidth() - g.getFontMetrics().stringWidth(getText())) / 2, getHeight() - 12);
            if (badge > 0) {
                String text = badgeText();
                g.setFont(Theme.font(9, true));
                int width = g.getFontMetrics().stringWidth(text);
                var shape = badgeShape(circle, width);
                g.setColor(Theme.SURFACE);
                g.setStroke(new BasicStroke(2f));
                g.draw(shape);
                g.setColor(Theme.INK);
                g.fill(shape);
                g.setColor(Theme.SURFACE);
                g.drawString(text, (float) (shape.getCenterX() - width / 2.0), (float) (shape.getY() + 11));
            }
            g.dispose();
        }
    }

    private static void drawGlyph(Graphics2D g, Destination destination) {
        switch (destination) {
            case ITEMS -> {
                g.drawRoundRect(3, 2, 13, 15, 3, 3);
                line(g, 6, 6, 13, 6);
                line(g, 6, 9, 13, 9);
                line(g, 6, 12, 11, 12);
            }
            case INTAKE -> {
                line(g, 8, 2, 10, 7, 15, 9, 10, 11, 8, 16, 6, 11, 1, 9, 6, 7, 8, 2);
                g.drawLine(15, 13, 15, 18);
                g.drawLine(13, 15, 17, 15);
            }
            case SOURCES -> {
                line(g, 4, 12, 4, 7, 14, 7, 14, 12);
                g.drawOval(7, 2, 4, 4);
                g.drawOval(2, 12, 4, 4);
                g.drawOval(12, 12, 4, 4);
                g.drawLine(9, 6, 9, 7);
            }
        }
    }

    private static void line(Graphics2D g, int... coordinates) {
        var path = new Path2D.Float();
        path.moveTo(coordinates[0], coordinates[1]);
        for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i + 1]);
        g.draw(path);
    }
}
