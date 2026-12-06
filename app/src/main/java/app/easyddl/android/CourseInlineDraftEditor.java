package app.easyddl.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.view.DragAndDropPermissions;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseLinks;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** A private draft channel attached to one verified course document at a time. */
final class CourseInlineDraftEditor {
    static final int PICK_FILE = 27;
    private static final int SAVE_DELAY = 250;

    private final Activity host;
    private final CourseSummaryDrafts store;
    private final long entry;
    private final String reference;
    private final String key;
    private final Handler main;
    private final Consumer<String> message;
    private final ExecutorService filesWorker = Executors.newSingleThreadExecutor();
    private final Map<String, CourseSummaryDrafts.Edit> edits = new LinkedHashMap<>();
    private final Map<String, CourseSummaryDrafts.Edit> pending = new LinkedHashMap<>();
    private final Map<String, CourseDraftAttachments.File> references = new LinkedHashMap<>();
    private final LinkedHashSet<Uri> permissions = new LinkedHashSet<>();
    private final List<DragAndDropPermissions> drops = new ArrayList<>();
    private final Runnable save = this::flush;
    private final Map<String, Boolean> completeness = new LinkedHashMap<>();
    private final Map<String, String> checkpointed = new LinkedHashMap<>();
    private volatile List<CourseDraftAttachments.Transfer> resources = List.of();
    private String origin;
    private String address;
    private WebView page;
    private WebMessagePort port;
    private record Pick(WebMessagePort port, String slot) {}
    private Pick pick;
    private Runnable confirmedSummary;
    private Submission submission;

    record Submission(String id, CourseChecks.SubmissionStart source, long started, Map<String, String> versions, Runnable summary) {
        boolean departing() { return SystemClock.elapsedRealtime() - started < 7_000; }
        boolean awaiting() { return SystemClock.elapsedRealtime() - started < 20_000; }
    }

    CourseInlineDraftEditor(Activity host, CourseSummaryDrafts store, long entry, String reference, Handler main, Consumer<String> message) {
        this.host = host;
        this.store = store;
        this.entry = entry;
        this.reference = reference;
        this.main = main;
        this.message = message;
        var saved = store.findEditor(entry, CourseLinks.assignmentKey(reference));
        key = saved.key();
        origin = saved.origin();
        for (var edit : saved.edits()) edits.put(edit.slot(), edit);
    }

    boolean hasEdits() { return !edits.isEmpty(); }

    boolean hasBackup() {
        return hasEdits() && pending.isEmpty() && completeness.values().stream().noneMatch(value -> !value);
    }

    void associateSummary(String text, List<CourseDraftAttachments.File> files, Runnable confirmed) {
        var identity = new JSONArray();
        identity.put(text);
        for (var file : files) identity.put(new JSONArray(List.of(file.address().toString(), file.name())));
        String digest;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            digest = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
        if (!hasEdits()) origin = digest;
        if (origin.equals(digest)) confirmedSummary = confirmed;
    }

    void attach(WebView view, String document, String token) {
        if (view == page && document.equals(address) && port != null) return;
        detach();
        page = view;
        address = document;
        var target = URI.create(document);
        var channel = view.createWebMessageChannel();
        port = channel[0];
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort from, WebMessage value) {
                if (current(from)) receive(value.getData());
            }
        }, main);
        view.postWebMessage(new WebMessage("EasyDDL local editor " + token + " " + document,
                new WebMessagePort[]{channel[1]}), Uri.parse(target.getScheme() + "://" + target.getRawAuthority()));
    }

    boolean attachedTo(WebView view) { return view == page && current(port); }

    private boolean current(WebMessagePort from) {
        return from != null && from == port && page != null && address.equals(page.getUrl());
    }

    private void receive(String value) {
        if (value == null) return;
        try {
            var data = new JSONObject(value);
            if (data.has("prepareSubmit")) {
                prepareSubmit(data);
            } else if (data.has("cancelSubmit")) {
                if (submission != null && submission.id().equals(data.optString("cancelSubmit"))) submission = null;
            } else if (data.optBoolean("ready")) {
                if (hasEdits()) sendEdits(List.copyOf(edits.values()), true);
            } else if (data.has("edit")) {
                receiveEdit(data);
            } else if (data.has("pick")) {
                choose(data.optString("pick"));
            } else if (data.optBoolean("unmatched")) {
                message.accept("本机草稿仍保留，当前课程页面暂时无法对应答题区。");
            }
        } catch (JSONException invalid) {
            // The draft channel only accepts structured editor events.
        }
    }

    private void receiveEdit(JSONObject state) throws JSONException {
        String slot = state.getString("edit");
        if (slot.isBlank()) return;
        checkpointed.remove(slot);
        if (submission != null && submission.versions().containsKey(slot)) submission = null;
        String text = state.getString("text"), baseline = state.getString("baseline");
        var selected = new ArrayList<CourseDraftAttachments.File>();
        var refs = state.getJSONArray("refs");
        for (int i = 0; i < refs.length(); i++) {
            var file = references.get(refs.getString(i));
            if (file == null) return;
            if (!selected.contains(file)) selected.add(file);
        }
        completeness.put(slot, state.optBoolean("complete"));
        var edit = new CourseSummaryDrafts.Edit(slot, baseline, new CourseSummaryDrafts.Answer(text, selected));
        if (selected.isEmpty() && baseline.equals(text)) edits.remove(slot);
        else {
            edits.put(slot, edit);
            if (state.optBoolean("complete") && !state.isNull("checkpoint")) checkpointed.put(slot, state.optString("checkpoint"));
        }
        pending.put(slot, edit);
        main.removeCallbacks(save);
        if (state.optBoolean("acknowledged")) {
            if (flush() && !hasEdits() && confirmedSummary != null) {
                var confirmed = confirmedSummary;
                confirmedSummary = null;
                confirmed.run();
            }
        } else main.postDelayed(save, SAVE_DELAY);
    }

    private void prepareSubmit(JSONObject request) throws JSONException {
        String id = request.optString("prepareSubmit");
        if (!id.matches("[0-9a-f]{32}")) return;
        submission = null;
        var slots = request.optJSONArray("slots");
        var versions = new LinkedHashMap<String, String>();
        if (slots != null && slots.length() > 0 && flush()) {
            for (int index = 0; index < slots.length(); index++) {
                String slot = slots.getString(index);
                var edit = edits.get(slot);
                if (edit == null || !id.equals(checkpointed.get(slot)) || versions.containsKey(slot)) break;
                versions.put(slot, edit.revision());
            }
            if (slots.length() == versions.size()) {
                var summary = versions.keySet().equals(edits.keySet()) ? confirmedSummary : null;
                var click = new CourseChecks.SubmissionStart(System.currentTimeMillis(), address, request.optJSONObject("before"));
                submission = new Submission(id, click, SystemClock.elapsedRealtime(), Map.copyOf(versions), summary);
            }
        }
        checkpointed.clear();
        var prepared = submission;
        var target = port;
        if (prepared == null) {
            replyPrepared(target, id, false);
            return;
        }
        var app = host.getApplicationContext();
        filesWorker.execute(() -> {
            var source = prepared.source();
            CourseReturnReviews.rememberSubmission(app, entry, reference, source.document(), source.sentAt());
            main.post(() -> {
                if (current(target)) replyPrepared(target, id, submission == prepared);
            });
        });
    }

    private static void replyPrepared(WebMessagePort target, String id, boolean ready) {
        try {
            var prepared = new JSONObject().put("id", id).put("ready", ready);
            target.postMessage(new WebMessage(new JSONObject().put("submitPrepared", prepared).toString()));
        } catch (JSONException | IllegalStateException unavailable) {
            // The page has its own timeout if its reply port is no longer available.
        }
    }

    Submission takeSubmission() {
        var departing = submission;
        submission = null;
        return departing != null && departing.departing() ? departing : null;
    }

    void confirmReturned(Submission submitted) {
        if (!submitted.awaiting() || !flush()) return;
        try {
            var result = store.retireEditor(key, submitted.versions());
            edits.clear();
            for (var edit : result.remaining().edits()) edits.put(edit.slot(), edit);
            origin = result.remaining().origin();
            if (result.removed() == submitted.versions().size() && !hasEdits()
                    && submitted.summary() != null && confirmedSummary == submitted.summary()) {
                confirmedSummary = null;
                submitted.summary().run();
            }
        } catch (RuntimeException unavailable) {
            message.accept("本机作答草稿暂时无法清理。");
        }
    }

    private void choose(String slot) {
        if (slot.isBlank() || pick != null) return;
        pick = new Pick(port, slot);
        try {
            var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            host.startActivityForResult(intent, PICK_FILE);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            pick = null;
            message.accept("系统文件选择器暂不可用。");
        }
    }

    void fileResult(int result, Intent data) {
        var requested = pick;
        pick = null;
        if (requested == null || !current(requested.port()) || result != Activity.RESULT_OK || data == null) return;
        add(requested.slot(), CourseDraftAttachments.selected(data.getClipData(), data.getData()), null,
                (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
    }

    void add(String slot, List<Uri> uris, DragAndDropPermissions grant, boolean mayPersist) {
        if (uris.isEmpty() || slot.isBlank() || !current(port)) {
            if (grant != null) grant.release();
            return;
        }
        if (grant != null) drops.add(grant);
        var target = port;
        filesWorker.execute(() -> {
            var files = CourseDraftAttachments.describe(host.getContentResolver(), uris);
            main.post(() -> {
                if (!current(target)) return;
                if (mayPersist) permissions.addAll(uris);
                sendEdits(List.of(new CourseSummaryDrafts.Edit(slot, "", new CourseSummaryDrafts.Answer("", files))), false);
            });
        });
    }

    private void sendEdits(List<CourseSummaryDrafts.Edit> values, boolean restore) {
        try {
            var rows = new JSONArray();
            var batches = new ArrayList<>(resources);
            for (var edit : values) {
                var transfer = new CourseDraftAttachments.Transfer(host.getContentResolver(), address, edit.answer().files());
                remember(transfer);
                if (!edit.answer().files().isEmpty()) batches.add(transfer);
                rows.put(new JSONObject().put("slot", edit.slot()).put("baseline", edit.baseline())
                        .put("text", edit.answer().text()).put("files", new JSONArray(transfer.manifest())));
            }
            resources = List.copyOf(batches);
            port.postMessage(new WebMessage(new JSONObject().put("edits", rows).put("restore", restore).toString()));
        } catch (JSONException | IllegalStateException unavailable) {
            message.accept("本机草稿仍保留，课程页面暂时无法接收。");
        }
    }

    void remember(CourseDraftAttachments.Transfer batch) { references.putAll(batch.references()); }

    WebResourceResponse respond(WebResourceRequest request) {
        for (var resource : resources) {
            if (resource.references().containsKey(request.getUrl().toString())) return resource.respond(request);
        }
        return CourseDraftAttachments.unavailable();
    }

    boolean flush() {
        main.removeCallbacks(save);
        if (pending.isEmpty()) return true;
        try {
            store.saveEditor(entry, key, origin, List.copyOf(pending.values()), List.copyOf(permissions));
            pending.clear();
            permissions.clear();
            return true;
        } catch (RuntimeException unavailable) {
            message.accept("本机作答草稿暂时无法保存。");
            return false;
        }
    }

    void detach() {
        flush();
        submission = null;
        checkpointed.clear();
        if (port != null) port.close();
        port = null;
        page = null;
        address = null;
        for (var resource : resources) resource.revoke();
        resources = List.of();
        references.clear();
        for (var drop : drops) drop.release();
        drops.clear();
    }

    void close() {
        detach();
        filesWorker.shutdown();
    }
}
