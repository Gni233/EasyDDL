package app.easyddl.windows;

import app.easyddl.core.ReleaseUpdates;
import app.easyddl.core.UpdateSession;

import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JFrame;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

final class WindowsUpdates implements AutoCloseable {
    private final Path data;
    private final JFrame frame;
    private final ReleaseUpdates.Kind kind = PortableUpdates.packaged() ? ReleaseUpdates.Kind.WINDOWS_NOTIFICATIONS
            : PortableUpdates.installedBySetup(PortableUpdates.launcher()) ? ReleaseUpdates.Kind.WINDOWS_SETUP : ReleaseUpdates.Kind.WINDOWS_PORTABLE;
    private final String version = System.getProperty("easyddl.version", "");
    private final UpdateSession update;
    private final Consumer<UpdateSession.InstallAction> restart;
    private final BooleanSupplier canShowNotice;
    private final Timer checks;
    private final Timer noticeTimeout = new Timer(UpdateSession.NOTICE_MILLIS, event -> hideNotice());
    private final ComponentAdapter resize = new ComponentAdapter() {
        @Override public void componentResized(ComponentEvent event) { positionNotice(); }
    };
    private final ComponentAdapter visibility = new ComponentAdapter() {
        @Override public void componentShown(ComponentEvent event) { update.reopen(); }
        @Override public void componentHidden(ComponentEvent event) { hideNotice(); }
    };
    private final WindowAdapter focus = new WindowAdapter() {
        @Override public void windowGainedFocus(WindowEvent event) { SwingUtilities.invokeLater(WindowsUpdates.this::showNotice); }
    };
    private JLabel message;
    private JButton primary, refresh, notes;
    private JProgressBar progress;
    private JPanel notice, noticeActions;
    private JLabel noticeText;
    private JProgressBar noticeProgress;
    private JButton installNotice, downloadNotice, muteNotice;

    WindowsUpdates(Path data, JFrame frame, Consumer<UpdateSession.InstallAction> restart,
                   BooleanSupplier canShowNotice) {
        this.data = data;
        this.frame = frame;
        this.restart = restart;
        this.canShowNotice = canShowNotice;
        update = new UpdateSession(UpdateSession.directory(data), data, kind, version, SwingUtilities::invokeLater, this::render);
        checks = new Timer(60 * 60 * 1000, event -> update.check(true));
        checks.setInitialDelay(750);
        noticeTimeout.setRepeats(false);
    }

    boolean busy() { return update.screen().busy(); }

    void start() {
        if (ReleaseUpdates.validVersion(version)) {
            frame.addWindowFocusListener(focus);
            frame.addComponentListener(visibility);
            frame.getLayeredPane().addComponentListener(resize);
            checks.start();
        }
    }

    void showNotice() {
        if (notice != null || !frame.isShowing() || !frame.isFocused() || !canShowNotice.getAsBoolean()) return;
        if (update.takeNotice() == null) return;
        notice = new JPanel(new BorderLayout(0, SPACING_SMALL)) {
            @Override protected void paintComponent(Graphics graphics) {
                paintRounded(graphics, 0, 0, getWidth(), getHeight(), CARD_RADIUS, SURFACE, EDGE);
            }
        };
        notice.setOpaque(false);
        notice.setBorder(BorderFactory.createEmptyBorder(SPACING_MEDIUM, SPACING_MEDIUM, SPACING_MEDIUM, SPACING_MEDIUM));
        noticeText = label("", BODY_SIZE, INK, true);
        notice.add(noticeText, BorderLayout.NORTH);
        noticeActions = SettingsView.actions(SURFACE, FlowLayout.LEADING);
        installNotice = button("下载并安装", true, event -> {
            noticeTimeout.restart();
            update.downloadAndInstall(this::prepare);
        });
        downloadNotice = quietButton("下载", event -> {
            noticeTimeout.restart();
            update.download();
        });
        muteNotice = quietButton("忽略", event -> {
            try {
                update.muteNotice(update.screen().release());
                hideNotice();
            } catch (IOException failure) {
                noticeText.setText("暂时无法保存提醒设置。");
                positionNotice();
            }
        });
        noticeActions.add(installNotice);
        noticeActions.add(downloadNotice);
        noticeActions.add(muteNotice);
        noticeProgress = downloadProgress();
        var controls = new JPanel(new BorderLayout());
        controls.setOpaque(false);
        controls.add(noticeActions, BorderLayout.NORTH);
        controls.add(noticeProgress, BorderLayout.CENTER);
        notice.add(controls, BorderLayout.CENTER);
        frame.getLayeredPane().add(notice, JLayeredPane.POPUP_LAYER);
        renderNotice(update.screen());
        noticeTimeout.restart();
    }

    private void renderNotice(UpdateSession.Screen state) {
        if (notice == null) return;
        if (state.release() == null) {
            hideNotice();
            return;
        }
        boolean ready = state.phase() == UpdateSession.Phase.READY;
        noticeText.setText(state.phase() == UpdateSession.Phase.AVAILABLE && state.feedback().isEmpty()
                ? "EasyDDL " + state.release().version() + " 可更新" : state.message());
        installNotice.setText(ready ? "安装更新" : "下载并安装");
        noticeActions.setVisible(!state.busy());
        downloadNotice.setVisible(state.phase() == UpdateSession.Phase.AVAILABLE);
        noticeProgress.setValue(state.percent());
        noticeProgress.setVisible(state.phase() == UpdateSession.Phase.DOWNLOADING);
        positionNotice();
    }

    private void positionNotice() {
        if (notice == null) return;
        var layer = frame.getLayeredPane();
        var preferred = notice.getPreferredSize();
        int width = Math.min(preferred.width, Math.max(0, layer.getWidth() - SPACING_MEDIUM * 2));
        notice.setBounds(layer.getWidth() - width - SPACING_MEDIUM, SPACING_MEDIUM, width, preferred.height);
        notice.revalidate();
        layer.repaint();
    }

    void hideNotice() {
        noticeTimeout.stop();
        if (notice == null) return;
        var layer = frame.getLayeredPane();
        layer.remove(notice);
        layer.repaint(notice.getBounds());
        notice = null;
        noticeText = null;
        noticeProgress = null;
        noticeActions = null;
        installNotice = downloadNotice = muteNotice = null;
    }

    private static JProgressBar downloadProgress() {
        var bar = new JProgressBar(0, 100) {
            @Override public Dimension getPreferredSize() { return new Dimension(230, 6); }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, 6); }
            @Override protected void paintComponent(Graphics g) {
                paintRounded(g, 0, 0, getWidth(), getHeight(), 3, EDGE, null);
                paintRounded(g, 0, 0, getWidth() * getPercentComplete(), getHeight(), 3, ACCENT, null);
            }
        };
        bar.setBorderPainted(false);
        bar.setOpaque(false);
        bar.getAccessibleContext().setAccessibleName("更新下载进度");
        return bar;
    }

    JPanel settings() {
        var card = SettingsView.card("软件更新");
        message = label("", CAPTION_SIZE, MUTED, false);
        progress = downloadProgress();
        primary = button("检查更新", true, event -> update.act(this::prepare));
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

    private UpdateSession.InstallAction prepare(Path file, ReleaseUpdates.Release release) throws IOException {
        if (kind == ReleaseUpdates.Kind.WINDOWS_NOTIFICATIONS) {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                throw new IOException("App Installer unavailable");
            }
            return () -> restart.accept(() -> Desktop.getDesktop().open(file.toFile()));
        }
        Path executable = kind == ReleaseUpdates.Kind.WINDOWS_SETUP ? file : PortableUpdates.prepare(data, file, release);
        return () -> restart.accept(() -> PortableUpdates.open(executable));
    }

    private void render(UpdateSession.Screen state) {
        renderNotice(state);
        boolean found = state.release() != null;
        if (found && !state.busy()) SwingUtilities.invokeLater(this::showNotice);
        if (message == null) return;
        boolean downloading = state.phase() == UpdateSession.Phase.DOWNLOADING;
        message.setText(state.message());
        progress.setValue(state.percent());
        progress.setVisible(downloading);
        primary.setText(state.action());
        primary.setVisible(!downloading);
        primary.setEnabled(!state.busy() && ReleaseUpdates.validVersion(version));
        refresh.setVisible(found && !state.busy());
        notes.setVisible(found && !state.busy());
    }

    @Override public void close() {
        checks.stop();
        frame.removeWindowFocusListener(focus);
        frame.removeComponentListener(visibility);
        frame.getLayeredPane().removeComponentListener(resize);
        hideNotice();
        update.close();
    }
}
