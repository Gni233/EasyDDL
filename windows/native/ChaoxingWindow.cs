using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class ChaoxingWindow : Form
{
    private const string ScopePart = @"[A-Za-z0-9_-]{1,100}";
    internal const string ExactCoursePattern = ScopePart + "/" + ScopePart;
    internal const string CourseScopePattern = ScopePart + @"(?:/" + ScopePart + ")?";
    internal const string CourseReviewPattern = "(?:" + CourseScopePattern + "|@" + ScopePart + "/" + ScopePart + ")";
    private const string Home = "https://i.chaoxing.com/";
    private const string UcasLogin = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
    private const string UcasCourses = ChaoxingNavigation.UcasCourses;
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly Button sync = EasyDdlAppearance.ToolbarButton("同步当前作业页");
    private readonly Button syncAll = EasyDdlAppearance.ToolbarButton("同步课程作业");
    private readonly CheckBox remember = new CheckBox { Text = "在此电脑记住登录", AutoSize = true, Enabled = false };
    private readonly TextBox address = new TextBox { ReadOnly = true, Dock = DockStyle.Top };
    private readonly Label status = new Label { Dock = DockStyle.Bottom, AutoSize = true, Padding = new Padding(8) };
    private readonly List<CoreWebView2Frame> frames = new List<CoreWebView2Frame>();
    private readonly Timer timer = new Timer { Interval = 800 };
    private readonly string script;
    private readonly string courseScript;
    private readonly string previewScript;
    private readonly ChaoxingWorkLinks workLinks;
    private readonly bool background;
    private readonly bool catalogOnly;
    private readonly bool reviewOnly;
    private readonly HashSet<string> trackedCourses;
    private readonly string[] deadlinePriority;
    private readonly bool campus;
    private readonly string resumeCatalog;
    private readonly HashSet<string> resumeCourses = new HashSet<string>(StringComparer.Ordinal);
    private readonly Stopwatch elapsed = new Stopwatch();
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();
    private readonly CourseNavigationState navigation = new CourseNavigationState();
    private bool syncing;
    private bool syncAfterLogin = true;
    private bool authenticatedSession;
    private bool handedOff;
    private int discoveryAttempts;
    private int pendingNavigation;
    private string blockedHost;
    private string lastUpgrade;
    private bool ending;
    private int previewBudget = 3;
    private int previewRequest;
    private TaskCompletionSource<string[]> previewReply;

    private bool RunsInBackground { get { return background || handedOff; } }

    protected override bool ShowWithoutActivation { get { return RunsInBackground; } }

    internal static int Open(int parentId, string profile, string initial, bool background, string resume, bool catalogOnly,
        bool reviewOnly, string[] trackedCourses, string[] deadlinePriority)
    {
        Application.EnableVisualStyles();
        using (Process parent = Process.GetProcessById(parentId))
        using (var window = new ChaoxingWindow(parent, profile, initial, background, resume, catalogOnly, reviewOnly, trackedCourses, deadlinePriority))
            Application.Run(window);
        return 0;
    }

    private ChaoxingWindow(Process parent, string profile, string initial, bool background, string resume, bool catalogOnly,
        bool reviewOnly, string[] trackedCourses, string[] deadlinePriority)
    {
        this.background = background;
        this.catalogOnly = catalogOnly;
        this.reviewOnly = reviewOnly;
        this.trackedCourses = new HashSet<string>(trackedCourses, StringComparer.Ordinal);
        this.deadlinePriority = deadlinePriority;
        campus = IsUcasHost(new Uri(initial).IdnHost);
        if (background && resume.Length > 0 && resume.Length <= 12000)
        {
            var fields = Encoding.UTF8.GetString(Convert.FromBase64String(resume)).Split('\n');
            if (fields.Length <= 121 && fields.All(field => Regex.IsMatch(field, "^[0-9a-f]{64}$")))
            {
                resumeCatalog = fields[0];
                resumeCourses.UnionWith(fields.Skip(1));
            }
        }
        script = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-assignments.js"), Encoding.UTF8);
        courseScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-courses.js"), Encoding.UTF8);
        previewScript = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-work-previews.js"), Encoding.UTF8)
            .Replace("__EASYDDL_PREVIEW_DETAIL__", File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-work-detail.js"), Encoding.UTF8));
        workLinks = new ChaoxingWorkLinks(Path.GetDirectoryName(profile));
        Text = campus ? "EasyDDL · 国科大在线" : "EasyDDL · 学习通";
        StartPosition = FormStartPosition.CenterScreen;
        MinimumSize = new Size(640, 440);
        Size = new Size(1050, 750);
        if (background)
        {
            ShowInTaskbar = false;
            Opacity = 0;
        }
        Font = new Font("Microsoft YaHei UI", 9);
        var controls = new FlowLayoutPanel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(8) };
        controls.Controls.Add(Button("返回", delegate { if (browser.CanGoBack) browser.GoBack(); }));
        controls.Controls.Add(Button(campus ? "国科大在线" : "学习通", delegate { OpenCourseEntry(campus ? UcasCourses : Home); }));
        if (campus) controls.Controls.Add(Button("SEP 登录", delegate { OpenCourseEntry(UcasLogin); }));
        controls.Controls.Add(Button("刷新", delegate
        {
            lastUpgrade = null;
            if (browser.CoreWebView2 != null) browser.Reload();
        }));
        sync.Enabled = false;
        if (!catalogOnly && !reviewOnly) controls.Controls.Add(sync);
        if (catalogOnly) syncAll.Text = "检查课程目录";
        if (reviewOnly) syncAll.Text = "核对提交状态";
        controls.Controls.Add(syncAll);
        controls.Controls.Add(remember);
        Controls.Add(browser);
        Controls.Add(status);
        Controls.Add(address);
        Controls.Add(controls);
        EasyDdlAppearance.Apply(this);
        status.Text = "正在打开课程平台…";
        string preference = Path.Combine(Path.GetDirectoryName(profile), "course-sign-in.txt");
        remember.Checked = !File.Exists(preference) || File.ReadAllText(preference).Trim() != "off";
        remember.CheckedChanged += async delegate
        {
            try
            {
                File.WriteAllText(preference, remember.Checked ? "on" : "off");
                CoreWebView2 view = browser.CoreWebView2;
                if (view == null) return;
                if (remember.Checked)
                {
                    if (authenticatedSession) await RememberSession();
                    if (!IsDisposed) status.Text = "登录后会在此电脑保存课程会话。";
                }
                else
                {
                    authenticatedSession = false;
                    await view.Profile.ClearBrowsingDataAsync(CoreWebView2BrowsingDataKinds.Cookies);
                    if (!IsDisposed) status.Text = "已清除本机课程登录状态。";
                }
            }
            catch (Exception) { if (!IsDisposed) status.Text = "无法更新本机登录设置。"; }
        };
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
            if (RunsInBackground && elapsed.Elapsed >= TimeSpan.FromMinutes(3)) { EndScan("CHAO_TIMEOUT"); return; }
            if (pendingNavigation <= 0 || syncing || !syncAfterLogin || !sync.Enabled) return;
            pendingNavigation--;
            if (pendingNavigation == 0) await DiscoverAndSync();
        };
        FormClosed += delegate { timer.Dispose(); };
        Shown += async delegate
        {
            elapsed.Start();
            timer.Start();
            CloseWithParentPipe();
            try
            {
                var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                await browser.EnsureCoreWebView2Async(environment);
                if (IsDisposed) return;
                CoreWebView2 view = browser.CoreWebView2;
                view.Settings.AreHostObjectsAllowed = false;
                view.Settings.IsWebMessageEnabled = false;
                view.Settings.AreDevToolsEnabled = false;
                if (background) view.Settings.AreDefaultScriptDialogsEnabled = false;
                view.PermissionRequested += delegate(object sender, CoreWebView2PermissionRequestedEventArgs args)
                {
                    if (RunsInBackground) args.State = CoreWebView2PermissionState.Deny;
                };
                view.DownloadStarting += delegate(object sender, CoreWebView2DownloadStartingEventArgs args)
                {
                    if (RunsInBackground) args.Cancel = true;
                };
                remember.Enabled = true;
                view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
                {
                    if (!navigation.Starting(args.NavigationId, args.Uri, args.IsRedirected)) { args.Cancel = true; return; }
                    string secure = ChaoxingNavigation.SecureTarget(args.Uri);
                    string target = secure ?? args.Uri;
                    if (RunsInBackground && !IsOfficial(target, false))
                    {
                        args.Cancel = true;
                        navigation.Reject(args.NavigationId);
                        EndScan(IsOfficial(target, true) ? "CHAO_LOGIN" : "CHAO_NAVIGATION_ERROR");
                        return;
                    }
                    if (UpgradeNavigation(view, secure, args.NavigationId)) { args.Cancel = true; return; }
                    args.Cancel = !IsWebPage(args.Uri);
                    if (!args.Cancel)
                    {
                        blockedHost = null;
                        sync.Enabled = false;
                        pendingNavigation = 0;
                    }
                    else
                    {
                        navigation.Reject(args.NavigationId);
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
                    if (RunsInBackground && !IsOfficial(ChaoxingNavigation.SecureTarget(args.Uri) ?? args.Uri, true)) return;
                    if (!args.IsUserInitiated && !IsOfficial(view.Source, true)) return;
                    if (IsWebPage(args.Uri) || ChaoxingNavigation.SecureTarget(args.Uri) != null) view.Navigate(args.Uri);
                };
                view.NavigationCompleted += delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
                {
                    bool canceled = !args.IsSuccess && args.WebErrorStatus == CoreWebView2WebErrorStatus.OperationCanceled;
                    if (!navigation.Completed(args.NavigationId, args.IsSuccess, canceled)) return;
                    if (args.IsSuccess) lastUpgrade = null;
                    bool official = IsOfficial(view.Source, true);
                    bool studyAddress = IsOfficial(view.Source, false);
                    bool needsLogin = official && (!studyAddress || args.HttpStatusCode == 401);
                    bool studyPage = args.IsSuccess && studyAddress && !needsLogin;
                    sync.Enabled = studyPage;
                    if (syncing && studyPage) return;
                    status.Text = studyPage ? syncAfterLogin ? "正在查找你的课程…" : "课程网页已打开。"
                        : args.IsSuccess ? IsOfficial(view.Source, true) ? "请在当前官方页面登录。" : "网页已打开。"
                        : blockedHost != null ? "无法打开这个网页地址 · " + blockedHost
                        : "网页加载失败 · " + args.WebErrorStatus + "。可刷新重试。";
                    if (studyPage) pendingNavigation = 2;
                    else if (needsLogin)
                    {
                        authenticatedSession = false;
                        EndScan("CHAO_LOGIN");
                    }
                    else if (!args.IsSuccess && !syncing) EndScan("CHAO_NAVIGATION_ERROR");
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
                EndScan("CHAO_ERROR");
            }
        };
    }

    private async void CloseWithParentPipe()
    {
        // Closing the input pipe lets the browser profile finish shutting down normally.
        try
        {
            while (!ending && !IsDisposed)
            {
                string line = await Task.Run(() => Console.In.ReadLine());
                if (line == null) break;
                var fields = line.Split('\t');
                if (previewReply == null || fields.Length != 3 || fields[0] != "CHAO_PREVIEW_ALLOW" ||
                    fields[1] != previewRequest.ToString(System.Globalization.CultureInfo.InvariantCulture) || fields[2].Length > 12000) continue;
                try { previewReply.TrySetResult(json.Deserialize<string[]>(Encoding.UTF8.GetString(Convert.FromBase64String(fields[2])))); }
                catch (ArgumentException) { previewReply.TrySetResult(new string[0]); }
                catch (FormatException) { previewReply.TrySetResult(new string[0]); }
                catch (InvalidOperationException) { previewReply.TrySetResult(new string[0]); }
            }
        }
        catch (IOException) { }
        if (!IsDisposed)
        {
            ending = true;
            Close();
        }
    }

    private void EndScan(string line)
    {
        if (ending || IsDisposed) return;
        Console.WriteLine(line);
        if (!RunsInBackground) return;
        ending = true;
        BeginInvoke(new Action(Close));
    }

    private void HandoffVerifiedCatalog()
    {
        if (!campus || RunsInBackground || ending || IsDisposed) return;
        handedOff = true;
        browser.CoreWebView2.Settings.AreDefaultScriptDialogsEnabled = false;
        elapsed.Restart();
        Hide();
        Console.WriteLine("CHAO_HANDOFF");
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
            if (catalog != null && catalog.state == "term-wait")
            {
                if (++discoveryAttempts < 8)
                {
                    status.Text = "正在按学校的学期筛选课程…";
                    pendingNavigation = 2;
                }
                else
                {
                    syncAfterLogin = false;
                    status.Text = "学校的学期筛选未加载。可刷新课程列表后重试。";
                    EndScan("CHAO_CATALOG_UNKNOWN");
                }
                return;
            }
            if (catalog == null || !catalog.empty && (catalog.courses == null || catalog.courses.Length == 0))
            {
                if (++discoveryAttempts < 8) { pendingNavigation = 1; return; }
                syncAfterLogin = false;
                status.Text = "未确认课程列表。再次同步时可重试。";
                EndScan("CHAO_CATALOG_UNKNOWN");
                return;
            }

            syncAfterLogin = false;
            previewBudget = 3;
            if (IsUcasHost(browser.Source.IdnHost) != campus)
            {
                status.Text = "当前页面与选定平台不一致。请从EasyDDL重新打开课程平台。";
                EndScan("CHAO_CATALOG_UNKNOWN");
                return;
            }
            string provider = campus ? "UCAS" : "CHAOXING";
            authenticatedSession = true;
            if (!background) await RememberSession();
            if (ending || IsDisposed || PauseOutsideCourse()) return;
            HandoffVerifiedCatalog();
            Console.WriteLine("CHAO_SCANNING");
            var primary = await ReadCatalog(catalog, "list", null);
            if (ending || IsDisposed || PauseOutsideCourse()) return;
            var available = primary.Courses;
            string term = catalog.term;
            bool partial = primary.Partial;
            bool verifiedCatalog = primary.CurrentTerm && !partial && available.Values.All(course => !string.IsNullOrWhiteSpace(course.title));
            if (verifiedCatalog)
                SendCatalog(provider, term, available.Values.ToArray());
            if (catalogOnly)
            {
                status.Text = verifiedCatalog ? "已检查本学期课程目录。" : "本学期课程目录待核对。";
                SendReport(provider, term, verifiedCatalog ? available.Count : 0, available.Count, !verifiedCatalog, new List<string>());
                return;
            }
            if (reviewOnly)
            {
                foreach (var entry in available.ToArray())
                    if (!trackedCourses.Any(target => (!CurrentTarget(target) || verifiedCatalog) && SameCourse(target, entry.Value.scope)))
                        available.Remove(entry.Key);
            }
            var missing = new HashSet<string>(trackedCourses, StringComparer.Ordinal);
            RemoveLocated(missing, available.Values);
            missing.RemoveWhere(CurrentTarget);
            var supplemental = new HashSet<string>(StringComparer.Ordinal);
            if (campus && missing.Count > 0 && available.Count < 120)
            {
                status.Text = "正在查找已有作业所属课程…";
                if (await Navigate(UcasCourses))
                {
                    CourseView all = await WaitFor(() => ReadCatalogPage("review-all"));
                    if (all != null)
                    {
                        var older = await ReadCatalog(all, "review-all", missing);
                        partial |= older.Partial;
                        foreach (var entry in older.Courses)
                        {
                            if (available.Count >= 120) { partial = true; break; }
                            available[entry.Key] = entry.Value;
                            supplemental.Add(entry.Key);
                        }
                        RemoveLocated(missing, available.Values);
                    }
                }
            }
            if (ending || IsDisposed || PauseOutsideCourse()) return;
            partial |= missing.Count > 0;
            if (available.Count == 0)
            {
                status.Text = partial ? "已有课程暂未查到，稍后重试。" : "当前课程平台显示暂无课程。";
                SendReport(provider, term, 0, 0, partial || !catalog.empty, new List<string>());
                return;
            }
            string catalogKey = reviewOnly && verifiedCatalog ? ReviewPlanKey(provider, term, trackedCourses) : null;
            if (catalogKey == null && !partial)
                catalogKey = Hash(provider + "\n" + (term ?? "") + "\n" + string.Join("\n", available.Keys.OrderBy(key => key, StringComparer.Ordinal)));
            int checkedCourses = 0;
            var failedCourses = new List<string>();
            foreach (var entry in CourseCheckOrder(available, supplemental, deadlinePriority))
            {
                if (ending || IsDisposed) return;
                var course = entry.Value;
                if (catalogKey != null && catalogKey == resumeCatalog && resumeCourses.Contains(entry.Key))
                {
                    checkedCourses++;
                    continue;
                }
                status.Text = "正在同步课程作业 · " + (checkedCourses + failedCourses.Count + 1) + " / " + available.Count;
                bool loaded = await Navigate(course.url);
                if (ending || IsDisposed || PauseOutsideCourse()) return;
                if (!loaded) { failedCourses.Add(course.title); continue; }
                CourseView tab = await WaitFor(() => ReadCourseView("work"));
                if (tab == null || !string.IsNullOrWhiteSpace(tab.next) && !await Navigate(tab.next))
                {
                    if (ending || IsDisposed || PauseOutsideCourse()) return;
                    failedCourses.Add(course.title);
                    continue;
                }
                bool statusOnly = reviewOnly || supplemental.Contains(entry.Key);
                var pages = await ReadAssignmentSeries(course.title, statusOnly);
                if (ending || IsDisposed || PauseOutsideCourse()) return;
                if (pages == null) { failedCourses.Add(course.title); continue; }
                checkedCourses++;
                Emit(pages, statusOnly, course.scope);
                if (!statusOnly) await CollectPreviews(pages);
                if (pages.Partial || frames.Count > 24) { partial = true; failedCourses.Add(course.title); }
                else if (catalogKey != null) Console.WriteLine("CHAO_COURSE\t{0}\t{1}\t{2}", provider, catalogKey, entry.Key);
            }

            if (!ending && !IsDisposed && !syncAfterLogin)
            {
                if (!background) await RememberSession();
                string summary = "课程同步" + (string.IsNullOrWhiteSpace(term) ? "" : " · " + term) +
                    " · 已检查 " + checkedCourses + " / " + available.Count + " 门" +
                    (failedCourses.Count > 0 ? " · " + failedCourses.Count + " 门未能确认" : "") + (partial ? " · 课程列表可能仍有未覆盖内容" : "");
                status.Text = summary;
                SendReport(provider, term, checkedCourses, available.Count, partial || failedCourses.Count > 0 || available.Count == 0, failedCourses);
            }
        }
        catch (Exception)
        {
            syncAfterLogin = false;
            if (!IsDisposed) status.Text = "课程同步中断，可以重新同步。";
            EndScan("CHAO_ERROR");
        }
        finally
        {
            syncing = false;
            if (!IsDisposed) syncAll.Enabled = true;
        }
    }

    private async Task<CatalogBatch> ReadCatalog(CourseView catalog, string action, ISet<string> only)
    {
        var result = new CatalogBatch { CurrentTerm = catalog.currentTerm };
        var seenPages = new HashSet<string>(StringComparer.Ordinal) { browser.CoreWebView2.Source };
        string term = catalog.term;
        for (int page = 0; page < 10 && !ending && !IsDisposed; page++)
        {
            result.Partial |= catalog.partial;
            result.CurrentTerm &= catalog.currentTerm && term == catalog.term;
            foreach (CourseLink course in catalog.courses ?? new CourseLink[0])
            {
                if (!IsOfficial(course.url, false) || string.IsNullOrWhiteSpace(course.key) || course.key.Length > 400)
                {
                    result.Partial = true;
                    continue;
                }
                if (!string.IsNullOrEmpty(course.scope) && !Regex.IsMatch(course.scope, @"\A" + CourseScopePattern + @"\z"))
                    course.scope = null;
                if (only != null && !only.Any(target => SameCourse(target, course.scope))) continue;
                string key = Hash(course.key);
                if (result.Courses.Count < 120 || result.Courses.ContainsKey(key)) result.Courses[key] = course;
                else result.Partial = true;
            }
            if (string.IsNullOrWhiteSpace(catalog.next)) return result;
            if (page == 9 || result.Courses.Count >= 120 || !seenPages.Add(catalog.next) || !await Navigate(catalog.next)) break;
            catalog = await WaitFor(() => ReadCatalogPage(action));
            if (catalog == null) break;
        }
        result.Partial = true;
        return result;
    }

    private async Task<CourseView> ReadCatalogPage(string action)
    {
        CourseView result = await ReadCourseView(action);
        return result != null && result.state == "list" && (action != "review-all" || result.allTerms) ? result : null;
    }

    private static void RemoveLocated(HashSet<string> targets, IEnumerable<CourseLink> courses)
    {
        foreach (var course in courses) targets.RemoveWhere(target => SameCourse(target, course.scope));
    }

    private static bool SameCourse(string target, string observed)
    {
        if (CurrentTarget(target)) return target.Substring(1) == observed;
        return !string.IsNullOrEmpty(target) && !string.IsNullOrEmpty(observed) && (target == observed ||
            target.IndexOf('/') < 0 && observed.StartsWith(target + "/", StringComparison.Ordinal) ||
            observed.IndexOf('/') < 0 && target.StartsWith(observed + "/", StringComparison.Ordinal));
    }

    private static IEnumerable<KeyValuePair<string, CourseLink>> CourseCheckOrder(Dictionary<string, CourseLink> courses,
        ISet<string> supplemental, string[] deadlinePriority)
    {
        if (deadlinePriority.Length == 0) return courses;
        return courses.OrderBy(entry =>
        {
            int rank = supplemental.Contains(entry.Key) ? -1 : Array.IndexOf(deadlinePriority, entry.Value.scope);
            return rank < 0 ? int.MaxValue : rank;
        });
    }

    private static bool CurrentTarget(string target) { return target != null && target.StartsWith("@", StringComparison.Ordinal); }

    private static string ReviewPlanKey(string provider, string term, IEnumerable<string> requested)
    {
        if (string.IsNullOrWhiteSpace(term)) return null;
        var classes = new SortedSet<string>(requested.Select(target => CurrentTarget(target) ? target.Substring(1) : target), StringComparer.Ordinal);
        if (classes.Count == 0 || classes.Any(target => !Regex.IsMatch(target, @"\A" + ScopePart + "/" + ScopePart + @"\z"))) return null;
        return Hash("review-plan-v1\n" + provider + "\n" + term + "\n" + string.Join("\n", classes));
    }

    private void SendReport(string provider, string term, int scanned, int total, bool partial, List<string> failures)
    {
        var names = new List<string>();
        foreach (string name in failures)
        {
            if (names.Count == 12) break;
            if (string.IsNullOrWhiteSpace(name)) continue;
            names.Add(name.Substring(0, Math.Min(name.Length, 48)));
        }
        var result = new { provider = provider, term = term ?? "", scanned = scanned, total = total, partial = partial, unverified = names };
        EndScan("CHAO_REPORT\t" + Encode(json.Serialize(result)));
    }

    private void SendCatalog(string provider, string term, CourseLink[] cards)
    {
        if (provider != "UCAS") return;
        Console.WriteLine("CHAO_CATALOG\t" + Encode(json.Serialize(new { term = term,
            titles = cards.Select(card => card.title).ToArray(), targets = cards.Select(card => card.scope).ToArray() })));
    }

    private async Task RememberSession()
    {
        if (IsDisposed || !remember.Checked) return;
        CoreWebView2 view = browser.CoreWebView2;
        Uri uri;
        if (view == null || !IsOfficial(view.Source, false) || !Uri.TryCreate(view.Source, UriKind.Absolute, out uri)) return;
        try { await ChaoxingSession.Remember(view, IsUcasHost(uri.IdnHost), () => !IsDisposed && remember.Checked); }
        catch (InvalidOperationException) { }
        catch (System.Runtime.InteropServices.COMException) { }
    }

    private async Task<CourseView> ReadCourseView(string action)
    {
        if (IsDisposed || !IsOfficial(browser.CoreWebView2.Source, false)) return null;
        foreach (string result in await Evaluate(courseScript.Replace("__EASYDDL_ACTION__", action), action == "work"))
        {
            var view = json.Deserialize<CourseView>(result);
            if (action == "work" && view.state == "work" || view.state == "portal" || view.state == "term-wait" ||
                view.state == "list" && (view.empty || view.courses != null && view.courses.Length > 0)) return view;
        }
        return null;
    }

    private bool PauseOutsideCourse()
    {
        string source = browser.CoreWebView2.Source;
        if (!navigation.HasReadyDocument || IsOfficial(source, false)) return false;
        if (RunsInBackground)
        {
            EndScan(IsOfficial(source, true) ? "CHAO_LOGIN" : "CHAO_NAVIGATION_ERROR");
            return true;
        }
        if (IsOfficial(source, true))
        {
            syncAfterLogin = true;
            discoveryAttempts = 0;
            status.Text = "课程平台需要登录。完成登录后继续同步。";
        }
        return true;
    }

    private async Task<bool> Navigate(string destination)
    {
        if (IsDisposed || !IsOfficial(destination, false)) return false;
        CoreWebView2 view = browser.CoreWebView2;
        if (navigation.CanReuse(view.Source, destination)) return true;
        lastUpgrade = null;
        var load = navigation.Plan(destination);
        bool timedOut = false;
        try
        {
            view.Navigate(destination);
            var completed = load.Completion.Task;
            timedOut = await Task.WhenAny(completed, Task.Delay(12500)) != completed;
            return !timedOut && await completed && !IsDisposed && navigation.IsReady(load) && IsOfficial(view.Source, false);
        }
        finally { navigation.Release(load, timedOut); }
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

    private async Task<AssignmentBatch> ReadAssignmentSeries(string title, bool statusOnly)
    {
        var batch = new AssignmentBatch();
        var targets = new HashSet<string>(StringComparer.Ordinal);
        for (int pageIndex = 0; pageIndex < 10 && !ending && !IsDisposed; pageIndex++)
        {
            var page = await WaitFor(() => ReadAssignments(title, true, statusOnly));
            if (page == null || batch.Pages.Count + page.Pages.Count > 25)
            {
                batch.Partial = batch.MissingPages = true;
                break;
            }
            batch.Pages.AddRange(page.Pages);
            foreach (var pair in page.Previews) batch.Previews[pair.Key] = pair.Value;
            batch.Partial |= page.Partial;
            batch.MissingPages |= page.MissingPages;
            if (string.IsNullOrWhiteSpace(page.Next)) return batch;
            if (pageIndex == 9 || !targets.Add(page.Next) || !await Navigate(page.Next))
            {
                batch.Partial = batch.MissingPages = true;
                break;
            }
        }
        return batch.Pages.Count == 0 ? null : batch;
    }

    private async Task<AssignmentBatch> ReadAssignments(string course, bool waitUntilReady, bool statusOnly = false)
    {
        var batch = new AssignmentBatch();
        var nextPages = new HashSet<string>(StringComparer.Ordinal);
        var targets = new Dictionary<string, string>(StringComparer.Ordinal);
        var lists = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (string result in await Evaluate(script))
        {
            var page = json.Deserialize<Dictionary<string, object>>(result);
            if (waitUntilReady && (int)page["inspected"] == 0 && !(bool)page["empty"]) continue;
            string next = (string)page["next"];
            if (!string.IsNullOrWhiteSpace(next) && IsOfficial(next, false))
            {
                nextPages.Add(next);
                if (waitUntilReady) page["more"] = false;
            }
            page.Remove("next");
            page.Remove("previous");
            batch.Partial |= (bool)page["more"] || (int)page["skipped"] > 0;
            batch.MissingPages |= (bool)page["more"];
            if (string.IsNullOrWhiteSpace((string)page["course"]) && !string.IsNullOrWhiteSpace(course)) page["course"] = course;
            var archived = (System.Collections.ArrayList)page["closedRows"];
            string list = (int)page["inspected"] == 0 ? null : await workLinks.ObserveList(browser.CoreWebView2, (string)page["listUrl"]);
            page.Remove("listUrl");
            var open = (System.Collections.ArrayList)page["rows"];
            foreach (var row in open.Cast<Dictionary<string, object>>().Concat(archived.Cast<Dictionary<string, object>>()))
            {
                string reference = row["url"] as string;
                object preview;
                if (row.TryGetValue("previewUrl", out preview))
                {
                    string address = preview as string;
                    if (!statusOnly && !string.IsNullOrWhiteSpace(reference) && IsOfficial(address, false) &&
                        ChaoxingWorkLinks.SameWork(reference, address, false)) batch.Previews[reference] = address;
                    row.Remove("previewUrl");
                }
                if (list != null && !string.IsNullOrWhiteSpace(reference)) lists[reference] = list;
                object full;
                if (!row.TryGetValue("launchUrl", out full)) continue;
                row.Remove("launchUrl");
                if (!string.IsNullOrWhiteSpace(reference) && full is string) targets[reference] = (string)full;
            }
            batch.Pages.Add(json.Serialize(page));
        }
        batch.Partial |= nextPages.Count > 1;
        batch.MissingPages |= nextPages.Count > 1;
        batch.Next = nextPages.Count == 1 ? nextPages.First() : null;
        workLinks.Save(targets);
        workLinks.SaveLists(lists);
        return batch.Pages.Count == 0 ? null : batch;
    }

    private void Emit(AssignmentBatch results, bool statusOnly = false, string course = null)
    {
        foreach (string result in results.Pages) Console.WriteLine("CHAO_PAGE\t" + Encode(result));
        bool missing = results.MissingPages || frames.Count > 24;
        Console.WriteLine("CHAO_DONE\t{0}\t{1}\t{2}\t{3}", results.Partial || missing ? "1" : "0", missing ? "1" : "0",
            statusOnly ? "review" : "intake", course == null ? "" : course);
    }

    private async Task CollectPreviews(AssignmentBatch batch)
    {
        if (previewBudget == 0 || batch.Previews.Count == 0 || ending || IsDisposed) return;
        try
        {
            var offered = batch.Previews.Take(300).Select(pair => new { reference = pair.Key, url = pair.Value }).ToArray();
            var reply = new TaskCompletionSource<string[]>();
            previewReply = reply;
            Console.WriteLine("CHAO_PREVIEW_SELECT\t{0}\t{1}\t{2}", ++previewRequest, previewBudget, Encode(json.Serialize(offered)));
            var ready = await Task.WhenAny(reply.Task, Task.Delay(2200)) == reply.Task ? await reply.Task : null;
            if (ready == null || ready.Length == 0 || ending || IsDisposed) return;
            var requests = ready.Distinct().Where(reference => batch.Previews.ContainsKey(reference)).Take(previewBudget)
                .Select(reference => new { reference = reference, url = batch.Previews[reference] }).ToArray();
            if (requests.Length == 0) return;
            previewBudget -= requests.Length;
            string script = previewScript.Replace("__EASYDDL_PREVIEW_REQUESTS__", json.Serialize(requests));
            for (int poll = 0; poll < 24 && !ending && !IsDisposed; poll++)
            {
                var evaluation = Evaluate(script, true);
                if (poll == 0)
                    Console.WriteLine("CHAO_PREVIEW_STARTED\t" + Encode(json.Serialize(requests.Select(request => request.reference).ToArray())));
                if (await Task.WhenAny(evaluation, Task.Delay(1000)) != evaluation) return;
                var answers = await evaluation;
                if (answers.Count == 0) return;
                var value = json.Deserialize<Dictionary<string, object>>(answers[0]);
                object results;
                if (value != null && value.TryGetValue("results", out results))
                {
                    Console.WriteLine("CHAO_PREVIEW_RESULT\t" + Encode(json.Serialize(results)));
                    return;
                }
                await Task.Delay(350);
            }
        }
        catch (Exception) { /* The assignment list has already been delivered. */ }
        finally { previewReply = null; }
    }

    private static string Hash(string value)
    {
        using (var sha = SHA256.Create())
            return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(value))).Replace("-", "").ToLowerInvariant();
    }

    private sealed class AssignmentBatch
    {
        internal readonly List<string> Pages = new List<string>();
        internal readonly Dictionary<string, string> Previews = new Dictionary<string, string>(StringComparer.Ordinal);
        internal string Next;
        internal bool Partial;
        internal bool MissingPages;
    }

    private sealed class CourseView
    {
        public string state { get; set; }
        public string term { get; set; }
        public bool empty { get; set; }
        public bool partial { get; set; }
        public string next { get; set; }
        public CourseLink[] courses { get; set; }
        public bool currentTerm { get; set; }
        public bool allTerms { get; set; }
    }

    private sealed class CatalogBatch
    {
        internal readonly Dictionary<string, CourseLink> Courses = new Dictionary<string, CourseLink>(StringComparer.Ordinal);
        internal bool CurrentTerm;
        internal bool Partial;
    }

    private sealed class CourseLink
    {
        public string url { get; set; }
        public string title { get; set; }
        public string key { get; set; }
        public string scope { get; set; }
    }

    private async Task Scan(bool requested)
    {
        if (catalogOnly || syncing || !sync.Enabled) return;
        CoreWebView2 view = browser.CoreWebView2;
        string page = view.Source;
        if (!IsOfficial(page, false) || IsUcasHost(new Uri(page).IdnHost) != campus) return;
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
            if (requested)
            {
                previewBudget = 3;
                await CollectPreviews(results);
            }
            status.Text = "已将当前页面的扫描结果交给EasyDDL。可打开下一门课继续补扫。";
        }
        catch (Exception)
        {
            if (!IsDisposed && requested) status.Text = "扫描中断，等作业页加载后可重试。";
        }
        finally { syncing = false; }
    }

    private static Button Button(string title, EventHandler action)
    {
        var button = EasyDdlAppearance.ToolbarButton(title);
        button.Click += action;
        return button;
    }

    private bool UpgradeNavigation(CoreWebView2 view, string secure, ulong sourceId)
    {
        if (secure == null) return false;
        if (string.Equals(secure, lastUpgrade, StringComparison.Ordinal))
        {
            blockedHost = new Uri(secure).IdnHost + "（反复返回旧地址）";
            navigation.Reject(sourceId);
            return true;
        }
        lastUpgrade = secure;
        navigation.Replace(sourceId, secure);
        BeginInvoke(new Action(delegate
        {
            if (IsDisposed || !navigation.CanReplace(sourceId, secure)) return;
            sync.Enabled = false;
            pendingNavigation = 0;
            view.Navigate(secure);
        }));
        return true;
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
        if (IsSepHost(host) || host == ChaoxingNavigation.UcasPassport) return allowLogin;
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
