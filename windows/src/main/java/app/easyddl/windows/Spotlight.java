package app.easyddl.windows;

import app.easyddl.core.SpotlightGeometry;
import app.easyddl.core.SpotlightGeometry.Layout;
import app.easyddl.core.SpotlightGeometry.Rect;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.RoundRectangle2D;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.Timer;

/**
 * Windows first-use spotlight. A themed ink scrim at ~50% clears one rounded hole around the real
 * control, with a soft accent halo instead of a test-style white frame. The hint card is a
 * borderless paper surface (radius 14, light shadow, text actions). Motion is 200ms ease-out:
 * scrim fade-in, hole contraction/lerp between steps, content fade and a 6px painted lift. All
 * hit testing uses the final hole and final card bounds from the first frame.
 */
final class Spotlight extends JPanel {
    interface Callbacks {
        void back();

        void skip();

        void primary();

        /** Runs before the lit target's real action so the layer can pause for dialogs. */
        default void beforeTarget() {}
    }

    private static final int MOTION_MILLIS = 200;

    private final Callbacks callbacks;
    private final Surface card = new Surface();
    private final JLabel title = new JLabel();
    private final JTextArea body = new JTextArea(2, 20);
    private final JButton backButton = textAction("上一步", Theme.MUTED, false);
    private final JButton skipButton = textAction("跳过", Theme.MUTED, false);
    private final JButton primaryButton = textAction("完成", Theme.ACCENT, true);
    private Supplier<Rect> targetRect = () -> null;
    private Runnable targetAction = () -> {};
    private Rect hitHole;
    private Rect fromHole;
    private Rect toHole;
    private Rect paintHole;
    private Rect lastTarget;
    private float entry = 1f;
    private float step = 1f;
    private float press;
    private float cardAlpha = 1f;
    private long entryStart;
    private long stepStart;
    private long pressStart;
    private boolean contentChanged;
    private final Timer motion = new Timer(15, event -> tick());
    private final Timer remeasure = new Timer(180, event -> refreshTarget());

    Spotlight(Callbacks callbacks) {
        this.callbacks = callbacks;
        setOpaque(false);
        setLayout(null);
        setFocusable(true);
        setCursor(Cursor.getDefaultCursor());

        title.setFont(Theme.font(15, true));
        title.setForeground(Theme.INK);
        body.setEditable(false);
        body.setOpaque(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setFont(Theme.font(13, false));
        body.setForeground(Theme.BODY);
        body.setBorder(null);
        body.setFocusable(false);
        body.setRows(2);

        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        title.setAlignmentX(LEFT_ALIGNMENT);
        card.add(title);
        card.add(Box.createVerticalStrut(7));
        body.setAlignmentX(LEFT_ALIGNMENT);
        body.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        card.add(body);
        card.add(Box.createVerticalStrut(10));
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        actions.setOpaque(false);
        actions.setAlignmentX(LEFT_ALIGNMENT);
        backButton.setVisible(false);
        actions.add(backButton);
        actions.add(skipButton);
        primaryButton.setVisible(false);
        actions.add(primaryButton);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        card.add(actions);

        backButton.addActionListener(event -> callbacks.back());
        skipButton.addActionListener(event -> callbacks.skip());
        primaryButton.addActionListener(event -> callbacks.primary());
        add(card);

        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                if (hitHole == null || !hitHole.contains(event.getX(), event.getY())) return;
                flashPress();
                callbacks.beforeTarget();
                targetAction.run();
            }

            @Override public void mouseMoved(MouseEvent event) {
                setCursor(hitHole != null && hitHole.contains(event.getX(), event.getY())
                        ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
            }
        });
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ESCAPE"), "skip-guide");
        getActionMap().put("skip-guide", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { callbacks.skip(); }
        });
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "activate-target");
        getActionMap().put("activate-target", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { activate(); }
        });
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("SPACE"), "activate-target-space");
        getActionMap().put("activate-target-space", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { activate(); }
        });
    }

    void stage(String heading, String copy, boolean showBack, String primaryLabel,
               Supplier<Rect> rect, Runnable action) {
        contentChanged = true;
        title.setText(heading);
        body.setText(twoLines(copy));
        var accessible = getAccessibleContext();
        if (accessible != null) {
            accessible.setAccessibleName(heading + "。" + copy.replace('\n', ' '));
            accessible.setAccessibleDescription("点击高亮区域完成当前步骤；可随时跳过。");
        }
        backButton.setVisible(showBack);
        primaryButton.setVisible(primaryLabel != null && !primaryLabel.isBlank());
        if (primaryLabel != null && !primaryLabel.isBlank()) primaryButton.setText(primaryLabel);
        targetRect = rect == null ? () -> null : rect;
        targetAction = action == null ? () -> {} : action;
        cardAlpha = toHole == null ? 1f : 0.2f;
        revalidate();
        repaint();
    }

    void start() {
        setVisible(true);
        remeasure.start();
        requestFocusInWindow();
        press = 0f;
        cardAlpha = 1f;
        if (!Theme.motionEnabled()) {
            entry = 1f;
            step = 1f;
            motion.stop();
            revalidate();
            repaint();
            return;
        }
        entry = 0f;
        entryStart = System.nanoTime();
        motion.restart();
        revalidate();
        repaint();
    }

    void pause() {
        motion.stop();
        remeasure.stop();
        setVisible(false);
    }

    void resume() {
        setVisible(true);
        entry = 1f;
        step = 1f;
        cardAlpha = 1f;
        press = 0f;
        remeasure.restart();
        requestFocusInWindow();
        revalidate();
        repaint();
    }

    void dispose() {
        motion.stop();
        remeasure.stop();
    }

    private void activate() {
        flashPress();
        callbacks.beforeTarget();
        targetAction.run();
    }

    private void flashPress() {
        if (!Theme.motionEnabled()) return;
        pressStart = System.nanoTime();
        motion.restart();
    }

    private void tick() {
        long now = System.nanoTime();
        if (entry < 1f) {
            entry = progress(entryStart, now);
            if (entry >= 1f) entry = 1f;
        }
        if (step < 1f) {
            step = progress(stepStart, now);
            if (step >= 1f) step = 1f;
            cardAlpha = (float) (0.2 + 0.8 * easeOut(step));
        }
        if (pressStart > 0) {
            double elapsed = (now - pressStart) / 1_000_000.0;
            press = elapsed < 80 ? (float) (elapsed / 80) : (float) Math.max(0, 1 - (elapsed - 80) / 80);
            if (elapsed >= 160) {
                pressStart = 0;
                press = 0;
            }
        }
        paintHole = SpotlightGeometry.lerp(fromHole, toHole, easeOut(step));
        if (entry >= 1f && step >= 1f && pressStart == 0) motion.stop();
        repaint();
    }

    private float progress(long started, long now) {
        return (float) Math.min(1, Math.max(0, (now - started) / 1_000_000.0 / MOTION_MILLIS));
    }

    private void refreshTarget() {
        Rect next = currentTarget();
        if (next == null ? lastTarget == null : next.equals(lastTarget)) return;
        lastTarget = next;
        revalidate();
        repaint();
    }

    private Rect currentTarget() {
        try {
            return targetRect.get();
        } catch (RuntimeException gone) {
            return null;
        }
    }

    @Override public void doLayout() {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        Rect target = currentTarget();
        lastTarget = target;
        if (target == null) target = new Rect(width / 2 - 40, height / 2 - 20, 80, 40);
        int cardWidth = Math.min(360, Math.max(200, width - 32));
        body.setSize(cardWidth - 36, 40);
        int fontHeight = body.getFontMetrics(body.getFont()).getHeight();
        int bodyHeight = Math.min(2, Math.max(1, body.getText().split("\n", -1).length)) * fontHeight + 4;
        body.setMaximumSize(new Dimension(Integer.MAX_VALUE, bodyHeight));
        body.setPreferredSize(new Dimension(cardWidth - 36, bodyHeight));
        card.setSize(cardWidth, card.getPreferredSize().height);
        Layout layout = SpotlightGeometry.place(target, width, height,
                new Rect(12, 12, Math.max(0, width - 24), Math.max(0, height - 24)),
                cardWidth, card.getPreferredSize().height);
        Rect finalHole = layout.hole();
        hitHole = finalHole;
        boolean moved = toHole == null || !finalHole.equals(toHole);
        if (moved) {
            fromHole = toHole == null ? expand(finalHole, 18) : toHole;
            toHole = finalHole;
            if (Theme.motionEnabled()) {
                step = 0f;
                stepStart = System.nanoTime();
                motion.restart();
            } else {
                step = 1f;
            }
        }
        // A pure move (scroll/resize) must not fade the readable copy; only a real step change
        // starts at low alpha in stage().
        if (!contentChanged || !moved || !Theme.motionEnabled()) cardAlpha = 1f;
        contentChanged = false;
        paintHole = SpotlightGeometry.lerp(fromHole, toHole, easeOut(step));
        Rect placed = layout.card();
        card.setBounds(placed.x(), placed.y(), placed.width(), placed.height());
    }

    private static Rect expand(Rect rect, int amount) {
        return new Rect(rect.x() - amount, rect.y() - amount,
                rect.width() + amount * 2, rect.height() + amount * 2);
    }

    private static double easeOut(double t) {
        double clamped = Math.max(0, Math.min(1, t));
        double remaining = 1 - clamped;
        return 1 - remaining * remaining * remaining;
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D canvas = (Graphics2D) graphics.create();
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Rect hole = paintHole;
            Area dim = new Area(new java.awt.Rectangle(0, 0, getWidth(), getHeight()));
            if (hole != null) dim.subtract(new Area(round(hole, radius(hole))));
            canvas.setComposite(AlphaComposite.SrcOver.derive(0.50f * entry));
            canvas.setColor(scrimColor());
            canvas.fill(dim);
            if (hole != null) {
                // Feather the cut edge inward so the breathing room reads as a gradient rather
                // than a sharp white frame; no test-style outline is drawn.
                Graphics2D feather = (Graphics2D) canvas.create();
                try {
                    feather.clip(round(hole, radius(hole)));
                    feather.setStroke(new BasicStroke(1.6f));
                    feather.setColor(scrimColor());
                    for (int index = 0; index < 10; index++) {
                        int inset = index + 1;
                        float alpha = 0.50f * 0.90f * (1 - index / 10f) * entry;
                        Rect ring = new Rect(hole.x() + inset, hole.y() + inset,
                                hole.width() - inset * 2, hole.height() - inset * 2);
                        if (ring.width() <= 0 || ring.height() <= 0) break;
                        feather.setComposite(AlphaComposite.SrcOver.derive(alpha));
                        feather.draw(round(ring, Math.max(0, radius(ring))));
                    }
                } finally {
                    feather.dispose();
                }
                for (int index = 0; index < 3; index++) {
                    float alpha = (24 - index * 7) / 255f * entry;
                    Rect ring = new Rect(hole.x() - index * 2, hole.y() - index * 2,
                            hole.width() + index * 4, hole.height() + index * 4);
                    canvas.setComposite(AlphaComposite.SrcOver.derive(alpha));
                    canvas.setColor(Theme.ACCENT);
                    canvas.setStroke(new BasicStroke(3 + index * 2));
                    canvas.draw(round(ring, radius(ring)));
                }
                if (press > 0) {
                    canvas.setComposite(AlphaComposite.SrcOver.derive(0.16f * press));
                    canvas.setColor(Theme.ACCENT);
                    canvas.fill(round(hole, radius(hole)));
                }
            }
        } finally {
            canvas.dispose();
        }
    }

    private static Color scrimColor() {
        Color ink = Theme.INK, paper = Theme.PAPER;
        return luminance(ink) <= luminance(paper) ? ink : paper;
    }

    private static double luminance(Color color) {
        return 0.2126 * color.getRed() + 0.7152 * color.getGreen() + 0.0722 * color.getBlue();
    }

    private static float radius(Rect hole) {
        return Math.min(SpotlightGeometry.RADIUS, hole.height() / 2f);
    }

    private static RoundRectangle2D round(Rect rect, float radius) {
        return new RoundRectangle2D.Float(rect.x(), rect.y(), rect.width(), rect.height(),
                radius * 2, radius * 2);
    }

    @Override protected void paintChildren(Graphics graphics) {
        Graphics2D canvas = (Graphics2D) graphics.create();
        try {
            // Paint-only lift/fade: the card's hit bounds stay final from the first frame.
            canvas.setComposite(AlphaComposite.SrcOver.derive(Math.max(0.2f, cardAlpha)));
            canvas.translate(0, (1 - Math.min(entry, step)) * 6);
            super.paintChildren(canvas);
        } finally {
            canvas.dispose();
        }
    }

    private static String twoLines(String copy) {
        if (copy == null) return "";
        String[] lines = copy.strip().split("\n");
        if (lines.length <= 2) return String.join("\n", lines);
        return lines[0] + "\n" + lines[1];
    }

    private static JButton textAction(String label, Color color, boolean strong) {
        JButton button = new JButton(label);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setOpaque(false);
        button.setForeground(color);
        button.setFont(Theme.font(13, strong));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        return button;
    }

    /** Borderless paper surface with a light shadow; no white outline or dialog chrome. */
    private static final class Surface extends JPanel {
        Surface() {
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(16, 18, 12, 18));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D canvas = (Graphics2D) graphics.create();
            try {
                canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                for (int depth = 6; depth >= 1; depth--) {
                    canvas.setComposite(AlphaComposite.SrcOver.derive(0.018f * depth));
                    canvas.setColor(Color.BLACK);
                    canvas.fill(new RoundRectangle2D.Float(2, 2 + depth, getWidth() - 4, getHeight() - 4, 28, 28));
                }
                canvas.setComposite(AlphaComposite.SrcOver);
                canvas.setColor(Theme.SURFACE);
                canvas.fill(new RoundRectangle2D.Float(0, 0, getWidth() - 2, getHeight() - 4, 28, 28));
            } finally {
                canvas.dispose();
            }
            super.paintComponent(graphics);
        }
    }
}
