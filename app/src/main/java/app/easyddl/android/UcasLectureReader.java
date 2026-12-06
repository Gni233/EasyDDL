package app.easyddl.android;

import android.app.AlertDialog;
import android.os.Handler;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceError;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import app.easyddl.core.UcasLecturePortal;

import java.util.function.BiConsumer;

final class UcasLectureReader {
    enum State { READY, LOGIN, UNAVAILABLE }

    private final WebView page;
    private final Handler handler;
    private final boolean interactive;
    private final boolean timetable;
    private final String lectureAddress;
    private final BiConsumer<State, UcasLecturePortal.Page> result;
    private final Runnable timeout = () -> finish(State.UNAVAILABLE);
    private AlertDialog login;
    private boolean reachedPortal;
    private int hops;
    private boolean closed;
    private String schedule;

    UcasLectureReader(MainActivity owner, Handler handler, boolean interactive, UcasLecturePortal.Request request,
                      BiConsumer<State, UcasLecturePortal.Page> result) {
        this.handler = handler;
        this.interactive = interactive;
        this.result = result;
        timetable = request.checkSchedule();
        lectureAddress = UcasLecturePortal.lectures(request.humanities());
        page = new WebView(owner);
        CourseDiscovery.configure(page);
        page.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !UcasLecturePortal.trusted(request.getUrl().toString());
            }
            @Override public void onPageFinished(WebView view, String address) { loaded(owner, address); }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) usePortal();
            }
        });
    }

    void start() {
        handler.postDelayed(timeout, interactive ? 180_000 : 25_000);
        page.loadUrl(entry());
    }

    private String entry() { return timetable ? UcasLecturePortal.SCHEDULE : lectureAddress; }

    private void loaded(MainActivity owner, String address) {
        if (closed || !address.equals(page.getUrl()) || !UcasLecturePortal.trusted(address)) return;
        page.evaluateJavascript("JSON.stringify({tables:Array.from(document.querySelectorAll('table')).map(e=>e.outerHTML).join(''),"
                + "login:!!document.querySelector('input[type=password],input[name=captcha]'),title:document.title})", value -> {
            if (closed || !address.equals(page.getUrl())) return;
            try {
                Object decoded = new org.json.JSONTokener(value).nextValue();
                if (!(decoded instanceof String serialized) || serialized.length() > 1_000_000) {
                    usePortal();
                    return;
                }
                var dom = new org.json.JSONObject(serialized);
                String tables = dom.optString("tables");
                if (dom.optBoolean("login") || dom.optString("title").contains("登录") && tables.isBlank()) {
                    if (interactive) showLogin(owner);
                    else finish(State.LOGIN);
                } else if (timetable && UcasLecturePortal.samePath(address, UcasLecturePortal.SCHEDULE) && !tables.isBlank()) {
                    schedule = tables;
                    if (login != null) {
                        login.dismiss();
                        if (page.getParent() instanceof android.view.ViewGroup holder) holder.removeView(page);
                        login = null;
                    }
                    page.loadUrl(UcasLecturePortal.onSite(address, lectureAddress));
                } else if (UcasLecturePortal.samePath(address, lectureAddress) && (!timetable || schedule != null) && !tables.isBlank()) {
                    CookieManager.getInstance().flush();
                    finish(State.READY, new UcasLecturePortal.Page(schedule == null ? "" : schedule, tables));
                } else if (UcasLecturePortal.selectionSite(address) && !UcasLecturePortal.samePath(address, entry())) {
                    if (schedule == null && hops++ == 0) page.loadUrl(UcasLecturePortal.onSite(address, entry()));
                    else finish(State.UNAVAILABLE);
                } else if (!address.startsWith("https://sep.") || !reachedPortal) {
                    usePortal();
                }
            } catch (org.json.JSONException invalid) { finish(State.UNAVAILABLE); }
        });
    }

    private void usePortal() {
        if (closed) return;
        if (reachedPortal || schedule != null) { finish(State.UNAVAILABLE); return; }
        reachedPortal = true;
        page.loadUrl(UcasLecturePortal.LOGIN);
    }

    private void showLogin(MainActivity owner) {
        if (login != null || owner.isDestroyed() || owner.isFinishing()) return;
        login = new AlertDialog.Builder(owner).setTitle("登录国科大选课系统").setView(page)
                .setNegativeButton("取消", (dialog, choice) -> finish(State.LOGIN))
                .setOnCancelListener(dialog -> finish(State.LOGIN)).show();
        var window = login.getWindow();
        if (window != null) {
            window.setLayout(-1, (int) (owner.getResources().getDisplayMetrics().heightPixels * .82));
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    void cancel() { close(); }

    private void finish(State state) { finish(state, null); }
    private void finish(State state, UcasLecturePortal.Page pages) {
        if (closed) return;
        close();
        result.accept(state, pages);
    }

    private void close() {
        if (closed) return;
        closed = true;
        handler.removeCallbacks(timeout);
        if (login != null) login.dismiss();
        if (page.getParent() instanceof android.view.ViewGroup holder) holder.removeView(page);
        page.stopLoading();
        page.destroy();
    }
}
