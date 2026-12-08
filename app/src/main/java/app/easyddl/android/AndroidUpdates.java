package app.easyddl.android;

import app.easyddl.core.ReleaseUpdates;
import app.easyddl.core.UpdateSession;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import static app.easyddl.core.VisualMetrics.*;

final class AndroidUpdates implements AutoCloseable {
    static final String CARD_TAG = "software-update-card";
    private final Activity activity;
    private final UpdateSession update;
    private boolean awaitingPermission;
    private AlertDialog notice;
    private TextView message;
    private Button primary, refresh, notes;
    private ProgressBar progress;

    AndroidUpdates(Activity activity, Runnable considerNotice) {
        this.activity = activity;
        update = new UpdateSession(UpdatePackageProvider.directory(activity), ReleaseUpdates.Kind.ANDROID,
                BuildConfig.VERSION_NAME, activity::runOnUiThread, state -> {
                    render(state);
                    if (state.release() != null && !state.busy()) considerNotice.run();
                });
    }

    void resume() {
        if (awaitingPermission) {
            awaitingPermission = false;
            if (activity.getPackageManager().canRequestPackageInstalls()) update.act(this::prepare);
        } else update.check(true);
    }

    LinearLayout settings(Paper ui) {
        var card = ui.panel(ui.colors.surface());
        card.setTag(CARD_TAG);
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

    void showNotice(Paper ui, Runnable openSettings) {
        if (notice != null) return;
        var release = update.takeNotice(activity.getFilesDir().toPath());
        if (release == null) return;
        notice = new AlertDialog.Builder(activity).setTitle("EasyDDL 有新版")
                .setMessage("版本 " + release.version() + " 已发布。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("查看更新", (dialog, choice) -> openSettings.run())
                .create();
        notice.setOnDismissListener(dialog -> notice = null);
        notice.show();
        ui.styleSettingsDialog(notice);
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
        return () -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (!manager.canRequestPackageInstalls()) {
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
        };
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo app) {
        var result = Build.VERSION.SDK_INT >= 28
                ? app.signingInfo == null ? null : app.signingInfo.getApkContentsSigners()
                : app.signatures;
        return result == null ? new Signature[0] : result;
    }

    private void render(UpdateSession.Screen state) {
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
        if (notice != null) notice.dismiss();
    }
}
