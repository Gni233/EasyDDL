package app.luohui.windows;

import app.luohui.core.Intake.Kind;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.event.ActionListener;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.UIManager;

final class Theme {
    static final Color PAPER = new Color(0xf6f0e1);
    static final Color RAIL = new Color(0xf1ebda);
    static final Color PANEL = new Color(0xede5d1);
    static final Color SELECTED = new Color(0xe5dbc3);
    static final Color EDGE = new Color(0xded2b8);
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
        JButton button = new JButton(text);
        button.putClientProperty("html.disable", true);
        button.setFont(font(13, true));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(primary ? PEACH : EDGE),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        button.setContentAreaFilled(false);
        button.setOpaque(true);
        button.setFocusPainted(true);
        button.setForeground(primary ? PAPER : MAROON);
        button.setBackground(primary ? PEACH : RAIL);
        button.addActionListener(action);
        return button;
    }

    static JPanel panel(Color color) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(color);
        return panel;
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
            case OTHER -> MAUVE;
        };
    }

    static BufferedImage icon() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setColor(PEACH);
        graphics.fillRoundRect(2, 2, 60, 60, 17, 17);
        graphics.setColor(PAPER);
        graphics.setStroke(new BasicStroke(2.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D layer = new Path2D.Double();
        layer.moveTo(16, 24);
        layer.lineTo(32, 15);
        layer.lineTo(48, 24);
        layer.lineTo(32, 33);
        layer.closePath();
        layer.moveTo(16, 32);
        layer.lineTo(32, 41);
        layer.lineTo(48, 32);
        layer.moveTo(16, 40);
        layer.lineTo(32, 49);
        layer.lineTo(48, 40);
        graphics.draw(layer);
        graphics.dispose();
        return image;
    }
}
