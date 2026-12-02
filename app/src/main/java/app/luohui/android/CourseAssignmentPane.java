package app.luohui.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.luohui.core.CourseLinks;
import app.luohui.core.CourseLinks.Provider;
import app.luohui.core.Intake;

import java.io.ByteArrayInputStream;
import java.io.IOException;

/** One official page and its live form, owned by the currently open agenda item. */
final class CourseAssignmentPane {
    static final int PICK_FILE = 25;

    private final Activity host;
    private final long itemId;
    private final String address;
    private final String assignment;
    private final Provider provider;
    private final String detailScript;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout surface;
    private final LinearLayout feedback;
    private final TextView message;
    private final LinearLayout feedbackActions;
    private WebView page;
    private ValueCallback<Uri[]> fileRequest;
    private int navigation;
    private int load;
    private String loadingAddress;
    private String failed;
    private String lastDetail;
    private volatile CampusPortal portal;
    private boolean handoffQueued;
    private boolean signingIn;
    private boolean returnedAfterLogin;
    private boolean seenAssignment;
    private boolean interactive;
    private boolean closed;

    private record CampusPortal(String address) {}

    static boolean supports(InboxStore.Entry item) {
        return item != null && item.kind() == Intake.Kind.HOMEWORK && !item.demo()
                && !item.general().status().sourceClosed() && CourseLinks.studyPage(item.link())
                && CourseLinks.assignmentKey(item.link()) != null && CourseSync.provider(item.link()) != null;
    }

    CourseAssignmentPane(Activity host, Paper ui, InboxStore.Entry item) {
        this.host = host;
        itemId = item.id();
        address = item.link();
        assignment = CourseLinks.assignmentKey(address);
        provider = CourseSync.provider(address);
        String script;
        try { script = CourseSync.asset(host, "chaoxing-work-detail.js"); }
        catch (IOException unavailable) { script = null; }
        detailScript = script;

        surface = ui.column();
        feedback = ui.column();
        feedback.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(10));
        message = ui.text("", 13, ui.colors.muted(), false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(feedback, message, 0);
        feedbackActions = ui.row();
        feedbackActions.addView(ui.button("重新打开", false, this::open));
        ui.marginButton(feedbackActions, ui.button("使用课程页", false, () -> LinkRouter.open(host, address)));
        ui.add(feedback, feedbackActions, 2);
        ui.add(surface, feedback, 0);
        open();
    }

    boolean owns(InboxStore.Entry item) {
        if (!supports(item) || itemId != item.id() || provider != CourseSync.provider(item.link())) return false;
        String current = CourseLinks.assignmentKey(item.link());
        return CourseLinks.assignmentMatch(assignment, current) == 2 || CourseLinks.issuedAnswerOf(assignment, current);
    }

    View view() { return surface; }
    String visitedAssignment() { return seenAssignment ? address : null; }

    void foreground(boolean active) {
        if (interactive == active) return;
        interactive = active;
        if (active) {
            CourseSyncJob.beginInteractive(host, this, provider);
            if (page != null) page.onResume();
        } else {
            if (page != null) page.onPause();
            CourseSyncJob.endInteractive(host, this);
        }
    }

    private void open() {
        if (closed) return;
        if (page == null) createPage();
        WebView current = page;
        current.stopLoading();
        portal = null;
        loadingAddress = null;
        failed = null;
        signingIn = false;
        returnedAfterLogin = false;
        int attempt = ++load;
        ++navigation;
        show("正在打开课程作业…", false);
        CourseSync.resolveTarget(host, address, target -> {
            if (owns(current) && attempt == load) {
                loadingAddress = target.launch();
                current.loadUrl(target.launch());
            }
        });
    }

    private void createPage() {
        page = new WebView(host);
        page.setBackgroundColor(android.graphics.Color.WHITE);
        surface.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        CourseDiscovery.configure(page);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String link = request.getUrl().toString();
                if (!request.isForMainFrame()) {
                    var source = portal;
                    return source != null && followPortal(view, CourseLinks.campusHandoff(source.address(), link));
                }
                String secure = CourseLinks.secureCourseTarget(link);
                if (provider.accepts(secure) || CourseLinks.authenticationPage(secure)) {
                    if (link.equals(secure)) return false;
                    int started = navigation;
                    main.post(() -> { if (owns(view) && navigation == started) view.loadUrl(secure); });
                } else if (request.hasGesture()) {
                    LinkRouter.external(host, link);
                }
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                var source = portal;
                if (source == null || request.isForMainFrame() || !"GET".equals(request.getMethod())
                        || !CoursePageActivity.frameDocument(request)) return null;
                String target = CourseLinks.campusHandoff(source.address(), request.getUrl().toString());
                if (target == null) return null;
                main.post(() -> { if (source == portal) followPortal(view, target); });
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }

            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (!owns(view)) return;
                ++navigation;
                loadingAddress = url;
                signingIn |= CourseLinks.authenticationPage(url);
                handoffQueued = false;
                portal = provider == Provider.UCAS && CourseLinks.campusPortal(url) ? new CampusPortal(url) : null;
                lastDetail = null;
                if (!url.equals(failed)) failed = null;
            }

            @Override public void onPageFinished(WebView view, String url) {
                CookieManager.getInstance().flush();
                if (!current(view, url, navigation)) return;
                feedback.setVisibility(View.GONE);
                if (portal != null) readPortal(view, url, navigation, 0);
                if (assignmentPage(url)) {
                    seenAssignment = true;
                    signingIn = false;
                    if (detailScript != null) readDetail(view, url, navigation, 0);
                } else if (signingIn && provider.accepts(url) && CourseLinks.studyPage(url)) returnFromLogin(view, url, navigation);
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) fail(view, request.getUrl().toString(), "课程网页暂不可用。");
            }

            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                if (request.isForMainFrame()) fail(view, request.getUrl().toString(), "课程平台暂时无法打开。");
            }

            @Override public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                handler.cancel();
                fail(view, error.getUrl(), "无法验证课程平台的 HTTPS 连接。");
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (owns(view)) {
                    releasePage();
                    show("课程网页已关闭，可以重新打开。", true);
                }
                return true;
            }
        });
        page.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams options) {
                if (!owns(view) || !provider.accepts(view.getUrl()) || !CourseLinks.studyPage(view.getUrl())) {
                    callback.onReceiveValue(null);
                    return true;
                }
                finishFile(null);
                fileRequest = callback;
                try { host.startActivityForResult(options.createIntent(), PICK_FILE); }
                catch (ActivityNotFoundException | SecurityException unavailable) { finishFile(null); }
                return true;
            }
        });
    }

    void fileResult(int result, Intent data) {
        finishFile(WebChromeClient.FileChooserParams.parseResult(result, data));
    }

    private void finishFile(Uri[] files) {
        var callback = fileRequest;
        fileRequest = null;
        if (callback != null) callback.onReceiveValue(files);
    }

    private boolean assignmentPage(String url) {
        return provider.accepts(url) && CourseLinks.studyPage(url)
                && CourseLinks.assignmentMatch(assignment, CourseLinks.assignmentKey(url)) > 0;
    }

    private boolean owns(WebView view) { return !closed && page == view; }

    private boolean current(WebView view, String url, int generation) {
        return owns(view) && navigation == generation && failed == null && url.equals(view.getUrl());
    }

    private void show(String text, boolean failed) {
        message.setText(text);
        feedbackActions.setVisibility(failed ? View.VISIBLE : View.GONE);
        feedback.setVisibility(View.VISIBLE);
    }

    private void fail(WebView view, String url, String summary) {
        if (!owns(view) || url == null || !url.equals(view.getUrl()) && !url.equals(loadingAddress)) return;
        failed = url;
        portal = null;
        show(summary, true);
    }

    private boolean followPortal(WebView view, String target) {
        if (!owns(view) || portal == null || failed != null || target == null) return false;
        if (handoffQueued) return true;
        handoffQueued = true;
        int started = navigation;
        main.post(() -> { if (owns(view) && failed == null && started == navigation) view.loadUrl(target); });
        return true;
    }

    private void readPortal(WebView view, String url, int generation, int attempt) {
        main.postDelayed(() -> {
            if (!current(view, url, generation) || handoffQueued || portal == null || !url.equals(portal.address())) return;
            view.evaluateJavascript(CoursePageActivity.CAMPUS_HANDOFF, raw -> {
                if (!current(view, url, generation) || handoffQueued) return;
                var result = CourseDiscovery.object(raw);
                String target = result == null ? null : CourseLinks.campusHandoff(url, result.optString("address"));
                if (followPortal(view, target)) return;
                if (attempt < 8) readPortal(view, url, generation, attempt + 1);
                else if (result != null && result.optBoolean("waiting")) show("校园登录已返回，作业页面暂未接续。", true);
            });
        }, attempt == 0 ? 100 : 450);
    }

    private void returnFromLogin(WebView view, String url, int generation) {
        if (returnedAfterLogin) {
            show("已打开课程平台，暂未找到这项作业。", true);
            return;
        }
        returnedAfterLogin = true;
        CourseSync.resolveTarget(host, address, target -> {
            if (current(view, url, generation)) view.loadUrl(target.launch());
        });
    }

    private void readDetail(WebView view, String url, int generation, int attempt) {
        if (!current(view, url, generation)) return;
        view.evaluateJavascript(detailScript, raw -> {
            if (!current(view, url, generation)) return;
            if (raw != null && !raw.equals(lastDetail)) {
                lastDetail = raw;
                CourseSync.saveWorkDetail(host, provider, assignment, url, raw);
            }
            if (attempt < 3) main.postDelayed(() -> readDetail(view, url, generation, attempt + 1), 600);
        });
    }

    private void releasePage() {
        finishFile(null);
        if (page == null) return;
        WebView old = page;
        page = null;
        surface.removeView(old);
        old.destroy();
    }

    void close() {
        foreground(false);
        closed = true;
        portal = null;
        main.removeCallbacksAndMessages(null);
        releasePage();
    }
}
