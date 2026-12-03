package app.luohui.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.webkit.JsResult;
import android.webkit.WebView;

import app.luohui.core.CourseLinks;
import app.luohui.core.CourseLinks.Provider;

import java.io.IOException;
import java.util.UUID;

/** Installs the local editor only in a verified document for the selected assignment. */
final class CourseAnswerDraft {
    private final Activity host;
    private final Provider provider;
    private final String assignment;
    private final String script;
    private final String inspect;
    private WebView document;
    private int generation;
    private boolean reading;
    private AlertDialog prompt;

    CourseAnswerDraft(Activity host, Provider provider, String assignment) {
        this.host = host;
        this.provider = provider;
        this.assignment = assignment;
        String token = UUID.randomUUID().toString().replace("-", "");
        String asset;
        try { asset = CourseSync.asset(host, "chaoxing-local-draft.js").replace("__EASYDDL_DRAFT_TOKEN__", token); }
        catch (IOException unavailable) { asset = null; }
        script = asset;
        String key = "window.easyDdlDraft_" + token;
        inspect = "typeof " + key + " === 'function' ? " + key + "() : false";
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
        if (script == null || !address.equals(page.getUrl()) || !accepted(address)) return;
        document = page;
        page.evaluateJavascript(script, null);
    }

    void clearDocument() {
        ++generation;
        document = null;
        reading = false;
        if (prompt != null) prompt.cancel();
    }

    void confirmLeave(Runnable leave) {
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
            else confirm(leave, () -> {});
        });
    }

    boolean beforeUnload(WebView page, String address, JsResult result) {
        if (page != document || !accepted(address)) return false;
        confirm(result::confirm, result::cancel);
        return true;
    }

    private void confirm(Runnable leave, Runnable stay) {
        if (host.isFinishing() || host.isDestroyed() || prompt != null) {
            stay.run();
            return;
        }
        var dialog = new AlertDialog.Builder(host)
                .setTitle("作答未保存")
                .setMessage("离开后，未保存的答案和附件会丢失。")
                .setNegativeButton("继续作答", (source, which) -> { prompt = null; stay.run(); })
                .setPositiveButton("离开", (source, which) -> { prompt = null; leave.run(); })
                .setOnCancelListener(source -> stay.run())
                .create();
        prompt = dialog;
        dialog.setOnDismissListener(source -> { if (prompt == dialog) prompt = null; });
        dialog.show();
    }
}
