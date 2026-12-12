package app.easyddl.windows;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.util.EnumMap;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.text.JTextComponent;

import static app.easyddl.core.VisualMetrics.*;
import static app.easyddl.windows.Theme.*;

final class SettingsView extends JPanel {
    enum Group {
        GENERAL("通用"), SOURCES("来源"), RULES("规则"), SERVICES("模型与同步");

        final String title;
        Group(String title) { this.title = title; }
    }

    private final EnumMap<Group, JPanel> sections = new EnumMap<>(Group.class);
    private final EnumMap<Group, JButton> tabs = new EnumMap<>(Group.class);
    private final JScrollPane scroll;
    private final Consumer<Group> remember;
    private boolean jumping;
    private long requestedJump;

    SettingsView(Consumer<Group> remember) {
        super(new BorderLayout());
        this.remember = remember;
        setBackground(PAPER);
        var toolbar = row(SURFACE, FlowLayout.LEFT);
        toolbar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(SPACING_SMALL, SPACING_MEDIUM, SPACING_SMALL, SPACING_MEDIUM)));
        toolbar.getAccessibleContext().setAccessibleName("设置分区");
        var body = column(PAPER);
        body.setBorder(BorderFactory.createEmptyBorder(SPACING_LARGE, 20, 28, 20));
        for (var group : Group.values()) {
            var tab = quietButton(group.title, event -> show(group));
            toolbar.add(tab);
            tabs.put(group, tab);
            var section = column(PAPER);
            Theme.add(section, label(group.title, BODY_SIZE, INK, true), SPACING_MEDIUM);
            Theme.add(body, section, SPACING_LARGE);
            sections.put(group, section);
        }
        var reader = new Reader(PAPER);
        reader.add(body);
        scroll = new JScrollPane(reader);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(PAPER);
        styleScrollPane(scroll);
        installWheelNavigation(scroll, false);
        scroll.getViewport().addChangeListener(event -> followReader());
        add(toolbar, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        mark(Group.GENERAL);
    }

    JPanel group(Group group) { return sections.get(group); }

    void show(Group group) {
        long requested = ++requestedJump;
        mark(group);
        SwingUtilities.invokeLater(() -> {
            if (requested != requestedJump) return;
            jumping = true;
            try {
                int y = top(group);
                int bottom = scroll.getViewport().getViewSize().height - scroll.getViewport().getExtentSize().height;
                scroll.getViewport().setViewPosition(new Point(0, Math.max(0, Math.min(y, bottom))));
            } finally {
                jumping = false;
            }
        });
    }

    private int top(Group group) {
        var section = sections.get(group);
        return SwingUtilities.convertPoint(section, 0, 0, scroll.getViewport().getView()).y - SPACING_LARGE;
    }

    private void followReader() {
        if (jumping || scroll.getViewport().getViewSize().height <= 0) return;
        int top = scroll.getViewport().getViewPosition().y;
        Group visible = Group.GENERAL;
        for (var group : Group.values()) {
            if (top(group) <= top + SPACING_LARGE) visible = group;
        }
        int bottom = scroll.getViewport().getViewSize().height - scroll.getViewport().getExtentSize().height;
        mark(bottom > 0 && top >= bottom ? Group.SERVICES : visible);
    }

    private void mark(Group active) {
        for (var entry : tabs.entrySet()) {
            var control = entry.getValue();
            boolean selected = entry.getKey() == active;
            control.setSelected(selected);
            control.setBackground(selected ? SELECTED : SURFACE);
            control.setForeground(selected ? INK : MUTED);
        }
        remember.accept(active);
    }

    static JPanel card(String title) {
        var card = new JPanel() {
            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }

            @Override protected void paintComponent(Graphics canvas) {
                rounded(canvas, getWidth(), getHeight(), CARD_RADIUS, SURFACE, EDGE);
            }
        };
        card.setLayout(new javax.swing.BoxLayout(card, javax.swing.BoxLayout.Y_AXIS));
        card.setOpaque(false);
        card.setBorder(BorderFactory.createEmptyBorder(SPACING_MEDIUM, SPACING_LARGE, SPACING_MEDIUM, SPACING_LARGE));
        Theme.add(card, label(title, SECTION_SIZE, INK, true), SPACING_MEDIUM);
        return card;
    }

    static JPanel actions(Color surface, int align) {
        var flow = new FlowLayout(align, SPACING_SMALL, SPACING_SMALL / 2) {
            @Override public Dimension preferredLayoutSize(Container target) {
                Dimension natural = super.preferredLayoutSize(target);
                var insets = target.getInsets();
                int width = target.getWidth();
                if (width <= 0 || natural.width <= width) return natural;
                int available = width - insets.left - insets.right - 2 * getHgap();
                int rowWidth = 0, rowHeight = 0, height = insets.top + insets.bottom + getVgap();
                for (var child : target.getComponents()) {
                    if (!child.isVisible()) continue;
                    var size = child.getPreferredSize();
                    if (rowWidth + size.width > available && rowWidth > 0) {
                        height += rowHeight + getVgap();
                        rowWidth = 0;
                        rowHeight = 0;
                    }
                    rowWidth += size.width + getHgap();
                    rowHeight = Math.max(rowHeight, size.height);
                }
                return new Dimension(width, height + rowHeight + getVgap());
            }
        };
        var panel = new JPanel(flow) {
            @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        panel.setBackground(surface);
        panel.setOpaque(false);
        panel.addComponentListener(new ComponentAdapter() {
            private int width;
            @Override public void componentResized(ComponentEvent event) {
                if (width == panel.getWidth()) return;
                width = panel.getWidth();
                panel.revalidate();
            }
        });
        return panel;
    }

    static JPanel form() { return column(SURFACE); }

    static JTextArea prompt(String value) {
        var text = status(value);
        text.setFont(font(BODY_SIZE, false));
        text.setForeground(BODY);
        text.setFocusable(false);
        return text;
    }

    static JTextArea status(String value) {
        var text = new JTextArea(value) {
            @Override public Dimension getPreferredSize() {
                int width = getWidth() > 0 ? getWidth() : 320;
                if (getDocument().getLength() == 0) return new Dimension(width, 0);
                var lines = getUI().getRootView(this);
                lines.setSize(width, Short.MAX_VALUE);
                return new Dimension(width, (int) Math.ceil(lines.getPreferredSpan(javax.swing.text.View.Y_AXIS)) + 2);
            }
            @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        text.setBackground(SURFACE);
        text.setForeground(MUTED);
        text.setFont(font(CAPTION_SIZE, false));
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setBorder(null);
        if (text.getCaret() instanceof javax.swing.text.DefaultCaret caret) {
            caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        }
        text.addComponentListener(new ComponentAdapter() {
            private int width;
            @Override public void componentResized(ComponentEvent event) {
                if (width == text.getWidth()) return;
                width = text.getWidth();
                text.revalidate();
            }
        });
        return text;
    }

    static void addField(JPanel form, String name, JTextComponent input) {
        var heading = label(name, CAPTION_SIZE, INK, true);
        heading.setLabelFor(input);
        Theme.add(form, heading, SPACING_SMALL / 2);
        Theme.add(form, input, SPACING_MEDIUM);
        styleField(input);
    }

    static void styleField(JTextComponent field) {
        field.setFont(font(BODY_SIZE, false));
        field.setOpaque(false);
        field.setForeground(INK);
        field.setCaretColor(INK);
        field.setBorder(fieldBorder(SPACING_SMALL, SPACING_MEDIUM));
        repaintOnFocus(field);
    }

    static void styleCombo(JComboBox<?> choices) {
        choices.setUI(new BasicComboBoxUI() {
            @Override public void paintCurrentValueBackground(Graphics canvas, java.awt.Rectangle bounds, boolean focused) {}

            @Override protected JButton createArrowButton() {
                var arrow = new JButton() {
                    @Override protected void paintComponent(Graphics canvas) {
                        var g = (Graphics2D) canvas.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        int x = getWidth() / 2, y = getHeight() / 2;
                        g.setColor(MUTED);
                        g.setStroke(new java.awt.BasicStroke(1.5f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                        g.drawPolyline(new int[]{x - 3, x, x + 3}, new int[]{y - 1, y + 2, y - 1}, 3);
                        g.dispose();
                    }
                };
                arrow.setPreferredSize(new Dimension(18, 0));
                arrow.setOpaque(false);
                arrow.setBorder(BorderFactory.createEmptyBorder());
                arrow.setContentAreaFilled(false);
                arrow.setFocusable(false);
                return arrow;
            }
        });
        choices.setFont(font(CAPTION_SIZE, false));
        var renderer = new DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        choices.setRenderer(renderer);
        choices.setOpaque(false);
        choices.setBackground(SURFACE);
        choices.setBorder(fieldBorder(6, SPACING_SMALL));
        repaintOnFocus(choices);
    }

    private static javax.swing.border.Border fieldBorder(int vertical, int horizontal) {
        return new javax.swing.border.AbstractBorder() {
            @Override public java.awt.Insets getBorderInsets(Component owner, java.awt.Insets insets) {
                insets.set(vertical, horizontal, vertical, horizontal);
                return insets;
            }
            @Override public void paintBorder(Component owner, Graphics canvas, int x, int y, int width, int height) {
                var g = (Graphics2D) canvas.create();
                g.translate(x, y);
                rounded(g, width, height, BUTTON_RADIUS, null, owner.hasFocus() ? MUTED : EDGE);
                g.dispose();
            }
        };
    }

    private static void repaintOnFocus(JComponent field) {
        field.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { field.repaint(); }
            @Override public void focusLost(FocusEvent event) { field.repaint(); }
        });
    }

    static int dialog(Window owner, String title, JComponent body, int primary, String... labels) {
        return dialog(owner, title, body, primary, button -> {}, labels);
    }

    static int dialog(Window owner, String title, JComponent body, int primary, Consumer<JButton> preparePrimary,
                      String... labels) {
        var dialog = new JDialog(owner, title, java.awt.Dialog.ModalityType.DOCUMENT_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var page = new JPanel(new BorderLayout());
        page.setBackground(SURFACE);
        var content = new Reader(SURFACE);
        content.setBorder(BorderFactory.createEmptyBorder(SPACING_LARGE, 20, SPACING_MEDIUM, 20));
        content.add(body);
        var scroll = new JScrollPane(content);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(SURFACE);
        styleScrollPane(scroll);
        page.add(scroll);
        int[] result = {-1};
        var footer = actions(SURFACE, FlowLayout.RIGHT);
        footer.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, EDGE),
                BorderFactory.createEmptyBorder(SPACING_SMALL, SPACING_MEDIUM, SPACING_SMALL, SPACING_MEDIUM)));
        for (int i = 0; i < labels.length; i++) {
            int choice = i;
            var control = button(labels[i], i == primary, event -> {
                result[0] = choice;
                dialog.dispose();
            });
            footer.add(control);
            if (i == primary) {
                dialog.getRootPane().setDefaultButton(control);
                preparePrimary.accept(control);
            }
        }
        page.add(footer, BorderLayout.SOUTH);
        dialog.setContentPane(page);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        var screen = owner == null ? dialog.getGraphicsConfiguration().getBounds() : owner.getGraphicsConfiguration().getBounds();
        dialog.setMinimumSize(new Dimension(Math.min(400, screen.width - 40), 180));
        dialog.setSize(Math.min(Math.clamp(dialog.getWidth(), 420, 625), screen.width - 40),
                Math.min(dialog.getHeight(), screen.height - 80));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    private static void rounded(Graphics canvas, int width, int height, int radius, Color fill, Color edge) {
        Theme.paintRounded(canvas, 0, 0, width, height, radius, fill, edge);
    }

    private static final class Reader extends JPanel implements Scrollable {
        Reader(Color color) { super(new BorderLayout()); setBackground(color); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(java.awt.Rectangle area, int direction, int sign) { return 18; }
        @Override public int getScrollableBlockIncrement(java.awt.Rectangle area, int direction, int sign) { return Math.max(18, area.height - 18); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
