using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class ChaoxingAssignmentWindow : Form
{
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly Label state = new Label { Dock = DockStyle.Bottom, AutoSize = true, Padding = new Padding(10) };
    private const int ReceiptPages = 10;
    private string previousDetail;
    private bool closeWithoutCheck;
    private CoreWebView2Controller inline;
    private bool inlineVisible;
    private string pendingDraft;
    private Func<Task> flushDraft;
    private WindowsCourseEditor editor;
    private Action<string> confirmSubmitted;
    private Action<string> continueSubmitted;
    private string requestedAttachment = "";

    internal static int OpenEmbedded(string profile, string reference, IntPtr parent, uint owner, string assignmentKey)
    {
        uint actual;
        if (parent == IntPtr.Zero || GetWindowThreadProcessId(parent, out actual) == 0 || actual != owner)
        {
            Console.WriteLine("WORK_ERROR");
            return 2;
        }
        var awareness = GetWindowDpiAwarenessContext(parent);
        if (awareness != IntPtr.Zero) SetThreadDpiAwarenessContext(awareness);
        Application.EnableVisualStyles();
        using (var context = new ApplicationContext())
        using (var window = new ChaoxingAssignmentWindow())
        {
            var ownerHandle = window.Handle;
            window.Disposed += delegate
            {
                try { if (window.inline != null) window.inline.Close(); }
                finally { context.ExitThread(); }
            };
            EventHandler begin = null;
            begin = async delegate
            {
                Application.Idle -= begin;
                window.ReadInlineCommands(parent);
                try
                {
                    var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                    if (window.IsDisposed) return;
                    var controller = await environment.CreateCoreWebView2ControllerAsync(parent);
                    if (window.IsDisposed) { controller.Close(); return; }
                    window.inline = controller;
                    controller.IsVisible = false;
                    controller.DefaultBackgroundColor = EasyDdlAppearance.Surface;
                    window.SetInlineBounds(parent);
                    controller.MoveFocusRequested += delegate(object sender, CoreWebView2MoveFocusRequestedEventArgs args)
                    {
                        if (!window.inlineVisible) return;
                        args.Handled = true;
                        Console.WriteLine(args.Reason == CoreWebView2MoveFocusReason.Previous ? "WORK_FOCUS_PREVIOUS" : "WORK_FOCUS_NEXT");
                    };
                    await window.LoadAssignment(profile, reference, assignmentKey, controller.CoreWebView2);
                    if (!window.IsDisposed) controller.IsVisible = window.inlineVisible;
                }
                catch (Exception)
                {
                    if (window.IsDisposed) return;
                    Console.WriteLine("WORK_ERROR");
                    window.Dispose();
                }
            };
            Application.Idle += begin;
            Application.Run(context);
        }
        return 0;
    }

    private ChaoxingAssignmentWindow() { Disposed += delegate { if (editor != null) editor.Dispose(); }; }

    private async void ReadInlineCommands(IntPtr parent)
    {
        try
        {
            while (!IsDisposed)
            {
                string line = await Task.Run(() => Console.In.ReadLine());
                if (line == null || IsDisposed) break;
                if (line == "show" || line == "hide")
                {
                    inlineVisible = line == "show";
                    if (inline != null)
                    {
                        if (inlineVisible) SetInlineBounds(parent);
                        inline.IsVisible = inlineVisible;
                    }
                }
                else if (inline != null && inlineVisible && line == "resize") SetInlineBounds(parent);
                else if (inline != null && inlineVisible && line == "focus") inline.MoveFocus(CoreWebView2MoveFocusReason.Programmatic);
                else if (line.StartsWith("draft ", StringComparison.Ordinal))
                {
                    pendingDraft = line.Substring(6);
                    if (flushDraft != null) await flushDraft();
                }
                else ReceiveSubmissionCommand(line);
            }
        }
        catch (IOException) { }
        catch (InvalidOperationException) { }
        catch (COMException) { }
        finally { if (!IsDisposed) Dispose(); }
    }

    private void SetInlineBounds(IntPtr parent)
    {
        NativeRect bounds;
        if (!GetClientRect(parent, out bounds)) throw new InvalidOperationException("作答区域已关闭。");
        inline.Bounds = Rectangle.FromLTRB(bounds.Left, bounds.Top, Math.Max(bounds.Right, 1), Math.Max(bounds.Bottom, 1));
        inline.NotifyParentWindowPositionChanged();
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct NativeRect { internal int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] private static extern bool GetClientRect(IntPtr window, out NativeRect rectangle);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("user32.dll")] private static extern IntPtr GetWindowDpiAwarenessContext(IntPtr window);
    [DllImport("user32.dll")] private static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);

    internal static int Open(string profile, string reference, string assignmentKey, string attachment)
    {
        Application.EnableVisualStyles();
        using (var window = new ChaoxingAssignmentWindow(profile, reference, assignmentKey, attachment)) Application.Run(window);
        return 0;
    }

    private ChaoxingAssignmentWindow(string profile, string reference, string assignmentKey, string attachment) : this()
    {
        requestedAttachment = attachment ?? "";
        Text = requestedAttachment.Length == 0 ? "EasyDDL · 作业详情" : "EasyDDL · 作业附件";
        StartPosition = FormStartPosition.CenterScreen;
        MinimumSize = new Size(670, 480);
        Size = new Size(1100, 790);
        Font = new Font("Microsoft YaHei UI", 9);
        var toolbar = new FlowLayoutPanel { Dock = DockStyle.Top, Padding = new Padding(10), AutoSize = true };
        var close = new Button { Text = "返回 EasyDDL", AutoSize = true };
        close.Click += delegate { Close(); };
        toolbar.Controls.Add(close);
        Controls.Add(browser);
        Controls.Add(state);
        Controls.Add(toolbar);
        EasyDdlAppearance.Apply(this);
        state.Text = "正在打开作业…";
        Shown += async delegate
        {
            CloseOnPipeEnd();
            try { await LoadAssignment(profile, reference, assignmentKey); }
            catch (Exception)
            {
                if (IsDisposed) return;
                state.Text = "无法打开作答页，可以重新同步课程作业后重试。";
                Console.WriteLine("WORK_ERROR");
            }
        };
    }

    private async void CloseOnPipeEnd()
    {
        try
        {
            while (!IsDisposed)
            {
                string line = await Task.Run(() => Console.In.ReadLine());
                if (line == null || IsDisposed) break;
                ReceiveSubmissionCommand(line);
            }
        }
        catch (IOException) { }
        if (!IsDisposed)
        {
            closeWithoutCheck = true;
            Close();
        }
    }

    private void ReceiveSubmissionCommand(string line)
    {
        if (line.StartsWith("confirm-submission ", StringComparison.Ordinal) && confirmSubmitted != null)
            confirmSubmitted(line.Substring(19));
        else if (line.StartsWith("continue-submission ", StringComparison.Ordinal) && continueSubmitted != null)
            continueSubmitted(line.Substring(20));
        else if (line.StartsWith("recorded-submission ", StringComparison.Ordinal) && editor != null)
            editor.SubmissionRecorded(line.Substring(20));
    }

    private async Task LoadAssignment(string profile, string reference, string assignmentKey, CoreWebView2 view = null)
    {
        var workLinks = new ChaoxingWorkLinks(Path.GetDirectoryName(profile));
        if (view == null)
        {
            await browser.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, profile));
            if (IsDisposed) return;
            view = browser.CoreWebView2;
        }
        var target = await workLinks.Resolve(view, reference);
        if (IsDisposed) return;
        if (target == null)
        {
            state.Text = "作业入口需要刷新。返回EasyDDL，打开课程平台同步一次。";
            Console.WriteLine("WORK_STALE");
            return;
        }
        string detailScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-work-detail.js"), Encoding.UTF8);
        string listScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-assignments.js"), Encoding.UTF8);
        string draftToken = "";
        string draftScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-local-draft.js"), Encoding.UTF8);
        string editorScript = "(() => { const easyDdlReadCourseSubmission = () => { const easyDdlSubmissionStatusOnly = true; return "
            + detailScript + "; }; " + draftScript + "; })()";
        var draftStore = string.IsNullOrEmpty(assignmentKey) ? null : new WindowsEditorDraftStore(Path.GetDirectoryName(profile), assignmentKey);
        string statusScript = "(() => { const list = " + listScript + @";
            if (!list || !list.inspected && !list.empty) return null;
            list.rows = list.rows.map(({url, status, title}) => ({url, status, title}));
            list.closedRows = list.closedRows.map(({url, status, title}) => ({url, status, title}));
            delete list.listUrl;
            return list;
        })()";
        view.Settings.AreDevToolsEnabled = false;
        view.Settings.AreHostObjectsAllowed = false;
        view.Settings.IsWebMessageEnabled = true;
        bool draftDirty = false;
        Uri draftPage = null;
        ulong? draftNavigation = null;
        string transferredDraft = null;
        bool returning = false;
        bool openedAssignment = false;
        ulong? assignmentNavigation = null;
        WindowsSubmission returnedSubmission = null;
        Uri receiptPage = null;
        ulong? receiptNavigation = null;
        TaskCompletionSource<bool> receiptLoaded = null;
        Func<ulong, Uri, bool> assignmentCurrent = (navigation, page) =>
            !IsDisposed && !returning && assignmentNavigation == navigation && view.Source == page.AbsoluteUri;
        Action releaseSubmission = delegate
        {
            var previous = returnedSubmission;
            returnedSubmission = null;
            if (previous == null) return;
            previous.Resolved.TrySetResult(false);
            if (!IsDisposed && previous.SummaryId != null) Console.WriteLine("WORK_NATIVE_DRAFT_UNAVAILABLE\t" + previous.SummaryId);
        };
        Disposed += delegate { releaseSubmission(); };
        Func<WindowsSubmission, string, object, Task<bool>> requestMore = async (submitted, kind, proof) =>
        {
            var continuation = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            submitted.ContinueList = continuation;
            submitted.EvidenceSent = true;
            SendSubmissionEvidence(submitted, kind, proof);
            var result = await Task.WhenAny(submitted.Resolved.Task, continuation.Task, Task.Delay(Math.Min(1500, submitted.Remaining)));
            if (submitted.ContinueList == continuation) submitted.ContinueList = null;
            return result == continuation.Task && continuation.Task.Result;
        };
        Func<ulong, Uri, string, Dictionary<string, object>, Task<bool>> offerReceipt = async (navigation, page, kind, proof) =>
        {
            var submitted = returnedSubmission;
            if (submitted == null || submitted.Navigation != navigation || !submitted.AwaitingResult) return false;
            Func<bool> current = () => returnedSubmission == submitted && assignmentCurrent(navigation, page) && submitted.AwaitingResult;
            try
            {
                bool more = await requestMore(submitted, kind, proof);
                if (more && kind == "list" && current() && ChaoxingWorkLinks.ReceiptListFor(reference, page))
                {
                    await WindowsSubmissionList.Scan(view.Environment, Handle, page, proof, statusScript, submitted, current,
                        pages => requestMore(submitted, "pages", new { pages }));
                }
            }
            catch (Exception unavailable)
            {
                if (!WindowsCourseEditor.IsRecoverable(unavailable)) throw;
            }
            finally
            {
                if (returnedSubmission == submitted) releaseSubmission();
            }
            return submitted.Resolved.Task.IsCompleted && submitted.Resolved.Task.Result;
        };
        continueSubmitted = id =>
        {
            var submitted = returnedSubmission;
            if (submitted != null && submitted.Id == id && submitted.ContinueList != null && submitted.AwaitingResult
                && !returning && assignmentNavigation == submitted.Navigation) submitted.ContinueList.TrySetResult(true);
        };
        confirmSubmitted = id =>
        {
            var submitted = returnedSubmission;
            if (submitted == null || submitted.Id != id || !submitted.EvidenceSent || !submitted.AwaitingResult
                || returning || assignmentNavigation != submitted.Navigation) return;
            try
            {
                var retired = draftStore.Retire(submitted.Versions);
                if (submitted.SummaryId != null)
                {
                    string status = retired.Contains(submitted.SummarySlot) ? "WORK_NATIVE_DRAFT_CONFIRMED" : "WORK_NATIVE_DRAFT_UNAVAILABLE";
                    Console.WriteLine(status + "\t" + submitted.SummaryId);
                }
                if (retired.Count == submitted.Versions.Count)
                {
                    draftDirty = false;
                    Console.WriteLine("WORK_DRAFT_CLEAN");
                }
                returnedSubmission = null;
                submitted.Resolved.TrySetResult(true);
            }
            catch (Exception unavailable)
            {
                if (!WindowsCourseEditor.IsRecoverable(unavailable)) throw;
                ReportEditor("WORK_EDITOR_SAVE_FAILED");
                releaseSubmission();
            }
        };
        if (inline != null)
        {
            flushDraft = async delegate
            {
                if (pendingDraft == null || draftPage == null || !draftNavigation.HasValue
                    || !assignmentCurrent(draftNavigation.Value, draftPage)) return;
                string payload = pendingDraft;
                pendingDraft = null;
                var draft = ReadDraft(payload);
                if (draft == null) return;
                var page = draftPage;
                ulong navigation = draftNavigation.Value;
                if (editor != null)
                {
                    editor.BindSummary(draft.id, draft.text, draft.files);
                    if (editor.HasSavedEdits) return;
                }
                transferredDraft = draft.id;
                bool accepted = await TransferDraft(view, "window.easyDdlNativeDraft_" + draftToken, draft,
                    () => assignmentCurrent(navigation, page));
                if (!accepted && transferredDraft == draft.id) transferredDraft = null;
                if (IsDisposed) return;
                if (!accepted) Console.WriteLine("WORK_NATIVE_DRAFT_UNAVAILABLE\t" + draft.id);
                else if (draft.action == "save" || draft.action == "submit")
                {
                    var json = new JavaScriptSerializer();
                    string expression = "window.easyDdlSendAnswer_" + draftToken + "(" + json.Serialize(page.AbsoluteUri)
                        + "," + json.Serialize(draft.id) + "," + json.Serialize(draft.action) + ")";
                    bool sent = inlineVisible && assignmentCurrent(navigation, page)
                        && await view.ExecuteScriptAsync(expression) == "true";
                    if (!sent && !IsDisposed) Console.WriteLine("WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE\t" + draft.id);
                }
            };
        }
        view.WebMessageReceived += async delegate(object sender, CoreWebView2WebMessageReceivedEventArgs args)
        {
            if (IsDisposed || returning || draftPage == null || args.Source != draftPage.AbsoluteUri
                || !draftNavigation.HasValue || !assignmentCurrent(draftNavigation.Value, draftPage)) return;
            string status;
            try { status = args.TryGetWebMessageAsString(); }
            catch (ArgumentException) { return; }
            string editorPrefix = draftToken + ":editor:";
            if (editor != null && status.StartsWith(editorPrefix, StringComparison.Ordinal))
            {
                try { await editor.Receive(status.Substring(editorPrefix.Length), args); }
                catch (Exception unavailable)
                {
                    if (!WindowsCourseEditor.IsRecoverable(unavailable)) throw;
                    ReportEditor("WORK_EDITOR_SAVE_FAILED");
                }
                return;
            }
            if (transferredDraft != null && status == draftToken + ":confirmed:" + transferredDraft)
            {
                Console.WriteLine("WORK_NATIVE_DRAFT_CONFIRMED\t" + transferredDraft);
                transferredDraft = null;
                return;
            }
            if (status != draftToken + ":dirty" && status != draftToken + ":clean") return;
            draftDirty = status.EndsWith(":dirty", StringComparison.Ordinal);
            Console.WriteLine(draftDirty ? "WORK_DRAFT_DIRTY" : "WORK_DRAFT_CLEAN");
        };
        view.LaunchingExternalUriScheme += delegate(object sender, CoreWebView2LaunchingExternalUriSchemeEventArgs args) { args.Cancel = true; };
        view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
        {
            Uri uri;
            if (returning)
            {
                args.Cancel = receiptPage == null || !Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) || receiptPage.AbsoluteUri != uri.AbsoluteUri;
                if (!args.Cancel) receiptNavigation = args.NavigationId;
                else if (receiptNavigation == args.NavigationId && receiptLoaded != null) receiptLoaded.TrySetResult(false);
                return;
            }
            if (Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) && ChaoxingWorkLinks.IsProvider(uri))
            {
                if (assignmentNavigation != args.NavigationId)
                {
                    releaseSubmission();
                    if (editor != null)
                    {
                        returnedSubmission = editor.TakeSubmission();
                        if (returnedSubmission != null) returnedSubmission.Navigation = args.NavigationId;
                        editor.Dispose();
                        editor = null;
                    }
                    draftNavigation = null;
                    if (transferredDraft != null && (returnedSubmission == null || returnedSubmission.SummaryId != transferredDraft))
                        Console.WriteLine("WORK_NATIVE_DRAFT_UNAVAILABLE\t" + transferredDraft);
                    transferredDraft = null;
                }
                assignmentNavigation = args.NavigationId;
                return;
            }
            args.Cancel = true;
            string secure = ChaoxingNavigation.SecureTarget(args.Uri);
            if (secure != null && Uri.TryCreate(secure, UriKind.Absolute, out uri) && ChaoxingWorkLinks.IsProvider(uri))
                BeginInvoke(new Action(delegate { if (!IsDisposed && !returning) view.Navigate(secure); }));
        };
        view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args)
        {
            Uri uri;
            args.Handled = returning || !args.IsUserInitiated || !Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) || !ChaoxingWorkLinks.IsProvider(uri);
        };
        bool signedInAgain = false;
        bool continued = false;
        bool wasOnWorkPage = false;
        if (inline != null)
        {
            view.ProcessFailed += delegate(object sender, CoreWebView2ProcessFailedEventArgs args)
            {
                if (args.ProcessFailedKind == CoreWebView2ProcessFailedKind.BrowserProcessExited
                    || args.ProcessFailedKind == CoreWebView2ProcessFailedKind.RenderProcessExited) Console.WriteLine("WORK_ERROR");
            };
            var watch = new Timer { Interval = 2000 };
            bool reading = false;
            watch.Tick += async delegate
            {
                Uri address;
                if (reading || IsDisposed || !inlineVisible || !assignmentNavigation.HasValue || !Uri.TryCreate(view.Source, UriKind.Absolute, out address)
                    || !ChaoxingWorkLinks.IsWorkPage(address) || !ChaoxingWorkLinks.SameWork(target.Reference, address.AbsoluteUri, false)
                        && !ChaoxingWorkLinks.IssuedAnswerOf(target.Reference, address.AbsoluteUri)) return;
                ulong navigation = assignmentNavigation.Value;
                reading = true;
                try
                {
                    string detail = await view.ExecuteScriptAsync(detailScript);
                    if (detail != "null" && assignmentCurrent(navigation, address)) PublishDetail(detail);
                }
                catch (InvalidOperationException) { }
                catch (COMException) { }
                finally { reading = false; }
            };
            Disposed += delegate { watch.Dispose(); };
            watch.Start();
        }
        view.NavigationCompleted += async delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            if (returning)
            {
                if (receiptNavigation == args.NavigationId && receiptLoaded != null) receiptLoaded.TrySetResult(args.IsSuccess);
                return;
            }
            if (IsDisposed || args.NavigationId != assignmentNavigation) return;
            if (!args.IsSuccess)
            {
                releaseSubmission();
                if (inline != null && args.WebErrorStatus != CoreWebView2WebErrorStatus.OperationCanceled)
                    Console.WriteLine("WORK_ERROR");
                return;
            }
            Uri uri;
            if (!Uri.TryCreate(view.Source, UriKind.Absolute, out uri)) return;
            if (uri.IdnHost.StartsWith("passport", StringComparison.OrdinalIgnoreCase) || uri.IdnHost == "sep.ucas.ac.cn")
            {
                releaseSubmission();
                signedInAgain = true;
                state.Text = "请在此窗口完成学校认证。";
                if (inline != null) Console.WriteLine("WORK_LOGIN");
                return;
            }
            if (signedInAgain && !continued && !ChaoxingWorkLinks.IsWorkPage(uri))
            {
                continued = true;
                view.Navigate(target.Address);
                return;
            }
            bool workPage = ChaoxingWorkLinks.IsWorkPage(uri);
            if (workPage && !ChaoxingWorkLinks.SameWork(target.Reference, uri.AbsoluteUri, false)
                && !ChaoxingWorkLinks.IssuedAnswerOf(target.Reference, uri.AbsoluteUri))
            {
                releaseSubmission();
                return;
            }
            bool leftWork = wasOnWorkPage && !workPage;
            wasOnWorkPage = workPage;
            openedAssignment |= workPage;
            try
            {
                if (workPage)
                {
                    if (returnedSubmission != null)
                    {
                        for (int probe = 0; probe < 5 && assignmentCurrent(args.NavigationId, uri); probe++)
                        {
                            string result = await view.ExecuteScriptAsync(detailScript);
                            if (!assignmentCurrent(args.NavigationId, uri)) return;
                            var detail = ParseReceiptPage(result);
                            object receipt;
                            if (detail != null && detail.TryGetValue("receipt", out receipt))
                            {
                                await offerReceipt(args.NavigationId, uri, "detail", detail);
                                break;
                            }
                            await Task.Delay(350);
                        }
                        if (!assignmentCurrent(args.NavigationId, uri)) return;
                        releaseSubmission();
                    }
                    if (requestedAttachment.Length != 0)
                    {
                        string script = "(() => { const easyDdlOpenAttachment = " + new JavaScriptSerializer().Serialize(requestedAttachment)
                            + "; return " + detailScript + "; })()";
                        for (int probe = 0; probe < 7 && assignmentCurrent(args.NavigationId, uri); probe++)
                        {
                            if (await view.ExecuteScriptAsync(script) == "true")
                            {
                                requestedAttachment = "";
                                break;
                            }
                            await Task.Delay(350);
                        }
                        if (!assignmentCurrent(args.NavigationId, uri)) return;
                    }
                    draftPage = uri;
                    draftNavigation = null;
                    if (inline != null)
                    {
                        draftToken = Guid.NewGuid().ToString("N");
                        await view.ExecuteScriptAsync(editorScript.Replace("__EASYDDL_DRAFT_TOKEN__", draftToken));
                        if (!assignmentCurrent(args.NavigationId, uri)) return;
                        draftNavigation = args.NavigationId;
                        if (draftStore != null)
                        {
                            try
                            {
                                ulong navigation = args.NavigationId;
                                editor = new WindowsCourseEditor(draftStore, view, draftToken,
                                    () => assignmentCurrent(navigation, uri), ReportEditor);
                                await editor.Offer();
                            }
                            catch (Exception unavailable)
                            {
                                if (!WindowsCourseEditor.IsRecoverable(unavailable)) throw;
                                ReportEditor("WORK_EDITOR_SAVE_FAILED");
                            }
                        }
                        if (flushDraft != null) await flushDraft();
                    }
                }
                for (int attempt = 0; attempt < 6 && assignmentCurrent(args.NavigationId, uri); attempt++)
                {
                    string detail = await view.ExecuteScriptAsync(workPage ? detailScript : statusScript);
                    if (!assignmentCurrent(args.NavigationId, uri)) return;
                    if (detail != "null")
                    {
                        if (!workPage)
                        {
                            var page = ParseReceiptPage(detail);
                            bool submissionConfirmed = page != null && await offerReceipt(args.NavigationId, uri, "list", page);
                            if (!assignmentCurrent(args.NavigationId, uri)) return;
                            if (page != null && !PageFlag(page, "earlier") && !PageFlag(page, "more"))
                            {
                                SendReceipt(new[] { page });
                            }
                            else if (inline != null && leftWork && !submissionConfirmed) Console.WriteLine("WORK_RETURN");
                            if (assignmentCurrent(args.NavigationId, uri)) releaseSubmission();
                            return;
                        }
                        state.Text = "";
                        PublishDetail(detail);
                        return;
                    }
                    await Task.Delay(500);
                }
                if (workPage && previousDetail == null && assignmentCurrent(args.NavigationId, uri))
                    state.Text = "请核对官方页面提示。入口失效时可返回EasyDDL重新同步。";
                if (inline != null && leftWork && assignmentCurrent(args.NavigationId, uri)) Console.WriteLine("WORK_RETURN");
                if (assignmentCurrent(args.NavigationId, uri)) releaseSubmission();
            }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        };
        Func<Task> checkReturnedAssignment = async delegate
        {
            try
            {
                Uri start = await workLinks.ReceiptList(view, target.Reference);
                if (start == null || IsDisposed) return;
                Func<Uri, Task<Dictionary<string, object>>> load = async address =>
                {
                    receiptPage = address;
                    receiptNavigation = null;
                    receiptLoaded = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                    view.NavigateWithWebResourceRequest(view.Environment.CreateWebResourceRequest(address.AbsoluteUri, "GET", null,
                        "Cache-Control: no-cache\r\nPragma: no-cache\r\n"));
                    if (!await receiptLoaded.Task) return null;
                    for (int attempt = 0; attempt < 6 && !IsDisposed && view.Source == address.AbsoluteUri; attempt++)
                    {
                        string result = await view.ExecuteScriptAsync(statusScript);
                        if (IsDisposed || view.Source != address.AbsoluteUri) return null;
                        if (result != "null") return ParseReceiptPage(result);
                        await Task.Delay(500);
                    }
                    return null;
                };
                var pages = await ReadReceipt(start, load);
                if (pages != null && !IsDisposed) SendReceipt(pages);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        };
        if (inline == null) FormClosing += async delegate(object sender, FormClosingEventArgs args)
        {
            if (closeWithoutCheck || !openedAssignment || args.CloseReason != CloseReason.UserClosing) return;
            args.Cancel = true;
            if (returning) return;
            if (editor != null) editor.Flush();
            string exitText = editor != null && editor.HasBackup ? "已保存本机草稿，下次打开这项作业可以继续编辑。"
                : "关闭后，尚未保存在本机的编辑会丢失。确定关闭吗？";
            if (draftDirty && MessageBox.Show(this, exitText,
                "作答未保存", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
            returning = true;
            releaseSubmission();
            Console.WriteLine("WORK_RETURN");
            Hide();
            await Task.Yield();
            try
            {
                await Task.WhenAny(checkReturnedAssignment(), Task.Delay(20000));
            }
            finally
            {
                if (receiptLoaded != null) receiptLoaded.TrySetResult(false);
                if (!IsDisposed)
                {
                    closeWithoutCheck = true;
                    Close();
                }
            }
        };
        view.Navigate(target.Address);
        Console.WriteLine("WORK_READY");
    }

    private void ReportEditor(string status)
    {
        Console.WriteLine(status);
        if (inline != null || IsDisposed) return;
        if (status == "WORK_EDITOR_SAVE_FAILED") state.Text = "本机作答草稿暂时无法保存。";
        else if (status == "WORK_EDITOR_UNMATCHED") state.Text = "本机草稿仍保留，当前课程页面暂时无法对应答题区。";
        else if (status == "WORK_EDITOR_ATTACHMENT_UNAVAILABLE") state.Text = "这个附件暂时无法保留到下次打开。";
    }

    private static NativeDraft ReadDraft(string encoded)
    {
        try
        {
            var json = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
            var draft = json.Deserialize<NativeDraft>(Encoding.UTF8.GetString(Convert.FromBase64String(encoded)));
            Guid id;
            return draft != null && Guid.TryParseExact(draft.id, "D", out id) && draft.text != null && draft.files != null ? draft : null;
        }
        catch (ArgumentException) { return null; }
        catch (FormatException) { return null; }
        catch (InvalidOperationException) { return null; }
    }

    private static async Task<bool> TransferDraft(CoreWebView2 view, string function, NativeDraft draft, Func<bool> current)
    {
        var json = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
        string objectId = null;
        try
        {
            if (Array.Exists(draft.files, path => !File.Exists(path))) return false;
            string text = json.Serialize(draft.text);
            string apply = function + "('apply'," + text + "," + draft.files.Length + "," + json.Serialize(draft.id) + ")";
            for (int attempt = 0; attempt < 12 && current(); attempt++)
            {
                if (draft.files.Length != 0)
                {
                    var payload = json.Serialize(new { expression = function + "('picker'," + text + ",0)" });
                    var response = json.Deserialize<Dictionary<string, object>>(await view.CallDevToolsProtocolMethodAsync("Runtime.evaluate", payload));
                    if (!current()) return false;
                    object result;
                    var picker = response.TryGetValue("result", out result) ? result as Dictionary<string, object> : null;
                    object handle;
                    if (picker != null && picker.TryGetValue("objectId", out handle)) objectId = handle as string;
                    if (objectId == null)
                    {
                        object denied;
                        if (picker != null && picker.TryGetValue("value", out denied) && denied is bool && !(bool)denied) return false;
                        await Task.Delay(250);
                        continue;
                    }
                    await view.CallDevToolsProtocolMethodAsync("DOM.setFileInputFiles", json.Serialize(new { files = draft.files, objectId }));
                    if (current()) await view.CallDevToolsProtocolMethodAsync("Runtime.releaseObject", json.Serialize(new { objectId }));
                }
                if (!current()) return false;
                string accepted = await view.ExecuteScriptAsync(apply);
                if (accepted == "true") return current();
                if (accepted == "false" || objectId != null) return false;
                await Task.Delay(250);
            }
        }
        catch (ArgumentException) { }
        catch (FormatException) { }
        catch (InvalidOperationException) { }
        catch (COMException) { }
        return false;
    }

    private sealed class NativeDraft
    {
        public string action { get; set; }
        public NativeDraft() { }
        public string id { get; set; }
        public string text { get; set; }
        public string[] files { get; set; }
    }

    private void PublishDetail(string detail)
    {
        if (previousDetail == detail) return;
        previousDetail = detail;
        Console.WriteLine("WORK_DETAIL\t" + Convert.ToBase64String(Encoding.UTF8.GetBytes(detail)));
    }

    internal static Dictionary<string, object> ParseReceiptPage(string raw)
    {
        try { return new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(raw); }
        catch (ArgumentException) { return null; }
        catch (InvalidOperationException) { return null; }
    }

    internal static async Task<IList<Dictionary<string, object>>> ReadReceipt(Uri start, Func<Uri, Task<Dictionary<string, object>>> load)
    {
        Uri current = start;
        var seen = new HashSet<Uri> { start };
        var page = await load(start);
        while (page != null && PageFlag(page, "earlier"))
        {
            Uri previous = PageLink(page, "previous", start);
            if (previous == null || seen.Count >= ReceiptPages || !seen.Add(previous)) return null;
            current = previous;
            page = await load(current);
        }
        if (page == null) return null;
        var pages = new List<Dictionary<string, object>>();
        seen.Clear();
        seen.Add(current);
        while (page != null)
        {
            Uri next = PageLink(page, "next", start);
            if (next == null && PageFlag(page, "more")) return null;
            page.Remove("previous");
            page.Remove("next");
            page["more"] = false;
            pages.Add(page);
            if (next == null) return pages;
            if (pages.Count >= ReceiptPages || !seen.Add(next)) return null;
            page = await load(next);
        }
        return null;
    }

    private static bool PageFlag(Dictionary<string, object> page, string key)
    {
        object value;
        return page.TryGetValue(key, out value) && value is bool && (bool)value;
    }

    private static Uri PageLink(Dictionary<string, object> page, string key, Uri start)
    {
        object value;
        Uri target;
        return page.TryGetValue(key, out value) && Uri.TryCreate(value as string, UriKind.Absolute, out target)
            && ChaoxingWorkLinks.IsProvider(target) && target.IdnHost == start.IdnHost && target.AbsolutePath == start.AbsolutePath
            ? target : null;
    }

    private static void SendReceipt(IEnumerable<Dictionary<string, object>> pages)
    {
        var packet = new JavaScriptSerializer().Serialize(new { pages = pages });
        byte[] contents = Encoding.UTF8.GetBytes(packet);
        if (contents.Length <= 370000)
            Console.WriteLine("WORK_STATUS\t" + Convert.ToBase64String(contents));
    }

    private static void SendSubmissionEvidence(WindowsSubmission attempt, string kind, object proof)
    {
        var packet = new JavaScriptSerializer().Serialize(new {
            id = attempt.Id, sentAt = attempt.SentAt, document = attempt.Document, before = attempt.PriorStatus, kind, proof
        });
        byte[] contents = Encoding.UTF8.GetBytes(packet);
        if (contents.Length <= 370000)
            Console.WriteLine("WORK_SUBMISSION_EVIDENCE\t" + Convert.ToBase64String(contents));
    }
}
