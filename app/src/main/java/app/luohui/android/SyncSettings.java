package app.luohui.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import app.luohui.core.GitHubAuthorization;
import app.luohui.core.GitHubSync;
import app.luohui.core.GitHubSyncSession;
import app.luohui.core.SourceCoverage;

import java.net.URI;
import java.util.function.IntSupplier;

final class SyncSettings {
    private SyncSettings() {}

    static void add(Activity activity, Paper ui, LinearLayout body, AndroidSync sync, IntSupplier missingSources, Runnable openSources) {
        var state = sync.view();
        boolean repositoryAccessRequired = state.status() != null && state.status().repositoryAccessRequired();
        var card = ui.panel(Paper.SURFACE);
        ui.add(card, ui.text("跨设备同步", 17, Paper.MAROON, true), 0);
        ui.add(card, ui.text(caption(state), 13, Paper.MUTED, false), 4);
        String note = state.error();
        if (note.isEmpty() && !state.busy() && repositoryAccessRequired) note = GitHubSync.RepositoryAccessRequired.MESSAGE;
        if (!note.isEmpty()) ui.add(card, ui.text(note, 13, Paper.INK, false), 5);

        if (!state.userCode().isEmpty()) {
            var actions = ui.row();
            actions.addView(ui.button("复制验证码并前往 GitHub", true, () -> {
                copy(activity, "GitHub 验证码", state.userCode());
                browser(activity, GitHubAuthorization.VERIFY);
            }));
            ui.marginButton(actions, ui.button("取消", false, sync::cancelAuthorization));
            ui.add(card, actions, 8);
        } else if (!state.busy()) {
            if (state.status() == null) {
                ui.add(card, ui.button("重试", false, sync::restore), 7);
            } else {
                var primary = ui.row();
                switch (state.status().phase()) {
                    case SIGN_IN -> primary.addView(ui.button("连接 GitHub", true, sync::connect));
                    case INSTALL_APP -> {
                        primary.addView(ui.button("在 GitHub 安装", true, () -> openRepositoryPage(activity, sync)));
                        ui.marginButton(primary, ui.button("安装后继续", false, sync::finishSetup));
                    }
                    case FINISH_SETUP -> {
                        String action = state.status().repositoryCheckPending() ? "继续连接" : "重试连接";
                        primary.addView(ui.button(action, true, sync::finishSetup));
                        ui.marginButton(primary, ui.button("管理 GitHub 仓库授权", false, () -> openRepositoryPage(activity, sync)));
                    }
                    case RECOVERY_KEY -> primary.addView(ui.button("输入恢复密钥", true, () -> enterKey(activity, ui, sync)));
                    case CONNECTED -> {
                        if (state.keyRejected()) primary.addView(ui.button("输入恢复密钥", true, () -> enterKey(activity, ui, sync)));
                        else primary.addView(ui.button(repositoryAccessRequired ? "重试同步" : "立即同步", false, sync::syncNow));
                    }
                }
                ui.add(card, primary, 8);
                if (repositoryAccessRequired && state.status().phase() != GitHubSyncSession.Phase.FINISH_SETUP) {
                    var access = ui.row();
                    access.addView(ui.button("管理 GitHub 仓库授权", true, () -> openRepositoryPage(activity, sync)));
                    ui.add(card, access, 4);
                }
                var secondary = ui.row();
                if (state.status().hasRecoveryKey()) secondary.addView(ui.button("查看恢复密钥", false,
                        () -> sync.showKey(key -> showKey(activity, ui, key))));
                if (state.status().phase() != GitHubSyncSession.Phase.SIGN_IN) {
                    ui.marginButton(secondary, ui.button("断开本机", false, sync::disconnect));
                }
                if (secondary.getChildCount() > 0) ui.add(card, secondary, 4);
            }
        }
        if (state.status() != null && state.status().hasSynced() && !state.keyRejected()) {
            int count = missingSources.getAsInt();
            if (count > 0) ui.add(card, ui.button(SourceCoverage.recoveryLabel(count), false, openSources), 5);
        }
        ui.add(body, card, 10);
    }

    private static String caption(AndroidSync.ViewState state) {
        if (!state.userCode().isEmpty()) return "在 GitHub 输入验证码 " + state.userCode();
        if (state.busy()) return state.activity();
        if (state.status() == null) return "同步设置暂不可用";
        return switch (state.status().phase()) {
            case SIGN_IN -> state.status().hasRecoveryKey() ? "同步已断开" : "使用 GitHub 私有仓库加密同步事项";
            case INSTALL_APP -> state.status().lastSuccess() == 0 ? "GitHub 已登录 · 待安装轻松汇 App"
                    : "同步暂停 · 待重新安装轻松汇 App";
            case FINISH_SETUP -> "GitHub 已登录，等待仓库连接";
            case RECOVERY_KEY -> "输入另一台设备的恢复密钥";
            case CONNECTED -> state.status().lastSuccess() == 0 ? "已连接 · 等待首次同步" : "上次同步 · " + Reminders.date(state.status().lastSuccess());
        };
    }

    private static void enterKey(Activity activity, Paper ui, AndroidSync sync) {
        var panel = ui.column();
        panel.setPadding(ui.dp(22), 0, ui.dp(22), 0);
        var key = new EditText(activity);
        key.setHint("恢复密钥");
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setSaveEnabled(false);
        panel.addView(key);
        var dialog = new AlertDialog.Builder(activity).setTitle("输入另一台设备的恢复密钥").setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("连接", (window, which) -> sync.restoreKey(key.getText().toString())).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(window -> key.getText().clear());
        dialog.show();
    }

    private static void showKey(Activity activity, Paper ui, String key) {
        if (activity.isDestroyed() || activity.isFinishing()) return;
        var panel = ui.column();
        panel.setPadding(ui.dp(22), ui.dp(10), ui.dp(22), ui.dp(6));
        var value = ui.text(key, 16, Paper.INK, false);
        value.setTypeface(android.graphics.Typeface.MONOSPACE);
        panel.addView(value);
        var dialog = new AlertDialog.Builder(activity).setTitle("恢复密钥 · 请妥善保存").setView(panel)
                .setNegativeButton("关闭", null).setPositiveButton("复制", (window, which) -> copy(activity, "恢复密钥", key)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private static void copy(Activity activity, String label, String value) {
        var clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        var clip = ClipData.newPlainText(label, value);
        var extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
    }

    private static void openRepositoryPage(Activity activity, AndroidSync sync) {
        if (browser(activity, sync.installPage())) sync.repositoryPageOpened();
    }

    private static boolean browser(Activity activity, URI address) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address.toString())).addCategory(Intent.CATEGORY_BROWSABLE));
            return true;
        }
        catch (ActivityNotFoundException unavailable) {
            Toast.makeText(activity, "未找到浏览器 · " + address, Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
