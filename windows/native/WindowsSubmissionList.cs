using System;
using System.Collections.Generic;
using System.Drawing;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using Microsoft.Web.WebView2.Core;

internal static class WindowsSubmissionList
{
    private const int MaxPages = 10;

    internal static async Task Scan(CoreWebView2Environment environment, IntPtr owner, Uri initial, Dictionary<string, object> visible,
        string script, WindowsSubmission submission, Func<bool> current, Func<IList<Dictionary<string, object>>, Task<bool>> more)
    {
        if (PageLink(initial, visible, "next") == null && PageLink(initial, visible, "previous") == null) return;
        var controller = await environment.CreateCoreWebView2ControllerAsync(owner);
        try
        {
            if (!current()) return;
            controller.IsVisible = false;
            controller.Bounds = new Rectangle(0, 0, 960, 720);
            var view = controller.CoreWebView2;
            view.Settings.AreDevToolsEnabled = false;
            view.Settings.AreHostObjectsAllowed = false;
            view.Settings.IsWebMessageEnabled = false;
            view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args) { args.Handled = true; };
            view.LaunchingExternalUriScheme += delegate(object sender, CoreWebView2LaunchingExternalUriSchemeEventArgs args) { args.Cancel = true; };
            view.DownloadStarting += delegate(object sender, CoreWebView2DownloadStartingEventArgs args) { args.Cancel = true; };
            await Visit(initial, visible, page => LoadPage(view, initial, page, script, submission, current), current, more);
        }
        finally { controller.Close(); }
    }

    private static async Task Visit(Uri initial, Dictionary<string, object> visible, Func<Uri, Task<Dictionary<string, object>>> load,
        Func<bool> current, Func<IList<Dictionary<string, object>>, Task<bool>> more)
    {
        var pages = new List<Dictionary<string, object>> { visible };
        var seen = new HashSet<Uri> { initial };
        var pending = new Stack<Uri>();
        QueueLinks(initial, visible, seen, pending);
        while (pending.Count > 0 && pages.Count < MaxPages && current())
        {
            var page = await load(pending.Pop());
            if (page == null || !current()) return;
            pages.Add(page);
            if (!await more(pages)) return;
            QueueLinks(initial, page, seen, pending);
        }
    }

    private static void QueueLinks(Uri initial, Dictionary<string, object> page, HashSet<Uri> seen, Stack<Uri> pending)
    {
        // The previous link is used first when the course sends the user to a later page.
        foreach (string direction in new[] { "next", "previous" })
        {
            var link = PageLink(initial, page, direction);
            if (link != null && seen.Add(link)) pending.Push(link);
        }
    }

    private static Uri PageLink(Uri initial, Dictionary<string, object> page, string direction)
    {
        object value;
        Uri link;
        return page.TryGetValue(direction, out value) && Uri.TryCreate(value as string, UriKind.Absolute, out link)
            && ChaoxingWorkLinks.SameReceiptList(initial, link) ? link : null;
    }

    private static async Task<Dictionary<string, object>> LoadPage(CoreWebView2 view, Uri initial, Uri requested, string script,
        WindowsSubmission submission, Func<bool> current)
    {
        var loaded = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        ulong? navigation = null;
        Uri landing = null;
        EventHandler<CoreWebView2NavigationStartingEventArgs> starting = delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
        {
            Uri address = null;
            bool valid = current() && Uri.TryCreate(args.Uri, UriKind.Absolute, out address)
                && ChaoxingWorkLinks.SameReceiptList(initial, address)
                && (navigation.HasValue ? args.NavigationId == navigation : address.Equals(requested));
            args.Cancel = !valid;
            if (!valid) loaded.TrySetResult(false);
            else
            {
                navigation = args.NavigationId;
                landing = address;
            }
        };
        EventHandler<CoreWebView2NavigationCompletedEventArgs> completed = delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            if (args.NavigationId == navigation) loaded.TrySetResult(args.IsSuccess);
        };
        view.NavigationStarting += starting;
        view.NavigationCompleted += completed;
        try
        {
            var request = view.Environment.CreateWebResourceRequest(requested.AbsoluteUri, "GET", null, "Cache-Control: no-cache\r\nPragma: no-cache\r\n");
            view.NavigateWithWebResourceRequest(request);
            var result = await Task.WhenAny(loaded.Task, submission.Resolved.Task, Task.Delay(Math.Min(submission.Remaining, 6500)));
            if (result != loaded.Task || !loaded.Task.Result || landing == null) return null;
            for (int attempt = 0; attempt < 5 && current() && view.Source == landing.AbsoluteUri; attempt++)
            {
                string raw = await view.ExecuteScriptAsync(script);
                if (!current() || view.Source != landing.AbsoluteUri) return null;
                if (raw != "null") return new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(raw);
                await Task.WhenAny(submission.Resolved.Task, Task.Delay(300));
            }
            return null;
        }
        finally
        {
            view.NavigationStarting -= starting;
            view.NavigationCompleted -= completed;
        }
    }
}
