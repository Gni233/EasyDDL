package app.luohui.windows;

import app.luohui.core.Intake.Kind;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicScrollBarUI;

final class Theme {
    private static final BufferedImage BRAND_ICON = loadIcon();
    static final Color PAPER = new Color(0xf6f0e1);
    static final Color RAIL = new Color(0xf1ebda);
    static final Color SURFACE = new Color(0xfcf8ed);
    static final Color PANEL = new Color(0xede5d1);
    static final Color SELECTED = new Color(0xe5dbc3);
    static final Color EDGE = new Color(0xded2b8);
    static final Color AXIS_LINE = new Color(0xac9b83);
    static final Color HISTORY_LINE = new Color(0x8d877d);
    static final Color HISTORY_TEXT = new Color(0x68635b);
    static final Color INK = new Color(0x251e11);
    static final Color MUTED = new Color(0x746951);
    static final Color PEACH = new Color(0x96442b);
    static final Color MAROON = new Color(0x7c3620);
    static final Color OCHRE = new Color(0xa8751f);
    static final Color GREEN = new Color(0x3e8153);
    static final Color TEAL = new Color(0x3e6b58);
    static final Color MAUVE = new Color(0x8c5f72);

    private Theme() {}

    static Font font(int size, boolean bold) {
        return new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, size);
    }

    static void install() {
        for (String name : new String[]{"Label", "Button", "TextField", "TextArea", "ComboBox", "OptionPane", "List", "CheckBox"}) {
            UIManager.put(name + ".font", font(14, false));
            UIManager.put(name + ".foreground", INK);
            UIManager.put(name + ".background", PAPER);
        }
        UIManager.put("Panel.background", PAPER);
        UIManager.put("OptionPane.background", PAPER);
        UIManager.put("OptionPane.messageFont", font(14, false));
        UIManager.put("OptionPane.buttonFont", font(13, true));
        UIManager.put("OptionPane.cancelButtonText", "取消");
        UIManager.put("OptionPane.okButtonText", "确定");
        UIManager.put("OptionPane.yesButtonText", "确定");
        UIManager.put("OptionPane.noButtonText", "取消");
    }

    static JLabel label(String value, int size, Color color, boolean bold) {
        JLabel label = new JLabel(value);
        label.putClientProperty("html.disable", true);
        label.setFont(font(size, bold));
        label.setForeground(color);
        return label;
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
        JButton button = new JButton(text) {
            @Override protected void paintComponent(Graphics canvas) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill = getBackground();
                if (getModel().isPressed()) fill = fill.darker();
                else if (getModel().isRollover() && !primary) fill = PANEL;
                g.setColor(fill);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g.setColor(hasFocus() ? MAROON : primary ? fill : EDGE);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
                g.dispose();
                super.paintComponent(canvas);
            }
        };
        button.putClientProperty("html.disable", true);
        button.setFont(font(13, true));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        button.setContentAreaFilled(false);
        button.setOpaque(false);
        button.setFocusPainted(false);
        button.setForeground(primary ? PAPER : MAROON);
        button.setBackground(primary ? PEACH : RAIL);
        button.addActionListener(action);
        return button;
    }

    static JButton moreButton(ActionListener action) {
        JButton button = button("", false, action);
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

    static JPanel panel(Color color) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(color);
        return panel;
    }

    static JPanel timelineCard(Color fill, Color outline) {
        JPanel card = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics canvas) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(fill);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                g.setColor(outline);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g.dispose();
            }
        };
        card.setOpaque(false);
        return card;
    }

    static void styleScrollPane(JScrollPane pane) {
        pane.getVerticalScrollBar().setUI(scrollBar());
        pane.getVerticalScrollBar().setPreferredSize(new Dimension(10, 0));
        pane.getHorizontalScrollBar().setUI(scrollBar());
        pane.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 10));
    }

    private static BasicScrollBarUI scrollBar() {
        return new BasicScrollBarUI() {
            @Override protected JButton createDecreaseButton(int orientation) { return arrow(); }
            @Override protected JButton createIncreaseButton(int orientation) { return arrow(); }
            @Override protected void paintTrack(Graphics g, javax.swing.JComponent c, Rectangle bounds) {
                g.setColor(c.getParent().getBackground());
                g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            }
            @Override protected void paintThumb(Graphics canvas, javax.swing.JComponent c, Rectangle bounds) {
                if (bounds.isEmpty()) return;
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isThumbRollover() ? MUTED : EDGE);
                boolean horizontal = scrollbar.getOrientation() == JScrollBar.HORIZONTAL;
                int xInset = horizontal ? 0 : 2;
                int yInset = horizontal ? 2 : 0;
                g.fillRoundRect(bounds.x + xInset, bounds.y + yInset,
                        Math.max(3, bounds.width - 2 * xInset), Math.max(3, bounds.height - 2 * yInset), 6, 6);
                g.dispose();
            }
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
        if (after > 0) panel.add(Box.createRigidArea(new Dimension(0, after)));
    }

    static Color type(Kind kind) {
        return switch (kind) {
            case HOMEWORK -> MAROON;
            case EVENT -> OCHRE;
            case REFERENCE -> TEAL;
            case OTHER, SCHEDULE -> MAUVE;
        };
    }

    static BufferedImage icon(int size) {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(BRAND_ICON, 0, 0, size, size, null);
        graphics.dispose();
        return image;
    }

    private static BufferedImage loadIcon() {
        try (var stream = Theme.class.getResourceAsStream("ic_luohui.png")) {
            if (stream == null) throw new IOException("Missing bundled app icon");
            return ImageIO.read(stream);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
