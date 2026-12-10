package app.easyddl.android;

import app.easyddl.core.ReleaseUpdates;
import app.easyddl.core.UpdateSession;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import static app.easyddl.core.VisualMetrics.*;

final class AndroidUpdates implements AutoCloseable {
    private final Activity activity;
    private final UpdateSession update;
    private boolean awaitingPermission, foreground;
    private ReleaseUpdates.Release pendingInstall;
    private LinearLayout notice;
    private TextView noticeText;
    private Button installNotice, downloadNotice, muteNotice;
    private final Runnable expireNotice = this::hideNotice;
    private TextView message;
    private Button primary, refresh, notes;
    private ProgressBar progress;

    AndroidUpdates(Activity activity, Runnable considerNotice) {
        this.activity = activity;
        update = new UpdateSession(UpdatePackageProvider.directory(activity), activity.getFilesDir().toPath(), ReleaseUpdates.Kind.ANDROID,
                BuildConfig.VERSION_NAME, activity::runOnUiThread, state -> {
                    render(state);
                    if (state.release() != null && !state.busy()) considerNotice.run();
                });
    }

    void resume() {
        foreground = true;
        if (pendingInstall != null) {
            var release = pendingInstall;
            pendingInstall = null;
            try { openInstaller(release); }
            catch (RuntimeException unavailable) {
                Toast.makeText(activity, "暂时无法打开安装，可在设置中重试。", Toast.LENGTH_SHORT).show();
            }
        } else if (awaitingPermission) {
            awaitingPermission = false;
            if (activity.getPackageManager().canRequestPackageInstalls()) update.act(this::prepare);
        } else update.check(true);
    }

    void pause() {
        foreground = false;
        hideNotice();
    }

    void reopen() { update.reopen(); }

    LinearLayout settings(Paper ui) {
        var card = ui.panel(ui.colors.surface());
        ui.add(card, ui.text("软件更新", SECTION_SIZE, ui.colors.ink(), true), 0);
        message = ui.text("", CAPTION_SIZE, ui.colors.muted(), false);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(ui.colors.accent()));
        progress.setContentDescription("更新下载进度");
        primary = ui.button("检查更新", true, () -> update.act(this::prepare));
        refresh = ui.quietButton("重新检查", () -> update.check(false));
        notes = ui.quietButton("发布说明", () -> {
            if (!LinkRouter.external(activity, update.screen().release().page().toString())) {
                Toast.makeText(activity, "暂时无法打开发布页。", Toast.LENGTH_SHORT).show();
            }
        });
        ui.add(card, message, SPACING_SMALL);
        ui.add(card, progress, SPACING_SMALL);
        ui.add(card, ui.actionRow(primary, refresh, notes), SPACING_SMALL);
        render(update.screen());
        return card;
    }

    void showNotice(Paper ui) {
        if (notice != null || !(activity.findViewById(android.R.id.content) instanceof FrameLayout host)
                || host.getWidth() <= 0) return;
        if (update.takeNotice() == null) return;
        notice = ui.panel(ui.colors.surface());
        notice.setElevation(ui.dp(8));
        notice.setClickable(true);
        noticeText = ui.text("", BODY_SIZE, ui.colors.ink(), true);
        noticeText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(notice, noticeText, 0);
        installNotice = ui.button("下载并安装", true, () -> {
            restartNoticeTimer();
            update.downloadAndInstall(this::prepare);
        });
        downloadNotice = ui.quietButton("下载", () -> {
            restartNoticeTimer();
            update.download();
        });
        muteNotice = ui.quietButton("忽略", () -> {
            try {
                update.muteNotice(update.screen().release());
                hideNotice();
            } catch (IOException failure) {
                noticeText.setText("暂时无法保存提醒设置。");
            }
        });
        ui.add(notice, ui.actionRow(installNotice, downloadNotice, muteNotice), SPACING_SMALL);
        int margin = ui.dp(SPACING_MEDIUM);
        var placement = new FrameLayout.LayoutParams(Math.min(ui.dp(360), host.getWidth() - margin * 2),
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        placement.topMargin = margin;
        placement.setMarginEnd(margin);
        if (Build.VERSION.SDK_INT >= 30 && host.getRootWindowInsets() != null) {
            var insets = host.getRootWindowInsets().getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            placement.topMargin += insets.top;
            placement.setMarginEnd(margin + (host.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? insets.left : insets.right));
            placement.width = Math.min(ui.dp(360), host.getWidth() - margin * 2 - insets.left - insets.right);
        }
        host.addView(notice, placement);
        renderNotice(update.screen());
        restartNoticeTimer();
    }

    private void restartNoticeTimer() {
        if (notice == null) return;
        notice.removeCallbacks(expireNotice);
        notice.postDelayed(expireNotice, UpdateSession.NOTICE_MILLIS);
    }

    private void renderNotice(UpdateSession.Screen state) {
        if (notice == null) return;
        if (state.release() == null) {
            hideNotice();
            return;
        }
        noticeText.setText(state.phase() == UpdateSession.Phase.AVAILABLE && state.feedback().isEmpty()
                ? "EasyDDL " + state.release().version() + " 可更新" : state.message());
        installNotice.setText(state.phase() == UpdateSession.Phase.READY ? "安装更新" : "下载并安装");
        installNotice.setVisibility(state.busy() ? View.GONE : View.VISIBLE);
        downloadNotice.setVisibility(state.phase() == UpdateSession.Phase.AVAILABLE ? View.VISIBLE : View.GONE);
        muteNotice.setVisibility(state.busy() ? View.GONE : View.VISIBLE);
    }

    private void hideNotice() {
        if (notice == null) return;
        notice.removeCallbacks(expireNotice);
        if (notice.getParent() instanceof FrameLayout host) host.removeView(notice);
        notice = null;
        noticeText = null;
        installNotice = downloadNotice = muteNotice = null;
    }

    @SuppressWarnings("deprecation")
    private UpdateSession.InstallAction prepare(Path apk, ReleaseUpdates.Release release) throws IOException {
        var manager = activity.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        var candidate = manager.getPackageArchiveInfo(apk.toString(), flags);
        PackageInfo installed;
        try { installed = manager.getPackageInfo(activity.getPackageName(), flags); }
        catch (PackageManager.NameNotFoundException missing) { throw new IOException("Current app unavailable", missing); }
        if (candidate == null || !activity.getPackageName().equals(candidate.packageName)
                || !release.version().equals(candidate.versionName)
                || (Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode) <= BuildConfig.VERSION_CODE
                || signers(installed).length == 0 || !Arrays.equals(signers(candidate), signers(installed))) {
            throw new IOException("The APK does not match this installation");
        }
        return () -> openInstaller(release);
    }

    private void openInstaller(ReleaseUpdates.Release release) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!foreground) {
            pendingInstall = release;
            return;
        }
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            var settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", activity.getPackageName(), null));
            activity.startActivity(settings);
            awaitingPermission = true;
            Toast.makeText(activity, "允许 EasyDDL 安装更新后返回。", Toast.LENGTH_LONG).show();
            return;
        }
        Uri file = UpdatePackageProvider.location(activity, release.fileName());
        var install = new Intent(Intent.ACTION_VIEW).setDataAndType(file, UpdatePackageProvider.APK_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        install.setClipData(ClipData.newRawUri("EasyDDL", file));
        activity.startActivity(install);
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo app) {
        var result = Build.VERSION.SDK_INT >= 28
                ? app.signingInfo == null ? null : app.signingInfo.getApkContentsSigners()
                : app.signatures;
        return result == null ? new Signature[0] : result;
    }

    private void render(UpdateSession.Screen state) {
        renderNotice(state);
        if (message == null) return;
        boolean available = state.release() != null && !state.busy();
        message.setText(state.message());
        progress.setProgress(state.percent());
        progress.setVisibility(state.phase() == UpdateSession.Phase.DOWNLOADING ? View.VISIBLE : View.GONE);
        primary.setText(state.action());
        primary.setEnabled(!state.busy());
        refresh.setVisibility(available ? View.VISIBLE : View.GONE);
        notes.setVisibility(available ? View.VISIBLE : View.GONE);
    }

    @Override public void close() {
        update.close();
        hideNotice();
    }
}
