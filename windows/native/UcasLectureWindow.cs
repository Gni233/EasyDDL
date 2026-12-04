using System;
using System.Drawing;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal sealed class UcasLectureWindow : Form
{
    private const string Origin = "https://jwxk.ucas.ac.cn";
    private const string Schedule = Origin + "/course/personSchedule";
    private const string Portal = "https://sep.ucas.ac.cn/portal/site/226/821";
    private readonly JavaScriptSerializer json = new JavaScriptSerializer { MaxJsonLength = 1200000 };
    private readonly WebView2 browser = new WebView2 { Dock = DockStyle.Fill };
    private readonly bool interactive;
    private readonly bool timetable;
    private readonly string lectures;
    private readonly Timer timeout;
    private bool triedPortal;
    private bool finished;
    private int hops;
    private string schedule;

    private sealed class Page
    {
        public Page() {}
        public string tables { get; set; }
        public bool login { get; set; }
        public string title { get; set; }
    }

    protected override bool ShowWithoutActivation { get { return true; } }

    internal static int Open(string profile, bool interactive, bool humanities, bool timetable)
    {
        Application.EnableVisualStyles();
        using (var window = new UcasLectureWindow(profile, interactive, humanities, timetable)) Application.Run(window);
        return 0;
    }

    private UcasLectureWindow(string profile, bool interactive, bool humanities, bool timetable)
    {
        this.interactive = interactive;
        this.timetable = timetable;
        lectures = Origin + (humanities ? "/subject/humanityLecture" : "/subject/lecture");
        Text = "EasyDDL · 登录国科大选课系统";
        Size = new Size(920, 670);
        StartPosition = FormStartPosition.CenterScreen;
        Opacity = 0;
        ShowInTaskbar = false;
        Controls.Add(browser);
        timeout = new Timer { Interval = interactive ? 180000 : 25000 };
        timeout.Tick += delegate { Complete("CAMPUS_UNAVAILABLE"); };
        FormClosed += delegate { timeout.Dispose(); if (!finished) Console.WriteLine("CAMPUS_LOGIN"); };
        Shown += async delegate
        {
            timeout.Start();
            try
            {
                var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                await browser.EnsureCoreWebView2Async(environment);
                if (IsDisposed) return;
                var view = browser.CoreWebView2;
                view.Settings.AreDevToolsEnabled = false;
                view.Settings.AreHostObjectsAllowed = false;
                view.Settings.IsWebMessageEnabled = false;
                view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
                {
                    if (!Trusted(args.Uri)) args.Cancel = true;
                };
                view.DownloadStarting += delegate(object sender, CoreWebView2DownloadStartingEventArgs args) { args.Cancel = true; };
                view.PermissionRequested += delegate(object sender, CoreWebView2PermissionRequestedEventArgs args)
                { args.State = CoreWebView2PermissionState.Deny; };
                view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args)
                {
                    args.Handled = true;
                    if (Trusted(args.Uri)) view.Navigate(args.Uri);
                };
                view.NavigationCompleted += async delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
                {
                    try { if (args.IsSuccess) await ReadPage(view); else UsePortal(view); }
                    catch (Exception) { Complete("CAMPUS_UNAVAILABLE"); }
                };
                view.Navigate(Entry());
            }
            catch (Exception) { Complete("CAMPUS_UNAVAILABLE"); }
        };
    }

    private async Task ReadPage(CoreWebView2 view)
    {
        string address = view.Source;
        if (finished || !Trusted(address)) return;
        const string script = "({tables:Array.from(document.querySelectorAll('table')).map(e=>e.outerHTML).join(''),"
            + "login:!!document.querySelector('input[type=password],input[name=captcha]'),title:document.title})";
        string result = await view.ExecuteScriptAsync(script);
        if (finished || address != view.Source) return;
        var page = result.Length < 1000000 ? json.Deserialize<Page>(result) : null;
        if (page == null) { UsePortal(view); return; }
        if (page.login || page.title.Contains("登录") && String.IsNullOrWhiteSpace(page.tables))
        {
            if (!interactive) { Complete("CAMPUS_LOGIN"); return; }
            ShowInTaskbar = true;
            Opacity = 1;
            Activate();
        }
        else if (timetable && SamePath(address, Schedule) && !String.IsNullOrWhiteSpace(page.tables))
        {
            schedule = page.tables;
            Opacity = 0;
            ShowInTaskbar = false;
            view.Navigate(OnSite(address, lectures));
        }
        else if (SamePath(address, lectures) && (!timetable || schedule != null) && !String.IsNullOrWhiteSpace(page.tables))
        {
            Console.WriteLine("CAMPUS_OK");
            Console.WriteLine(Convert.ToBase64String(Encoding.UTF8.GetBytes(schedule ?? "")));
            Console.WriteLine(Convert.ToBase64String(Encoding.UTF8.GetBytes(page.tables)));
            Complete(null);
        }
        else if (SelectionSite(new Uri(address)) && !SamePath(address, Entry())
            && schedule == null && hops++ == 0) view.Navigate(OnSite(address, Entry()));
        else if (!address.StartsWith("https://sep.", StringComparison.Ordinal) || !triedPortal) UsePortal(view);
    }

    private string Entry() { return timetable ? Schedule : lectures; }

    private void UsePortal(CoreWebView2 view)
    {
        if (finished) return;
        if (triedPortal || schedule != null) { Complete("CAMPUS_UNAVAILABLE"); return; }
        triedPortal = true;
        view.Navigate(Portal);
    }

    private void Complete(string status)
    {
        if (finished) return;
        finished = true;
        if (status != null) Console.WriteLine(status);
        Close();
    }

    private static bool Trusted(string address)
    {
        Uri uri;
        if (!Uri.TryCreate(address, UriKind.Absolute, out uri) || uri.Scheme != "https" || uri.UserInfo.Length != 0) return false;
        return SelectionSite(uri) || uri.Host == "sep.ucas.ac.cn" || uri.Host == "sep.ucas.edu.cn"
            || uri.Host == "passport.ucas.ac.cn" || uri.Host == "pass.ucas.ac.cn" || uri.Host == "passport.escience.cn";
    }

    private static bool SelectionSite(Uri uri)
    {
        return uri.Host == "jwxk.ucas.ac.cn" || uri.Host == "xkcts.ucas.ac.cn" || uri.Host == "xkgo.ucas.ac.cn";
    }

    private static bool SamePath(string address, string target)
    {
        var site = new Uri(address);
        return SelectionSite(site) && site.AbsolutePath == new Uri(target).AbsolutePath;
    }

    private static string OnSite(string address, string destination)
    {
        return new Uri(new Uri(address), new Uri(destination).AbsolutePath).AbsoluteUri;
    }
}
