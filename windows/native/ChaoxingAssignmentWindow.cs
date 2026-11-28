using System;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class ChaoxingAssignmentWindow : Form
{
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly Label state = new Label { Dock = DockStyle.Bottom, AutoSize = true, Padding = new Padding(10) };
    private string previousDetail;
    private bool closeWithoutCheck;

    internal static int Open(string profile, string reference)
    {
        Application.EnableVisualStyles();
        using (var window = new ChaoxingAssignmentWindow(profile, reference)) Application.Run(window);
        return 0;
    }

    private ChaoxingAssignmentWindow(string profile, string reference)
    {
        Text = "轻松汇 · 作业详情与提交";
        StartPosition = FormStartPosition.CenterScreen;
        MinimumSize = new Size(670, 480);
        Size = new Size(1100, 790);
        Font = new Font("Microsoft YaHei UI", 9);
        var toolbar = new FlowLayoutPanel { Dock = DockStyle.Top, Padding = new Padding(10), AutoSize = true,
            BackColor = Color.FromArgb(246, 240, 225) };
        toolbar.Controls.Add(new Label { AutoSize = true, Text = "作业详情与提交", Padding = new Padding(4, 6, 14, 0) });
        var close = new Button { Text = "返回轻松汇", AutoSize = true };
        close.Click += delegate { Close(); };
        toolbar.Controls.Add(close);
        Controls.Add(browser);
        Controls.Add(state);
        Controls.Add(toolbar);
        state.Text = "正在打开作业…";
        Shown += async delegate
        {
            CloseOnPipeEnd();
            try { await LoadAssignment(profile, reference); }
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
        try { await Task.Run(() => Console.In.ReadLine()); }
        catch (IOException) { }
        if (!IsDisposed)
        {
            closeWithoutCheck = true;
            Close();
        }
    }

    private async Task LoadAssignment(string profile, string reference)
    {
        var workLinks = new ChaoxingWorkLinks(Path.GetDirectoryName(profile));
        string signed = workLinks.Resolve(reference);
        if (signed == null)
        {
            state.Text = "作业入口需要刷新。返回轻松汇，打开课程平台同步一次。";
            Console.WriteLine("WORK_STALE");
            return;
        }
        string detailScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-work-detail.js"), Encoding.UTF8);
        string listScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-assignments.js"), Encoding.UTF8);
        string statusScript = "(() => { const list = " + listScript + @";
            if (!list || !list.inspected) return null;
            const address = new URL(list.page);
            return {page: address.origin + address.pathname, completed: list.completed, rows: list.rows.map(({url, status}) => ({url, status}))};
        })()";
        await browser.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, profile));
        if (IsDisposed) return;
        var view = browser.CoreWebView2;
        view.Settings.AreDevToolsEnabled = false;
        view.Settings.AreHostObjectsAllowed = false;
        view.Settings.IsWebMessageEnabled = false;
        bool returning = false;
        bool openedAssignment = false;
        Uri receiptPage = null;
        ulong? receiptNavigation = null;
        var receiptLoaded = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        view.LaunchingExternalUriScheme += delegate(object sender, CoreWebView2LaunchingExternalUriSchemeEventArgs args) { args.Cancel = true; };
        view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
        {
            Uri uri;
            if (returning)
            {
                args.Cancel = receiptPage == null || !Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) || receiptPage.AbsoluteUri != uri.AbsoluteUri;
                if (!args.Cancel) receiptNavigation = args.NavigationId;
                else if (receiptNavigation == args.NavigationId) receiptLoaded.TrySetResult(false);
                return;
            }
            if (Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) && ChaoxingWorkLinks.IsProvider(uri)) return;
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
        view.NavigationCompleted += async delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            if (returning)
            {
                if (receiptNavigation == args.NavigationId) receiptLoaded.TrySetResult(args.IsSuccess);
                return;
            }
            if (!args.IsSuccess || IsDisposed) return;
            Uri uri;
            if (!Uri.TryCreate(view.Source, UriKind.Absolute, out uri)) return;
            if (uri.IdnHost.StartsWith("passport", StringComparison.OrdinalIgnoreCase) || uri.IdnHost == "sep.ucas.ac.cn")
            {
                signedInAgain = true;
                state.Text = "请在此窗口完成学校认证。";
                return;
            }
            if (signedInAgain && !continued && !ChaoxingWorkLinks.IsWorkPage(uri))
            {
                continued = true;
                view.Navigate(signed);
                return;
            }
            bool workPage = ChaoxingWorkLinks.IsWorkPage(uri);
            openedAssignment |= workPage && ChaoxingWorkLinks.SameWork(reference, uri.AbsoluteUri, false);
            try
            {
                for (int attempt = 0; attempt < 6 && !IsDisposed && !returning && view.Source == uri.AbsoluteUri; attempt++)
                {
                    string detail = await view.ExecuteScriptAsync(workPage ? detailScript : statusScript);
                    if (IsDisposed || returning || view.Source != uri.AbsoluteUri) return;
                    if (detail != "null")
                    {
                        if (!workPage)
                        {
                            Console.WriteLine("WORK_STATUS\t" + Convert.ToBase64String(Encoding.UTF8.GetBytes(detail)));
                            return;
                        }
                        state.Text = "可直接在下方作答、添附文件并提交。";
                        if (previousDetail != detail)
                        {
                            previousDetail = detail;
                            Console.WriteLine("WORK_DETAIL\t" + Convert.ToBase64String(Encoding.UTF8.GetBytes(detail)));
                        }
                        return;
                    }
                    await Task.Delay(500);
                }
                if (workPage && !IsDisposed && previousDetail == null && view.Source == uri.AbsoluteUri)
                    state.Text = "请核对官方页面提示。入口失效时可返回轻松汇重新同步。";
            }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        };
        Func<Task> checkReturnedAssignment = async delegate
        {
            try
            {
                receiptPage = await workLinks.ReceiptList(view, reference);
                if (receiptPage == null || IsDisposed) return;
                view.NavigateWithWebResourceRequest(view.Environment.CreateWebResourceRequest(receiptPage.AbsoluteUri, "GET", null,
                    "Cache-Control: no-cache\r\nPragma: no-cache\r\n"));
                if (!await receiptLoaded.Task) return;
                for (int attempt = 0; attempt < 6 && !IsDisposed && view.Source == receiptPage.AbsoluteUri; attempt++)
                {
                    string result = await view.ExecuteScriptAsync(statusScript);
                    if (IsDisposed || view.Source != receiptPage.AbsoluteUri) return;
                    if (result != "null")
                    {
                        Console.WriteLine("WORK_STATUS\t" + Convert.ToBase64String(Encoding.UTF8.GetBytes(result)));
                        return;
                    }
                    await Task.Delay(500);
                }
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        };
        FormClosing += async delegate(object sender, FormClosingEventArgs args)
        {
            if (closeWithoutCheck || !openedAssignment || args.CloseReason != CloseReason.UserClosing) return;
            args.Cancel = true;
            if (returning) return;
            returning = true;
            Hide();
            await Task.Yield();
            try
            {
                await Task.WhenAny(checkReturnedAssignment(), Task.Delay(8000));
            }
            finally
            {
                if (!IsDisposed)
                {
                    closeWithoutCheck = true;
                    Close();
                }
            }
        };
        view.Navigate(signed);
        Console.WriteLine("WORK_READY");
    }
}
