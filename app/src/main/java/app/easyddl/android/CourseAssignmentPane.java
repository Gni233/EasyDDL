package app.easyddl.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.DragEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.Intake;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/** One official page and its live form, owned by the currently open agenda item. */
final class CourseAssignmentPane {
    static final int PICK_FILE = 25;
    private static final String DENIED = "(() => {"
            + "const body=document.body;if(!body || body.querySelector('.detailsHead,.work-detail,.workDetail,.questionLi,.question-stem'))return false;"
            + "const text=(body.innerText||'').trim();return text.length<500 && "
            + "/(?:没有权限访问|无权访问|没有访问权限|无访问权限|您没有权限|访问被拒绝)/.test(text);})()";

    private final Activity host;
    private final long itemId;
    private final String address;
    private final String assignment;
    private final Provider provider;
    private final CourseAnswerDraft draft;
    private final CourseInlineDraftEditor inline;
    private final String detailScript;
    private final String receiptListScript;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout surface;
    private final LinearLayout feedback;
    private final TextView message;
    private final TextView draftNotice;
    private final LinearLayout feedbackActions;
    private final Button retry;
    private Runnable retryAction;
    private WebView page;
    private CourseDiscovery entryDiscovery;
    private CourseDiscovery submissionDiscovery;
    private ValueCallback<Uri[]> fileRequest;
    private record SummaryTransfer(String id, String text, List<CourseDraftAttachments.File> files, boolean backedUp, String action, Runnable confirmed) {}
    private SummaryTransfer summaryTransfer;
    private SummaryTransfer deliveredSummary;
    private final Runnable summaryReview = () -> reviewSummary(null);
    private volatile CourseDraftAttachments.Transfer summaryFiles;
    private int navigation;
    private int load;
    private String loadingAddress;
    private String failed;
    private String lastDetail;
    private volatile CampusPortal portal;
    private boolean handoffQueued;
    private boolean signingIn;
    private boolean returnedAfterLogin;
    private boolean recoveredEntry;
    private boolean askedForLogin;
    private boolean seenAssignment;
    private boolean interactive;
    private boolean closed;
    private CourseChecks.Receipt lastReceipt;
    private ReturnedSubmission returnedSubmission;
    private String redirectedTo;

    private record CampusPortal(String address) {}
    private record ReturnedSubmission(CourseInlineDraftEditor.Submission submitted, CourseChecks.Receipt prior) {}

    static boolean supports(InboxStore.Entry item) {
        return item != null && item.kind() == Intake.Kind.HOMEWORK && !item.demo()
                && !item.general().status().sourceClosed() && CourseLinks.studyPage(item.link())
                && CourseLinks.assignmentKey(item.link()) != null && CourseSync.provider(item.link()) != null;
    }

    CourseAssignmentPane(Activity host, Paper ui, InboxStore.Entry item, CourseSummaryDrafts drafts) {
        this.host = host;
        itemId = item.id();
        address = item.link();
        assignment = CourseLinks.assignmentKey(address);
        provider = CourseSync.provider(address);
        var prior = CourseChecks.detail(host.getFilesDir().toPath(), provider, address, System.currentTimeMillis(),
                ZoneId.systemDefault(), CourseChecks.Condition.WAITING);
        if (prior.unconfirmedAt() == 0) lastReceipt = prior.receipt();
        detailScript = readAsset("chaoxing-work-detail.js");
        draft = new CourseAnswerDraft(host, provider, assignment, detailScript);
        receiptListScript = readAsset("chaoxing-assignments.js");

        surface = ui.column();
        feedback = ui.panel(ui.colors.surface());
        message = ui.text("", 13, ui.colors.muted(), false);
        draftNotice = ui.text("", 13, ui.colors.muted(), false);
        draftNotice.setPaddingRelative(ui.dp(16), ui.dp(5), ui.dp(16), ui.dp(7));
        draftNotice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        draftNotice.setVisibility(View.GONE);
        // Draft-channel errors are independent from the page error/action. Never hide an
        // attachment retry because a later local draft message arrived.
        inline = new CourseInlineDraftEditor(host, drafts, itemId, address, main, this::showDraftNotice);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(feedback, message, 0);
        retry = ui.button("重试草稿和附件", true, view -> {
            var action = retryAction;
            if (action != null) action.run();
        });
        retry.setVisibility(View.GONE);
        feedbackActions = ui.actionRow(
                retry,
                ui.button("重新打开", false, () -> confirmLeave(this::open)),
                ui.quietButton("登录课程平台", () -> confirmLeave(this::login)));
        ui.add(feedback, feedbackActions, 6);
        ui.add(surface, feedback, 0);
        ui.add(surface, draftNotice, 0);
        open();
    }

    private String readAsset(String file) {
        try { return CourseSync.asset(host, file); }
        catch (IOException unavailable) { return null; }
    }

    boolean owns(InboxStore.Entry item) {
        if (item == null || itemId != item.id() || provider != CourseSync.provider(item.link())) return false;
        String current = CourseLinks.assignmentKey(item.link());
        return CourseLinks.assignmentMatch(assignment, current) == 2 || CourseLinks.issuedAnswerOf(assignment, current);
    }

    View view() { return surface; }
    void confirmLeave(Runnable leave) {
        inline.flush();
        reviewSummary(() -> draft.confirmLeave(leave, hasSummaryBackup(), inline.hasBackup()));
    }

    boolean hasDeliveredSummary() { return deliveredSummary != null || inline.hasEdits(); }

    private boolean hasSummaryBackup() { return deliveredSummary != null && deliveredSummary.backedUp(); }

    void useSummaryAnswer(String text, List<CourseDraftAttachments.File> files, boolean backedUp, String action, Runnable confirmed) {
        if (summaryTransfer != null || deliveredSummary != null) {
            show("请在平台作答区确认所选操作。", false);
            return;
        }
        inline.associateSummary(text, files, confirmed);
        if (inline.hasEdits()) {
            show("作答区已有草稿，请核对后确认所选操作。", false);
            return;
        }
        summaryTransfer = new SummaryTransfer(UUID.randomUUID().toString(), text, files, backedUp, action, confirmed);
        if (page == null || !seenAssignment) return;
        String current = page.getUrl();
        if (current != null && current(page, current, navigation) && inline.attachedTo(page)) {
            transferSummary(page, current, navigation, summaryTransfer, 0);
        }
    }

    void showSummary() {
        var transfer = summaryTransfer;
        if (transfer == null) return;
        summaryTransfer = null;
        releaseSummaryFiles();
        draft.cancelSummary(transfer.id(), copied -> {
            if (copied && !closed && summaryTransfer == null) rememberSummary(transfer);
        });
        if ("正在准备附件…".contentEquals(message.getText())) feedback.setVisibility(View.GONE);
    }

    void foreground(boolean active) {
        if (interactive == active) return;
        interactive = active;
        if (active) {
            CourseSyncJob.beginInteractive(host, this, provider);
            if (seenAssignment) CourseReturnReviews.ensurePending(host, itemId, address);
            if (page != null) page.onResume();
            scheduleSummaryReview();
        } else {
            inline.flush();
            main.removeCallbacks(summaryReview);
            if (page != null) page.onPause();
            CourseSyncJob.endInteractive(host, this);
        }
    }

    private void open() {
        if (closed) return;
        if (page == null) createPage();
        resetSubmissionReview();
        if (entryDiscovery != null) entryDiscovery.close();
        entryDiscovery = null;
        WebView current = page;
        current.stopLoading();
        portal = null;
        loadingAddress = null;
        failed = null;
        signingIn = false;
        returnedAfterLogin = false;
        recoveredEntry = false;
        askedForLogin = false;
        int attempt = ++load;
        ++navigation;
        show("正在打开课程作业…", false);
        CourseSync.resolveTarget(host, address, target -> {
            if (!owns(current) || attempt != load) return;
            if (target.launch().equals(address) && CourseLinks.requiresAssignmentLaunch(address)) recoverEntry(current, target.list());
            else loadAssignment(current, target.launch());
        });
    }

    private void loadAssignment(WebView view, String launch) {
        loadingAddress = launch;
        show("正在打开课程作业…", false);
        view.loadUrl(launch);
    }

    private void refreshEntry(WebView view) {
        if (recoveredEntry) {
            show("课程平台拒绝访问这项作业。可重新登录后再试。", true);
            return;
        }
        int attempt = load;
        CourseSync.resolveTarget(host, address, target -> {
            if (owns(view) && attempt == load) recoverEntry(view, target.list());
        });
    }

    private void recoverEntry(WebView view, String list) {
        if (entryDiscovery != null) return;
        recoveredEntry = true;
        show("正在从课程列表重新获取作业入口…", false);
        int attempt = load;
        try {
            entryDiscovery = new CourseDiscovery(host, provider, report -> {
                entryDiscovery = null;
                if (!owns(view) || load != attempt) return;
                if (report.state() == CourseSync.State.LOGIN && !askedForLogin) {
                    login();
                    return;
                }
                if (report.state() != CourseSync.State.READY) {
                    if (CourseLinks.assignmentListFor(assignment, list) && report.state() != CourseSync.State.LOGIN) {
                        recoverEntry(view, null);
                        return;
                    }
                    show(report.state() == CourseSync.State.LOGIN ? "请在 EasyDDL 内登录课程平台后重试。"
                            : "课程列表暂未找到这项作业的入口。", true);
                    return;
                }
                CourseSync.resolveTarget(host, address, target -> {
                    if (!owns(view) || attempt != load) return;
                    if (target.launch().equals(address)) show("课程平台暂未提供可用的作业入口。", true);
                    else loadAssignment(view, target.launch());
                });
            });
            entryDiscovery.refreshAssignmentEntry(address, list);
        } catch (IOException | RuntimeException unavailable) {
            if (entryDiscovery != null) entryDiscovery.close();
            entryDiscovery = null;
            show("暂时无法重新获取作业入口。", true);
        }
    }

    private void login() {
        if (page == null || closed) return;
        resetSubmissionReview();
        if (entryDiscovery != null) entryDiscovery.close();
        entryDiscovery = null;
        ++load;
        askedForLogin = true;
        recoveredEntry = false;
        signingIn = true;
        returnedAfterLogin = false;
        failed = null;
        show("请在这里登录课程平台。", true);
        page.loadUrl(provider.login);
    }

    private void createPage() {
        page = new WebView(host);
        page.setOnDragListener((view, event) -> dropAttachment((WebView) view, event));
        page.setBackgroundColor(android.graphics.Color.WHITE);
        surface.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        CourseDiscovery.configure(page);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (CourseDraftAttachments.HOST.equals(request.getUrl().getHost())) return true;
                String link = request.getUrl().toString();
                if (!request.isForMainFrame()) {
                    var source = portal;
                    return source != null && followPortal(view, CourseLinks.campusHandoff(source.address(), link));
                }
                String secure = CourseLinks.secureCourseTarget(link);
                if (provider.accepts(secure) || CourseLinks.authenticationPage(secure)) {
                    if (request.isRedirect() && provider.accepts(secure)) redirectedTo = secure;
                    if (link.equals(secure)) return false;
                    int started = navigation;
                    main.post(() -> { if (owns(view) && navigation == started) view.loadUrl(secure); });
                } else if (request.hasGesture()) {
                    LinkRouter.external(host, link);
                }
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (CourseDraftAttachments.HOST.equals(request.getUrl().getHost())) {
                    var files = summaryFiles;
                    return files != null && files.references().containsKey(request.getUrl().toString())
                            ? files.respond(request) : inline.respond(request);
                }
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
                closeSubmissionDiscovery();
                followSubmission(url);
                draftNotice.setVisibility(View.GONE);
                inline.detach();
                clearDeliveredSummary();
                releaseSummaryFiles();
                draft.clearDocument();
                finishFile(null);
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
                if (!signingIn) feedback.setVisibility(View.GONE);
                if (portal != null) readPortal(view, url, navigation, 0);
                if (returnedSubmission != null) {
                    reviewSubmission(view, url, navigation, returnedSubmission, 0);
                    return;
                }
                if (assignmentPage(url)) {
                    checkAccess(view, url, navigation);
                } else if (signingIn && !url.equals(provider.login) && provider.accepts(url) && CourseLinks.studyPage(url)) {
                    returnFromLogin(view, url, navigation);
                } else if (!seenAssignment && provider.accepts(url) && CourseLinks.studyPage(url)) {
                    checkAccess(view, url, navigation);
                }
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) fail(view, request.getUrl().toString(), "课程网页暂不可用。");
            }

            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                if (!request.isForMainFrame()) return;
                String url = request.getUrl().toString();
                if (owns(view) && !seenAssignment && !signingIn && provider.accepts(url) && url.equals(loadingAddress)
                        && (error.getStatusCode() == 401 || error.getStatusCode() == 403)) {
                    failed = url;
                    refreshEntry(view);
                } else fail(view, url, "课程平台暂时无法打开。");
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
            @Override public boolean onJsBeforeUnload(WebView view, String url, String message, JsResult result) {
                inline.flush();
                return draft.beforeUnload(view, url, result, hasSummaryBackup(), inline.hasBackup());
            }

            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams options) {
                if (!owns(view) || !draft.accepted(view.getUrl())) {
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
        finishFile(CourseAnswerDraft.selectedFiles(WebChromeClient.FileChooserParams.parseResult(result, data)));
    }

    void inlineFileResult(int result, Intent data) { inline.fileResult(result, data); }

    private boolean dropAttachment(WebView view, DragEvent event) {
        if (event.getAction() == DragEvent.ACTION_DRAG_STARTED) return inline.attachedTo(view) && event.getClipDescription() != null;
        if (event.getAction() != DragEvent.ACTION_DROP) return true;
        var files = CourseDraftAttachments.selected(event.getClipData(), null);
        if (files.isEmpty() || !inline.attachedTo(view)) return false;
        var grant = host.requestDragAndDropPermissions(event);
        draft.dropSlot(view, event.getX(), event.getY(), slot -> {
            if (!inline.attachedTo(view)) {
                if (grant != null) grant.release();
                return;
            }
            inline.add(slot, files, grant, true);
        });
        return true;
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

    private void resetSubmissionReview() {
        closeSubmissionDiscovery();
        inline.takeSubmission();
        returnedSubmission = null;
        redirectedTo = null;
    }

    private void followSubmission(String url) {
        var prepared = inline.takeSubmission();
        boolean course = provider.accepts(url) && CourseLinks.studyPage(url) && !CourseLinks.authenticationPage(url);
        if (prepared != null && course) returnedSubmission = new ReturnedSubmission(prepared, lastReceipt);
        else if (!course || !url.equals(redirectedTo)) returnedSubmission = null;
        redirectedTo = null;
    }

    private void reviewSubmission(WebView view, String url, int generation, ReturnedSubmission returned, int attempt) {
        if (!current(view, url, generation) || returnedSubmission != returned || submissionDiscovery != null) return;
        boolean detail = assignmentPage(url);
        boolean list = !detail && CourseLinks.assignmentListFor(assignment, url);
        String script = detail ? detailScript : list ? receiptListScript : null;
        if (script == null || !returned.submitted().awaiting()) {
            finishSubmissionReview(view, url, generation, returned, null);
            return;
        }
        view.evaluateJavascript(script, raw -> {
            if (!current(view, url, generation) || returnedSubmission != returned) return;
            var proof = CourseDiscovery.object(raw);
            var receipt = CourseChecks.submittedAfterNavigation(provider, assignment, returned.prior(), proof, detail,
                    returned.submitted().source(), System.currentTimeMillis());
            if (receipt == null && attempt < 4 && returned.submitted().awaiting()) {
                main.postDelayed(() -> reviewSubmission(view, url, generation, returned, attempt + 1), 350);
                return;
            }
            if (receipt == null && list && proof != null && continueSubmissionList(view, url, generation, returned, proof)) return;
            finishSubmissionReview(view, url, generation, returned, receipt);
        });
    }

    private boolean continueSubmissionList(WebView view, String url, int generation, ReturnedSubmission returned, JSONObject proof) {
        if (submissionDiscovery != null || !returned.submitted().awaiting() || !CourseSync.recognizable(proof)
                || proof.optString("next").isEmpty() && proof.optString("previous").isEmpty()
                || !CourseChecks.canReviewReturnedList(provider, assignment, returned.prior(), returned.submitted().source(),
                System.currentTimeMillis())) return false;
        try {
            submissionDiscovery = new CourseDiscovery(host.getApplicationContext(), provider, report -> {
                var scanner = submissionDiscovery;
                submissionDiscovery = null;
                if (scanner != null && current(view, url, generation) && returnedSubmission == returned) {
                    finishSubmissionReview(view, url, generation, returned, scanner.submittedListReceipt());
                }
            });
            if (submissionDiscovery.continueSubmittedList(address, url, proof, returned.prior(), returned.submitted().source())) return true;
        } catch (IOException | RuntimeException unavailable) {
            // A new official course check can still update the item later.
        }
        closeSubmissionDiscovery();
        return false;
    }

    private void closeSubmissionDiscovery() {
        if (submissionDiscovery != null) submissionDiscovery.close();
        submissionDiscovery = null;
    }

    private void finishSubmissionReview(WebView view, String url, int generation, ReturnedSubmission returned, CourseChecks.Receipt receipt) {
        returnedSubmission = null;
        if (receipt != null) {
            inline.confirmReturned(returned.submitted());
            lastReceipt = receipt;
            CourseSync.saveAssignmentCheck(host, provider, assignment, receipt, 0, saved -> {});
        }
        if (current(view, url, generation) && assignmentPage(url)) checkAccess(view, url, generation);
    }

    private void checkAccess(WebView view, String url, int generation) {
        view.evaluateJavascript(DENIED, denied -> {
            if (!current(view, url, generation)) return;
            if ("true".equals(denied)) {
                failed = url;
                refreshEntry(view);
                return;
            }
            if (!assignmentPage(url)) return;
            if (!seenAssignment) CourseReturnReviews.remember(host, itemId, address, url);
            seenAssignment = true;
            signingIn = false;
            feedback.setVisibility(View.GONE);
            draft.install(view, url, () -> {
                if (!current(view, url, generation)) return;
                inline.attach(view, url, draft.token());
                if (summaryTransfer != null) transferSummary(view, url, generation, summaryTransfer, 0);
            });
            if (detailScript != null) readDetail(view, url, generation, 0);
        });
    }

    private void transferSummary(WebView view, String url, int generation, SummaryTransfer transfer, int attempt) {
        if (!current(view, url, generation) || summaryTransfer != transfer) return;
        retryAction = null;
        if (!transfer.files().isEmpty() && summaryFiles == null && draft.installedIn(view, url)) {
            summaryFiles = new CourseDraftAttachments.Transfer(host.getContentResolver(), url, transfer.files());
            inline.remember(summaryFiles);
        }
        var files = summaryFiles;
        draft.transferSummary(view, url, transfer.text(), files == null ? "[]" : files.manifest(), transfer.id(), raw -> {
            if (!current(view, url, generation) || summaryTransfer != transfer) return;
            if ("\"loading\"".equals(raw)) {
                if (feedback.getVisibility() != View.VISIBLE) show("正在准备附件…", false);
                main.postDelayed(() -> transferSummary(view, url, generation, transfer, attempt), 450);
                return;
            }
            if ("null".equals(raw) && attempt < 6) {
                main.postDelayed(() -> transferSummary(view, url, generation, transfer, attempt + 1), 450);
                return;
            }
            boolean copied = "true".equals(raw);
            summaryTransfer = null;
            releaseSummaryFiles();
            if (copied) {
                feedback.setVisibility(View.GONE);
                rememberSummary(transfer);
                if (interactive) draft.sendSummary(view, url, transfer.id(), transfer.action(), sent -> {
                    if (!sent && current(view, url, generation)) show("请在平台作答区确认所选操作，草稿仍保留。", false);
                });
                else show("请在平台作答区确认所选操作，草稿仍保留。", false);
            }
            else if ("\"attachments\"".equals(raw)) offerTransferRetry(view, url, generation, transfer,
                    "附件暂时打不开。草稿仍在事项信息里，可重试。");
            else offerTransferRetry(view, url, generation, transfer,
                    "草稿仍在事项信息里。请核对课程平台答题区，或重试。");
        });
    }

    /** Failure stays in place: the same transfer can be retried without retyping or reattaching. */
    private void offerTransferRetry(WebView view, String url, int generation, SummaryTransfer transfer, String text) {
        retryAction = () -> {
            if (!current(view, url, generation) || closed) return;
            summaryTransfer = transfer;
            retryAction = null;
            show("正在重新准备草稿和附件…", false);
            transferSummary(view, url, generation, transfer, 0);
        };
        show(text, true);
    }

    private void rememberSummary(SummaryTransfer transfer) {
        deliveredSummary = transfer;
        scheduleSummaryReview();
    }

    private void scheduleSummaryReview() {
        main.removeCallbacks(summaryReview);
        if (interactive && deliveredSummary != null) main.postDelayed(summaryReview, 1200);
    }

    private void reviewSummary(Runnable after) {
        var sent = deliveredSummary;
        var current = page;
        var url = current == null ? null : current.getUrl();
        if (sent == null || url == null || !draft.installedIn(current, url)) {
            if (after != null) after.run();
            return;
        }
        draft.confirmSummary(current, url, sent.id(), confirmed -> {
            if (confirmed && deliveredSummary == sent) {
                clearDeliveredSummary();
                sent.confirmed().run();
            }
            if (after != null) after.run();
            else scheduleSummaryReview();
        });
    }

    private void clearDeliveredSummary() {
        deliveredSummary = null;
        main.removeCallbacks(summaryReview);
    }

    private void releaseSummaryFiles() {
        var batch = summaryFiles;
        summaryFiles = null;
        if (batch != null) batch.revoke();
    }

    private boolean owns(WebView view) { return !closed && page == view; }

    private boolean current(WebView view, String url, int generation) {
        return owns(view) && navigation == generation && failed == null && url.equals(view.getUrl());
    }

    private void showDraftNotice(String text) {
        draftNotice.setText(text);
        draftNotice.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void show(String text, boolean failed) {
        message.setText(text);
        feedbackActions.setVisibility(failed ? View.VISIBLE : View.GONE);
        retry.setVisibility(failed && retryAction != null ? View.VISIBLE : View.GONE);
        feedback.setVisibility(View.VISIBLE);
    }

    private void fail(WebView view, String url, String summary) {
        if (!owns(view) || url == null || !url.equals(view.getUrl()) && !url.equals(loadingAddress)) return;
        retryAction = null;
        resetSubmissionReview();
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
            if (current(view, url, generation)) recoverEntry(view, target.list());
        });
    }

    private void readDetail(WebView view, String url, int generation, int attempt) {
        if (!current(view, url, generation)) return;
        view.evaluateJavascript(detailScript, raw -> {
            if (!current(view, url, generation)) return;
            if (raw != null && !raw.equals(lastDetail)) {
                lastDetail = raw;
                var detail = CourseDiscovery.object(raw);
                var observed = detail == null ? null : CourseChecks.detailReceipt(provider, assignment, detail, System.currentTimeMillis());
                if (observed != null) lastReceipt = observed;
                CourseSync.saveWorkDetail(host, provider, assignment, url, raw);
            }
            if (attempt < 3) main.postDelayed(() -> readDetail(view, url, generation, attempt + 1), 600);
        });
    }

    private void releasePage() {
        resetSubmissionReview();
        inline.detach();
        clearDeliveredSummary();
        releaseSummaryFiles();
        draft.clearDocument();
        finishFile(null);
        if (page == null) return;
        WebView old = page;
        page = null;
        surface.removeView(old);
        old.destroy();
    }

    void close() {
        if (!closed && seenAssignment) CourseReturnReviews.ensurePending(host, itemId, address);
        foreground(false);
        closed = true;
        summaryTransfer = null;
        portal = null;
        if (entryDiscovery != null) entryDiscovery.close();
        entryDiscovery = null;
        main.removeCallbacksAndMessages(null);
        releasePage();
        inline.close();
    }
}
