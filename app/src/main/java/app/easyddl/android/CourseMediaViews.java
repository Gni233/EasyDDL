package app.easyddl.android;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;
import app.easyddl.core.CourseMedia;
import app.easyddl.core.WorkAttachments;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.concurrent.Executors;

import static app.easyddl.core.VisualMetrics.SUPPORTING_TEXT_SIZE;

final class CourseMediaViews {
    static final int SAVE_DOCUMENT = 32;
    private final Activity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService reads = Executors.newFixedThreadPool(3);
    private final LinkedHashMap<String, Bitmap> images = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> entry) { return size() > 10; }
    };
    private WebView downloader;
    private WebView preview;
    private Button previewCloseControl;
    private long previewGeneration;
    private Runnable previewClosed;
    private Pending pending;
    private boolean resolving;
    private boolean closed;

    private record Pending(String reference, WorkAttachments.File file) {}

    CourseMediaViews(Activity host) { this.host = host; }

    void download(String reference, WorkAttachments.File file) {
        if (pending != null || resolving) return;
        var request = new Pending(reference, file);
        if (Build.VERSION.SDK_INT >= 29) {
            resolve(request, null);
            return;
        }
        pending = request;
        var save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, CourseMedia.filename(file.name()));
        try { host.startActivityForResult(save, SAVE_DOCUMENT); }
        catch (android.content.ActivityNotFoundException unavailable) {
            pending = null;
            report("无法选择附件保存位置。");
        }
    }

    void saveResult(int result, Intent data) {
        var request = pending;
        pending = null;
        if (request != null && result == Activity.RESULT_OK && data != null && data.getData() != null) {
            resolve(request, data.getData());
        }
    }

    private void resolve(Pending request, Uri destination) {
        if (closed) return;
        resolving = true;
        report("正在下载 " + request.file().name());
        if (!request.file().href().isEmpty()) {
            save(request, destination, request.file().href());
            return;
        }
        String reference = CourseMedia.preview(request.reference(), request.file());
        if (reference.isEmpty()) { failed(); return; }
        var view = configureWeb(new WebView(host));
        downloader = view;
        view.setDownloadListener((address, agent, disposition, type, length) -> {
            if (downloader != view) return;
            String source = CourseMedia.address(address);
            releaseDownloadView();
            if (source.isEmpty() || length > CourseMedia.MAX_DOWNLOAD) failed();
            else save(request, destination, source);
        });
        view.setWebViewClient(new WebViewClient() {
            private boolean clicked;

            @Override public boolean shouldOverrideUrlLoading(WebView current, WebResourceRequest nav) {
                return route(current, nav);
            }

            @Override public void onPageFinished(WebView current, String url) {
                if (downloader == view && !clicked && reference.equals(url)) {
                    clicked = true;
                    clickDownload(view, reference, 0);
                }
            }
        });
        view.loadUrl(reference);
        main.postDelayed(() -> { if (downloader == view) failed(); }, 18_000);
    }

    private void clickDownload(WebView view, String address, int pass) {
        if (downloader != view || !address.equals(view.getUrl())) return;
        String script = "(function(){const a=document.querySelector('a.btnDown[href]');if(!a)return false;"
                + "a.removeAttribute('target');a.click();return true;})()";
        view.evaluateJavascript(script, result -> {
            if (downloader != view) return;
            if (!"true".equals(result) && pass < 7) main.postDelayed(() -> clickDownload(view, address, pass + 1), 350);
        });
    }

    private void save(Pending request, Uri document, String source) {
        reads.execute(() -> {
            var resolver = host.getContentResolver();
            Uri target = document;
            boolean created = document == null && Build.VERSION.SDK_INT >= 29;
            boolean saved = false;
            try {
                if (created) {
                    var values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, CourseMedia.filename(request.file().name()));
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                }
                if (target == null) throw new IOException("No destination");
                try (var output = resolver.openOutputStream(target, "w")) {
                    if (output == null) throw new IOException("Download cannot be saved");
                    String previewAddress = CourseMedia.preview(request.reference(), request.file());
                    CourseMedia.transfer(source, previewAddress.isEmpty() ? request.reference() : previewAddress,
                            CookieManager.getInstance()::getCookie, output, CourseMedia.MAX_DOWNLOAD, false);
                }
                if (created) {
                    var published = new ContentValues();
                    published.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    if (resolver.update(target, published, null, null) != 1) throw new IOException("Download cannot be published");
                }
                saved = true;
            } catch (IOException | RuntimeException unavailable) {
                if (created && target != null) {
                    try { resolver.delete(target, null, null); }
                    catch (RuntimeException ignored) { }
                }
            }
            boolean complete = saved;
            main.post(() -> {
                resolving = false;
                report(complete ? "已下载 " + request.file().name() : "附件下载失败，可以重试。");
            });
        });
    }

    void addImage(Paper ui, LinearLayout body, WorkAttachments.Image image, String reference) {
        var picture = new ImageView(host);
        picture.setAdjustViewBounds(true);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        picture.setMaxHeight(ui.dp(510));
        picture.setContentDescription(image.caption().isBlank() ? "作业图片" : image.caption());
        var section = ui.column();
        ui.add(body, section, 7);
        var cached = images.get(image.href());
        if (cached != null) {
            showImage(ui, section, picture, cached, image);
            return;
        }
        ui.add(section, ui.text("正在加载图片…", 12, ui.colors.muted(), false), 0);
        reads.execute(() -> {
            Bitmap bitmap = null;
            try (var data = new ByteArrayOutputStream()) {
                CourseMedia.transfer(image.href(), reference, CookieManager.getInstance()::getCookie, data, CourseMedia.MAX_IMAGE, true);
                byte[] bytes = data.toByteArray();
                var options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (options.outWidth > 0 && options.outHeight > 0 && options.outWidth <= 16_000 && options.outHeight <= 16_000) {
                    options.inJustDecodeBounds = false;
                    options.inSampleSize = Math.max(1, (Math.max(options.outWidth, options.outHeight) + 1249) / 1250);
                    bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                }
            } catch (IOException | RuntimeException unavailable) { }
            var loaded = bitmap;
            main.post(() -> {
                if (closed) return;
                if (loaded == null) {
                    section.removeAllViews();
                    var button = ui.button("查看图片", false, () -> {});
                    setPreviewLabel(button, "查看图片", image.caption());
                    button.setOnClickListener(view -> togglePreview(ui, section, button, image.href(), "查看图片", image.caption()));
                    ui.add(section, button, 0);
                } else {
                    images.put(image.href(), loaded);
                    showImage(ui, section, picture, loaded, image);
                }
            });
        });
    }

    private void showImage(Paper ui, LinearLayout section, ImageView picture, Bitmap bitmap, WorkAttachments.Image image) {
        section.removeAllViews();
        picture.setImageBitmap(bitmap);
        ui.add(section, picture, 0);
        if (!image.caption().isBlank()) {
            ui.add(section, ui.text(image.caption(), SUPPORTING_TEXT_SIZE, ui.colors.muted(), false), 4);
        }
    }

    void togglePreview(Paper ui, LinearLayout container, Button control, String address, String label, String subject) {
        if (closed || address.isEmpty()) return;
        if (preview != null && preview.getParent() == container) {
            onPreviewEvent(preview, CoursePreviewFeedback.Event.CLOSE, true, control, subject);
            return;
        }
        closePreview();
        var view = configureWeb(new PreviewWebView(host));
        preview = view;
        previewGeneration++;
        var footer = ui.quietButton("关闭预览，返回正文",
                () -> onPreviewEvent(view, CoursePreviewFeedback.Event.CLOSE, true, control, subject));
        previewCloseControl = footer;
        previewClosed = () -> {
            container.removeView(footer);
            setPreviewLabel(control, label, subject);
        };
        control.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        setPreviewLabel(control, "收起预览", subject);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView current, WebResourceRequest nav) {
                return route(current, nav);
            }

            @Override public void onReceivedError(WebView current, WebResourceRequest request,
                                                  android.webkit.WebResourceError error) {
                onPreviewEvent(current, CoursePreviewFeedback.Event.FRAME_ERROR, request.isForMainFrame(), control, subject);
            }

            @Override public void onReceivedHttpError(WebView current, WebResourceRequest request,
                                                      android.webkit.WebResourceResponse error) {
                onPreviewEvent(current, CoursePreviewFeedback.Event.FRAME_ERROR, request.isForMainFrame(), control, subject);
            }

            @Override public boolean onRenderProcessGone(WebView current, RenderProcessGoneDetail detail) {
                onPreviewEvent(current, CoursePreviewFeedback.Event.RENDERER_GONE, true, control, subject);
                // The dead preview was removed; never reload a destroyed WebView.
                return true;
            }

            @Override public void onPageFinished(WebView current, String url) {
                if (preview == current && Uri.parse(url).getPath() != null
                        && Uri.parse(url).getPath().endsWith("/ueditorupload/read")) {
                    current.evaluateJavascript("document.querySelector('a.btnDown')?.setAttribute('hidden','')", null);
                }
            }
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View current) {}
            @Override public void onViewDetachedFromWindow(View current) {
                main.post(() -> { if (preview == view && !view.isAttachedToWindow()) closePreview(); });
            }
        });
        container.addView(view, new LinearLayout.LayoutParams(-1, ui.dp(420)));
        ui.add(container, footer, 5);
        view.loadUrl(address);
    }

    private static void setPreviewLabel(Button control, String label, String subject) {
        control.setContentDescription(CoursePreviewFeedback.actionDescription(label, subject));
        control.setText(label);
    }

    private void onPreviewEvent(WebView current, CoursePreviewFeedback.Event event, boolean mainFrame, Button control, String subject) {
        boolean active = preview == current;
        boolean ownedFocus = active && (current.hasFocus()
                || previewCloseControl != null && previewCloseControl.hasFocus());
        var feedback = CoursePreviewFeedback.decide(event, active, mainFrame, ownedFocus);
        if (!feedback.close()) return;
        closePreview(event == CoursePreviewFeedback.Event.RENDERER_GONE);
        if (feedback.retry()) setPreviewLabel(control, "预览失败，重试", subject);
        if (!feedback.returnToTrigger()) return;
        long closingGeneration = previewGeneration;
        control.post(() -> {
            if (!CoursePreviewFeedback.canRestoreFocus(closingGeneration, previewGeneration,
                    preview != null, closed, control.isAttachedToWindow())) return;
            control.requestFocus();
            control.requestRectangleOnScreen(new Rect(0, 0, control.getWidth(), control.getHeight()));
        });
    }

    private static final class PreviewWebView extends WebView {
        PreviewWebView(Activity host) { super(host); }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            // Keep document drags in the preview, but leave click/scroll dispatch to WebView.
            var parent = getParent();
            if (parent != null && isEnabled()) {
                int action = event.getActionMasked();
                parent.requestDisallowInterceptTouchEvent(action != MotionEvent.ACTION_UP
                        && action != MotionEvent.ACTION_CANCEL);
            }
            return super.dispatchTouchEvent(event);
        }
    }

    private static WebView configureWeb(WebView view) {
        var settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        return view;
    }

    private static boolean route(WebView view, WebResourceRequest request) {
        String original = request.getUrl().toString();
        String target = CourseMedia.address(original);
        if (target.isEmpty()) return true;
        if (target.equals(original)) return false;
        if (request.isForMainFrame()) view.post(() -> view.loadUrl(target));
        return true;
    }

    private void failed() {
        releaseDownloadView();
        resolving = false;
        report("附件下载失败，可以重试。");
    }

    private void releaseDownloadView() {
        var view = downloader;
        downloader = null;
        if (view != null) { view.stopLoading(); view.destroy(); }
    }

    private void closePreview() {
        closePreview(false);
    }

    private void closePreview(boolean rendererGone) {
        var view = preview;
        preview = null;
        previewCloseControl = null;
        if (view != null) {
            if (view.getParent() instanceof android.view.ViewGroup parent) parent.removeView(view);
            if (!rendererGone) view.stopLoading();
            view.destroy();
        }
        if (previewClosed != null) { previewClosed.run(); previewClosed = null; }
    }

    void close() {
        closed = true;
        releaseDownloadView();
        closePreview();
        main.removeCallbacksAndMessages(null);
        reads.shutdownNow();
        images.clear();
    }

    private void report(String text) {
        if (!closed && !host.isDestroyed()) Toast.makeText(host, text, Toast.LENGTH_SHORT).show();
    }
}
