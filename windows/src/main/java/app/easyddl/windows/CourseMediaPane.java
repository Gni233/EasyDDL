package app.easyddl.windows;

import app.easyddl.core.CourseMedia;
import app.easyddl.core.WorkAttachments;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

final class CourseMediaPane {
    private final Path directory;
    private int downloads;
    boolean busy() { return downloads != 0; }
    private final Consumer<String> status;
    private final java.util.concurrent.ExecutorService imageReads = Executors.newFixedThreadPool(3,
            Thread.ofVirtual().name("easyddl-course-images-", 0).factory());
    private final LinkedHashMap<String, BufferedImage> images = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, BufferedImage> entry) { return size() > 12; }
    };

    CourseMediaPane(Path directory, Consumer<String> status) {
        this.directory = directory;
        this.status = status;
    }

    JButton action(String caption, String filename, ActionListener listener) {
        var control = quietButton(caption, listener);
        control.setFont(font(CAPTION_SIZE, false));
        control.setBackground(PAPER);
        control.setBorder(BorderFactory.createEmptyBorder(6, SPACING_SMALL, 6, SPACING_SMALL));
        control.getAccessibleContext().setAccessibleDescription(filename);
        return control;
    }

    void download(JButton from, String reference, WorkAttachments.File file) {
        String preview = CourseMedia.preview(reference, file);
        String source = file.href().isEmpty() ? preview : file.href();
        if (source.isEmpty()) return;
        var chooser = new JFileChooser(Path.of(System.getProperty("user.home"), "Downloads").toFile());
        chooser.setDialogTitle("保存作业附件");
        chooser.setSelectedFile(new java.io.File(CourseMedia.filename(file.name())));
        if (chooser.showSaveDialog(from) != JFileChooser.APPROVE_OPTION) return;
        Path destination = chooser.getSelectedFile().toPath().toAbsolutePath();
        if (Files.exists(destination)) {
            status.accept("已有同名文件，请选择其他文件名。");
            return;
        }
        from.setEnabled(false);
        downloads++;
        status.accept("正在下载 " + file.name());
        Thread.ofVirtual().start(() -> {
            Path temp = null;
            Path transfer = null;
            boolean saved = false;
            try {
                temp = Files.createTempDirectory(destination.getParent(), ".easyddl-download-");
                transfer = temp.resolve("attachment");
                retrieve(file.href().isEmpty() ? "download-preview" : "download", source, transfer);
                Files.move(transfer, destination);
                saved = true;
            } catch (IOException | InterruptedException unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally {
                clean(transfer);
                clean(temp);
                boolean complete = saved;
                SwingUtilities.invokeLater(() -> {
                    downloads--;
                    from.setEnabled(true);
                    status.accept(complete ? "已下载 " + destination.getFileName() : "附件下载失败，可以重试。");
                });
            }
        });
    }

    JPanel image(WorkAttachments.Image entry, Runnable preview) {
        var frame = column(SURFACE);
        var loading = label("正在加载图片…", 12, MUTED, false);
        add(frame, loading, 0);
        var cached = images.get(entry.href());
        if (cached != null) showImage(frame, cached, entry.caption(), preview);
        else imageReads.execute(() -> {
            BufferedImage image = null;
            Path temp = null;
            try {
                temp = Files.createTempFile("easyddl-course-image-", ".tmp");
                retrieve("image", entry.href(), temp);
                try (var input = ImageIO.createImageInputStream(temp.toFile())) {
                    var readers = ImageIO.getImageReaders(input);
                    if (readers.hasNext()) {
                        var reader = readers.next();
                        try {
                            reader.setInput(input);
                            int width = reader.getWidth(0);
                            int height = reader.getHeight(0);
                            if (width > 0 && height > 0 && width <= 16_000 && height <= 16_000) {
                                var options = reader.getDefaultReadParam();
                                int stride = Math.max(1, (Math.max(width, height) + 1249) / 1250);
                                options.setSourceSubsampling(stride, stride, 0, 0);
                                image = reader.read(0, options);
                            }
                        } finally { reader.dispose(); }
                    }
                }
            } catch (IOException | InterruptedException unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally { clean(temp); }
            var decoded = image;
            SwingUtilities.invokeLater(() -> {
                if (decoded != null) images.put(entry.href(), decoded);
                if (frame.getParent() == null) return;
                if (decoded == null) {
                    frame.removeAll();
                    add(frame, button("查看图片", false, event -> preview.run()), 0);
                    frame.revalidate();
                    frame.repaint();
                } else showImage(frame, decoded, entry.caption(), preview);
            });
        });
        return frame;
    }

    private static void showImage(JPanel panel, BufferedImage image, String caption, Runnable preview) {
        panel.removeAll();
        var drawing = new JPanel() {
            @Override public Dimension getPreferredSize() {
                int offered = panel.getWidth() > 0 ? panel.getWidth() : 420;
                double scale = Math.min(1, Math.min(offered / (double) image.getWidth(), 510.0 / image.getHeight()));
                return new Dimension(offered, Math.max(1, (int) Math.round(image.getHeight() * scale)));
            }
            @Override protected void paintComponent(Graphics canvas) {
                super.paintComponent(canvas);
                var graphics = (Graphics2D) canvas.create();
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                double scale = Math.min(1, Math.min(getWidth() / (double) image.getWidth(), getHeight() / (double) image.getHeight()));
                graphics.drawImage(image, 0, 0, (int) (image.getWidth() * scale), (int) (image.getHeight() * scale), null);
                graphics.dispose();
            }
        };
        drawing.setBackground(SURFACE);
        drawing.getAccessibleContext().setAccessibleName(caption.isBlank() ? "作业图片" : caption);
        drawing.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        drawing.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) preview.run();
            }
        });
        add(panel, drawing, 0);
        if (!caption.isBlank()) add(panel, label(caption, 11, MUTED, false), 4);
        panel.revalidate();
        panel.repaint();
    }

    private void retrieve(String mode, String url, Path output) throws IOException, InterruptedException {
        var process = WindowsBridge.start("course-media", mode, directory.resolve("chaoxing-webview").toString(), url, output.toString());
        try {
            if (!process.waitFor(mode.equals("image") ? 32 : 130, java.util.concurrent.TimeUnit.SECONDS)
                    || process.exitValue() != 0 || !Files.isRegularFile(output) || Files.size(output) == 0)
                throw new IOException("Course media unavailable");
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    void close() { imageReads.shutdownNow(); }

    private static void clean(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); }
        catch (IOException unavailable) { }
    }
}
