package app.easyddl.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.view.View;

import app.easyddl.core.Intake;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.WorkAttachments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.ZoneId;
import java.util.function.Consumer;

/** Reads the selected assignment with the existing course session. */
final class CourseContentReader implements AutoCloseable {
    record Result(CoursePreviews.Detail detail, boolean loginRequired) {}

    private final Context context;
    private final String reference;
    private final String title;
    private final String script;
    private final Consumer<Result> result;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish(null, false);
    private WebView page;
    private CourseDiscovery discovery;
    private boolean recovering;
    private boolean closed;
    private int generation;
    private String attemptedLaunch;

    CourseContentReader(Context context, String reference, String title, Consumer<Result> result) throws IOException {
        this.context = context;
        this.reference = reference;
        this.title = title;
        this.result = result;
        script = CourseSync.asset(context, "chaoxing-work-detail.js");
    }

    static boolean supports(InboxStore.Entry entry) {
        if (entry == null || entry.demo() || entry.kind() != Intake.Kind.HOMEWORK
                || !CourseLinks.studyPage(entry.link()) || CourseLinks.assignmentKey(entry.link()) == null) return false;
        var provider = CourseSync.provider(entry.link());
        return provider != null && provider.active();
    }

    void start() {
        setTimeout(14_000);
        CourseSync.resolveTarget(context, reference, this::load);
    }

    private void setTimeout(long millis) {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, millis);
    }

    private void recover(String list) {
        if (recovering) { finish(null, false); return; }
        recovering = true;
        stopPage();
        setTimeout(23_000);
        try {
            discovery = new CourseDiscovery(context, CourseSync.provider(reference), report -> {
                discovery = null;
                if (closed) return;
                if (report.state() == CourseSync.State.READY) CourseSync.resolveTarget(context, reference, this::load);
                else finish(null, report.state() == CourseSync.State.LOGIN);
            });
            discovery.refreshAssignmentEntry(reference, list);
        } catch (IOException | RuntimeException unavailable) { finish(null, false); }
    }

    private void load(CourseTargetStore.Target target) {
        if (closed) return;
        String launch = target.launch();
        if (launch.equals(attemptedLaunch)) { finish(null, false); return; }
        if (CourseLinks.requiresAssignmentLaunch(launch) || !matches(launch)) {
            recover(target.list());
            return;
        }
        attemptedLaunch = launch;
        setTimeout(14_000);
        try {
            page = new WebView(context);
            CourseDiscovery.configure(page);
            int width = Math.max(context.getResources().getDisplayMetrics().widthPixels, 480);
            page.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY));
            page.layout(0, 0, width, 900);
            page.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    if (("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())) && CourseSync.provider(url) != null) return null;
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (!request.isForMainFrame() || matches(request.getUrl().toString())) return false;
                    failedPage(view, CourseLinks.authenticationPage(request.getUrl().toString()), target.list());
                    return true;
                }
                @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                    generation++;
                    if (!matches(url)) failedPage(view, CourseLinks.authenticationPage(url), target.list());
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (view == page && matches(url) && url.equals(view.getUrl())) poll(url, generation, 0, null, target.list());
                }
                @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (request.isForMainFrame()) failedPage(view, false, target.list());
                }
                @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                    if (request.isForMainFrame()) failedPage(view, error.getStatusCode() == 401, target.list());
                }
                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (view == page) finish(null, false);
                    return true;
                }
            });
            page.loadUrl(launch);
        } catch (RuntimeException unavailable) { finish(null, false); }
    }

    private void failedPage(WebView failed, boolean login, String list) {
        main.post(() -> {
            if (page != failed || closed) return;
            if (login) finish(null, true);
            else recover(list);
        });
    }

    private boolean matches(String url) {
        return CoursePreviews.assignmentContentPage(reference, url);
    }

    private void poll(String url, int checked, int attempt, CoursePreviews.Detail previous, String list) {
        if (page == null || checked != generation || !url.equals(page.getUrl())) return;
        page.evaluateJavascript(script, raw -> {
            if (page == null || checked != generation || !url.equals(page.getUrl())) return;
            var detail = CoursePreviews.readAssignmentContent(CourseDiscovery.object(raw), reference, url, ZoneId.systemDefault());
            var best = detail != null && CoursePreviews.available(detail.work(), title) ? detail : previous;
            if (best != null && !best.work().prompts().isBlank() && WorkAttachments.scanned(best.work().attachments()))
                finish(best, false);
            else if (attempt >= 8) {
                if (best != null) finish(best, false);
                else recover(list);
            } else main.postDelayed(() -> poll(url, checked, attempt + 1, best, list), 450);
        });
    }

    private void finish(CoursePreviews.Detail detail, boolean login) {
        if (closed) return;
        close();
        result.accept(new Result(detail, login));
    }

    private void stopPage() {
        generation++;
        if (page == null) return;
        var current = page;
        page = null;
        current.destroy();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (discovery != null) discovery.close();
        stopPage();
    }
}
