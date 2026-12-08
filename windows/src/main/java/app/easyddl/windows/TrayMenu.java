package app.easyddl.windows;

import java.awt.Component;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

/** The tray uses the same text rendering as the main window, including CJK font fallback. */
final class TrayMenu extends JDialog {
    TrayMenu(Point pointer, Runnable open, Runnable exit) {
        super((Frame) null, "EasyDDL", false, screenAt(pointer));
        setUndecorated(true);
        setType(Window.Type.POPUP);
        setAlwaysOnTop(true);
        var content = Theme.column(Theme.SURFACE);
        content.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.EDGE),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        var show = row("打开 EasyDDL", open);
        var quit = row("退出 EasyDDL（停止卡片和提醒）", exit);
        content.add(show);
        content.add(quit);
        setContentPane(content);
        getRootPane().registerKeyboardAction(event -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        for (int key : new int[]{KeyEvent.VK_UP, KeyEvent.VK_DOWN}) {
            getRootPane().registerKeyboardAction(event -> {
                if (show.hasFocus()) quit.requestFocusInWindow();
                else show.requestFocusInWindow();
            }, KeyStroke.getKeyStroke(key, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        }
        addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent event) { dispose(); }
        });
        pack();
        var screen = getGraphicsConfiguration();
        var bounds = screen.getBounds();
        var insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
        var usable = new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom);
        setLocation(Math.clamp(pointer.x - getWidth() / 2, usable.x, Math.max(usable.x, usable.x + usable.width - getWidth())),
                Math.clamp(pointer.y - getHeight() - 3, usable.y, Math.max(usable.y, usable.y + usable.height - getHeight())));
        setVisible(true);
        SwingUtilities.invokeLater(show::requestFocusInWindow);
    }

    private JButton row(String label, Runnable action) {
        var button = Theme.button(label, false, event -> {
            dispose();
            action.run();
        });
        button.setHorizontalAlignment(SwingConstants.LEADING);
        button.setAlignmentX(Component.LEFT_ALIGNMENT);
        button.setFont(Theme.font(14, false));
        button.setFocusPainted(true);
        button.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
        return button;
    }

    private static GraphicsConfiguration screenAt(Point pointer) {
        var screens = GraphicsEnvironment.getLocalGraphicsEnvironment();
        for (var device : screens.getScreenDevices()) {
            var config = device.getDefaultConfiguration();
            if (config.getBounds().contains(pointer)) return config;
        }
        return screens.getDefaultScreenDevice().getDefaultConfiguration();
    }
}
