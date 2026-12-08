package app.easyddl.windows;

import app.easyddl.core.ReleaseUpdates;
import app.easyddl.core.UpdateSession;

import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

final class WindowsUpdates implements AutoCloseable {
    private final Path data;
    private final JFrame frame;
    private final boolean packaged = PortableUpdates.packaged();
    private final String version = System.getProperty("easyddl.version", "");
    private final UpdateSession update;
    private final Consumer<UpdateSession.InstallAction> restart;
    private final BooleanSupplier canShowNotice;
    private final Runnable openSettings;
    private final Timer checks;
    private final WindowAdapter focus = new WindowAdapter() {
        @Override public void windowGainedFocus(WindowEvent event) { SwingUtilities.invokeLater(WindowsUpdates.this::showNotice); }
    };
    private JLabel message;
    private JButton primary, refresh, notes;
    private JProgressBar progress;
    WindowsUpdates(Path data, JFrame frame, Consumer<UpdateSession.InstallAction> restart,
                   BooleanSupplier canShowNotice, Runnable openSettings) {
        this.data = data;
        this.frame = frame;
        this.restart = restart;
        this.canShowNotice = canShowNotice;
        this.openSettings = openSettings;
        var kind = packaged ? ReleaseUpdates.Kind.WINDOWS_NOTIFICATIONS : ReleaseUpdates.Kind.WINDOWS_PORTABLE;
        update = new UpdateSession(UpdateSession.directory(data), kind, version, SwingUtilities::invokeLater, this::render);
        checks = new Timer(60 * 60 * 1000, event -> update.check(true));
        checks.setInitialDelay(2800);
    }

    void start() {
        if (ReleaseUpdates.validVersion(version)) {
            frame.addWindowFocusListener(focus);
            checks.start();
        }
    }

    void showNotice() {
        if (!frame.isShowing() || !frame.isFocused() || !canShowNotice.getAsBoolean()) return;
        var release = update.takeNotice(data);
        if (release == null) return;
        var message = SettingsView.status("版本 " + release.version() + " 已发布。");
        if (SettingsView.dialog(frame, "EasyDDL 有新版", message, 1, "稍后", "查看更新") == 1) openSettings.run();
    }

    JPanel settings() {
        var card = SettingsView.card("软件更新");
        message = label("", CAPTION_SIZE, MUTED, false);
        progress = new JProgressBar(0, 100);
        progress.setStringPainted(true);
        progress.getAccessibleContext().setAccessibleName("更新下载进度");
        primary = button("检查更新", true, event -> update.act((file, release) -> {
            if (packaged) {
                if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                    throw new java.io.IOException("App Installer unavailable");
                return () -> restart.accept(() -> Desktop.getDesktop().open(file.toFile()));
            }
            Path executable = PortableUpdates.prepare(data, file, release);
            return () -> restart.accept(() -> PortableUpdates.open(executable));
        }));
        refresh = quietButton("重新检查", event -> update.check(false));
        notes = quietButton("发布说明", event -> {
            try { Desktop.getDesktop().browse(update.screen().release().page()); }
            catch (java.io.IOException | UnsupportedOperationException unavailable) { message.setText("暂时无法打开发布页。"); }
        });
        var actions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        actions.add(primary);
        actions.add(refresh);
        actions.add(notes);
        add(card, message, SPACING_SMALL);
        add(card, progress, SPACING_SMALL);
        add(card, actions, 0);
        render(update.screen());
        return card;
    }

    private void render(UpdateSession.Screen state) {
        boolean found = state.release() != null;
        if (found && !state.busy()) SwingUtilities.invokeLater(this::showNotice);
        if (message == null) return;
        boolean downloading = state.phase() == UpdateSession.Phase.DOWNLOADING;
        message.setText(state.message());
        progress.setValue(state.percent());
        progress.setVisible(downloading);
        primary.setText(state.action());
        primary.setEnabled(!state.busy() && ReleaseUpdates.validVersion(version));
        refresh.setVisible(found && !state.busy());
        notes.setVisible(found && !state.busy());
    }

    @Override public void close() {
        checks.stop();
        frame.removeWindowFocusListener(focus);
        update.close();
    }
}
