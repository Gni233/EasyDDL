package app.luohui.android;

import app.luohui.core.CourseLinks;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

public final class CoursePageActivity extends Activity {
    static final String ADDRESS = "courseAddress";
    private static final int PICK_FILE = 21;
    private static final Map<String, String> SESSION_TARGETS = new LinkedHashMap<>();
    private WebView page;
    private ValueCallback<Uri[]> fileRequest;
    private TextView heading;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String address = getIntent().getStringExtra(ADDRESS);
        if (!CourseLinks.coursePage(address)) { finish(); return; }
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
        ui.marginButton(bar, ui.button("收录本页", true, () -> importPage(true)));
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
        WebSettings web = page.getSettings();
        web.setJavaScriptEnabled(true);
        web.setDomStorageEnabled(true);
        web.setAllowFileAccess(false);
        web.setAllowContentAccess(false);
        web.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String link = request.getUrl().toString();
                if (CourseLinks.coursePage(link)) return false;
                if (request.hasGesture()) LinkRouter.external(CoursePageActivity.this, link);
                return true;
            }
            @Override public void onPageFinished(WebView view, String url) {
                CookieManager.getInstance().flush();
                if (url.equals(view.getUrl())) importPage(false);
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
            String key = CourseLinks.assignmentKey(address);
            page.loadUrl(key == null ? address : SESSION_TARGETS.getOrDefault(key, address));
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
        if (fileRequest != null) fileRequest.onReceiveValue(null);
        if (page != null) {
            page.stopLoading();
            if (page.getParent() instanceof LinearLayout parent) parent.removeView(page);
            page.destroy();
        }
        super.onDestroy();
    }

    private void importPage(boolean requested) {
        if (page == null || !CourseLinks.coursePage(page.getUrl())) return;
        String address = page.getUrl();
        try (var stream = getAssets().open("chaoxing-assignments.js"); var copy = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1) copy.write(buffer, 0, count);
            page.evaluateJavascript(new String(copy.toByteArray(), StandardCharsets.UTF_8), value -> {
                if (!isDestroyed() && address.equals(page.getUrl())) receiveAssignments(value, requested);
            });
        } catch (Exception missing) { if (requested) toast("无法读取本页作业"); }
    }

    private void receiveAssignments(String value, boolean requested) {
        if (isFinishing() || !CourseLinks.coursePage(page.getUrl())) return;
        if (value == null || value.equals("null")) {
            if (requested) toast("打开课程的作业列表后即可收录");
            return;
        }
        try (var inbox = new InboxStore(this)) {
            var report = new JSONObject(value);
            var rows = report.getJSONArray("rows");
            var completed = report.optJSONArray("completed");
            var keys = new HashSet<String>();
            if (completed != null) for (int i = 0; i < Math.min(300, completed.length()); i++) {
                String key = CourseLinks.assignmentKey(completed.optString(i));
                if (key != null) keys.add(key);
            }
            String course = report.optString("course").trim();
            int added = 0;
            for (int i = 0; i < Math.min(300, rows.length()); i++) {
                var row = rows.optJSONObject(i);
                if (row == null) continue;
                String title = row.optString("title").trim();
                String address = row.optString("url");
                String key = CourseLinks.assignmentKey(address);
                if (title.isEmpty() || key == null) continue;
                keys.remove(key);
                if (!requested) continue;
                String launch = row.optString("launchUrl");
                if (key.equals(CourseLinks.assignmentKey(launch)) && SESSION_TARGETS.size() < 1500) SESSION_TARGETS.put(key, launch);
                String body = (course.isEmpty() ? "" : "【" + course + "】") + title;
                if (!row.optString("deadline").trim().isEmpty()) body += "\n截止时间 " + row.optString("deadline");
                if (inbox.captureCourse(course, body + "\n" + address, System.currentTimeMillis()).added()) added++;
            }
            inbox.completeCourse(keys);
            if (requested) toast(added > 0 ? "已收录 " + added + " 项" : "当前作业列表已检查");
        } catch (Exception invalid) { if (requested) toast("无法读取本页作业"); }
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
