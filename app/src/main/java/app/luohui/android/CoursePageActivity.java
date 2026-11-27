package app.luohui.android;

import app.luohui.core.CourseLinks;
import app.luohui.core.CourseLinks.Provider;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public final class CoursePageActivity extends Activity {
    static final String ADDRESS = "courseAddress";
    static final String CONNECT = "courseProvider";
    private static final int PICK_FILE = 21;
    private WebView page;
    private ValueCallback<Uri[]> fileRequest;
    private TextView heading;
    private String address;
    private Provider provider;
    private boolean connecting;
    private boolean assignment;
    private boolean automaticStarted;
    private boolean refreshEntry;
    private CourseDiscovery discovery;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        address = getIntent().getStringExtra(ADDRESS);
        if (!CourseLinks.coursePage(address)) { finish(); return; }
        provider = CourseSync.provider(address);
        connecting = provider.name().equals(getIntent().getStringExtra(CONNECT));
        assignment = CourseLinks.assignmentKey(address) != null;
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        var ui = new Paper(this);
        var root = ui.column();
        root.setBackgroundColor(Paper.BACKGROUND);
        var bar = ui.row();
        bar.setPadding(ui.dp(11), ui.dp(7), ui.dp(11), ui.dp(7));
        bar.addView(ui.button("返回", false, this::onBackPressed));
        heading = ui.text("课程平台", 16, Paper.INK, true);
        heading.setPadding(ui.dp(11), 0, 0, 0);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.weight(bar, heading);
        String sync = connecting ? "同步课程" : assignment ? "核对状态" : "收录本页";
        ui.marginButton(bar, ui.button(sync, true, () -> {
            if (connecting || assignment) startDiscovery(true);
            else importPage(true);
        }));
        ui.add(root, bar, 0);
        ui.line(root, 0);
        page = new WebView(this);
        page.setBackgroundColor(Paper.SURFACE);
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                root.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        CourseDiscovery.configure(page);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String link = request.getUrl().toString();
                String secure = CourseLinks.secureCourseTarget(link);
                if (provider.accepts(secure) || CourseLinks.authenticationPage(secure)) {
                    if (link.equals(secure)) return false;
                    view.post(() -> { if (!isDestroyed()) view.loadUrl(secure); });
                    return true;
                }
                if (request.hasGesture()) LinkRouter.external(CoursePageActivity.this, link);
                return true;
            }
            @Override public void onPageFinished(WebView view, String url) {
                CookieManager.getInstance().flush();
                if (!url.equals(view.getUrl()) || !CourseLinks.studyPage(url)) return;
                importPage(false);
                if (connecting) discoverAfterLogin(url, 0);
                if (refreshEntry && discovery == null) startDiscovery(false);
            }
        });
        page.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) heading.setText(title);
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams options) {
                if (fileRequest != null) fileRequest.onReceiveValue(null);
                fileRequest = callback;
                try { startActivityForResult(options.createIntent(), PICK_FILE); return true; }
                catch (ActivityNotFoundException unavailable) { fileRequest = null; callback.onReceiveValue(null); return true; }
            }
        });
        if (saved == null || page.restoreState(saved) == null) {
            String target = CourseSync.target(address);
            refreshEntry = assignment && target.equals(address) && new CourseSync(this).hasSession(provider);
            page.loadUrl(target);
        }
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        if (page != null) page.saveState(saved);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE || fileRequest == null) return;
        fileRequest.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
        fileRequest = null;
    }

    @Override public void onBackPressed() {
        if (page != null && page.canGoBack()) page.goBack();
        else finish();
    }

    @Override protected void onDestroy() {
        if (discovery != null) discovery.close();
        if (fileRequest != null) fileRequest.onReceiveValue(null);
        if (page != null) {
            page.stopLoading();
            if (page.getParent() instanceof LinearLayout parent) parent.removeView(page);
            page.destroy();
        }
        super.onDestroy();
    }

    @Override protected void onStop() {
        if (isFinishing() && assignment) new CourseSync(this).checkSoon(provider);
        super.onStop();
    }

    private void discoverAfterLogin(String url, int attempt) {
        if (automaticStarted || discovery != null || !CourseSync.enabled(new Preferences(this).rule())) return;
        try {
            String script = CourseSync.asset(this, "chaoxing-courses.js").replace("__LUOHUI_ACTION__", "list");
            page.postDelayed(() -> {
                if (isDestroyed() || isFinishing() || automaticStarted || !url.equals(page.getUrl())) return;
                page.evaluateJavascript(CourseDiscovery.frames(script, true), raw -> {
                    if (isDestroyed() || !url.equals(page.getUrl())) return;
                    var catalog = CourseDiscovery.object(raw);
                    if (catalog != null) startDiscovery(false);
                    else if (attempt < 7) discoverAfterLogin(url, attempt + 1);
                });
            }, 700);
        } catch (java.io.IOException unavailable) { toast("无法读取课程列表"); }
    }

    private void startDiscovery(boolean requested) {
        if (discovery != null) { if (requested) toast("正在同步课程"); return; }
        automaticStarted = true;
        if (assignment) refreshEntry = false;
        try {
            discovery = new CourseDiscovery(this, provider, report -> {
                discovery = null;
                if (isFinishing() || isDestroyed()) return;
                if (report.state() == CourseSync.State.LOGIN) {
                    automaticStarted = false;
                    toast("请在轻松汇内完成课程平台登录");
                    return;
                }
                String target = CourseSync.target(address);
                if (assignment && !address.equals(target) && !target.equals(page.getUrl()) && !requested) page.loadUrl(target);
                if (report.verified()) toast("已检查 " + report.checked() + "/" + report.total() + " 门 · 收录 " + report.added() + " 项");
                else if (requested || assignment) toast("课程页暂不可用，可重试同步");
            });
            discovery.start();
            if (requested) toast("正在检查课程作业");
        } catch (java.io.IOException | RuntimeException unavailable) {
            discovery = null;
            toast("无法启动课程同步");
        }
    }

    private void importPage(boolean requested) {
        if (page == null || !CourseLinks.coursePage(page.getUrl())) return;
        String address = page.getUrl();
        try {
            String script = CourseSync.asset(this, "chaoxing-assignments.js");
            page.evaluateJavascript(CourseDiscovery.frames(script, false), value -> {
                if (!isDestroyed() && address.equals(page.getUrl())) receiveAssignments(value, requested);
            });
        } catch (Exception missing) { if (requested) toast("无法读取本页作业"); }
    }

    private void receiveAssignments(String value, boolean requested) {
        if (isFinishing() || !CourseLinks.coursePage(page.getUrl())) return;
        var report = CourseDiscovery.object(value);
        if (!CourseSync.recognizable(report)) {
            if (requested) toast("打开课程的作业列表后即可收录");
            return;
        }
        CourseSync.readAssignments(this, provider, report, "", requested, false, true, imported -> {
            if (!requested || isDestroyed() || isFinishing()) return;
            if (imported == null) toast("无法读取本页作业");
            else toast(imported.added() > 0 ? "已收录 " + imported.added() + " 项" : "当前作业列表已检查");
        });
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
