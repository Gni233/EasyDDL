package app.easyddl.android;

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
import app.easyddl.core.GitHubAuthorization;
import app.easyddl.core.GitHubSync;
import app.easyddl.core.GitHubSyncSession;

import java.net.URI;

import static app.easyddl.core.VisualMetrics.*;

final class SyncSettings {
    static final String CARD_TAG = "cross-device-sync";

    private SyncSettings() {}

    static void add(Activity activity, Paper ui, LinearLayout body, AndroidSync sync) {
        var state = sync.view();
        boolean repositoryAccessRequired = state.status() != null && state.status().repositoryAccessRequired();
        var card = ui.panel(ui.colors.surface());
        card.setTag(CARD_TAG);
        var heading = ui.text("跨设备同步", BODY_SIZE, ui.colors.ink(), true);
        ui.heading(heading);
        ui.add(card, heading, 0);
        var status = ui.text(caption(state), CAPTION_SIZE, ui.colors.muted(), false);
        if (state.busy()) status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(card, status, 4);
        String note = state.error();
        if (note.isEmpty() && !state.busy() && repositoryAccessRequired) note = GitHubSync.RepositoryAccessRequired.MESSAGE;
        if (!note.isEmpty()) ui.add(card, ui.text(note, CAPTION_SIZE, ui.colors.ochre(), false), SPACING_SMALL);

        if (!state.userCode().isEmpty()) {
            var code = ui.text(state.userCode(), DEADLINE_TIME_SIZE, ui.colors.ink(), true);
            code.setFontFeatureSettings("tnum");
            code.setContentDescription("GitHub 验证码 " + state.userCode());
            ui.add(card, code, 4);
            var actions = ui.actionRow(ui.button("复制验证码并前往 GitHub", true, () -> {
                copy(activity, "GitHub 验证码", state.userCode());
                browser(activity, GitHubAuthorization.VERIFY);
            }), ui.quietButton("取消", sync::cancelAuthorization));
            ui.add(card, actions, SPACING_SMALL);
        } else if (!state.busy()) {
            if (state.status() == null) {
                ui.add(card, ui.actionRow(ui.button("重试", false, sync::restore)), SPACING_SMALL);
            } else {
                var primary = ui.actionRow();
                switch (state.status().phase()) {
                    case SIGN_IN -> primary.addView(ui.button("连接 GitHub", true, sync::connect));
                    case INSTALL_APP -> {
                        primary.addView(ui.button("在 GitHub 安装", true, () -> openRepositoryPage(activity, sync)));
                        primary.addView(ui.quietButton("安装后继续", sync::finishSetup));
                    }
                    case FINISH_SETUP -> {
                        String action = state.status().repositoryCheckPending() ? "继续连接" : "重试连接";
                        primary.addView(ui.button(action, true, sync::finishSetup));
                        primary.addView(ui.quietButton("管理 GitHub 仓库授权", () -> openRepositoryPage(activity, sync)));
                    }
                    case RECOVERY_KEY -> primary.addView(ui.button("输入恢复密钥", true, () -> enterKey(activity, ui, sync)));
                    case CONNECTED -> {
                        if (state.keyRejected()) primary.addView(ui.button("输入恢复密钥", true, () -> enterKey(activity, ui, sync)));
                        else primary.addView(ui.button(repositoryAccessRequired ? "重试同步" : "立即同步", false, sync::syncNow));
                    }
                }
                ui.add(card, primary, SPACING_SMALL);
                if (repositoryAccessRequired && state.status().phase() != GitHubSyncSession.Phase.FINISH_SETUP) {
                    ui.add(card, ui.actionRow(ui.button("管理 GitHub 仓库授权", true, () -> openRepositoryPage(activity, sync))), 4);
                }
                var secondary = ui.actionRow();
                if (state.status().hasRecoveryKey()) secondary.addView(ui.quietButton("查看恢复密钥",
                        () -> sync.showKey(key -> showKey(activity, ui, key))));
                if (state.status().phase() != GitHubSyncSession.Phase.SIGN_IN) {
                    secondary.addView(ui.quietButton("断开本机", sync::disconnect));
                }
                if (secondary.getChildCount() > 0) ui.add(card, secondary, 4);
            }
        }
        ui.add(body, card, SPACING_SMALL);
    }

    private static String caption(AndroidSync.ViewState state) {
        if (!state.userCode().isEmpty()) return "在 GitHub 输入验证码";
        if (state.busy()) return state.activity();
        if (state.status() == null) return "同步设置暂不可用";
        return switch (state.status().phase()) {
            case SIGN_IN -> state.status().hasRecoveryKey() ? "同步已断开" : "使用 GitHub 私有仓库加密同步已收录事项和规则";
            case INSTALL_APP -> state.status().lastSuccess() == 0 ? "GitHub 已登录 · 待安装同步应用"
                    : "同步暂停 · 待重新安装同步应用";
            case FINISH_SETUP -> "GitHub 已登录，等待仓库连接";
            case RECOVERY_KEY -> "输入另一台设备的恢复密钥";
            case CONNECTED -> state.status().lastSuccess() == 0 ? "已连接 · 等待首次同步" : "上次同步 · " + Reminders.date(state.status().lastSuccess());
        };
    }

    private static void enterKey(Activity activity, Paper ui, AndroidSync sync) {
        var panel = ui.column();
        panel.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(8));
        var key = new EditText(activity);
        key.setHint("恢复密钥");
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setSaveEnabled(false);
        ui.formField(panel, "恢复密钥", key, 0);
        var dialog = new AlertDialog.Builder(activity).setTitle("输入另一台设备的恢复密钥").setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("连接", (window, which) -> sync.restoreKey(key.getText().toString())).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(window -> key.getText().clear());
        dialog.show();
        ui.styleSettingsDialog(dialog);
    }

    private static void showKey(Activity activity, Paper ui, String key) {
        if (activity.isDestroyed() || activity.isFinishing()) return;
        var panel = ui.column();
        panel.setPadding(ui.dp(22), ui.dp(10), ui.dp(22), ui.dp(6));
        var value = ui.text(key, BODY_SIZE, ui.colors.ink(), false);
        value.setTypeface(android.graphics.Typeface.MONOSPACE);
        value.setBackground(ui.shape(ui.colors.rail(), ui.colors.rail(), BUTTON_RADIUS));
        value.setPadding(ui.dp(SPACING_MEDIUM), ui.dp(SPACING_SMALL), ui.dp(SPACING_MEDIUM), ui.dp(SPACING_SMALL));
        ui.add(panel, value, 0);
        var dialog = new AlertDialog.Builder(activity).setTitle("恢复密钥 · 请妥善保存").setView(panel)
                .setNegativeButton("关闭", null).setPositiveButton("复制", (window, which) -> copy(activity, "恢复密钥", key)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        ui.styleSettingsDialog(dialog);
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
