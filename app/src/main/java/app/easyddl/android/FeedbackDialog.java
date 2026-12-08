package app.easyddl.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.easyddl.core.Feedback;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import static app.easyddl.core.VisualMetrics.*;

final class FeedbackDialog {
    static final int PICK_IMAGES = 43;
    private final Activity activity;
    private final Paper ui;
    private final EditText message;
    private final LinearLayout files;
    private final TextView status;
    private final LinkedHashMap<Uri, CourseDraftAttachments.File> images = new LinkedHashMap<>();
    private final AlertDialog dialog;
    private final java.net.URI endpoint = Feedback.endpoint(
            BuildConfig.FEEDBACK_URL.isEmpty() ? Feedback.DEFAULT_URL : BuildConfig.FEEDBACK_URL);
    private UUID request;
    private String submittedText;
    private List<Uri> submittedImages;

    FeedbackDialog(Activity activity, Paper ui, EditText message, Runnable dismissed) {
        this.activity = activity;
        this.ui = ui;
        this.message = message;
        var body = ui.panel(ui.colors.surface());
        files = new LinearLayout(activity);
        files.setOrientation(LinearLayout.VERTICAL);
        status = ui.text(endpoint == null ? "反馈通道暂未开通。" : Feedback.IMAGE_LIMIT,
                CAPTION_SIZE, ui.colors.muted(), false);
        message.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(Feedback.MAX_TEXT)});
        ui.add(body, message, 0);
        ui.add(body, ui.actionRow(ui.quietButton("添加图片", this::pick)), SPACING_SMALL);
        ui.add(body, files, SPACING_SMALL);
        ui.add(body, status, SPACING_SMALL);
        var scroll = new android.widget.ScrollView(activity);
        scroll.addView(body);
        dialog = new AlertDialog.Builder(activity).setTitle("使用反馈").setView(scroll)
                .setNegativeButton("关闭", null).setPositiveButton("发送", null).create();
        dialog.setOnDismissListener(ignored -> dismissed.run());
    }

    void show() {
        dialog.show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(endpoint != null);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> send());
    }

    void close() { dialog.dismiss(); }

    private void pick() {
        var select = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { activity.startActivityForResult(select, PICK_IMAGES); }
        catch (android.content.ActivityNotFoundException unavailable) { status.setText("系统图片选择器暂不可用。"); }
    }

    void picked(int result, Intent data) {
        if (result != Activity.RESULT_OK || data == null) return;
        var selected = CourseDraftAttachments.selected(data.getClipData(), data.getData());
        var all = new java.util.LinkedHashSet<>(images.keySet());
        all.addAll(selected);
        if (all.size() > Feedback.MAX_IMAGES) { status.setText(Feedback.IMAGE_LIMIT); return; }
        for (var file : CourseDraftAttachments.describe(activity.getContentResolver(), selected)) images.put(file.address(), file);
        renderFiles();
    }

    private void renderFiles() {
        files.removeAllViews();
        for (var file : images.values()) {
            var row = ui.row();
            var name = ui.text(file.name(), CAPTION_SIZE, ui.colors.ink(), false);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            ui.marginButton(row, ui.quietButton("移除", () -> {
                images.remove(file.address());
                renderFiles();
            }));
            ui.add(files, row, SPACING_SMALL);
        }
    }

    private void send() {
        String text = message.getText().toString().trim();
        if (text.isEmpty() && images.isEmpty()) {
            status.setText("请填写反馈或添加图片。");
            return;
        }
        var selected = List.copyOf(images.keySet());
        if (request == null || !text.equals(submittedText) || !selected.equals(submittedImages)) {
            request = UUID.randomUUID();
            submittedText = text;
            submittedImages = selected;
        }
        UUID id = request;
        var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        button.setEnabled(false);
        status.setText("正在发送…");
        new Thread(() -> {
            String failure = null;
            try {
                var attachments = new ArrayList<Feedback.Image>();
                for (Uri address : selected) {
                    try (var input = activity.getContentResolver().openInputStream(address)) {
                        attachments.add(Feedback.readImage(input));
                    }
                }
                Feedback.send(endpoint, id, text, attachments);
            } catch (IOException | SecurityException unavailable) {
                failure = unavailable instanceof java.net.SocketTimeoutException || unavailable instanceof java.net.UnknownHostException
                        || unavailable instanceof SecurityException ? "暂时无法发送，请检查网络或重新选择图片。" : unavailable.getMessage();
                if (failure == null) failure = "反馈暂未送达，请稍后重试。";
            }
            String error = failure;
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                if (error != null) {
                    status.setText(error);
                    button.setEnabled(true);
                } else {
                    dialog.dismiss();
                    android.widget.Toast.makeText(activity, "反馈已送达", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }, "easyddl-feedback").start();
    }
}
