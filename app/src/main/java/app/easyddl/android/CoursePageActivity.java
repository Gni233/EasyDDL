package app.easyddl.android;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.AgendaSelection;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;

public final class CoursePageActivity extends Activity {
    static final String ATTACHMENT_ID = "courseAttachmentId";
    static final String ORIGINAL_EDITOR = "originalCourseEditor";
    static final String ADDRESS = "courseAddress";
    static final String CONNECT = "courseProvider";
    static final String RECOVERY_SCOPE = "courseRecoveryScope";
    static final String RECOVERED = "courseRecovered";
    static final String NOTICE = "courseNotice";
    static final String NOTICE_CLASS = "courseNoticeClass";
    private static final int PICK_FILE = 21;
    private WebView page;
    private ValueCallback<Uri[]> fileRequest;
    private TextView heading;
    private LinearLayout entryProblem;
    private TextView entryMessage;
    private String loadingAddress;
    private String failedAddress;
    private boolean pageLoadFailed;
    private String address;
    private Provider provider;
    private boolean connecting;
    private String assignmentKey;
    private boolean returnReviewRemembered;
    private CourseAnswerDraft draft;
    private String detailScript;
    private String attachmentId;
    private String lastWorkDetail;
    private int pageGeneration;
    private boolean campusHandoffQueued;
    private volatile CampusPortal campusPortal;
    private boolean automaticStarted;
    private boolean catalogHandoffStarted;
    private int loginProbe;
    private boolean refreshEntry;
    private boolean resolvingDiscovery;
    private boolean visible;
    private int discoveryGeneration;
    private CourseDiscovery discovery;
    private String recoveryScope;
    private String recovered;
    private AgendaSelection.Ref notice;
    private String noticeClass;

    private record CampusPortal(String address) {}

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        address = getIntent().getStringExtra(ADDRESS);
        if (!CourseLinks.coursePage(address)) { finish(); return; }
        provider = CourseSync.provider(address);
        connecting = provider.name().equals(getIntent().getStringExtra(CONNECT));
        String noticeExtra = getIntent().getStringExtra(NOTICE);
        if (noticeExtra != null) {
            var original = AgendaSelection.Opened.stored(noticeExtra);
            noticeClass = getIntent().getStringExtra(NOTICE_CLASS);
            if (!connecting || original == null || !app.easyddl.core.CourseReview.exactClass(noticeClass)) { finish(); return; }
            notice = original.ref();
        }
        recoveryScope = getIntent().getStringExtra(RECOVERY_SCOPE);
        if (saved != null && saved.containsKey(RECOVERED)) {
            recovered = saved.getString(RECOVERED);
            setResult(RESULT_OK, new Intent().putExtra(RECOVERED, recovered)
                    .putExtra(CONNECT, provider.name()).putExtra(RECOVERY_SCOPE, recoveryScope));
        }
        assignmentKey = CourseLinks.assignmentKey(address);
        String attachment = getIntent().getStringExtra(ATTACHMENT_ID);
        if (app.easyddl.core.WorkAttachments.validEmbedId(attachment)) attachmentId = attachment;
        if (assignmentKey != null) {
            if (!getIntent().getBooleanExtra(ORIGINAL_EDITOR, false)) {
                draft = new CourseAnswerDraft(this, provider, assignmentKey, null);
            }
            setResult(RESULT_OK, new Intent().putExtra(ADDRESS, address));
            try { detailScript = CourseSync.asset(this, "chaoxing-work-detail.js"); }
            catch (java.io.IOException unavailable) { detailScript = null; }
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        var ui = new Paper(this);
        var root = ui.column();
        root.setBackgroundColor(ui.colors.paper());
        var navigation = ui.row();
        var back = ui.button("返回", false, draft == null ? this::onBackPressed : () -> draft.confirmLeave(this::finish));
        navigation.addView(back);
        heading = ui.text("课程平台", 16, ui.colors.ink(), true);
        heading.setPaddingRelative(ui.dp(11), 0, 0, 0);
        heading.setMaxLines(2);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.heading(heading);
        ui.weight(navigation, heading);
        String sync = notice != null ? "核对作业" : connecting ? "同步课程" : assignmentKey != null ? "核对提交状态" : "收录本页";
        var action = provider.active() ? ui.button(sync, true, () -> {
            if (connecting || assignmentKey != null) startDiscovery(true);
            else if (recoveryScope == null) importPage(true);
        }) : null;
        var bar = new CoursePageActionLane(this, navigation, action, ui.dp(8), () ->
                CoursePageActionLane.naturalWidth(back) + heading.getPaddingStart()
                        + (int) Math.ceil(heading.getPaint().measureText("课程平台标题")));
        bar.setPaddingRelative(ui.dp(11), ui.dp(7), ui.dp(11), ui.dp(7));
        ui.add(root, bar, 0);
        ui.line(root, 0);
        entryMessage = ui.text("", 13, ui.colors.ink(), false);
        entryMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var retryEntry = ui.button("重新打开", false,
                draft == null ? this::retryEntry : () -> draft.confirmLeave(this::retryEntry));
        entryProblem = new CoursePageActionLane(this, entryMessage, retryEntry, ui.dp(8), () ->
                (int) Math.ceil(entryMessage.getPaint().measureText("课程页面暂时无法打开，请重试。")));
        entryProblem.setPaddingRelative(ui.dp(13), ui.dp(5), ui.dp(11), ui.dp(5));
        entryProblem.setVisibility(View.GONE);
        ui.add(root, entryProblem, 0);
        page = new WebView(this);
        page.setBackgroundColor(android.graphics.Color.WHITE);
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
                String link = request.getUrl().toString();
                if (!request.isForMainFrame()) {
                    return followCampusHandoff(view, CourseLinks.campusHandoff(view.getUrl(), link));
                }
                String secure = CourseLinks.secureCourseTarget(link);
                if (provider.accepts(secure) || CourseLinks.authenticationPage(secure)) {
                    if (link.equals(secure)) return false;
                    view.post(() -> { if (!isDestroyed()) view.loadUrl(secure); });
                    return true;
                }
                if (request.hasGesture()) LinkRouter.external(CoursePageActivity.this, link);
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                var portal = campusPortal;
                if (portal == null || request.isForMainFrame() || !"GET".equals(request.getMethod()) || !frameDocument(request)) return null;
                String target = CourseLinks.campusHandoff(portal.address(), request.getUrl().toString());
                if (target == null) return null;
                view.post(() -> {
                    // A retry can start a different SEP document at the same URL.
                    if (!isFinishing() && !isDestroyed() && portal == campusPortal) followCampusHandoff(view, target);
                });
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (draft != null) {
                    draft.clearDocument();
                    finishFile(null);
                }
                pageGeneration++;
                // A main document error can arrive before onPageStarted for the same URL.
                pageLoadFailed = url.equals(failedAddress) && !url.equals(loadingAddress);
                if (!pageLoadFailed) {
                    failedAddress = null;
                    entryProblem.setVisibility(View.GONE);
                }
                loadingAddress = url;
                campusHandoffQueued = false;
                campusPortal = !pageLoadFailed && connecting && provider == Provider.UCAS && CourseLinks.campusPortal(url)
                        ? new CampusPortal(url) : null;
                lastWorkDetail = null;
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame()) return;
                String message = switch (error.getErrorCode()) {
                    case ERROR_FAILED_SSL_HANDSHAKE -> "无法验证课程平台的 HTTPS 连接。请检查设备时间和网络。";
                    case ERROR_HOST_LOOKUP -> "找不到课程平台，请检查网络后重新打开。";
                    case ERROR_CONNECT, ERROR_TIMEOUT -> "课程平台连接未完成，可以重新打开。";
                    default -> "课程页面未加载，可以重新打开。";
                };
                failPage(view, request.getUrl().toString(), message);
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                failPage(view, error.getUrl(), "无法验证课程平台的 HTTPS 连接。请检查设备时间和网络。");
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                if (request.isForMainFrame()) {
                    failPage(view, request.getUrl().toString(), "课程平台暂时无法打开（HTTP " + error.getStatusCode() + "）。");
                }
            }
            @Override public void onPageCommitVisible(WebView view, String url) {
                if (loginOnly() && !pageLoadFailed && url.equals(view.getUrl())) discoverAfterLogin(url);
            }

            @Override public void onPageFinished(WebView view, String url) {
                boolean login = loginOnly();
                if (!login) CookieManager.getInstance().flush();
                if (pageLoadFailed || !url.equals(view.getUrl())) return;
                if (connecting && provider == Provider.UCAS && CourseLinks.campusPortal(url)) {
                    findCampusHandoff(view, pageGeneration, 0, false);
                    return;
                }
                if (!CourseLinks.studyPage(url)) return;
                if (login) {
                    if (CourseLinks.ucasCourseHome(url)) view.evaluateJavascript(UCAS_PERSONAL_SPACE, null);
                    discoverAfterLogin(url);
                    return;
                }
                if (draft != null) draft.install(view, url);
                if (recoveryScope == null && notice == null) importPage(false);
                if (assignmentKey != null && detailScript != null && provider.accepts(url)
                        && CourseLinks.assignmentMatch(assignmentKey, CourseLinks.assignmentKey(url)) > 0) readWorkDetail(url, pageGeneration, 0);
                if (attachmentId != null && detailScript != null && app.easyddl.core.CoursePreviews.assignmentContentPage(address, url)) {
                    openAttachment(url, pageGeneration, 0);
                }
                if (connecting) discoverAfterLogin(url);
                if (refreshEntry && discovery == null) startDiscovery(false);
            }
        });
        page.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) heading.setText(title);
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams options) {
                if (draft != null && !draft.accepted(view.getUrl())) {
                    callback.onReceiveValue(null);
                    return true;
                }
                finishFile(null);
                fileRequest = callback;
                try { startActivityForResult(options.createIntent(), PICK_FILE); return true; }
                catch (ActivityNotFoundException | SecurityException unavailable) { finishFile(null); return true; }
            }

            @Override public boolean onJsBeforeUnload(WebView view, String url, String message, JsResult result) {
                return draft != null && draft.beforeUnload(view, url, result);
            }
        });
        if (saved == null || page.restoreState(saved) == null) openEntry();
    }

    private void openEntry() {
        if (assignmentKey == null) {
            page.loadUrl(address);
            return;
        }
        int generation = pageGeneration;
        CourseSync.resolveTarget(this, address, resolved -> {
            if (isFinishing() || isDestroyed() || pageGeneration != generation) return;
            String target = resolved.launch();
            refreshEntry = target.equals(address) && new CourseSync(this).hasSession(provider);
            page.loadUrl(target);
        });
    }

    private void retryEntry() {
        campusPortal = null;
        page.stopLoading();
        pageGeneration++;
        pageLoadFailed = true;
        loadingAddress = null;
        failedAddress = null;
        automaticStarted = false;
        catalogHandoffStarted = false;
        loginProbe++;
        entryProblem.setVisibility(View.GONE);
        openEntry();
    }

    private void failPage(WebView view, String url, String message) {
        if (isFinishing() || isDestroyed() || url == null || !url.equals(loadingAddress) && !url.equals(view.getUrl())) return;
        failedAddress = url;
        pageLoadFailed = true;
        campusPortal = null;
        showEntryProblem(message);
    }

    private void showEntryProblem(String message) {
        entryMessage.setText(message);
        entryProblem.setVisibility(View.VISIBLE);
    }

    static boolean frameDocument(WebResourceRequest request) {
        String destination = null;
        String accepts = null;
        for (var header : request.getRequestHeaders().entrySet()) {
            if (header.getKey().equalsIgnoreCase("Sec-Fetch-Dest")) destination = header.getValue();
            if (header.getKey().equalsIgnoreCase("Accept")) accepts = header.getValue();
        }
        if (destination != null) return destination.equals("iframe") || destination.equals("frame");
        return accepts != null && accepts.contains("text/html");
    }

    private boolean followCampusHandoff(WebView view, String target) {
        if (!connecting || provider != Provider.UCAS || target == null || pageLoadFailed) return false;
        if (campusHandoffQueued) return true;
        campusHandoffQueued = true;
        int generation = pageGeneration;
        view.post(() -> {
            if (!isFinishing() && !isDestroyed() && !pageLoadFailed && generation == pageGeneration) view.loadUrl(target);
        });
        return true;
    }

    private void findCampusHandoff(WebView view, int generation, int attempt, boolean sawHandoff) {
        view.postDelayed(() -> {
            if (!currentCampusPortal(view, generation)) return;
            view.evaluateJavascript(CAMPUS_HANDOFF, raw -> {
                if (!currentCampusPortal(view, generation)) return;
                var result = CourseDiscovery.object(raw);
                String target = result == null ? null : CourseLinks.campusHandoff(view.getUrl(), result.optString("address"));
                if (followCampusHandoff(view, target)) return;
                boolean waiting = sawHandoff || result != null && result.optBoolean("waiting");
                if (attempt < 8) findCampusHandoff(view, generation, attempt + 1, waiting);
                else if (waiting && loginOnly() && !catalogHandoffStarted) openCampusCatalog(false);
                else if (waiting) showEntryProblem("校园登录已返回，但课程平台暂未接续。可点击「同步课程」重试。");
            });
        }, attempt == 0 ? 100 : 450);
    }

    private boolean currentCampusPortal(WebView view, int generation) {
        return !isFinishing() && !isDestroyed() && !pageLoadFailed && !campusHandoffQueued && pageGeneration == generation
                && CourseLinks.campusPortal(view.getUrl());
    }

    static final String CAMPUS_HANDOFF = """
            (function find(doc, depth) {
              if (depth > 2 || !doc.body) return null;
              let waiting = doc.body.innerText.replace(/\\s/g, '').includes('正在跳转至业务系统');
              if (waiting) {
                for (const link of doc.querySelectorAll('a[href]')) {
                  if (link.textContent.trim() === '这里' && /^https?:/i.test(link.href)) return {address: link.href, waiting: true};
                }
              }
              for (const frame of Array.from(doc.querySelectorAll('iframe,frame')).slice(0, 12)) {
                try {
                  const destination = frame.contentDocument && find(frame.contentDocument, depth + 1);
                  if (destination && destination.address) return destination;
                  waiting = waiting || (destination && destination.waiting);
                } catch (unavailable) { }
              }
              return waiting ? {waiting: true} : null;
            })(document, 0)
            """;

    private static final String UCAS_PERSONAL_SPACE = """
            (() => {
              if (location.origin !== 'https://mooc.ucas.edu.cn' || !/^\\/portal\\/?$/.test(location.pathname)
                  || window.easyDdlCourseSpace) return;
              window.easyDdlCourseSpace = true;
              window.addEventListener('click', event => {
                const link = event.target.closest?.('a, button, [role=button]');
                if (!link || link.textContent.trim() !== '个人空间') return;
                event.preventDefault();
                event.stopImmediatePropagation();
                location.assign('https://mooc.ucas.edu.cn/courselist/mycourse');
              }, true);
            })()
            """;

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        if (page != null) page.saveState(saved);
        if (recovered != null) saved.putString(RECOVERED, recovered);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (provider == null) return;
        CourseSyncJob.beginInteractive(this, this, provider);
        if (returnReviewRemembered) CourseReturnReviews.ensurePending(this, -1, address);
        if (connecting && page != null && !pageLoadFailed && CourseLinks.studyPage(page.getUrl())) discoverAfterLogin(page.getUrl());
    }

    @Override protected void onStop() {
        visible = false;
        loginProbe++;
        if (discovery != null) {
            discoveryGeneration++;
            discovery.close();
            discovery = null;
            automaticStarted = false;
        }
        CourseSyncJob.endInteractive(this, this);
        super.onStop();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE) return;
        Uri[] files = WebChromeClient.FileChooserParams.parseResult(result, data);
        finishFile(draft == null ? files : CourseAnswerDraft.selectedFiles(files));
    }

    private void finishFile(Uri[] files) {
        var callback = fileRequest;
        fileRequest = null;
        if (callback != null) callback.onReceiveValue(files);
    }

    @Override public void onBackPressed() {
        if (draft != null) draft.confirmLeave(this::finish);
        else if (connecting) finish();
        else if (page != null && page.canGoBack()) page.goBack();
        else finish();
    }

    @Override protected void onDestroy() {
        if (isFinishing() && returnReviewRemembered) CourseReturnReviews.ensurePending(this, -1, address);
        if (discovery != null) discovery.close();
        if (draft != null) draft.clearDocument();
        finishFile(null);
        if (page != null) {
            page.stopLoading();
            if (page.getParent() instanceof LinearLayout parent) parent.removeView(page);
            page.destroy();
        }
        super.onDestroy();
    }

    private void openAttachment(String url, int generation, int attempt) {
        if (page == null || pageGeneration != generation || !url.equals(page.getUrl()) || attachmentId == null) return;
        String script = "(() => { const easyDdlOpenAttachment = " + org.json.JSONObject.quote(attachmentId)
                + "; return " + detailScript + "; })()";
        page.evaluateJavascript(script, result -> {
            if (page == null || pageGeneration != generation || !url.equals(page.getUrl())) return;
            if ("true".equals(result)) attachmentId = null;
            else if (attempt < 6) page.postDelayed(() -> openAttachment(url, generation, attempt + 1), 350);
        });
    }

    private void readWorkDetail(String url, int generation, int attempt) {
        page.postDelayed(() -> {
            if (isDestroyed() || isFinishing() || generation != pageGeneration || !url.equals(page.getUrl())) return;
            page.evaluateJavascript(detailScript, raw -> {
                if (isDestroyed() || isFinishing() || generation != pageGeneration || !url.equals(page.getUrl())) return;
                if (raw != null && !raw.equals(lastWorkDetail)) {
                    lastWorkDetail = raw;
                    if (!returnReviewRemembered && !"null".equals(raw)) {
                        returnReviewRemembered = CourseReturnReviews.remember(this, -1, address, url);
                    }
                    CourseSync.saveWorkDetail(this, provider, assignmentKey, url, raw);
                }
                if (attempt < 3) readWorkDetail(url, generation, attempt + 1);
            });
        }, attempt == 0 ? 0 : 600);
    }

    private void discoverAfterLogin(String url) {
        if (!visible || automaticStarted || discovery != null || !provider.accepts(url) || !CourseLinks.studyPage(url)) return;
        boolean login = loginOnly();
        var rule = new Preferences(this).rule();
        if (!login && !CourseSync.needed(rule, provider, new CourseSync(this).reviewCourses(rule, provider))) return;
        try {
            String script = CourseSync.asset(this, "chaoxing-courses.js").replace("__EASYDDL_ACTION__", login ? "session" : "list");
            probeCoursePage(url, ++loginProbe, CourseDiscovery.frames(script, !login), login, 0);
        } catch (java.io.IOException unavailable) { toast("无法读取课程列表"); }
    }

    private void probeCoursePage(String url, int probe, String script, boolean login, int attempt) {
        page.postDelayed(() -> {
            if (!currentLoginProbe(url, probe) || automaticStarted) return;
            page.evaluateJavascript(script, raw -> {
                if (!currentLoginProbe(url, probe) || automaticStarted) return;
                var result = CourseDiscovery.object(raw);
                if (result != null && login && "authenticated".equals(result.optString("state"))) returnAfterLogin();
                else if (result != null && !login) startDiscovery(false);
                else if (attempt < 7) probeCoursePage(url, probe, script, login, attempt + 1);
                else if (login) showEntryProblem("暂未确认课程平台登录。可点击「同步课程」重试或返回应用。");
            });
        }, login && attempt == 0 ? 0 : 700);
    }

    private boolean currentLoginProbe(String url, int probe) {
        return visible && !isDestroyed() && !isFinishing() && !pageLoadFailed
                && probe == loginProbe && url.equals(page.getUrl());
    }

    private void openCampusCatalog(boolean requested) {
        catalogHandoffStarted = true;
        loginProbe++;
        CookieManager.getInstance().flush();
        if (requested) toast("正在打开国科大在线课程目录…");
        page.loadUrl(provider.catalog);
    }

    private boolean loginOnly() {
        return connecting && provider == Provider.UCAS && assignmentKey == null && notice == null && recoveryScope == null;
    }

    private void returnAfterLogin() {
        automaticStarted = true;
        CookieManager.getInstance().flush();
        var sync = new CourseSync(this);
        sync.verifiedCourseSession(provider);
        sync.checkSoon(provider);
        toast("已登录国科大在线，正在后台同步。");
        finish();
    }

    private void startDiscovery(boolean requested) {
        if (!visible || !provider.active()) return;
        if (loginOnly()) {
            String current = page.getUrl();
            if (!pageLoadFailed && CourseLinks.catalogPage(current)) {
                if (requested) toast("正在核对课程目录…");
                discoverAfterLogin(current);
            } else openCampusCatalog(requested);
            return;
        }
        if (!currentRecovery()) {
            if (requested) toast("课程汇入范围已更新，请返回EasyDDL。");
            return;
        }
        if (discovery != null || resolvingDiscovery) { if (requested) toast("正在同步课程"); return; }
        automaticStarted = true;
        if (assignmentKey != null) refreshEntry = false;
        if (requested && assignmentKey != null) {
            resolvingDiscovery = true;
            CourseSync.resolveTarget(this, address, resolved -> {
                resolvingDiscovery = false;
                if (visible && !isFinishing() && !isDestroyed()) runDiscovery(true, resolved.list());
            });
        } else runDiscovery(requested, null);
    }

    private void runDiscovery(boolean requested, String list) {
        var focused = notice == null ? null : noticeReview();
        if (notice != null && focused == null) { finish(); return; }
        int attempt = ++discoveryGeneration;
        try {
            discovery = new CourseDiscovery(this, provider, focused, report -> {
                if (attempt != discoveryGeneration) return;
                discovery = null;
                if (isFinishing() || isDestroyed()) return;
                if (report.state() == CourseSync.State.LOGIN) {
                    automaticStarted = false;
                    toast("请在EasyDDL内完成课程平台登录");
                    return;
                }
                if (focused != null) { finish(); return; }
                if (recoveryScope != null && currentRecovery() && (report.verified() || !report.refs().isEmpty())) {
                    recordRecovered(report);
                    if (provider == Provider.UCAS) { finish(); return; }
                }
                if (assignmentKey != null && !requested) {
                    int generation = pageGeneration;
                    CourseSync.resolveTarget(this, address, resolved -> {
                        if (isFinishing() || isDestroyed() || generation != pageGeneration) return;
                        String target = resolved.launch();
                        if (!address.equals(target) && !target.equals(page.getUrl())) page.loadUrl(target);
                    });
                }
                if (list != null) toast(report.verified() ? "已核对该作业的提交状态" : "暂未读到该作业的提交状态");
                else if (assignmentKey == null && !new CourseSync(this).reviewCourses(new Preferences(this).rule(), provider).isEmpty()) {
                    if (report.verified()) toast("已核对已有作业的提交状态");
                    else if (requested) toast("暂未核对到已有作业的提交状态");
                } else if (assignmentKey == null && CourseSync.rosterOnly(new Preferences(this).rule(), provider)) {
                    toast(report.verified() ? "已核对本学期课程目录" : "最新学期课程目录待核对");
                } else if (report.verified()) toast("已检查 " + report.checked() + "/" + report.total() + " 门 · 收录 " + report.added() + " 项");
                else if (requested || assignmentKey != null) toast("课程页暂不可用，可重试同步");
            });
            if (list != null) discovery.startAssignmentList(list, assignmentKey);
            else discovery.start();
            if (requested) toast(list == null ? "正在检查课程作业" : "正在核对这项作业");
        } catch (java.io.IOException | RuntimeException unavailable) {
            if (discovery != null) discovery.close();
            discovery = null;
            toast("无法启动课程同步");
        }
    }

    private boolean currentRecovery() {
        if (recoveryScope == null) return true;
        var rule = new Preferences(this).rule();
        return CourseSync.needed(rule, provider) && recoveryScope.equals(CourseProgress.scope(rule, provider));
    }

    private CourseSync.NoticeReview noticeReview() {
        try (var inbox = new InboxStore(this)) {
            var plan = new CourseSync(this).noticeReview(inbox.rememberedEntry(notice), new Preferences(this).rule(), System.currentTimeMillis());
            return plan != null && plan.target().provider() == provider && plan.target().course().equals(noticeClass) ? plan : null;
        }
    }

    private void recordRecovered(CourseSync.Report report) {
        var refs = new java.util.LinkedHashMap<Long, AgendaSelection.Ref>();
        var previous = recovered == null ? null : AgendaSelection.stored(recovered);
        if (previous != null) previous.refs().forEach(ref -> refs.put(ref.id(), ref));
        report.refs().forEach(ref -> refs.put(ref.id(), ref));
        try {
            recovered = new AgendaSelection(refs.values().stream().limit(300).collect(java.util.stream.Collectors.toList())).encoded();
            setResult(RESULT_OK, new Intent().putExtra(RECOVERED, recovered).putExtra(CONNECT, provider.name()).putExtra(RECOVERY_SCOPE, recoveryScope));
        } catch (Exception invalid) { toast("课程已检查，本次结果暂不可打开。"); }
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
