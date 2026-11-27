using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class ChaoxingWindow : Form
{
    private const string Home = "https://i.chaoxing.com/";
    private const string Ucas = "https://mooc.ucas.edu.cn/portal";
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly Button sync = new Button { Text = "同步当前作业页", AutoSize = true, Enabled = false };
    private readonly CheckBox syncOnNavigation = new CheckBox { Text = "打开作业页时自动同步", AutoSize = true };
    private readonly TextBox address = new TextBox { ReadOnly = true, Dock = DockStyle.Top };
    private readonly Label status = new Label { Dock = DockStyle.Bottom, AutoSize = true, Padding = new Padding(8) };
    private readonly List<CoreWebView2Frame> frames = new List<CoreWebView2Frame>();
    private readonly Timer timer = new Timer { Interval = 800 };
    private readonly string script;
    private bool syncing;
    private int pendingNavigation;

    internal static int Open(int parentId, string profile, string initial)
    {
        Application.EnableVisualStyles();
        using (Process parent = Process.GetProcessById(parentId))
        using (var window = new ChaoxingWindow(parent, profile, initial))
            Application.Run(window);
        return 0;
    }

    private ChaoxingWindow(Process parent, string profile, string initial)
    {
        script = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-assignments.js"), Encoding.UTF8);
        Text = "罗汇 · 学习通网页";
        StartPosition = FormStartPosition.CenterScreen;
        MinimumSize = new Size(640, 440);
        Size = new Size(1050, 750);
        Font = new Font("Microsoft YaHei UI", 9);
        var controls = new FlowLayoutPanel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(8) };
        controls.Controls.Add(Button("返回", delegate { if (browser.CanGoBack) browser.GoBack(); }));
        controls.Controls.Add(Button("学习通首页", delegate { if (browser.CoreWebView2 != null) browser.CoreWebView2.Navigate(Home); }));
        controls.Controls.Add(Button("国科大在线", delegate { if (browser.CoreWebView2 != null) browser.CoreWebView2.Navigate(Ucas); }));
        controls.Controls.Add(Button("刷新", delegate { if (browser.CoreWebView2 != null) browser.Reload(); }));
        controls.Controls.Add(sync);
        controls.Controls.Add(syncOnNavigation);
        Controls.Add(browser);
        Controls.Add(status);
        Controls.Add(address);
        Controls.Add(controls);
        status.Text = "正在打开学习通官方网页…";
        sync.Click += async delegate { await Scan(true); };
        timer.Tick += async delegate
        {
            if (parent.HasExited) { Close(); return; }
            if (pendingNavigation <= 0 || syncing || !syncOnNavigation.Checked) return;
            pendingNavigation--;
            if (pendingNavigation == 0) await Scan(false);
        };
        FormClosed += delegate { timer.Dispose(); };
        Shown += async delegate
        {
            timer.Start();
            try
            {
                var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                await browser.EnsureCoreWebView2Async(environment);
                if (IsDisposed) return;
                CoreWebView2 view = browser.CoreWebView2;
                view.Settings.AreHostObjectsAllowed = false;
                view.Settings.IsWebMessageEnabled = false;
                view.Settings.AreDevToolsEnabled = false;
                view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
                {
                    args.Cancel = !IsOfficial(args.Uri, true);
                    if (!args.Cancel)
                    {
                        sync.Enabled = false;
                        pendingNavigation = 0;
                    }
                    else status.Text = "当前窗口仅打开 HTTPS 学习通网页。";
                };
                view.SourceChanged += delegate
                {
                    Uri uri;
                    address.Text = Uri.TryCreate(view.Source, UriKind.Absolute, out uri) ? uri.GetLeftPart(UriPartial.Path) : "";
                };
                view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args)
                {
                    args.Handled = true;
                    if (args.IsUserInitiated && IsOfficial(args.Uri, true)) view.Navigate(args.Uri);
                };
                view.NavigationCompleted += delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
                {
                    bool studyPage = args.IsSuccess && IsOfficial(view.Source, false);
                    sync.Enabled = studyPage;
                    status.Text = studyPage ? "进入「我学的课」，打开课程的「作业」，选择「全部」后同步。"
                        : args.IsSuccess ? "请在学习通官方页面登录。" : "学习通网页加载失败，可以刷新重试。";
                    if (studyPage) pendingNavigation = 2;
                    else Console.WriteLine(args.IsSuccess ? "CHAO_LOGIN" : "CHAO_NAVIGATION_ERROR");
                };
                view.FrameCreated += delegate(object sender, CoreWebView2FrameCreatedEventArgs args) { Track(args.Frame); };
                view.Navigate(IsOfficial(initial, false) ? initial : Home);
                Console.WriteLine("CHAO_READY");
            }
            catch (Exception error)
            {
                if (IsDisposed) return;
                status.Text = error is WebView2RuntimeNotFoundException ? "请安装 Microsoft Edge WebView2 运行时。"
                    : "无法初始化学习通网页，请关闭后重试。";
                Console.WriteLine("CHAO_ERROR");
            }
        };
    }

    private void Track(CoreWebView2Frame frame)
    {
        frames.Add(frame);
        frame.FrameCreated += delegate(object sender, CoreWebView2FrameCreatedEventArgs args) { Track(args.Frame); };
        frame.DOMContentLoaded += delegate { pendingNavigation = 2; };
        frame.Destroyed += delegate { frames.Remove(frame); };
    }

    private async Task Scan(bool requested)
    {
        if (syncing || !sync.Enabled) return;
        CoreWebView2 view = browser.CoreWebView2;
        string page = view.Source;
        if (!IsOfficial(page, false)) return;
        syncing = true;
        try
        {
            var results = new List<string>();
            bool partial = frames.Count > 24;
            string primary = await view.ExecuteScriptAsync(script);
            if (primary != "null") results.Add(primary);
            foreach (var frame in frames.GetRange(0, Math.Min(frames.Count, 24)))
            {
                if (frame.IsDestroyed() != 0) continue;
                try
                {
                    string result = await frame.ExecuteScriptAsync(script);
                    if (result != "null") results.Add(result);
                }
                catch (InvalidOperationException) { partial = true; }
                catch (System.Runtime.InteropServices.COMException) { partial = true; }
            }
            if (IsDisposed || view.Source != page) return;
            if (results.Count == 0)
            {
                if (requested) status.Text = "未识别到作业列表。请打开一门课的「作业」页，加载完后再试。";
                return;
            }
            foreach (string json in results) Console.WriteLine("CHAO_PAGE\t" + Encode(json));
            Console.WriteLine("CHAO_DONE\t{0}", partial ? "1" : "0");
            status.Text = "已将当前页面的扫描结果交给罗汇。可打开下一门课继续补扫。";
        }
        catch (Exception)
        {
            if (!IsDisposed && requested) status.Text = "扫描中断，等作业页加载后可重试。";
        }
        finally { syncing = false; }
    }

    private static Button Button(string title, EventHandler action)
    {
        var button = new Button { Text = title, AutoSize = true };
        button.Click += action;
        return button;
    }

    private static string Encode(string value) { return Convert.ToBase64String(Encoding.UTF8.GetBytes(value)); }

    private static bool IsOfficial(string value, bool allowLogin)
    {
        Uri uri;
        if (!Uri.TryCreate(value, UriKind.Absolute, out uri) || uri.Scheme != "https" || !uri.IsDefaultPort || uri.UserInfo.Length != 0)
            return false;
        string host = uri.IdnHost.ToLowerInvariant();
        if (host != "mooc.ucas.edu.cn" && host != "chaoxing.com" && !host.EndsWith(".chaoxing.com", StringComparison.Ordinal)) return false;
        if (allowLogin) return true;
        string path = uri.AbsolutePath.ToLowerInvariant();
        return !host.StartsWith("passport", StringComparison.Ordinal) && !host.StartsWith("sso.", StringComparison.Ordinal) &&
            !host.StartsWith("cas.", StringComparison.Ordinal) && !path.Contains("login") && !path.Contains("signin") &&
            !path.Contains("captcha") && !path.Contains("passport");
    }
}
