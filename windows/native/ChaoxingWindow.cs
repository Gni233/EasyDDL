using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class ChaoxingWindow : Form
{
    private const string Home = "https://i.chaoxing.com/";
    private const string UcasLogin = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
    private const string UcasCourses = ChaoxingNavigation.UcasCourses;
    private const string UcasSecureReturn = "https://sep.ucas.ac.cn/portal/siteToUrl/441/001?toUrl=https%3A%2F%2Fmooc.ucas.edu.cn%2Fcourselist%2Fmycourse";
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly Button sync = new Button { Text = "同步当前作业页", AutoSize = true, Enabled = false };
    private readonly Button syncAll = new Button { Text = "同步全部课程", AutoSize = true };
    private readonly TextBox address = new TextBox { ReadOnly = true, Dock = DockStyle.Top };
    private readonly Label status = new Label { Dock = DockStyle.Bottom, AutoSize = true, Padding = new Padding(8) };
    private readonly List<CoreWebView2Frame> frames = new List<CoreWebView2Frame>();
    private readonly Timer timer = new Timer { Interval = 800 };
    private readonly string script;
    private readonly string courseScript;
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();
    private bool syncing;
    private bool syncAfterLogin = true;
    private int discoveryAttempts;
    private int pendingNavigation;
    private string blockedHost;
    private int legacyReturns;
    private string lastHost;
    private string lastUpgrade;
    private bool replacingNavigation;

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
        courseScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-courses.js"), Encoding.UTF8);
        Text = "罗汇 · 学习通网页";
        StartPosition = FormStartPosition.CenterScreen;
        MinimumSize = new Size(640, 440);
        Size = new Size(1050, 750);
        Font = new Font("Microsoft YaHei UI", 9);
        var controls = new FlowLayoutPanel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(8) };
        controls.Controls.Add(Button("返回", delegate { if (browser.CanGoBack) browser.GoBack(); }));
        controls.Controls.Add(Button("学习通", delegate { OpenCourseEntry(Home); }));
        controls.Controls.Add(Button("国科大在线", delegate { OpenCourseEntry(UcasCourses); }));
        controls.Controls.Add(Button("SEP 登录", delegate
        {
            legacyReturns = 0;
            OpenCourseEntry(UcasLogin);
        }));
        controls.Controls.Add(Button("刷新", delegate
        {
            lastUpgrade = null;
            if (browser.CoreWebView2 != null) browser.Reload();
        }));
        controls.Controls.Add(sync);
        controls.Controls.Add(syncAll);
        Controls.Add(browser);
        Controls.Add(status);
        Controls.Add(address);
        Controls.Add(controls);
        status.Text = "正在打开学习通官方网页…";
        sync.Click += async delegate { await Scan(true); };
        syncAll.Click += delegate
        {
            if (browser.CoreWebView2 == null) return;
            syncAfterLogin = true;
            discoveryAttempts = 0;
            pendingNavigation = 1;
            if (IsOfficial(browser.Source == null ? "" : browser.Source.AbsoluteUri, false) && !IsCourseCatalog(browser.Source))
                browser.CoreWebView2.Navigate(IsUcasHost(browser.Source.IdnHost) ? UcasCourses : Home);
        };
        timer.Tick += async delegate
        {
            if (parent.HasExited) { Close(); return; }
            if (pendingNavigation <= 0 || syncing || !syncAfterLogin || !sync.Enabled) return;
            pendingNavigation--;
            if (pendingNavigation == 0) await DiscoverAndSync();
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
                    if (ContinueUcas(view, args.Uri) || UpgradeNavigation(view, args.Uri)) { args.Cancel = true; return; }
                    args.Cancel = !IsWebPage(args.Uri);
                    if (!args.Cancel)
                    {
                        blockedHost = null;
                        sync.Enabled = false;
                        pendingNavigation = 0;
                    }
                    else
                    {
                        Uri uri;
                        blockedHost = Uri.TryCreate(args.Uri, UriKind.Absolute, out uri) ? uri.IdnHost : "未知地址";
                        status.Text = "无法打开这个网页地址 · " + blockedHost;
                    }
                };
                view.SourceChanged += delegate
                {
                    Uri uri;
                    address.Text = Uri.TryCreate(view.Source, UriKind.Absolute, out uri) ? uri.GetLeftPart(UriPartial.Path) : "";
                };
                view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args)
                {
                    args.Handled = true;
                    if (!args.IsUserInitiated && !IsOfficial(view.Source, true)) return;
                    if (ContinueUcas(view, args.Uri)) return;
                    if (IsWebPage(args.Uri) || ChaoxingNavigation.SecureTarget(args.Uri) != null) view.Navigate(args.Uri);
                };
                view.NavigationCompleted += delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
                {
                    Uri current;
                    if (replacingNavigation && !args.IsSuccess && args.WebErrorStatus == CoreWebView2WebErrorStatus.OperationCanceled) return;
                    if (args.IsSuccess && Uri.TryCreate(view.Source, UriKind.Absolute, out current))
                    {
                        lastHost = current.IdnHost;
                        lastUpgrade = null;
                    }
                    bool studyPage = args.IsSuccess && IsOfficial(view.Source, false);
                    sync.Enabled = studyPage;
                    if (syncing && studyPage) return;
                    status.Text = studyPage ? syncAfterLogin ? "正在查找你的课程…" : "课程网页已打开。"
                        : args.IsSuccess ? IsOfficial(view.Source, true) ? "请在当前官方页面登录。" : "网页已打开。"
                        : blockedHost != null ? "无法打开这个网页地址 · " + blockedHost
                        : "网页加载失败 · " + args.WebErrorStatus + "。可刷新重试。";
                    if (studyPage) pendingNavigation = 2;
                    else if (!args.IsSuccess) Console.WriteLine("CHAO_NAVIGATION_ERROR");
                    else if (IsOfficial(view.Source, true)) Console.WriteLine("CHAO_LOGIN");
                };
                view.FrameCreated += delegate(object sender, CoreWebView2FrameCreatedEventArgs args) { Track(args.Frame); };
                view.Navigate(IsOfficial(initial, true) ? initial : Home);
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

    private void OpenCourseEntry(string url)
    {
        if (browser.CoreWebView2 == null || syncing) return;
        syncAfterLogin = true;
        discoveryAttempts = 0;
        lastUpgrade = null;
        browser.CoreWebView2.Navigate(url);
    }

    private async Task DiscoverAndSync()
    {
        syncing = true;
        syncAll.Enabled = false;
        try
        {
            CourseView catalog = await ReadCourseView("list");
            if (catalog != null && catalog.state == "portal")
            {
                browser.CoreWebView2.Navigate(UcasCourses);
                return;
            }
            if (catalog == null || !catalog.empty && (catalog.courses == null || catalog.courses.Length == 0))
            {
                if (++discoveryAttempts < 8) { pendingNavigation = 1; return; }
                syncAfterLogin = false;
                status.Text = "未确认课程列表。再次同步时可重试。";
                Console.WriteLine("CHAO_CATALOG_UNKNOWN");
                return;
            }

            syncAfterLogin = false;
            if (catalog.empty)
            {
                status.Text = "当前课程平台显示暂无课程。";
                Console.WriteLine("CHAO_EMPTY_CATALOG");
                return;
            }

            var available = new Dictionary<string, CourseLink>(StringComparer.Ordinal);
            var seenPages = new HashSet<string>(StringComparer.Ordinal);
            bool partial = false;
            for (int page = 0; page < 10 && catalog != null; page++)
            {
                partial |= catalog.partial;
                foreach (CourseLink course in catalog.courses ?? new CourseLink[0])
                    if (IsOfficial(course.url, false) && available.Count < 120) available[course.url] = course;
                if (string.IsNullOrWhiteSpace(catalog.next)) break;
                if (page == 9 || available.Count >= 120 || !seenPages.Add(catalog.next) || !await Navigate(catalog.next))
                {
                    partial = true;
                    break;
                }
                catalog = await WaitFor(() => ReadCourseView("list"));
                if (catalog == null || catalog.state != "list") { partial = true; break; }
            }

            int checkedCourses = 0;
            int failedCourses = 0;
            foreach (CourseLink course in available.Values)
            {
                if (IsDisposed) return;
                status.Text = "正在同步课程作业 · " + (checkedCourses + failedCourses + 1) + " / " + available.Count;
                if (!await Navigate(course.url)) { failedCourses++; continue; }
                if (!IsOfficial(browser.CoreWebView2.Source, false))
                {
                    syncAfterLogin = true;
                    discoveryAttempts = 0;
                    status.Text = "课程平台需要登录。完成登录后继续同步。";
                    break;
                }
                CourseView tab = await WaitFor(() => ReadCourseView("work"));
                if (tab == null || !string.IsNullOrWhiteSpace(tab.next) && !await Navigate(tab.next))
                {
                    failedCourses++;
                    continue;
                }
                var pages = await WaitFor(() => ReadAssignments(course.title, true));
                if (pages == null) { failedCourses++; continue; }
                checkedCourses++;
                Emit(pages);
            }

            if (!syncAfterLogin)
            {
                string summary = "课程同步 · 已检查 " + checkedCourses + " / " + available.Count + " 门" +
                    (failedCourses > 0 ? " · " + failedCourses + " 门未能确认" : "") + (partial ? " · 课程列表可能仍有未覆盖内容" : "");
                status.Text = summary;
                Console.WriteLine("CHAO_COVERAGE\t" + Encode(summary));
            }
        }
        catch (Exception)
        {
            syncAfterLogin = false;
            if (!IsDisposed) status.Text = "课程同步中断，可以重新同步。";
        }
        finally
        {
            syncing = false;
            if (!IsDisposed) syncAll.Enabled = true;
        }
    }

    private async Task<CourseView> ReadCourseView(string action)
    {
        if (IsDisposed || !IsOfficial(browser.CoreWebView2.Source, false)) return null;
        foreach (string result in await Evaluate(courseScript.Replace("__LUOHUI_ACTION__", action), action == "work"))
        {
            var view = json.Deserialize<CourseView>(result);
            if (action == "work" && view.state == "work" || view.state == "portal" ||
                view.state == "list" && (view.empty || view.courses != null && view.courses.Length > 0)) return view;
        }
        return null;
    }

    private async Task<bool> Navigate(string destination)
    {
        if (IsDisposed || !IsOfficial(destination, false)) return false;
        CoreWebView2 view = browser.CoreWebView2;
        if (view.Source == destination) return true;
        var completed = new TaskCompletionSource<bool>();
        EventHandler<CoreWebView2NavigationCompletedEventArgs> onComplete = delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            completed.TrySetResult(args.IsSuccess);
        };
        view.NavigationCompleted += onComplete;
        try
        {
            view.Navigate(destination);
            return await Task.WhenAny(completed.Task, Task.Delay(12500)) == completed.Task && await completed.Task;
        }
        finally { view.NavigationCompleted -= onComplete; }
    }

    private async Task<T> WaitFor<T>(Func<Task<T>> read) where T : class
    {
        for (int attempt = 0; attempt < 8 && !IsDisposed; attempt++)
        {
            if (!IsOfficial(browser.CoreWebView2.Source, false)) return null;
            T value = await read();
            if (value != null) return value;
            await Task.Delay(850);
        }
        return null;
    }

    private async Task<List<string>> Evaluate(string content, bool firstResult = false)
    {
        var evaluated = new List<string>();
        string primary = await browser.CoreWebView2.ExecuteScriptAsync(content);
        if (primary != "null") evaluated.Add(primary);
        if (firstResult && evaluated.Count > 0) return evaluated;
        foreach (var frame in frames.GetRange(0, Math.Min(frames.Count, 24)))
        {
            if (frame.IsDestroyed() != 0) continue;
            try
            {
                string value = await frame.ExecuteScriptAsync(content);
                if (value != "null") evaluated.Add(value);
                if (firstResult && evaluated.Count > 0) break;
            }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        }
        return evaluated;
    }

    private async Task<List<string>> ReadAssignments(string course, bool waitUntilReady)
    {
        var results = new List<string>();
        foreach (string result in await Evaluate(script))
        {
            if (!waitUntilReady) { results.Add(result); continue; }
            var page = json.Deserialize<Dictionary<string, object>>(result);
            if ((int)page["inspected"] == 0 && !(bool)page["empty"]) continue;
            if (string.IsNullOrWhiteSpace((string)page["course"]) && !string.IsNullOrWhiteSpace(course)) page["course"] = course;
            results.Add(json.Serialize(page));
        }
        return results.Count == 0 ? null : results;
    }

    private void Emit(List<string> results)
    {
        foreach (string result in results) Console.WriteLine("CHAO_PAGE\t" + Encode(result));
        Console.WriteLine("CHAO_DONE\t{0}", frames.Count > 24 ? "1" : "0");
    }

    private sealed class CourseView
    {
        public string state { get; set; }
        public bool empty { get; set; }
        public bool partial { get; set; }
        public string next { get; set; }
        public CourseLink[] courses { get; set; }
    }

    private sealed class CourseLink
    {
        public string url { get; set; }
        public string title { get; set; }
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
            var results = await ReadAssignments(null, false);
            if (IsDisposed || view.Source != page) return;
            if (results == null)
            {
                if (requested) status.Text = "未识别到作业列表。请打开一门课的「作业」页，加载完后再试。";
                return;
            }
            Emit(results);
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

    private bool ContinueUcas(CoreWebView2 view, string destination)
    {
        Uri uri;
        if (!Uri.TryCreate(destination, UriKind.Absolute, out uri) || !uri.IsDefaultPort || uri.UserInfo.Length != 0 ||
            (uri.Scheme != "http" && uri.Scheme != "https") || uri.IdnHost != "ecourse.ucas.ac.cn" || !IsSepHost(lastHost)) return false;
        // SEP's legacy course entry can lead to HTTP or an expired TLS certificate. Ask SEP for its current HTTPS course entry.
        string next = legacyReturns == 0 ? UcasSecureReturn : UcasCourses;
        if (legacyReturns < 2)
        {
            legacyReturns++;
            ReplaceNavigation(view, next);
        }
        blockedHost = "ecourse.ucas.ac.cn（旧校内入口）";
        return true;
    }

    private bool UpgradeNavigation(CoreWebView2 view, string destination)
    {
        string secure = ChaoxingNavigation.SecureTarget(destination);
        if (secure == null) return false;
        if (string.Equals(secure, lastUpgrade, StringComparison.Ordinal))
        {
            blockedHost = new Uri(secure).IdnHost + "（反复返回旧地址）";
            return true;
        }
        lastUpgrade = secure;
        ReplaceNavigation(view, secure);
        return true;
    }

    private void ReplaceNavigation(CoreWebView2 view, string destination)
    {
        replacingNavigation = true;
        BeginInvoke(new Action(delegate
        {
            replacingNavigation = false;
            if (!IsDisposed) view.Navigate(destination);
        }));
    }

    private static string Encode(string value) { return Convert.ToBase64String(Encoding.UTF8.GetBytes(value)); }

    private static bool IsWebPage(string value)
    {
        Uri uri;
        return Uri.TryCreate(value, UriKind.Absolute, out uri) && uri.Scheme == Uri.UriSchemeHttps &&
            uri.IdnHost.Length > 0 && uri.UserInfo.Length == 0;
    }

    private static bool IsOfficial(string value, bool allowLogin)
    {
        Uri uri;
        if (!Uri.TryCreate(value, UriKind.Absolute, out uri) || uri.Scheme != "https" || !uri.IsDefaultPort || uri.UserInfo.Length != 0)
            return false;
        string host = uri.IdnHost.ToLowerInvariant();
        if (IsSepHost(host) || host == "passport.mooc.ucas.edu.cn") return allowLogin;
        if (host != "mooc.ucas.edu.cn" && host != "mooc.mooc.ucas.edu.cn" && host != "chaoxing.com" &&
            !host.EndsWith(".chaoxing.com", StringComparison.Ordinal)) return false;
        if (allowLogin) return true;
        string path = uri.AbsolutePath.ToLowerInvariant();
        return !host.StartsWith("passport", StringComparison.Ordinal) && !host.StartsWith("sso.", StringComparison.Ordinal) &&
            !host.StartsWith("cas.", StringComparison.Ordinal) && !path.Contains("login") && !path.Contains("signin") &&
            !path.Contains("captcha") && !path.Contains("passport");
    }

    private static bool IsSepHost(string host) { return host == "sep.ucas.ac.cn" || host == "sep.ucas.edu.cn"; }
    private static bool IsUcasHost(string host) { return host == "mooc.ucas.edu.cn" || host == "mooc.mooc.ucas.edu.cn"; }
    private static bool IsCourseCatalog(Uri uri)
    {
        return uri != null && (uri.AbsolutePath.StartsWith("/courselist/", StringComparison.OrdinalIgnoreCase) ||
            (uri.IdnHost == "i.chaoxing.com" && uri.AbsolutePath == "/base"));
    }
}
