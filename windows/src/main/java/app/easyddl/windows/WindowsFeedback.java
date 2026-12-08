package app.easyddl.windows;

import app.easyddl.core.Feedback;

import java.awt.FlowLayout;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

import static app.easyddl.core.VisualMetrics.*;
import static app.easyddl.windows.Theme.*;

final class WindowsFeedback {
    private final java.net.URI endpoint = Feedback.endpoint(System.getProperty("easyddl.feedback.url", Feedback.DEFAULT_URL));
    private final Window owner;
    private final JPanel body = SettingsView.form();
    private final JTextArea message = new JTextArea(5, 38);
    private final JTextArea status = SettingsView.status(endpoint == null ? "反馈通道暂未开通。" : Feedback.IMAGE_LIMIT);
    private final JPanel files = SettingsView.form();
    private final JButton send;
    private final LinkedHashSet<Path> images = new LinkedHashSet<>();
    private UUID request;
    private String submittedText;
    private List<Path> submittedImages;
    private boolean sending;
    private boolean delivered;

    private WindowsFeedback(Window owner) {
        this.owner = owner;
        message.setLineWrap(true);
        message.setWrapStyleWord(true);
        SettingsView.styleField(message);
        var editor = new JScrollPane(message);
        editor.setBorder(null);
        styleScrollPane(editor);
        var prompt = label("描述一下你遇到的问题", CAPTION_SIZE, INK, true);
        prompt.setLabelFor(message);
        add(body, prompt, 0);
        add(body, editor, 0);
        var actions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        actions.add(quietButton("添加图片", event -> pick()));
        send = button("发送", true, event -> send());
        send.setEnabled(endpoint != null);
        actions.add(send);
        add(body, files, SPACING_SMALL);
        add(body, actions, SPACING_SMALL);
        add(body, status, SPACING_SMALL);
    }

    static void show(Window owner) {
        var feedback = new WindowsFeedback(owner);
        SettingsView.dialog(owner, "使用反馈", feedback.body, -1, "关闭");
    }

    private void pick() {
        if (sending || delivered) return;
        var picker = new JFileChooser();
        picker.setDialogTitle("添加图片");
        picker.setMultiSelectionEnabled(true);
        picker.setAcceptAllFileFilterUsed(false);
        picker.setFileFilter(new FileNameExtensionFilter("图片", "png", "jpg", "jpeg", "webp", "gif"));
        if (picker.showOpenDialog(body) != JFileChooser.APPROVE_OPTION) return;
        var combined = new LinkedHashSet<>(images);
        for (var file : picker.getSelectedFiles()) combined.add(file.toPath());
        if (combined.size() > Feedback.MAX_IMAGES) { status.setText(Feedback.IMAGE_LIMIT); return; }
        images.addAll(combined);
        renderImages();
    }

    private void renderImages() {
        files.removeAll();
        for (Path image : images) {
            var row = SettingsView.actions(SURFACE, FlowLayout.LEFT);
            row.add(label(image.getFileName().toString(), CAPTION_SIZE, INK, false));
            row.add(quietButton("移除", event -> {
                if (!sending && !delivered && images.remove(image)) renderImages();
            }));
            add(files, row, 0);
        }
        files.revalidate();
        files.repaint();
    }

    private void send() {
        String text = message.getText().trim();
        var selected = List.copyOf(images);
        if (text.isEmpty() && selected.isEmpty()) { status.setText("请填写反馈或添加图片。"); return; }
        if (text.length() > Feedback.MAX_TEXT) { status.setText("反馈文字不能超过 4000 字。"); return; }
        if (request == null || !text.equals(submittedText) || !selected.equals(submittedImages)) {
            request = UUID.randomUUID();
            submittedText = text;
            submittedImages = selected;
        }
        UUID id = request;
        sending = true;
        send.setEnabled(false);
        message.setEditable(false);
        status.setText("正在发送…");
        Thread.ofVirtual().start(() -> {
            String failure = null;
            try {
                var attachments = new ArrayList<Feedback.Image>();
                for (Path path : selected) {
                    try (var image = Files.newInputStream(path)) { attachments.add(Feedback.readImage(image)); }
                }
                Feedback.send(endpoint, id, text, attachments);
            } catch (IOException | SecurityException unavailable) {
                failure = unavailable instanceof java.net.SocketTimeoutException || unavailable instanceof java.net.UnknownHostException
                        || unavailable instanceof SecurityException ? "暂时无法发送，请检查网络或重新选择图片。" : unavailable.getMessage();
                if (failure == null) failure = "反馈暂未送达，请稍后重试。";
            }
            String error = failure;
            SwingUtilities.invokeLater(() -> {
                sending = false;
                delivered = error == null;
                if (!owner.isShowing() || !body.isShowing()) return;
                status.setText(delivered ? "反馈已送达" : error);
                send.setEnabled(!delivered);
                message.setEditable(!delivered);
            });
        });
    }
}
