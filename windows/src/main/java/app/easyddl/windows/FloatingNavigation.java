package app.easyddl.windows;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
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
    private static final int HEIGHT = 100;
    private static final int BUTTON_GAP = 64;
    private static final int GROWTH = 16;
    private static final int SURFACE_HEIGHT = AgendaLayout.NAV_SURFACE_HEIGHT;
    private static final int SURFACE_RADIUS = AgendaLayout.NAV_SURFACE_RADIUS;
    private static final int SURFACE_MARGIN = AgendaLayout.NAV_SURFACE_MARGIN;
    private static final int SHADOW_INSET = 4;
    private static final int SHADOW_SCALE = 2;
    private static final int FRAME_INTERVAL_MILLIS = 8;
    private static final double MAGNET_RADIUS = 106;
    private static final double RESPONSE = 19;
    private static final Font CAPTION = Theme.font(app.easyddl.core.VisualMetrics.SUPPORTING_TEXT_SIZE, false);
    private static final Font BADGE = Theme.font(9, true);
    private static final BasicStroke GLYPH_STROKE = new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke BADGE_STROKE = new BasicStroke(2f);
    private static final BufferedImage SHADOW = buildShadow();

    private final EnumMap<Destination, NavigationButton> destinations = new EnumMap<>(Destination.class);
    private final RoundRectangle2D.Double surface = new RoundRectangle2D.Double();
    private final Timer timer = new Timer(FRAME_INTERVAL_MILLIS, event -> pulse());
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
            @Override public void mousePressed(MouseEvent event) {
                destinations.values().forEach(button -> button.showKeyboardFocus(false));
            }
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
        sources.badge(count);
        String summary = count == 0 ? "汇入状态" : "汇入状态 · " + count + " 条未读更新";
        sources.getAccessibleContext().setAccessibleDescription(summary);
        sources.repaint();
    }

    @Override public Dimension getPreferredSize() { return new Dimension(MAX_WIDTH, HEIGHT); }

    /** Painted dock bounds in this panel's coordinates; used to keep rows out from under it. */
    java.awt.Rectangle surfaceArea() {
        var bounds = surface.getBounds();
        if (bounds.width <= 0 || bounds.height <= 0) {
            bounds.setBounds(0, getHeight() - SURFACE_HEIGHT - SURFACE_MARGIN,
                    getWidth(), SURFACE_HEIGHT + SURFACE_MARGIN);
        }
        return bounds;
    }

    @Override public void doLayout() {
        refreshGeometry();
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

    private boolean animationsEnabled() {
        return windowsMotion && !Boolean.getBoolean("easyddl.reduceMotion")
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
            if (timer.isRunning()) stopAnimation();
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
        double seconds = Math.min(.10, (now - previousFrame) / 1_000_000_000.0);
        previousFrame = now;
        boolean moving = false;
        for (var button : destinations.values()) {
            double restCenter = getWidth() / 2.0 + (button.destination.ordinal() - 1) * BUTTON_GAP;
            double distance = Math.abs(pointerX - restCenter);
            double proximity = Double.isNaN(distance) ? 0 : Math.max(0, 1 - distance / MAGNET_RADIUS);
            moving |= button.approach(proximity * proximity * (3 - 2 * proximity), seconds);
        }
        refreshGeometry();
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
        refreshGeometry();
        repaint();
    }

    private void refreshGeometry() {
        int gutter = Math.min(24, getWidth() / 4);
        int available = (getWidth() - gutter) / destinations.size();
        int baseWidth = Math.min(BUTTON_GAP, available);
        int growth = Math.min(GROWTH, available - baseWidth);
        double row = 0;
        for (var button : destinations.values()) row += baseWidth + growth * button.progress();
        double bias = 4 * (destinations.get(Destination.SOURCES).progress() - destinations.get(Destination.ITEMS).progress());
        double width = row + gutter;
        double x = Math.clamp((getWidth() - width) / 2.0 + bias, 0, getWidth() - width);
        surface.setRoundRect(x, getHeight() - SURFACE_HEIGHT - SURFACE_MARGIN, width, SURFACE_HEIGHT,
                SURFACE_RADIUS * 2, SURFACE_RADIUS * 2);
        double start = x + gutter / 2.0;
        for (var button : destinations.values()) {
            double span = baseWidth + growth * button.progress();
            int left = (int) Math.round(start);
            int right = (int) Math.round(start + span);
            button.setBounds(left, 0, right - left, getHeight());
            button.shapeAt(start + span / 2 - left);
            start += span;
        }
    }

    @Override public boolean contains(int x, int y) {
        if (!super.contains(x, y)) return false;
        if (surface.contains(x, y)) return true;
        for (var button : destinations.values()) {
            if (button.contains(x - button.getX(), y - button.getY())) return true;
        }
        return false;
    }

    @Override protected void paintComponent(Graphics canvas) {
        var g = (Graphics2D) canvas.create();
        var original = g.getTransform();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.translate(surface.x - SHADOW_INSET, surface.y);
        g.scale((surface.width + SHADOW_INSET * 2) / SHADOW.getWidth(), 1.0 / SHADOW_SCALE);
        g.drawImage(SHADOW, 0, 0, null);
        g.setTransform(original);
        Theme.paintRounded(g, surface.x, surface.y, surface.width, surface.height, SURFACE_RADIUS, Theme.SURFACE, Theme.EDGE);
        g.dispose();
    }

    private static BufferedImage buildShadow() {
        int width = WIDTH - 8 + SHADOW_INSET * 2;
        var image = new BufferedImage(width * SHADOW_SCALE, (SURFACE_HEIGHT + SURFACE_MARGIN) * SHADOW_SCALE,
                BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        g.scale(SHADOW_SCALE, SHADOW_SCALE);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var layer = new RoundRectangle2D.Double();
        for (int falloff = 6; falloff > 0; falloff--) {
            g.setColor(new Color(0, 0, 0, falloff <= 3 ? 7 : 3));
            layer.setRoundRect(SHADOW_INSET - falloff / 2.0, falloff - 1, width - 2 * SHADOW_INSET + falloff,
                    SURFACE_HEIGHT, SURFACE_RADIUS * 2 + falloff, SURFACE_RADIUS * 2 + falloff);
            g.fill(layer);
        }
        g.dispose();
        return image;
    }

    private final class NavigationButton extends JButton {
        private final Destination destination;
        private final Shape glyph;
        private final Ellipse2D.Double circle = new Ellipse2D.Double();
        private final Ellipse2D.Double focusRing = new Ellipse2D.Double();
        private final RoundRectangle2D.Double badgeShape = new RoundRectangle2D.Double();
        private String badgeText = "";
        private int badgeTextWidth;
        private boolean keyboardFocused;
        private double magnification;
        private double velocity;

        NavigationButton(Destination destination, Runnable action) {
            super(destination.title);
            this.destination = destination;
            this.glyph = glyph(destination);
            setFont(CAPTION);
            setBorder(BorderFactory.createEmptyBorder());
            setOpaque(false);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setRequestFocusEnabled(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent event) {
                    showKeyboardFocus(switch (event.getCause()) {
                        case TRAVERSAL, TRAVERSAL_FORWARD, TRAVERSAL_BACKWARD, TRAVERSAL_UP, TRAVERSAL_DOWN -> true;
                        default -> false;
                    });
                }

                @Override public void focusLost(FocusEvent event) { showKeyboardFocus(false); }
            });
            addActionListener(event -> action.run());
        }

        private void showKeyboardFocus(boolean visible) {
            if (keyboardFocused == visible) return;
            keyboardFocused = visible;
            repaint();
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

        void shapeAt(double centerX) {
            double progress = progress();
            double diameter = Math.min(34 + 10 * progress, Math.max(0, getWidth() - 10));
            double centerY = getHeight() - SURFACE_MARGIN - SURFACE_HEIGHT / 2.0 - 3 * progress;
            circle.setFrame(centerX - diameter / 2, centerY - diameter / 2, diameter, diameter);
            focusRing.setFrame(circle.x - 3, circle.y - 3, diameter + 6, diameter + 6);
            placeBadge();
        }

        void badge(int count) {
            badgeText = count <= 0 ? "" : count > 99 ? "99+" : Integer.toString(count);
            badgeTextWidth = getFontMetrics(BADGE).stringWidth(badgeText);
            placeBadge();
        }

        private void placeBadge() {
            int width = Math.max(15, badgeTextWidth + 8);
            double x = Math.min(getWidth() - width - 2, circle.getMaxX() - 8);
            badgeShape.setRoundRect(x, Math.max(0, circle.getY() - 1), width, 15, 15, 15);
        }

        @Override public boolean contains(int x, int y) {
            if (!super.contains(x, y)) return false;
            if (circle.contains(x, y)) return true;
            if (!badgeText.isEmpty() && badgeShape.contains(x, y)) return true;
            return x >= 3 && x < getWidth() - 3
                    && y >= getHeight() - SURFACE_HEIGHT - SURFACE_MARGIN
                    && y < getHeight() - SURFACE_MARGIN;
        }

        @Override protected void paintComponent(Graphics canvas) {
            var g = (Graphics2D) canvas.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            var model = getModel();
            if (model.isSelected() || model.isPressed()) {
                g.setColor(model.isSelected() ? Theme.SELECTED : Theme.RAIL);
                g.fill(circle);
            } else {
                float tint = model.isRollover() && !animationsEnabled() ? 1f : (float) Math.min(1, progress() * 1.3);
                if (tint > 0) {
                    var composite = g.getComposite();
                    g.setComposite(AlphaComposite.SrcOver.derive(tint));
                    g.setColor(Theme.RAIL);
                    g.fill(circle);
                    g.setComposite(composite);
                }
            }
            boolean showFocus = keyboardFocused && hasFocus();
            if (showFocus) {
                g.setColor(Theme.MUTED);
                g.setStroke(GLYPH_STROKE);
                g.draw(focusRing);
            }
            if (circle.width > 0) {
                var transform = g.getTransform();
                double scale = circle.width / 31;
                g.translate(circle.getCenterX() - 9.5 * scale, circle.getCenterY() - 9.5 * scale);
                g.scale(scale, scale);
                g.setColor(Theme.INK);
                g.setStroke(GLYPH_STROKE);
                g.draw(glyph);
                g.setTransform(transform);
            }
            if (model.isRollover() || showFocus && Double.isNaN(pointerX)) {
                g.setFont(CAPTION);
                var metrics = g.getFontMetrics();
                int textWidth = metrics.stringWidth(getText());
                int height = metrics.getHeight() + 4;
                double x = circle.getCenterX() - textWidth / 2.0 - 7;
                double y = Math.max(0, circle.y - height - 5);
                Theme.paintRounded(g, x, y, textWidth + 14, height, 7, Theme.SURFACE, Theme.EDGE);
                g.setColor(Theme.INK);
                g.drawString(getText(), (float) (x + 7), (float) (y + 2 + metrics.getAscent()));
            }
            if (!badgeText.isEmpty()) {
                g.setFont(BADGE);
                g.setColor(Theme.SURFACE);
                g.setStroke(BADGE_STROKE);
                g.draw(badgeShape);
                g.setColor(Theme.INK);
                g.fill(badgeShape);
                g.setColor(Theme.SURFACE);
                g.drawString(badgeText, (float) (badgeShape.getCenterX() - badgeTextWidth / 2.0), (float) (badgeShape.y + 11));
            }
            g.dispose();
        }
    }

    private static Shape glyph(Destination destination) {
        var path = new Path2D.Double();
        switch (destination) {
            case ITEMS -> {
                path.append(new RoundRectangle2D.Double(3, 2, 13, 15, 3, 3), false);
                line(path, 6, 6, 13, 6);
                line(path, 6, 9, 13, 9);
                line(path, 6, 12, 11, 12);
            }
            case INTAKE -> {
                line(path, 8, 2, 10, 7, 15, 9, 10, 11, 8, 16, 6, 11, 1, 9, 6, 7, 8, 2);
                line(path, 15, 13, 15, 18);
                line(path, 13, 15, 17, 15);
            }
            case SOURCES -> {
                line(path, 4, 12, 4, 7, 14, 7, 14, 12);
                path.append(new Ellipse2D.Double(7, 2, 4, 4), false);
                path.append(new Ellipse2D.Double(2, 12, 4, 4), false);
                path.append(new Ellipse2D.Double(12, 12, 4, 4), false);
                line(path, 9, 6, 9, 7);
            }
        }
        return path;
    }

    private static void line(Path2D path, int... coordinates) {
        path.moveTo(coordinates[0], coordinates[1]);
        for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i + 1]);
    }
}
