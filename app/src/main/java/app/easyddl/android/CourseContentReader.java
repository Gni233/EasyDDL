package app.easyddl.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.WorkAttachments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.ZoneId;
import java.util.function.Consumer;

/** Reads the selected assignment with the existing course session. */
final class CourseContentReader implements AutoCloseable {
    private final Context context;
    private final String reference;
    private final String title;
    private final String script;
    private final Consumer<CoursePreviews.Detail> result;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish(null);
    private WebView page;
    private CourseDiscovery discovery;
    private boolean recovering;
    private boolean closed;
    private int generation;

    CourseContentReader(Context context, String reference, String title, Consumer<CoursePreviews.Detail> result) throws IOException {
        this.context = context;
        this.reference = reference;
        this.title = title;
        this.result = result;
        script = CourseSync.asset(context, "chaoxing-work-detail.js");
    }

    void start() {
        main.postDelayed(timeout, 14_000);
        CourseSync.resolveTarget(context, reference, this::load);
    }

    private void load(CourseTargetStore.Target target) {
        if (closed) return;
        if (target.launch().equals(reference) && CourseLinks.requiresAssignmentLaunch(reference) && !recovering && target.list() != null) {
            recovering = true;
            var provider = CourseSync.provider(reference);
            try {
                discovery = new CourseDiscovery(context, provider, report -> {
                    discovery = null;
                    if (closed) return;
                    if (report.state() == CourseSync.State.READY) CourseSync.resolveTarget(context, reference, this::load);
                    else finish(null);
                });
                discovery.refreshAssignmentEntry(reference, target.list());
            } catch (IOException | RuntimeException unavailable) { finish(null); }
            return;
        }
        if (!matches(target.launch())) { finish(null); return; }
        try {
            page = new WebView(context);
            CourseDiscovery.configure(page);
            int width = context.getResources().getDisplayMetrics().widthPixels;
            page.layout(0, 0, Math.max(width, 480), 900);
            page.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    if (("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())) && CourseSync.provider(url) != null) return null;
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (!request.isForMainFrame() || matches(request.getUrl().toString())) return false;
                    main.post(() -> finish(null));
                    return true;
                }
                @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                    generation++;
                    if (!matches(url)) main.post(() -> finish(null));
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (matches(url) && url.equals(view.getUrl())) poll(url, generation, 0, null);
                }
                @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                    if (request.isForMainFrame()) main.post(() -> finish(null));
                }
                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    finish(null);
                    return true;
                }
            });
            page.loadUrl(target.launch());
        } catch (RuntimeException unavailable) { finish(null); }
    }

    private boolean matches(String url) {
        return CoursePreviews.assignmentContentPage(reference, url);
    }

    private void poll(String url, int checked, int attempt, CoursePreviews.Detail previous) {
        if (page == null || checked != generation || !url.equals(page.getUrl())) return;
        page.evaluateJavascript(script, raw -> {
            if (page == null || checked != generation || !url.equals(page.getUrl())) return;
            var detail = CoursePreviews.readAssignmentContent(CourseDiscovery.object(raw), reference, url, ZoneId.systemDefault());
            var best = detail != null && CoursePreviews.available(detail.work(), title) ? detail : previous;
            if (best != null && !best.work().prompts().isBlank() && WorkAttachments.scanned(best.work().attachments())
                    || attempt >= 8) finish(best);
            else main.postDelayed(() -> poll(url, checked, attempt + 1, best), 450);
        });
    }

    private void finish(CoursePreviews.Detail detail) {
        if (closed) return;
        close();
        result.accept(detail);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (discovery != null) discovery.close();
        if (page != null) {
            var current = page;
            page = null;
            current.destroy();
        }
    }
}
