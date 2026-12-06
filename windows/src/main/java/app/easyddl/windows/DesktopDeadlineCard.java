package app.easyddl.windows;

import app.easyddl.core.AgendaSelection;
import app.easyddl.core.WidgetAgenda;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Canvas;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class DesktopDeadlineCard {
    static final String TITLE = "最近DDL";
    private static final int WIDTH = 314;
    private static final int CORNER_RADIUS = 10;
    private static final String FILE = "desktop-deadlines.properties";

    private final JFrame agenda;
    private final Path directory;
    private final Supplier<List<WidgetAgenda.Row>> entries;
    private final Consumer<AgendaSelection.Ref> open;
    private final Runnable changed;
    private final Timer maintenance = new Timer(5_000, event -> maintain());
    private Settings settings;
    private JFrame window;
    private Canvas nativeAnchor;
    private JPanel rows;
    private JLabel countdown;
    private JButton close;
    private final MouseAdapter closeVisibility = new MouseAdapter() {
        @Override public void mouseEntered(MouseEvent event) {
            if (window != null) close.setVisible(true);
        }

        @Override public void mouseExited(MouseEvent event) {
            if (window != null && !window.getBounds().contains(event.getLocationOnScreen())) close.setVisible(false);
        }
    };
    private List<WidgetAgenda.Row> shown;
    private List<DesktopCardPlacement.Screen> screens = List.of();
    private boolean dragging;
    private boolean attached;
    private String problem = "";

    DesktopDeadlineCard(JFrame agenda, Path directory, Supplier<List<WidgetAgenda.Row>> entries,
                        Consumer<AgendaSelection.Ref> open, Runnable changed) {
        this.agenda = agenda;
        this.directory = directory;
        this.entries = entries;
        this.open = open;
        this.changed = changed;
        this.settings = Settings.read(directory.resolve(FILE));
    }

    boolean enabled() { return settings.enabled(); }
    boolean pin() { return settings.pin(); }

    String message() {
        if (!problem.isEmpty()) return problem;
        if (!enabled() || !pin()) return "";
        return attached ? "已关联 Windows 桌面" : "当前桌面无法固定，卡片可继续使用";
    }

    void toggle() {
        var next = new Settings(!enabled(), pin(), settings.anchor());
        if (!save(next)) {
            settings = next;
            problem = enabled() ? "卡片仅本次显示，无法保存设置" : "卡片已关闭，无法保存设置";
        }
        if (enabled()) start();
        else stop();
        changed.run();
    }

    void pin(boolean pin) {
        if (pin == pin() || !save(new Settings(enabled(), pin, settings.anchor()))) return;
        if (window != null) updateAttachment();
        changed.run();
    }

    void start() {
        if (!enabled() || window != null) return;
        build();
        maintain();
        maintenance.start();
    }

    void stop() {
        maintenance.stop();
        disposeCard();
    }

    private void disposeCard() {
        var previous = window;
        window = null;
        dragging = false;
        if (previous != null && (pin() || attached)) AssignmentHost.releaseDesktopOwner(nativeAnchor);
        attached = false;
        if (previous != null) previous.dispose();
    }

    void refresh() {
        if (window == null) return;
        var current = entries.get();
        String remaining = WidgetAgenda.countdown(current, System.currentTimeMillis(), ZoneId.systemDefault());
        if (!remaining.equals(countdown.getText())) countdown.setText(remaining);
        countdown.setVisible(!remaining.isEmpty());
        if (current.equals(shown)) return;
        var focused = window.getFocusOwner();
        Object ref = focused instanceof JButton button ? button.getClientProperty("agenda.ref") : null;
        rows.removeAll();
        if (current.isEmpty()) {
            var empty = Theme.button("打开事项", false, event -> open.accept(null));
            empty.getAccessibleContext().setAccessibleDescription("暂无即将截止的事项");
            var caption = Theme.label("暂无即将截止的事项", 13, Theme.MUTED, false);
            caption.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 0));
            rows.add(caption);
            rows.add(empty);
        }
        for (var entry : current) {
            JButton button = entryButton(entry);
            rows.add(button);
            if (Objects.equals(ref, entry.ref())) button.requestFocusInWindow();
        }
        for (var row : rows.getComponents()) trackHover(row);
        shown = current;
        window.setSize(WIDTH, current.isEmpty() ? 108 : 48 + 38 * current.size());
        if (window.getBackground().getAlpha() == 255 && window.getGraphicsConfiguration().getDevice()
                .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT)) {
            int arc = CORNER_RADIUS * 2;
            window.setShape(new RoundRectangle2D.Double(0, 0, window.getWidth(), window.getHeight(), arc, arc));
        }
        if (window.isVisible() && !dragging) place(activeScreens());
        rows.revalidate();
        rows.repaint();
    }

    private void build() {
        JFrame card = new JFrame(TITLE);
        window = card;
        card.setName("desktop-deadline-card");
        card.setUndecorated(true);
        card.setType(Window.Type.UTILITY);
        boolean alpha = card.getGraphicsConfiguration().getDevice()
                .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT);
        if (alpha) card.setBackground(new java.awt.Color(0, 0, 0, 0));
        card.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        card.setAutoRequestFocus(false);
        card.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { if (window == card) toggle(); }
        });
        var surface = new JPanel(new BorderLayout(0, 4)) {
            @Override protected void paintComponent(Graphics canvas) {
                Theme.paintRounded(canvas, 0, 0, getWidth(), getHeight(),
                        alpha || card.getShape() != null ? CORNER_RADIUS : 0, Theme.SURFACE, Theme.EDGE);
            }
        };
        surface.setOpaque(!alpha);
        surface.setBorder(BorderFactory.createEmptyBorder(10, 11, 8, 11));

        var header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        var heading = new JPanel();
        heading.setOpaque(false);
        heading.setLayout(new BoxLayout(heading, BoxLayout.X_AXIS));
        heading.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        var title = Theme.label(TITLE, 15, Theme.INK, true);
        countdown = Theme.label("", 12, Theme.MUTED, false);
        heading.add(title);
        heading.add(Box.createHorizontalStrut(9));
        heading.add(countdown);
        header.add(heading, BorderLayout.CENTER);

        close = Theme.quietButton("×", event -> toggle());
        close.setFont(Theme.font(16, false));
        close.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        close.setRequestFocusEnabled(false);
        close.getAccessibleContext().setAccessibleName("关闭最近DDL");
        close.setToolTipText("关闭卡片");
        var closeSlot = new JPanel(new BorderLayout());
        closeSlot.setOpaque(false);
        closeSlot.setPreferredSize(close.getPreferredSize());
        closeSlot.add(close);
        close.setVisible(false);
        header.add(closeSlot, BorderLayout.EAST);
        addDragTo(card, header, heading, title, countdown);
        surface.add(header, BorderLayout.NORTH);

        rows = new JPanel(new GridLayout(0, 1, 0, 2)) {
            @Override protected void paintComponent(Graphics canvas) {
                super.paintComponent(canvas);
                if (shown == null || shown.size() < 2) return;
                canvas.setColor(Theme.CARD_DIVIDER);
                for (int index = 1; index < getComponentCount(); index++) {
                    int y = getComponent(index).getY() - 1;
                    canvas.drawLine(8, y, getWidth() - 9, y);
                }
            }
        };
        rows.setOpaque(false);
        surface.add(rows, BorderLayout.CENTER);

        // The one-pixel native peer lets the existing JAWT bridge identify only this card's HWND.
        nativeAnchor = new Canvas() {
            @Override public void paint(Graphics canvas) {
                canvas.setColor(Theme.SURFACE);
                canvas.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        nativeAnchor.setBackground(Theme.SURFACE);
        nativeAnchor.setFocusable(false);
        nativeAnchor.setPreferredSize(new Dimension(1, 1));
        var anchorSlot = new JPanel(new BorderLayout());
        anchorSlot.setOpaque(false);
        anchorSlot.add(nativeAnchor, BorderLayout.WEST);
        surface.add(anchorSlot, BorderLayout.SOUTH);
        card.setContentPane(surface);
        trackHover(surface);
        shown = null;
        refresh();
        var available = activeScreens();
        place(available);
        screens = available;
        card.setVisible(true);
    }

    private JButton entryButton(WidgetAgenda.Row entry) {
        var button = Theme.quietButton("", event -> open.accept(entry.ref()));
        button.setLayout(new BorderLayout(7, 0));
        button.setBorder(BorderFactory.createEmptyBorder(4, 9, 4, 9));
        button.putClientProperty("agenda.ref", entry.ref());
        var title = Theme.label("", 13, Theme.INK, false);
        title.setText(entry.title());
        button.add(title, BorderLayout.CENTER);
        button.add(Theme.label(entry.deadlineLabel(), 11, entry.urgent() ? Theme.ACCENT_TEXT : Theme.MUTED, false), BorderLayout.EAST);
        button.getAccessibleContext().setAccessibleName(entry.title() + "，" + entry.deadlineLabel());
        return button;
    }

    private void trackHover(Component component) {
        component.addMouseListener(closeVisibility);
        if (component instanceof Container group) {
            for (var child : group.getComponents()) trackHover(child);
        }
    }

    private void addDragTo(JFrame card, Component... handles) {
        var drag = new MouseAdapter() {
            private Point start;
            private Point previousLocation;

            @Override public void mousePressed(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event)) return;
                start = SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), card);
                previousLocation = card.getLocation();
                dragging = true;
            }

            @Override public void mouseDragged(MouseEvent event) {
                if (start != null) card.setLocation(event.getXOnScreen() - start.x, event.getYOnScreen() - start.y);
            }

            @Override public void mouseReleased(MouseEvent event) {
                if (start == null) return;
                start = null;
                dragging = false;
                if (card.getLocation().equals(previousLocation)) return;
                var available = activeScreens();
                var anchor = DesktopCardPlacement.capture(card.getBounds(), available);
                if (!anchor.equals(settings.anchor())) {
                    var next = new Settings(enabled(), pin(), anchor);
                    if (!save(next)) settings = next;  // Keep the current position even when persistence fails.
                }
                place(available);
                screens = available;
            }
        };
        for (var handle : handles) {
            handle.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
            handle.addMouseListener(drag);
            handle.addMouseMotionListener(drag);
        }
    }

    private void maintain() {
        if (window == null) return;
        if (!window.isDisplayable()) { disposeCard(); build(); }
        var available = activeScreens();
        if (!dragging && !available.equals(screens)) {
            place(available);
            screens = available;
        }
        if (!dragging && (pin() || attached)) updateAttachment();
        refresh();
    }

    private void updateAttachment() {
        var result = AssignmentHost.desktopOwner(nativeAnchor, pin());
        if (result == AssignmentHost.DesktopOwner.PEER_LOST) {
            disposeCard();
            build();
            changed.run();
            return;
        }
        boolean active = result == AssignmentHost.DesktopOwner.ATTACHED;
        if (active != attached) {
            attached = active;
            changed.run();
        }
    }

    private void place(List<DesktopCardPlacement.Screen> available) {
        var defaultScreen = agenda.getGraphicsConfiguration().getDevice().getIDstring();
        window.setLocation(DesktopCardPlacement.restore(settings.anchor(), available, defaultScreen, window.getSize()));
    }

    private static List<DesktopCardPlacement.Screen> activeScreens() {
        return Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()).map(device -> {
            var config = device.getDefaultConfiguration();
            var bounds = config.getBounds();
            var insets = Toolkit.getDefaultToolkit().getScreenInsets(config);
            return new DesktopCardPlacement.Screen(device.getIDstring(), new Rectangle(bounds.x + insets.left,
                    bounds.y + insets.top, Math.max(1, bounds.width - insets.left - insets.right),
                    Math.max(1, bounds.height - insets.top - insets.bottom)));
        }).toList();
    }

    private boolean save(Settings next) {
        try {
            next.save(directory);
            settings = next;
            problem = "";
            return true;
        } catch (IOException failure) {
            problem = "无法保存桌面卡片设置";
            changed.run();
            return false;
        }
    }

    private record Settings(boolean enabled, boolean pin, DesktopCardPlacement.Anchor anchor) {
        static Settings read(Path path) {
            var values = new Properties();
            try (var input = Files.newInputStream(path)) { values.load(input); }
            catch (IOException | IllegalArgumentException invalid) { return new Settings(false, false, null); }
            DesktopCardPlacement.Anchor anchor = null;
            try {
                if (values.containsKey("screen")) {
                    anchor = new DesktopCardPlacement.Anchor(values.getProperty("screen"),
                            Double.parseDouble(values.getProperty("x", "")), Double.parseDouble(values.getProperty("y", "")));
                }
            } catch (IllegalArgumentException invalid) { /* Ignore only the unusable screen position. */ }
            return new Settings(Boolean.parseBoolean(values.getProperty("enabled")),
                    Boolean.parseBoolean(values.getProperty("pin")), anchor);
        }

        void save(Path directory) throws IOException {
            Files.createDirectories(directory);
            var target = directory.resolve(FILE);
            var temporary = Files.createTempFile(directory, "desktop-deadlines-", ".tmp");
            try {
                var values = new Properties();
                values.setProperty("enabled", Boolean.toString(enabled));
                values.setProperty("pin", Boolean.toString(pin));
                if (anchor != null) {
                    values.setProperty("screen", anchor.screen());
                    values.setProperty("x", Double.toString(anchor.x()));
                    values.setProperty("y", Double.toString(anchor.y()));
                }
                try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
                try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException unavailable) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
