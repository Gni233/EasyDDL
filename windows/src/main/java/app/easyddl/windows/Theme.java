package app.easyddl.windows;

import app.easyddl.core.Intake.Kind;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.PaperColors;
import app.easyddl.core.Timeline;

import java.awt.AlphaComposite;
import java.awt.AWTEvent;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.awt.event.ActionListener;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.plaf.BorderUIResource;
import javax.swing.plaf.basic.BasicScrollBarUI;

import static app.easyddl.core.VisualMetrics.*;

final class Theme {
    private static final class OriginalIcon {
        static final BufferedImage IMAGE = loadIcon();
    }
    private static final ConcurrentHashMap<Integer, BufferedImage> ICON_RASTERS = new ConcurrentHashMap<>();
    static final List<Integer> WINDOWS_ICON_SIZES =
            List.of(16, 20, 24, 28, 32, 36, 40, 44, 48, 56, 64, 72, 80, 88, 96, 112, 128, 160, 192, 256);
    static Color PAPER, RAIL, SURFACE, PANEL, SELECTED, EDGE, CARD_DIVIDER, AXIS_LINE, HISTORY_LINE;
    static Color INK, BODY, MUTED, ACCENT, ACCENT_TEXT, OCHRE, GREEN, TEAL, MAUVE;
    private static Color onAccent, pastCaption;
    private static final BasicStroke DEADLINE_EDGE = new BasicStroke(1f);
    static Color urgentSurface, urgentText;
    private static PaperColors.Palette activePalette = PaperColors.LIGHT;
    private static final EnumMap<Timeline.DeadlineStatus, Color> DEADLINE_OUTLINES = new EnumMap<>(Timeline.DeadlineStatus.class);

    private static app.easyddl.core.InterfaceStyle style = app.easyddl.core.InterfaceStyle.DEFAULT;

    private Theme() {}

    static app.easyddl.core.InterfaceStyle style() { return style; }

    static Font font(int size, boolean bold) {
        return new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, size).deriveFont(style.font(size));
    }

    static Graphics2D inputGraphics(Graphics canvas) {
        var graphics = (Graphics2D) canvas.create();
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return graphics;
    }

    static void paintRounded(Graphics canvas, double x, double y, double width, double height,
                             int radius, Color fill, Color outline) {
        if (width < 1 || height < 1) return;
        var g = (Graphics2D) canvas.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            double inset = outline == null ? 0 : .5;
            double arc = Math.min(style.radius(radius) * 2.0, Math.min(width, height));
            var shape = new RoundRectangle2D.Double(x + inset, y + inset, width - 2 * inset, height - 2 * inset, arc, arc);
            if (fill != null) { g.setColor(fill); g.fill(shape); }
            if (outline != null) { g.setColor(outline); g.draw(shape); }
        } finally { g.dispose(); }
    }

    static void install(PaperColors.Palette palette) {
        install(palette, app.easyddl.core.InterfaceStyle.DEFAULT);
    }

    static void install(PaperColors.Palette palette, app.easyddl.core.InterfaceStyle profile) {
        style = profile;
        activePalette = palette;
        PAPER = new Color(palette.paper());
        RAIL = new Color(palette.rail());
        SURFACE = new Color(palette.surface());
        PANEL = new Color(palette.panel());
        SELECTED = new Color(palette.selected());
        EDGE = new Color(palette.edge());
        CARD_DIVIDER = blend(SURFACE, EDGE, .5f);
        AXIS_LINE = new Color(palette.axis());
        HISTORY_LINE = new Color(palette.past());
        INK = new Color(palette.ink());
        BODY = new Color(palette.body());
        MUTED = new Color(palette.muted());
        ACCENT = new Color(palette.accent());
        ACCENT_TEXT = new Color(palette.accentText());
        onAccent = new Color(palette.onAccent());
        pastCaption = new Color(palette.pastText());
        urgentSurface = new Color(palette.urgentSurface());
        urgentText = new Color(palette.urgentText());
        OCHRE = new Color(palette.ochre());
        GREEN = new Color(palette.green());
        TEAL = new Color(palette.teal());
        MAUVE = new Color(palette.mauve());
        DesktopAppearance.installWindowTheme(palette);
        for (var status : Timeline.DeadlineStatus.values()) {
            int outline = palette.deadlineMarkOutline(status);
            DEADLINE_OUTLINES.put(status, outline == 0 ? null : new Color(outline, true));
        }
        for (String name : new String[]{"Label", "Button", "TextField", "PasswordField", "TextArea",
                "ComboBox", "OptionPane", "List", "CheckBox", "RadioButton", "Menu", "MenuItem",
                "RadioButtonMenuItem", "ToolTip", "PopupMenu"}) {
            UIManager.put(name + ".font", font(14, false));
            UIManager.put(name + ".foreground", INK);
            UIManager.put(name + ".background", SURFACE);
        }
        for (String name : new String[]{"TextField", "PasswordField", "TextArea"}) {
            UIManager.put(name + ".caretForeground", INK);
            UIManager.put(name + ".selectionBackground", SELECTED);
            UIManager.put(name + ".selectionForeground", INK);
            UIManager.put(name + ".inactiveForeground", MUTED);
            UIManager.put(name + ".inactiveBackground", RAIL);
        }
        for (String name : new String[]{"List", "ComboBox", "Menu", "MenuItem", "RadioButtonMenuItem"}) {
            UIManager.put(name + ".selectionBackground", SELECTED);
            UIManager.put(name + ".selectionForeground", INK);
        }
        for (String name : new String[]{"Button", "ComboBox", "CheckBox", "RadioButton"}) {
            UIManager.put(name + ".gradient", List.of(0.0f, 0.0f, RAIL, RAIL, RAIL));
        }
        UIManager.put("Button.disabledText", MUTED);
        UIManager.put("Button.select", SELECTED);
        UIManager.put("Button.focus", MUTED);
        UIManager.put("ComboBox.disabledForeground", MUTED);
        UIManager.put("ComboBox.disabledBackground", RAIL);
        UIManager.put("MenuItem.disabledForeground", MUTED);
        UIManager.put("PopupMenu.border", new BorderUIResource.LineBorderUIResource(EDGE));
        UIManager.put("ToolTip.border", new BorderUIResource.LineBorderUIResource(EDGE));
        UIManager.put("Panel.background", PAPER);
        UIManager.put("Viewport.background", PAPER);
        UIManager.put("SplitPane.background", PAPER);
        UIManager.put("SplitPaneDivider.draggingColor", SELECTED);
        UIManager.put("OptionPane.background", SURFACE);
        UIManager.put("OptionPane.messageForeground", INK);
        UIManager.put("OptionPane.messageFont", font(14, false));
        UIManager.put("OptionPane.buttonFont", font(13, true));
        UIManager.put("OptionPane.cancelButtonText", "取消");
        UIManager.put("OptionPane.okButtonText", "确定");
        UIManager.put("OptionPane.yesButtonText", "确定");
        UIManager.put("OptionPane.noButtonText", "取消");
    }

    /** Single-argument marks default to history so a missing flag never paints an old item red. */
    static Color deadlineMark(Timeline.DeadlineStatus status) { return deadlineMark(status, true); }

    static Color deadlineMark(Timeline.DeadlineStatus status, boolean historical) {
        return new Color(activePalette.deadlineMark(status, historical));
    }

    static void paintDeadlineMark(Graphics2D graphics, Timeline.DeadlineStatus status, int x, int y, int diameter) {
        paintDeadlineMark(graphics, status, true, x, y, diameter);
    }

    static void paintDeadlineMark(Graphics2D graphics, Timeline.DeadlineStatus status, boolean historical,
                                  int x, int y, int diameter) {
        var g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        var outline = DEADLINE_OUTLINES.get(status);
        double inset = outline == null ? 0 : .75;
        var circle = new Ellipse2D.Double(x + inset, y + inset, diameter - 2 * inset, diameter - 2 * inset);
        g.setColor(deadlineMark(status, historical));
        g.fill(circle);
        if (outline != null) {
            g.setStroke(DEADLINE_EDGE);
            g.setColor(outline);
            g.draw(circle);
        }
        g.dispose();
    }

    static JLabel label(String value, int size, Color color, boolean bold) {
        JLabel label = new JLabel(value);
        label.putClientProperty("html.disable", true);
        label.setFont(font(size, bold));
        label.setForeground(color);
        return label;
    }

    /** A single-line label that ends long text with an ellipsis instead of clipping it mid-character. */
    static JLabel ellipsisLabel(String value, int size, Color color, boolean bold) {
        return new EllipsisLabel(value, size, color, bold);
    }

    static String elided(String value, java.awt.FontMetrics metrics, int width) {
        if (value == null || value.isEmpty()) return "";
        if (width <= 0) return "";
        if (metrics.stringWidth(value) <= width) return value;
        String mark = "…";
        int ellipsis = metrics.stringWidth(mark);
        if (width <= ellipsis) return "";
        int end = value.length();
        while (end > 0) {
            end = value.offsetByCodePoints(0, value.codePointCount(0, end) - 1);
            if (metrics.stringWidth(value.substring(0, end) + mark) <= width) return value.substring(0, end) + mark;
        }
        return mark;
    }

    private static final class EllipsisLabel extends JLabel {
        EllipsisLabel(String value, int size, Color color, boolean bold) {
            super(value);
            putClientProperty("html.disable", true);
            setFont(font(size, bold));
            setForeground(color);
        }

        @Override public Dimension getMinimumSize() {
            var size = super.getMinimumSize();
            size.width = 0;
            return size;
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, super.getPreferredSize().height);
        }

        @Override protected void paintComponent(Graphics canvas) {
            String text = getText();
            if (text == null || text.isEmpty() || getWidth() <= 0) return;
            var metrics = canvas.getFontMetrics(getFont());
            var insets = getInsets();
            int iconWidth = getIcon() == null ? 0 : getIcon().getIconWidth() + getIconTextGap();
            int available = getWidth() - insets.left - insets.right - iconWidth;
            if (metrics.stringWidth(text) <= available) {
                super.paintComponent(canvas);
                return;
            }
            if (isOpaque()) {
                canvas.setColor(getBackground());
                canvas.fillRect(0, 0, getWidth(), getHeight());
            }
            String shown = elided(text, metrics, available);
            if (shown.isEmpty()) return;
            var graphics = (Graphics2D) canvas.create();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int textWidth = metrics.stringWidth(shown);
                int x = insets.left + iconWidth;
                if (getHorizontalAlignment() == javax.swing.SwingConstants.RIGHT) x = getWidth() - insets.right - textWidth;
                else if (getHorizontalAlignment() == javax.swing.SwingConstants.CENTER) {
                    x = insets.left + iconWidth + (available - textWidth) / 2;
                }
                int y = insets.top + (getHeight() - insets.top - insets.bottom - metrics.getHeight()) / 2 + metrics.getAscent();
                graphics.setColor(isEnabled() ? getForeground() : UIManager.getColor("Label.disabledForeground"));
                graphics.drawString(shown, x, y);
            } finally {
                graphics.dispose();
            }
        }
    }

    static final class DeadlineCaption extends JLabel {
        private Timeline.DeadlineStatus status;
        private boolean historical = true;

        DeadlineCaption(String text, int size, boolean bold, Timeline.DeadlineStatus status) {
            this(text, size, bold, status, true);
        }

        DeadlineCaption(String text, int size, boolean bold, Timeline.DeadlineStatus status, boolean historical) {
            super(text);
            putClientProperty("html.disable", true);
            setFont(font(size, bold));
            setIconTextGap(7);
            setIcon(new Icon() {
                @Override public int getIconWidth() { return 7; }
                @Override public int getIconHeight() { return 7; }

                @Override public void paintIcon(Component component, Graphics canvas, int x, int y) {
                    paintDeadlineMark((Graphics2D) canvas, DeadlineCaption.this.status,
                            DeadlineCaption.this.historical, x, y, getIconWidth());
                }
            });
            color(status, historical);
        }

        void color(Timeline.DeadlineStatus status) {
            color(status, historical);
        }

        void color(Timeline.DeadlineStatus status, boolean historical) {
            this.status = status;
            this.historical = historical;
            // Keep ordinary captions quiet; only an open overdue or soon deadline is red.
            setForeground((status == Timeline.DeadlineStatus.URGENT
                    || status == Timeline.DeadlineStatus.PAST && !historical) ? urgentText
                    : status == Timeline.DeadlineStatus.PAST ? pastCaption : MUTED);
            repaint();
        }
    }

    static final class DeadlineCard extends JPanel {
        private final DeadlineCaption heading;
        private final JLabel time = label("", DEADLINE_TIME_SIZE, INK, true);
        private final JLabel remaining = label("", CAPTION_SIZE, urgentText, true);
        private final JLabel within = label("24 小时内截止", CAPTION_SIZE, urgentText, false);
        private final JPanel warning = column(SURFACE);

        DeadlineCard(boolean original) {
            super(new BorderLayout(SPACING_MEDIUM, 0));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(DEADLINE_PADDING_VERTICAL, DEADLINE_PADDING_HORIZONTAL,
                    DEADLINE_PADDING_VERTICAL, DEADLINE_PADDING_HORIZONTAL));
            heading = new DeadlineCaption(original ? "原截止时间" : "截止时间", CAPTION_SIZE, false, Timeline.DeadlineStatus.UNDATED);
            JPanel term = column(SURFACE);
            term.setOpaque(false);
            add(term, BorderLayout.CENTER);
            Theme.add(term, heading, 1);
            Theme.add(term, time, 0);
            warning.setOpaque(false);
            warning.setLayout(new java.awt.GridLayout(2, 1));
            remaining.setHorizontalAlignment(JLabel.RIGHT);
            within.setHorizontalAlignment(JLabel.RIGHT);
            warning.add(remaining);
            warning.add(within);
            add(warning, BorderLayout.EAST);
        }

        void refresh(DeadlinePresentation.Card card, Timeline.DeadlineStatus status) {
            refresh(card, status, true);
        }

        void refresh(DeadlinePresentation.Card card, Timeline.DeadlineStatus status, boolean historical) {
            heading.color(status, historical);
            time.setText(card.time());
            // Leave the last glyph room for fractional display scales in a BoxLayout.
            time.setMaximumSize(new Dimension(Integer.MAX_VALUE, time.getPreferredSize().height));
            remaining.setText(card.remaining());
            warning.setVisible(!card.remaining().isEmpty());
            repaint();
        }

        @Override protected void paintComponent(Graphics canvas) {
            paintRounded(canvas, 0, 0, getWidth(), getHeight(), DEADLINE_CARD_RADIUS, warning.isVisible() ? urgentSurface : RAIL, null);
        }
    }

    static JTextArea area(String value, int rows) {
        JTextArea area = new JTextArea(value, rows, 35);
        area.setFont(font(14, false));
        area.setForeground(INK);
        area.setBackground(PAPER);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setMargin(new Insets(8, 9, 8, 9));
        return area;
    }

    static JButton button(String text, boolean primary, ActionListener action) {
        JButton button = new SurfaceButton(text, primary);
        button.putClientProperty("html.disable", true);
        button.setFont(font(13, true));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createEmptyBorder(SPACING_SMALL, SPACING_MEDIUM, SPACING_SMALL, SPACING_MEDIUM));
        button.setContentAreaFilled(false);
        button.setOpaque(false);
        button.setFocusPainted(false);
        button.setForeground(primary ? onAccent : INK);
        button.setBackground(primary ? ACCENT : SURFACE);
        button.addActionListener(action);
        return button;
    }

    static JButton quietButton(String text, ActionListener action) {
        var button = button(text, false, action);
        button.putClientProperty("quietBorder", Boolean.TRUE);
        return button;
    }

    static JToggleButton modeToggle(String text) {
        var toggle = new JToggleButton(text) {
            @Override protected void paintComponent(Graphics canvas) {
                var model = getModel();
                var fill = isSelected() ? SELECTED : model.isRollover() ? RAIL : null;
                if (model.isArmed() && model.isPressed()) fill = SELECTED;
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), BUTTON_RADIUS, fill, hasFocus() ? MUTED : null);
                super.paintComponent(canvas);
            }
        };
        toggle.setContentAreaFilled(false);
        toggle.setFocusPainted(false);
        toggle.setRolloverEnabled(true);
        toggle.setBorder(BorderFactory.createEmptyBorder(6, SPACING_MEDIUM, 6, SPACING_MEDIUM));
        toggle.setOpaque(false);
        toggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        toggle.setFont(font(CAPTION_SIZE, false));
        toggle.setForeground(MUTED);
        toggle.addItemListener(event -> toggle.setForeground(toggle.isSelected() ? INK : MUTED));
        return toggle;
    }

    static JPopupMenu roundedMenu() {
        var menu = new JPopupMenu() {
            @Override protected void paintComponent(Graphics canvas) {
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), CARD_RADIUS, SURFACE, EDGE);
            }
        };
        menu.setOpaque(false);
        menu.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        return menu;
    }

    static JMenuItem menuAction(String text, ActionListener action) {
        var item = new JMenuItem(text) {
            @Override protected void paintComponent(Graphics canvas) {
                if (getModel().isArmed() || hasFocus()) {
                    paintRounded(canvas, 0, 0, getWidth(), getHeight(), BUTTON_RADIUS, SELECTED, hasFocus() ? MUTED : null);
                }
                super.paintComponent(canvas);
            }
        };
        item.setUI(new javax.swing.plaf.basic.BasicMenuItemUI() {
            @Override protected void paintBackground(Graphics canvas, JMenuItem item, Color background) {}
        });
        item.putClientProperty("html.disable", true);
        item.setOpaque(false);
        item.setBorder(BorderFactory.createEmptyBorder(7, SPACING_MEDIUM, 7, SPACING_MEDIUM));
        item.setFont(font(13, false));
        item.setForeground(INK);
        item.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        item.addActionListener(action);
        return item;
    }

    static boolean motionEnabled() {
        return style.motion() && !Boolean.getBoolean("easyddl.reduceMotion")
                && !Boolean.TRUE.equals(Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on"));
    }

    private static final class SurfaceButton extends JButton {
        private final boolean primary;
        private Color from, target, visible;
        private long started;
        private final Timer motion = new Timer(15, event -> advance());

        SurfaceButton(String text, boolean primary) {
            super(text);
            this.primary = primary;
            setRolloverEnabled(true);
            getModel().addChangeListener(event -> feedback());
        }

        private void feedback() {
            var next = fill();
            if (next == null || next.equals(target)) return;
            target = next;
            if (!isShowing() || !motionEnabled()) {
                visible = next;
                motion.stop();
                repaint();
                return;
            }
            from = visible == null ? getBackground() : visible;
            visible = from;
            started = System.nanoTime();
            motion.restart();
        }

        private Color fill() {
            var model = getModel();
            if (!isEnabled()) return primary ? RAIL : getBackground();
            if (model.isPressed() && model.isArmed()) return primary ? blend(ACCENT, onAccent, .20f) : SELECTED;
            if (model.isRollover()) return primary ? blend(ACCENT, onAccent, .11f) : RAIL;
            return getBackground();
        }

        private void advance() {
            float t = Math.min(1, (System.nanoTime() - started) / 110_000_000f);
            visible = blend(from, target, (float) revealProgress(t));
            repaint();
            if (t >= 1 || !isShowing()) motion.stop();
        }

        @Override public void removeNotify() {
            motion.stop();
            target = null;
            visible = null;
            super.removeNotify();
        }

        @Override protected void paintComponent(Graphics canvas) {
            Color fill = motion.isRunning() ? visible : fill();
            visible = fill;
            boolean quiet = Boolean.TRUE.equals(getClientProperty("quietBorder"));
            Color outline = hasFocus() ? MUTED : quiet || primary && isEnabled() ? null : EDGE;
            paintRounded(canvas, 0, 0, getWidth(), getHeight(), BUTTON_RADIUS, fill, outline);
            super.paintComponent(canvas);
        }
    }

    private static Color blend(Color from, Color to, float t) {
        return new Color(Math.round(from.getRed() + (to.getRed() - from.getRed()) * t),
                Math.round(from.getGreen() + (to.getGreen() - from.getGreen()) * t),
                Math.round(from.getBlue() + (to.getBlue() - from.getBlue()) * t));
    }

    static class RevealPanel extends JPanel {
        private float opacity = 1;
        private float from;
        private long duration;
        private long started;
        private float height = 1;
        private float heightFrom = 1;
        private float heightTarget = 1;
        private long heightStarted;
        private boolean collapsing;
        private final Timer motion = new Timer(15, event -> advance());
        private final Timer heightMotion = new Timer(15, event -> advanceHeight());

        /** Grows the panel from zero height while fading in, so a disclosure never jumps. */
        void reveal() {
            reveal(.78f, MOTION_MILLIS);
        }

        void reveal(float initial, int milliseconds) {
            if (!isShowing() || !motionEnabled()) {
                height = 1;
                return;
            }
            from = initial;
            duration = milliseconds * 1_000_000L;
            opacity = from;
            started = System.nanoTime();
            heightFrom = 0;
            heightTarget = 1;
            height = 0;
            heightStarted = System.nanoTime();
            collapsing = false;
            motion.restart();
            heightMotion.restart();
            repaint();
        }

        /** Shrinks to zero before the caller hides the panel, keeping the reading column calm. */
        void collapse() {
            if (!isShowing() || !motionEnabled()) {
                height = 1;
                setVisible(false);
                return;
            }
            collapsing = true;
            heightFrom = Math.max(.001f, height);
            heightTarget = 0;
            heightStarted = System.nanoTime();
            heightMotion.restart();
        }

        void settle() {
            motion.stop();
            heightMotion.stop();
            opacity = 1;
            height = 1;
            collapsing = false;
            repaint();
        }

        private void advance() {
            float t = Math.min(1, (System.nanoTime() - started) / (float) duration);
            opacity = from + (1 - from) * (float) revealProgress(t);
            repaint();
            if (t >= 1 || !isShowing()) motion.stop();
        }

        private void advanceHeight() {
            float t = Math.min(1, (System.nanoTime() - heightStarted) / (float) (MOTION_MILLIS * 1_000_000L));
            height = heightFrom + (heightTarget - heightFrom) * (float) revealProgress(t);
            revalidate();
            repaint();
            if (getParent() != null) getParent().revalidate();
            if (t >= 1 || !isShowing()) {
                heightMotion.stop();
                if (collapsing && isShowing()) {
                    height = 1;
                    setVisible(false);
                    if (getParent() != null) {
                        getParent().revalidate();
                        getParent().repaint();
                    }
                }
                collapsing = false;
            }
        }

        @Override public Dimension getPreferredSize() {
            var natural = super.getPreferredSize();
            return height >= .999f ? natural
                    : new Dimension(natural.width, Math.max(1, Math.round(natural.height * height)));
        }

        @Override public Dimension getMinimumSize() {
            var natural = super.getMinimumSize();
            return height >= .999f ? natural
                    : new Dimension(natural.width, Math.max(1, Math.round(natural.height * height)));
        }

        @Override public Dimension getMaximumSize() {
            var natural = super.getMaximumSize();
            return height >= .999f ? natural
                    : new Dimension(natural.width, Math.max(1, Math.round(natural.height * height)));
        }

        @Override public void removeNotify() {
            settle();
            super.removeNotify();
        }

        @Override protected void paintChildren(Graphics canvas) {
            if (opacity >= 1) { super.paintChildren(canvas); return; }
            var g = (Graphics2D) canvas.create();
            g.setComposite(AlphaComposite.SrcOver.derive(opacity));
            super.paintChildren(g);
            g.dispose();
        }
    }

    static JButton moreButton(ActionListener action) {
        JButton button = button("", false, action);
        button.setRequestFocusEnabled(false);
        button.setIcon(new Icon() {
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
            @Override public void paintIcon(Component owner, Graphics canvas, int x, int y) {
                canvas.setColor(owner.getForeground());
                for (int offset = 1; offset < 10; offset += 4) canvas.fillOval(x + offset, y + 5, 2, 2);
            }
        });
        return button;
    }

    static void disclosure(JButton button, boolean expanded) {
        button.setIcon(new Icon() {
            @Override public int getIconWidth() { return 11; }
            @Override public int getIconHeight() { return 11; }
            @Override public void paintIcon(Component owner, Graphics canvas, int x, int y) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new java.awt.BasicStroke(1.4f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                g.setColor(MUTED);
                if (expanded) g.drawPolyline(new int[]{x + 2, x + 5, x + 8}, new int[]{y + 4, y + 7, y + 4}, 3);
                else g.drawPolyline(new int[]{x + 4, x + 7, x + 4}, new int[]{y + 2, y + 5, y + 8}, 3);
                g.dispose();
            }
        });
        button.setHorizontalTextPosition(JButton.LEFT);
        button.setIconTextGap(8);
    }

    static JPanel panel(Color color) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(color);
        return panel;
    }

    static void styleScrollPane(JScrollPane pane) {
        pane.getVerticalScrollBar().setUI(scrollBar());
        pane.getVerticalScrollBar().setPreferredSize(new Dimension(10, 0));
        pane.getHorizontalScrollBar().setUI(scrollBar());
        pane.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 10));
    }

    static void installWheelNavigation(JScrollPane pane, boolean dateAxis) {
        installWheelNavigation(pane, dateAxis, null, null, null);
    }

    static void installWheelNavigation(JScrollPane pane, WheelFocus focus) {
        installWheelNavigation(pane, false, null, null, focus);
    }

    static void installWheelNavigation(JScrollPane pane, boolean dateAxis, java.util.function.IntSupplier today,
                                       java.util.function.BiConsumer<Integer, Boolean> arrived, WheelFocus focus) {
        var horizontal = new WheelPosition(pane.getHorizontalScrollBar(), today, arrived);
        var vertical = new WheelPosition(pane.getVerticalScrollBar(), null, null);
        pane.setWheelScrollingEnabled(false);
        MouseWheelListener navigate = event -> {
            double rotation = event.getPreciseWheelRotation();
            if (!Double.isFinite(rotation) || rotation == 0) return;
            Point local = event.getLocationOnScreen();
            SwingUtilities.convertPointFromScreen(local, pane);
            boolean overVerticalBar = vertical.bar.isVisible() && vertical.bar.getBounds().contains(local);
            var position = event.isShiftDown() || !vertical.bar.isVisible() || dateAxis && !overVerticalBar ? horizontal : vertical;
            var bar = position.bar;
            if (!bar.isVisible() || !bar.isEnabled() || bar.getValueIsAdjusting()) return;
            int direction = rotation > 0 ? 1 : -1;
            boolean page = event.getScrollType() == MouseWheelEvent.WHEEL_BLOCK_SCROLL;
            if (!page && event.getScrollAmount() <= 0) return;
            boolean timelineTravel = dateAxis && position == horizontal;
            double distance = page && !timelineTravel ? bar.getBlockIncrement(direction)
                    : (double) bar.getUnitIncrement(direction) * (dateAxis ? 1 : event.getScrollAmount());
            if (distance <= 0) return;
            boolean easeWheel = (timelineTravel || rotation == Math.rint(rotation)) && motionEnabled();
            if (position.move(distance * rotation, easeWheel, Math.abs(rotation) > 1)) {
                (position == horizontal ? vertical : horizontal).stop();
                event.consume();
            }
        };
        pane.addMouseWheelListener(event -> {
            if (event.isControlDown() || event.isAltDown() || event.isMetaDown()) return;
            if (focus == null) navigate.mouseWheelMoved(event);
            else focus.route(pane, navigate, event);
        });
    }

    /** Layout changes keep the wheel on its original pane until the pointer moves. */
    static final class WheelFocus {
        private Point pointer;
        private JScrollPane target;
        private MouseWheelListener navigation;

        void watch(Window window) {
            var toolkit = window.getToolkit();
            AWTEventListener motion = event -> {
                if (pointer == null) return;
                var mouse = (MouseEvent) event;
                if (!pointer.equals(mouse.getLocationOnScreen())) clear();
            };
            toolkit.addAWTEventListener(motion, AWTEvent.MOUSE_MOTION_EVENT_MASK);
            var lifecycle = new WindowAdapter() {
                @Override public void windowLostFocus(WindowEvent event) { clear(); }
                @Override public void windowClosed(WindowEvent event) {
                    toolkit.removeAWTEventListener(motion);
                    clear();
                }
            };
            window.addWindowFocusListener(lifecycle);
            window.addWindowListener(lifecycle);
        }

        void route(JScrollPane pane, MouseWheelListener navigate, MouseWheelEvent event) {
            Point current = event.getLocationOnScreen();
            if (!current.equals(pointer) || target == null || !target.isShowing()) {
                pointer = current;
                target = pane;
                navigation = navigate;
            }
            navigation.mouseWheelMoved(event);
            if (target != pane) event.consume();
        }

        void clear() {
            pointer = null;
            target = null;
            navigation = null;
        }
    }

    private static final class WheelPosition {
        private static final long GESTURE_PAUSE = 220_000_000L;
        private static final long RAPID_INTERVAL = 120_000_000L;
        private final JScrollBar bar;
        private final Timer motion = new Timer(15, event -> advance());
        private final java.util.function.IntSupplier today;
        private final java.util.function.BiConsumer<Integer, Boolean> arrived;
        private final app.easyddl.core.TimelineDetent detent;
        private double fraction;
        private int start, target, lastDirection, observed, durationMillis = 110;
        private long started, lastInput;
        private boolean applying, rapid;

        WheelPosition(JScrollBar bar, java.util.function.IntSupplier today,
                      java.util.function.BiConsumer<Integer, Boolean> arrived) {
            this.bar = bar;
            this.today = today;
            this.arrived = arrived;
            detent = today == null ? null : new app.easyddl.core.TimelineDetent();
            observed = bar.getValue();
            bar.addAdjustmentListener(event -> {
                if (!applying && event.getValue() != observed) {
                    stop();
                    lastInput = 0;
                    if (detent != null) detent.reset();
                }
                observed = event.getValue();
            });
        }

        boolean move(double pixels, boolean easeWheel, boolean severalNotches) {
            int value = bar.getValue();
            int minimum = bar.getMinimum();
            int maximum = bar.getMaximum() - bar.getVisibleAmount();
            double range = (double) maximum - minimum;
            if (range <= 0 || pixels < 0 && value <= minimum || pixels > 0 && value >= maximum) {
                stop();
                return false;
            }
            double amount = Math.max(-range, Math.min(range, fraction + pixels));
            int whole = (int) amount;
            fraction = amount - whole;
            if (whole == 0) return true;
            int from = easeWheel && motion.isRunning() ? target : value;
            int requested = (int) Math.max(minimum, Math.min(maximum, (long) from + whole));
            long now = System.nanoTime();
            if (detent != null) {
                int direction = Integer.signum(whole);
                long interval = lastInput == 0 ? Long.MAX_VALUE : now - lastInput;
                var boundary = today.getAsInt();
                if (boundary >= 0) boundary = Math.max(minimum, Math.min(maximum, boundary));
                boolean newGesture = interval > GESTURE_PAUSE || direction != lastDirection;
                if (newGesture) detent.begin(from, boundary);
                rapid = severalNotches || direction == lastDirection && interval < RAPID_INTERVAL;
                durationMillis = rapid ? 100 : 168;
                lastDirection = direction;
                lastInput = now;
                target = detent.limit(from, requested, boundary);
                if (target != requested) {
                    fraction = 0;
                    if (newGesture && target == value && easeWheel && arrived != null) arrived.accept(target, false);
                }
            } else target = requested;
            if (target == minimum || target == maximum) fraction = 0;
            if (easeWheel && target != value) {
                start = value;
                started = now;
                motion.start();
            } else {
                motion.stop();
                set(target);
            }
            return true;
        }

        private void advance() {
            if (!bar.isDisplayable()) { stop(); return; }
            float elapsed = Math.min(1f, (System.nanoTime() - started) / (durationMillis * 1_000_000f));
            double progress = rapid ? elapsed * (2 - elapsed) : revealProgress(elapsed);
            set(start + (int) Math.round((target - start) * progress));
            if (elapsed >= 1f) {
                motion.stop();
                if (arrived != null) arrived.accept(target, rapid);
            }
        }

        private void set(int value) {
            applying = true;
            try { bar.setValue(value); }
            finally { applying = false; }
        }

        private void stop() {
            fraction = 0;
            motion.stop();
        }
    }

    private static BasicScrollBarUI scrollBar() {
        return new BasicScrollBarUI() {
            @Override protected JButton createDecreaseButton(int orientation) { return arrow(); }
            @Override protected JButton createIncreaseButton(int orientation) { return arrow(); }
            @Override protected Dimension getMinimumThumbSize() {
                return horizontal() ? new Dimension(28, 10) : new Dimension(10, 28);
            }

            @Override protected void paintTrack(Graphics g, javax.swing.JComponent c, Rectangle bounds) {
                var base = c.getParent() instanceof JScrollPane pane ? pane.getViewport().getBackground() : c.getBackground();
                g.setColor(base);
                g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
                if (!isThumbRollover() && !isDragging) return;
                g.setColor(blend(base, EDGE, .75f));
                if (horizontal()) g.fillRect(bounds.x, bounds.y + bounds.height / 2 - 1, bounds.width, 2);
                else g.fillRect(bounds.x + bounds.width / 2 - 1, bounds.y, 2, bounds.height);
            }

            @Override protected void paintThumb(Graphics canvas, javax.swing.JComponent c, Rectangle bounds) {
                if (bounds.isEmpty() || !scrollbar.isEnabled()) return;
                boolean horizontal = horizontal();
                boolean contrast = Boolean.TRUE.equals(Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on"));
                int available = horizontal ? bounds.height : bounds.width;
                int thickness = Math.min(available, isThumbRollover() || isDragging || contrast ? 6 : 4);
                int x = bounds.x + (horizontal ? 2 : (bounds.width - thickness) / 2);
                int y = bounds.y + (horizontal ? (bounds.height - thickness) / 2 : 2);
                int width = horizontal ? bounds.width - 4 : thickness;
                int height = horizontal ? thickness : bounds.height - 4;
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isDragging ? ACCENT : isThumbRollover() || contrast ? MUTED : blend(EDGE, AXIS_LINE, .68f));
                g.fillRoundRect(x, y, width, height, thickness, thickness);
                g.dispose();
            }

            private boolean horizontal() { return scrollbar.getOrientation() == JScrollBar.HORIZONTAL; }

            private JButton arrow() {
                JButton button = new JButton();
                button.setPreferredSize(new Dimension(0, 0));
                button.setFocusable(false);
                return button;
            }
        };
    }

    static JPanel column(Color color) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBackground(color);
        return panel;
    }

    static JPanel row(Color color, int align) {
        JPanel panel = new JPanel(new FlowLayout(align, 8, 0));
        panel.setBackground(color);
        return panel;
    }

    static void add(JPanel panel, Component component, int after) {
        if (component instanceof javax.swing.JComponent widget) widget.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(component);
        if (after > 0) panel.add(Box.createRigidArea(new Dimension(0, style.gap(after))));
    }

    static Color type(Kind kind) {
        return switch (kind) {
            case HOMEWORK -> ACCENT_TEXT;
            case EVENT -> OCHRE;
            case REFERENCE -> TEAL;
            case OTHER, SCHEDULE -> MAUVE;
        };
    }

    static BufferedImage icon(int size) {
        return ICON_RASTERS.computeIfAbsent(size, Theme::resizeIcon);
    }

    private static BufferedImage resizeIcon(int size) {
        // jpackage already needs every frame of the ICO. Reuse those exact PNGs
        // instead of downsampling the source twenty times on every window startup.
        try (var stream = Theme.class.getResourceAsStream("icons/" + size + ".png")) {
            if (stream != null) {
                var baked = ImageIO.read(stream);
                if (baked != null && baked.getWidth() == size && baked.getHeight() == size) return baked;
            }
        } catch (IOException ignored) { /* development builds can also use the source */ }
        Image scaled = OriginalIcon.IMAGE.getScaledInstance(size, size, Image.SCALE_AREA_AVERAGING);
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.drawImage(new ImageIcon(scaled).getImage(), 0, 0, null);
        graphics.dispose();
        return image;
    }

    static List<Image> windowIcons() {
        return WINDOWS_ICON_SIZES.stream().<Image>map(Theme::icon).toList();
    }

    private static BufferedImage loadIcon() {
        try (var stream = Theme.class.getResourceAsStream("ic_easyddl.png")) {
            if (stream == null) throw new IOException("Missing bundled app icon");
            return ImageIO.read(stream);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
