using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;

internal sealed class WindowsCourseEditor : IDisposable
{
    private readonly WindowsEditorDraftStore store;
    private readonly Dictionary<string, WindowsEditorDraftStore.Edit> saved;
    private readonly Dictionary<string, WindowsEditorDraftStore.Edit> pending = new Dictionary<string, WindowsEditorDraftStore.Edit>();
    private readonly Dictionary<string, string> offers = new Dictionary<string, string>();
    private readonly Dictionary<string, string> missingFiles = new Dictionary<string, string>();
    private readonly HashSet<string> incomplete = new HashSet<string>();
    private readonly Dictionary<string, string> checkpointed = new Dictionary<string, string>();
    private readonly Timer writeDelay = new Timer { Interval = 250 };
    private readonly CoreWebView2 view;
    private readonly Func<bool> current;
    private readonly Action<string> report;
    private readonly string function;
    private string summaryId, summaryStamp;
    private bool reportedBackup;
    private bool disposed;
    private WindowsSubmission submission;

    internal WindowsCourseEditor(WindowsEditorDraftStore store, CoreWebView2 view, string token, Func<bool> current, Action<string> report)
    {
        this.store = store;
        this.view = view;
        this.current = current;
        this.report = report;
        function = "window.easyDdlDesktopEditor_" + token;
        saved = store.Read();
        foreach (string slot in saved.Keys) offers.Add(slot, Guid.NewGuid().ToString("N"));
        writeDelay.Tick += delegate { Flush(); };
    }

    internal bool HasSavedEdits { get { return saved.Count != 0; } }
    internal bool HasBackup { get { return HasSavedEdits && pending.Count == 0 && incomplete.Count == 0; } }

    internal Task Offer()
    {
        return Invoke("offer", saved.Select(pair => new {
            slot = pair.Key, id = offers[pair.Key], baseline = pair.Value.baseline, text = pair.Value.text
        }).ToArray());
    }

    internal void BindSummary(string id, string text, string[] files)
    {
        summaryId = id;
        summaryStamp = WindowsEditorDraftStore.Digest(WindowsEditorDraftStore.Json.Serialize(new { text, files }));
    }

    internal async Task Receive(string value, CoreWebView2WebMessageReceivedEventArgs message)
    {
        if (disposed || !current()) return;
        var update = WindowsEditorDraftStore.Json.Deserialize<Signal>(value);
        if (update == null) return;
        if (update.cancelSubmit != null)
        {
            if (submission != null && submission.Id == update.cancelSubmit) submission = null;
            return;
        }
        if (update.prepareSubmit != null)
        {
            PrepareSubmission(update);
            var prepared = submission;
            if (prepared != null && prepared.Document != null)
            {
                report("WORK_SUBMIT_STARTED\t" + prepared.Id + "\t" + prepared.SentAt);
                await Task.WhenAny(prepared.Recorded.Task, Task.Delay(200));
            }
            if (!disposed && current())
                await Invoke("submitPrepared", new { id = update.prepareSubmit, ready = prepared != null && submission == prepared });
            return;
        }
        if (update.restore != null)
        {
            var slot = offers.FirstOrDefault(pair => pair.Value == update.restore).Key;
            if (slot != null) await Restore(slot, update.restore);
            return;
        }
        if (update.unmatched)
        {
            report("WORK_EDITOR_UNMATCHED");
            return;
        }
        if (IsSlot(update.unavailable))
        {
            Unavailable(update.unavailable);
            return;
        }
        if (!IsSlot(update.edit) || update.text == null || update.baseline == null || update.refs == null || update.count < 0) return;
        checkpointed.Remove(update.edit);
        if (submission != null && submission.Versions.ContainsKey(update.edit)) submission = null;
        if (offers.ContainsKey(update.edit))
        {
            incomplete.Add(update.edit);
            PublishBackup();
            return; // An explicit restore can still recover the previous local answer.
        }
        var files = new List<string>();
        if (update.count > 0)
        {
            var selected = message.AdditionalObjects;
            if (selected.Count != update.count) { Unavailable(update.edit); return; }
            foreach (var valueObject in selected)
            {
                var file = valueObject as CoreWebView2File;
                if (file == null || !IsFilePath(file.Path)) { Unavailable(update.edit); return; }
                if (!files.Contains(file.Path, StringComparer.OrdinalIgnoreCase)) files.Add(file.Path);
            }
        }
        foreach (string reference in update.refs)
        {
            string file;
            if (reference == null || !missingFiles.TryGetValue(reference, out file)) return;
            if (!files.Contains(file, StringComparer.OrdinalIgnoreCase)) files.Add(file);
        }
        incomplete.Remove(update.edit);
        WindowsEditorDraftStore.Edit previous;
        if (!pending.TryGetValue(update.edit, out previous)) saved.TryGetValue(update.edit, out previous);
        var origin = previous == null ? null : previous.origin;
        if (summaryId != null && update.summary == summaryId) origin = summaryStamp;
        var empty = update.baseline == update.text && files.Count == 0;
        pending[update.edit] = empty ? null : new WindowsEditorDraftStore.Edit {
            revision = Guid.NewGuid().ToString("N"), baseline = update.baseline, text = update.text, files = files.ToArray(),
            origin = update.acknowledged ? null : origin
        };
        if (!empty && update.checkpoint != null) checkpointed[update.edit] = update.checkpoint;
        if (update.acknowledged)
        {
            Flush();
            if (!pending.ContainsKey(update.edit) && origin != null && origin == summaryStamp)
            {
                report("WORK_NATIVE_DRAFT_CONFIRMED\t" + summaryId);
                summaryId = summaryStamp = null;
            }
        }
        else
        {
            if (!disposed) PublishBackup();
            writeDelay.Stop();
            writeDelay.Start();
        }
    }

    private void PrepareSubmission(Signal request)
    {
        submission = null;
        Guid identifier;
        if (!Guid.TryParseExact(request.prepareSubmit, "N", out identifier) || request.slots == null || request.slots.Length == 0) return;
        Flush();
        var versions = new Dictionary<string, string>();
        string summarySlot = null;
        foreach (string slot in request.slots)
        {
            string stamp;
            WindowsEditorDraftStore.Edit edit;
            if (!IsSlot(slot) || versions.ContainsKey(slot) || incomplete.Contains(slot) || pending.ContainsKey(slot)
                || !checkpointed.TryGetValue(slot, out stamp) || stamp != request.prepareSubmit || !saved.TryGetValue(slot, out edit)) return;
            versions.Add(slot, edit.revision);
            if (summaryId != null && edit.origin == summaryStamp) summarySlot = slot;
        }
        checkpointed.Clear();
        submission = new WindowsSubmission(request.prepareSubmit, versions, summarySlot, summarySlot == null ? null : summaryId,
            ChaoxingWorkLinks.ReceiptDocument(view.Source), request.before);
    }

    internal void SubmissionRecorded(string id)
    {
        if (submission != null && submission.Id == id) submission.Recorded.TrySetResult(true);
    }

    internal WindowsSubmission TakeSubmission()
    {
        var prepared = submission;
        submission = null;
        return prepared != null && prepared.Departing ? prepared : null;
    }

    private static bool IsSlot(string slot)
    {
        return slot != null && slot.Length <= 512
            && (slot == "single" || slot.StartsWith("field:", StringComparison.Ordinal) || slot.StartsWith("question:", StringComparison.Ordinal));
    }

    private static bool IsFilePath(string path)
    {
        return !string.IsNullOrWhiteSpace(path) && Path.IsPathRooted(path) && Path.GetPathRoot(path).Length > 1;
    }

    internal void Unavailable(string slot = "")
    {
        incomplete.Add(slot);
        PublishBackup();
        report("WORK_EDITOR_ATTACHMENT_UNAVAILABLE");
    }

    private async Task Restore(string slot, string id)
    {
        var edit = saved[slot];
        var request = new { slot, id };
        var available = new List<string>();
        var missing = new List<string[]>();
        foreach (string file in edit.files)
        {
            if (File.Exists(file)) available.Add(file);
            else
            {
                string reference = Guid.NewGuid().ToString("N");
                missingFiles[reference] = file;
                missing.Add(new[] { reference, Path.GetFileName(file) });
            }
        }
        bool accepted = false;
        try
        {
            if ((available.Count == 0 || await LoadFiles(request, available.ToArray())) && current())
            {
                offers.Remove(slot);
                accepted = await Invoke("apply", new { slot, id, text = edit.text, count = available.Count, missing }) == "true";
                if (accepted) incomplete.Remove(slot);
            }
        }
        catch (Exception failure)
        {
            if (!IsRecoverable(failure)) throw;
        }
        if (!accepted && current())
        {
            offers[slot] = id;
            report("WORK_EDITOR_UNMATCHED");
            await Invoke("failed", request);
        }
        PublishBackup();
    }

    private async Task<bool> LoadFiles(object request, string[] files)
    {
        var json = WindowsEditorDraftStore.Json;
        var response = json.Deserialize<Dictionary<string, object>>(await view.CallDevToolsProtocolMethodAsync("Runtime.evaluate",
            json.Serialize(new { expression = Expression("picker", request) })));
        if (!current()) return false;
        object value, handle;
        var picker = response.TryGetValue("result", out value) ? value as Dictionary<string, object> : null;
        if (picker == null || !picker.TryGetValue("objectId", out handle) || !(handle is string)) return false;
        var objectId = (string)handle;
        var applied = await view.CallDevToolsProtocolMethodAsync("DOM.setFileInputFiles", json.Serialize(new { files, objectId }));
        if (!current()) return false;
        await view.CallDevToolsProtocolMethodAsync("Runtime.releaseObject", json.Serialize(new { objectId }));
        return applied == "{}";
    }

    private string Expression(string action, object value)
    {
        return function + "('" + action + "'," + WindowsEditorDraftStore.Json.Serialize(value) + ")";
    }

    private Task<string> Invoke(string action, object value) { return view.ExecuteScriptAsync(Expression(action, value)); }

    internal void Flush()
    {
        writeDelay.Stop();
        foreach (var pair in pending.ToArray())
        {
            WindowsEditorDraftStore.Edit original;
            saved.TryGetValue(pair.Key, out original);
            try
            {
                store.Replace(pair.Key, original == null ? null : original.revision, pair.Value);
                if (pair.Value == null) saved.Remove(pair.Key);
                else saved[pair.Key] = pair.Value;
                pending.Remove(pair.Key);
            }
            catch (Exception failure)
            {
                if (!IsRecoverable(failure)) throw;
                report("WORK_EDITOR_SAVE_FAILED");
            }
        }
        PublishBackup();
    }

    private void PublishBackup()
    {
        if (disposed) return;
        if (reportedBackup != HasBackup)
        {
            reportedBackup = HasBackup;
            report(reportedBackup ? "WORK_EDITOR_BACKED_UP" : "WORK_EDITOR_UNSAVED");
        }
    }

    internal static bool IsRecoverable(Exception failure)
    {
        return failure is IOException || failure is UnauthorizedAccessException || failure is ArgumentException
            || failure is CryptographicException || failure is InvalidOperationException || failure is COMException
            || failure is NotImplementedException || failure is NotSupportedException;
    }

    public void Dispose()
    {
        if (disposed) return;
        Flush();
        disposed = true;
        writeDelay.Dispose();
    }

    private sealed class Signal
    {
        public Signal() { }
        public string restore { get; set; }
        public string prepareSubmit { get; set; }
        public string cancelSubmit { get; set; }
        public string checkpoint { get; set; }
        public Dictionary<string, object> before { get; set; }
        public string[] slots { get; set; }
        public string unavailable { get; set; }
        public string edit { get; set; }
        public string baseline { get; set; }
        public string text { get; set; }
        public string[] refs { get; set; }
        public int count { get; set; }
        public string summary { get; set; }
        public bool acknowledged { get; set; }
        public bool unmatched { get; set; }
    }
}
