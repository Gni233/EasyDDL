package app.easyddl.windows;

import app.easyddl.core.ReleaseUpdates;
import app.easyddl.core.UpdateSession;

import java.awt.Desktop;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

final class WindowsUpdates implements AutoCloseable {
    private final Path data;
    private final boolean packaged = PortableUpdates.packaged();
    private final String version = System.getProperty("easyddl.version", "");
    private final UpdateSession update;
    private final Consumer<UpdateSession.InstallAction> restart;
    private final Consumer<String> available;
    private final Timer checks;
    private JLabel message;
    private JButton primary, refresh, notes;
    private JProgressBar progress;
    private String announced;

    WindowsUpdates(Path data, Consumer<UpdateSession.InstallAction> restart, Consumer<String> available) {
        this.data = data;
        this.restart = restart;
        this.available = available;
        var kind = packaged ? ReleaseUpdates.Kind.WINDOWS_NOTIFICATIONS : ReleaseUpdates.Kind.WINDOWS_PORTABLE;
        update = new UpdateSession(UpdateSession.directory(data), kind, version, SwingUtilities::invokeLater, this::render);
        checks = new Timer(60 * 60 * 1000, event -> update.check(true));
        checks.setInitialDelay(2800);
    }

    void start() {
        if (ReleaseUpdates.validVersion(version)) checks.start();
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
        if (found && !state.busy() && !state.release().version().equals(announced)) {
            announced = state.release().version();
            available.accept("EasyDDL " + announced + " 可在设置中更新。");
        }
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
        update.close();
    }
}
