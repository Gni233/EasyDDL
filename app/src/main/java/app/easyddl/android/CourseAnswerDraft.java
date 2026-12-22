package app.easyddl.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.webkit.JsResult;
import android.webkit.WebView;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.IOException;
import java.util.UUID;
import java.util.function.Consumer;

/** Installs the local editor only in a verified document for the selected assignment. */
final class CourseAnswerDraft {
    private final Activity host;
    private final String token;
    private final Provider provider;
    private final String assignment;
    private final String script;
    private final String inspect;
    private final String summaryAnswer;
    private final String cancelSummary;
    private final String confirmedSummary;
    private WebView document;
    private int generation;
    private boolean reading;
    private AlertDialog prompt;

    CourseAnswerDraft(Activity host, Provider provider, String assignment, String detailScript) {
        this.host = host;
        this.provider = provider;
        this.assignment = assignment;
        token = UUID.randomUUID().toString().replace("-", "");
        String asset;
        try { asset = CourseSync.asset(host, "chaoxing-local-draft.js").replace("__EASYDDL_DRAFT_TOKEN__", token)
                    .replace("__EASYDDL_DRAFT_APPEARANCE__", "android"); }
        catch (IOException unavailable) { asset = null; }
        script = asset == null || detailScript == null ? asset
                : "(() => { const easyDdlReadCourseSubmission = () => { const easyDdlSubmissionStatusOnly = true; return "
                + detailScript + "; }; " + asset + "; })()";
        String key = "window.easyDdlDraft_" + token;
        inspect = "typeof " + key + " === 'function' ? " + key + "() : false";
        summaryAnswer = "window.easyDdlSummaryAnswer_" + token;
        cancelSummary = "window.easyDdlCancelSummary_" + token;
        confirmedSummary = "window.easyDdlConfirmedSummary_" + token;
    }

    boolean accepted(String address) {
        if (!provider.accepts(address) || !CourseLinks.studyPage(address)) return false;
        String key = CourseLinks.assignmentKey(address);
        return CourseLinks.assignmentMatch(assignment, key) == 2 || CourseLinks.issuedAnswerOf(assignment, key);
    }

    static Uri[] selectedFiles(Uri[] files) {
        if (files == null || files.length == 0) return null;
        for (Uri file : files) {
            if (file == null || !"content".equalsIgnoreCase(file.getScheme())) return null;
        }
        return files;
    }

    void install(WebView page, String address) {
        install(page, address, null);
    }

    void install(WebView page, String address, Runnable ready) {
        if (script == null || !address.equals(page.getUrl()) || !accepted(address)) return;
        document = page;
        int requested = generation;
        page.evaluateJavascript(script, ignored -> {
            if (ready != null && requested == generation && installedIn(page, address)) ready.run();
        });
    }

    String token() { return token; }

    void dropSlot(WebView page, float x, float y, Consumer<String> result) {
        String address = page.getUrl();
        if (address == null || !installedIn(page, address)) {
            result.accept("");
            return;
        }
        String drop = "window.easyDdlDropSlot_" + token;
        int requested = generation;
        page.evaluateJavascript("typeof " + drop + " === 'function' ? " + drop + "(" + x + "," + y + ") : ''", raw -> {
            String slot = "";
            if (requested == generation && installedIn(page, address) && raw != null) {
                try { slot = new JSONArray("[" + raw + "]").optString(0); }
                catch (JSONException ignored) { }
            }
            result.accept(slot);
        });
    }

    boolean installedIn(WebView page, String address) {
        return document == page && address.equals(page.getUrl()) && accepted(address);
    }

    void transferSummary(WebView page, String address, String text, String manifest, String id, Consumer<String> result) {
        if (!installedIn(page, address)) {
            result.accept("false");
            return;
        }
        int requested = generation;
        String expression = "typeof " + summaryAnswer + " === 'function' ? " + summaryAnswer + "("
                + JSONObject.quote(address) + "," + JSONObject.quote(text) + "," + manifest + "," + JSONObject.quote(id) + ") : null";
        page.evaluateJavascript(expression, value -> {
            if (requested == generation && address.equals(page.getUrl())) result.accept(value);
        });
    }

    void sendSummary(WebView page, String address, String id, String action, Consumer<Boolean> result) {
        if (!installedIn(page, address)) {
            result.accept(false);
            return;
        }
        int requested = generation;
        String send = "window.easyDdlSendAnswer_" + token;
        page.evaluateJavascript("typeof " + send + " === 'function' && " + send + "(" + JSONObject.quote(address)
                + "," + JSONObject.quote(id) + "," + JSONObject.quote(action) + ")", value -> {
            if (requested == generation && address.equals(page.getUrl())) result.accept("true".equals(value));
        });
    }

    void cancelSummary(String id, Consumer<Boolean> result) {
        var page = document;
        String address = page == null ? null : page.getUrl();
        if (address == null || !accepted(address)) {
            result.accept(false);
            return;
        }
        int requested = generation;
        String expression = "typeof " + cancelSummary + " === 'function' && " + cancelSummary + "(" + JSONObject.quote(id) + ")";
        page.evaluateJavascript(expression, value -> {
            if (requested == generation && address.equals(page.getUrl())) result.accept("true".equals(value));
        });
    }

    void confirmSummary(WebView page, String address, String id, Consumer<Boolean> result) {
        if (!installedIn(page, address)) {
            result.accept(false);
            return;
        }
        int requested = generation;
        String expression = "typeof " + confirmedSummary + " === 'function' && "
                + confirmedSummary + "() === " + JSONObject.quote(id);
        page.evaluateJavascript(expression, value -> {
            if (requested == generation && address.equals(page.getUrl())) result.accept("true".equals(value));
        });
    }

    void clearDocument() {
        ++generation;
        document = null;
        reading = false;
        if (prompt != null) prompt.cancel();
    }

    void confirmLeave(Runnable leave) {
        confirmLeave(leave, false);
    }

    void confirmLeave(Runnable leave, boolean summaryBackedUp) {
        confirmLeave(leave, summaryBackedUp, false);
    }

    void confirmLeave(Runnable leave, boolean summaryBackedUp, boolean inlineBackedUp) {
        if (reading || prompt != null) return;
        var page = document;
        if (page == null || !accepted(page.getUrl())) {
            leave.run();
            return;
        }
        int requested = generation;
        reading = true;
        page.evaluateJavascript(inspect, value -> {
            if (requested != generation || host.isFinishing() || host.isDestroyed()) return;
            reading = false;
            if ("false".equals(value)) leave.run();
            else confirm(leave, () -> {}, summaryBackedUp, inlineBackedUp);
        });
    }

    boolean beforeUnload(WebView page, String address, JsResult result) {
        return beforeUnload(page, address, result, false);
    }

    boolean beforeUnload(WebView page, String address, JsResult result, boolean summaryBackedUp) {
        return beforeUnload(page, address, result, summaryBackedUp, false);
    }

    boolean beforeUnload(WebView page, String address, JsResult result, boolean summaryBackedUp, boolean inlineBackedUp) {
        if (page != document || !accepted(address)) return false;
        confirm(result::confirm, result::cancel, summaryBackedUp, inlineBackedUp);
        return true;
    }

    private void confirm(Runnable leave, Runnable stay, boolean summaryBackedUp, boolean inlineBackedUp) {
        if (host.isFinishing() || host.isDestroyed() || prompt != null) {
            stay.run();
            return;
        }
        var dialog = new AlertDialog.Builder(host)
                .setTitle("作答未保存")
                .setMessage(inlineBackedUp ? "作答草稿保存在本机，可以返回这项作业继续编辑。"
                        : summaryBackedUp ? "这台设备保留了事项摘要草稿。此作答页后来新增的内容会丢失。"
                        : "离开后，未保存的答案和附件会丢失。")
                .setNegativeButton("继续作答", (source, which) -> { prompt = null; stay.run(); })
                .setPositiveButton("离开", (source, which) -> { prompt = null; leave.run(); })
                .setOnCancelListener(source -> stay.run())
                .create();
        prompt = dialog;
        dialog.setOnDismissListener(source -> { if (prompt == dialog) prompt = null; });
        dialog.show();
    }
}
