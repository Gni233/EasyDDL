using System;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;

internal static class CourseMediaWindow
{
    private const long DownloadLimit = 512L * 1024 * 1024;
    private const long ImageLimit = 12L * 1024 * 1024;

    internal static int Run(string mode, string profile, string address, string output, IntPtr parent, uint owner)
    {
        Uri target = Secure(address);
        if (target == null) return 2;
        if (parent != IntPtr.Zero)
        {
            uint actual;
            if (GetWindowThreadProcessId(parent, out actual) == 0 || actual != owner) return 2;
            var awareness = GetWindowDpiAwarenessContext(parent);
            if (awareness != IntPtr.Zero) SetThreadDpiAwarenessContext(awareness);
        }
        Application.EnableVisualStyles();
        using (var shell = new Form())
        using (var context = new ApplicationContext())
        using (var timeout = new Timer { Interval = mode == "preview" ? 18000 : 120000 })
        {
            var shellHandle = shell.Handle;
            var handle = parent == IntPtr.Zero ? shellHandle : parent;
            CoreWebView2Controller controller = null;
            int result = 1;
            bool closing = false;
            Action<int> complete = code =>
            {
                if (closing) return;
                closing = true;
                result = code;
                timeout.Stop();
                try { if (controller != null) controller.Close(); }
                finally { context.ExitThread(); }
            };
            timeout.Tick += delegate { complete(1); };
            EventHandler begin = null;
            begin = async delegate
            {
                Application.Idle -= begin;
                try
                {
                    var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                    if (closing) return;
                    var created = await environment.CreateCoreWebView2ControllerAsync(handle);
                    if (closing) { created.Close(); return; }
                    controller = created;
                    controller.DefaultBackgroundColor = EasyDdlAppearance.Surface;
                    controller.IsVisible = mode == "preview";
                    if (parent != IntPtr.Zero) Resize(controller, parent);
                    else controller.Bounds = new Rectangle(0, 0, 900, 720);
                    var web = controller.CoreWebView2;
                    web.Settings.AreDevToolsEnabled = false;
                    web.Settings.AreHostObjectsAllowed = false;
                    web.Settings.IsWebMessageEnabled = false;
                    if (mode == "image" || mode == "download")
                    {
                        complete(await Copy(web, target, output, mode == "image") ? 0 : 1);
                        return;
                    }
                    if (mode == "preview") WatchParent(shell, parent, controller, complete);
                    ConfigureNavigation(shell, web, mode, target, output, timeout, complete);
                    web.Navigate(target.AbsoluteUri);
                }
                catch (Exception ex)
                {
                    if (!WindowsCourseEditor.IsRecoverable(ex) && !(ex is WebException)) throw;
                    complete(1);
                }
            };
            Application.Idle += begin;
            timeout.Start();
            Application.Run(context);
            return result;
        }
    }

    private static async void WatchParent(Form shell, IntPtr parent, CoreWebView2Controller controller, Action<int> complete)
    {
        try
        {
            for (string command; (command = await Task.Run(() => Console.In.ReadLine())) != null;)
            {
                if (!IsWindow(parent)) break;
                if (command == "resize") Resize(controller, parent);
                else if (command == "hide" || command == "show") controller.IsVisible = command == "show";
                else if (command == "focus") controller.MoveFocus(CoreWebView2MoveFocusReason.Programmatic);
            }
        }
        catch (IOException) { }
        catch (COMException) { }
        catch (InvalidOperationException) { }
        complete(0);
    }

    private static void ConfigureNavigation(Form shell, CoreWebView2 web, string mode, Uri target, string output,
        Timer timeout, Action<int> complete)
    {
        bool clicked = false;
        bool ready = false;
        bool accepted = false;
        web.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args) { args.Handled = true; };
        web.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
        {
            Uri next = Secure(args.Uri);
            if (next == null) { args.Cancel = true; return; }
            if (next.Scheme != new Uri(args.Uri).Scheme)
            {
                args.Cancel = true;
                shell.BeginInvoke(new Action(() => web.Navigate(next.AbsoluteUri)));
            }
        };
        web.NavigationCompleted += async delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            if (!args.IsSuccess) return;
            if (mode == "preview")
            {
                var current = Secure(web.Source);
                if (current != null && current.AbsolutePath.EndsWith("/ueditorupload/read", StringComparison.Ordinal))
                {
                    try { await web.ExecuteScriptAsync("document.querySelector('a.btnDown')?.setAttribute('hidden','')"); }
                    catch (COMException) { return; }
                    catch (InvalidOperationException) { return; }
                }
                if (!ready) { ready = true; timeout.Stop(); Console.WriteLine("MEDIA_READY"); }
                return;
            }
            if (clicked || web.Source != target.AbsoluteUri && Secure(web.Source) != target) return;
            const string click = "(function(){const a=document.querySelector('a.btnDown[href]');if(!a)return false;"
                + "const u=new URL(a.href);if(!['http:','https:'].includes(u.protocol))return false;"
                + "a.removeAttribute('target');a.click();return true;})()";
            try
            {
                for (int probe = 0; probe < 8 && web.Source == target.AbsoluteUri; probe++)
                {
                    if (await web.ExecuteScriptAsync(click) == "true") { clicked = true; return; }
                    await Task.Delay(350);
                }
            }
            catch (COMException) { }
            catch (InvalidOperationException) { }
            if (!accepted) complete(1);
        };
        web.DownloadStarting += delegate(object sender, CoreWebView2DownloadStartingEventArgs args)
        {
            var transfer = args.DownloadOperation;
            args.Handled = true;
            if (mode != "download-preview" || accepted || Secure(transfer.Uri) == null
                || transfer.TotalBytesToReceive > DownloadLimit)
            {
                args.Cancel = true;
                return;
            }
            accepted = true;
            args.ResultFilePath = output;
            transfer.BytesReceivedChanged += delegate { if (transfer.BytesReceived > DownloadLimit) transfer.Cancel(); };
            EventHandler<object> changed = delegate
            {
                if (transfer.State == CoreWebView2DownloadState.Completed)
                    shell.BeginInvoke(new Action(() => complete(transfer.BytesReceived > 0 && transfer.BytesReceived <= DownloadLimit ? 0 : 1)));
                else if (transfer.State == CoreWebView2DownloadState.Interrupted)
                    shell.BeginInvoke(new Action(() => complete(1)));
            };
            transfer.StateChanged += changed;
            changed(null, null);
        };
    }

    private static async Task<bool> Copy(CoreWebView2 web, Uri target, string output, bool image)
    {
        long limit = image ? ImageLimit : DownloadLimit;
        Uri referer = target;
        for (int hop = 0; hop <= 6 && target != null; hop++)
        {
            var request = (HttpWebRequest) WebRequest.Create(target);
            request.AllowAutoRedirect = false;
            request.Timeout = 12000;
            request.Referer = referer.AbsoluteUri;
            var cookies = await web.CookieManager.GetCookiesAsync(target.AbsoluteUri);
            string header = string.Join("; ", cookies.Where(cookie => !cookie.Name.Any(char.IsControl)
                && !cookie.Value.Any(char.IsControl)).Select(cookie => cookie.Name + "=" + cookie.Value));
            if (header.Length != 0) request.Headers[HttpRequestHeader.Cookie] = header;
            using (var response = (HttpWebResponse) await request.GetResponseAsync())
            {
                int status = (int) response.StatusCode;
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                {
                    Uri location;
                    target = Uri.TryCreate(target, response.Headers["Location"] ?? "", out location) ? Secure(location.AbsoluteUri) : null;
                    continue;
                }
                if (status != 200 || response.ContentLength > limit) return false;
                string type = response.ContentType ?? "";
                if (image && !type.StartsWith("image/", StringComparison.OrdinalIgnoreCase)
                    || !image && type.StartsWith("text/html", StringComparison.OrdinalIgnoreCase)
                    && (response.Headers["Content-Disposition"] ?? "").IndexOf("attachment", StringComparison.OrdinalIgnoreCase) < 0) return false;
                using (var from = response.GetResponseStream())
                using (var to = new FileStream(output, FileMode.Create, FileAccess.Write, FileShare.None, 32768, true))
                {
                    byte[] buffer = new byte[32768];
                    long count = 0;
                    for (int read; (read = await from.ReadAsync(buffer, 0, buffer.Length)) != 0;)
                    {
                        count += read;
                        if (count > limit) return false;
                        await to.WriteAsync(buffer, 0, read);
                    }
                    return count > 0 && (response.ContentLength < 0 || count == response.ContentLength);
                }
            }
        }
        return false;
    }

    private static Uri Secure(string value)
    {
        Uri url;
        if (!Uri.TryCreate(value, UriKind.Absolute, out url) || !string.IsNullOrEmpty(url.UserInfo) || !url.IsDefaultPort
            || url.Scheme != Uri.UriSchemeHttp && url.Scheme != Uri.UriSchemeHttps) return null;
        string host = url.IdnHost;
        if (!(host == "chaoxing.com" || host.EndsWith(".chaoxing.com", StringComparison.Ordinal)
            || host == "mooc.ucas.edu.cn" || host.EndsWith(".mooc.ucas.edu.cn", StringComparison.Ordinal))) return null;
        return url.Scheme == Uri.UriSchemeHttps ? url : new UriBuilder(url) { Scheme = "https", Port = -1 }.Uri;
    }

    private static void Resize(CoreWebView2Controller controller, IntPtr handle)
    {
        RectangleBounds bounds;
        if (!GetClientRect(handle, out bounds)) return;
        controller.Bounds = new Rectangle(0, 0, Math.Max(1, bounds.right), Math.Max(1, bounds.bottom));
        controller.NotifyParentWindowPositionChanged();
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RectangleBounds { public int left, top, right, bottom; }
    [DllImport("user32.dll")] private static extern bool GetClientRect(IntPtr handle, out RectangleBounds bounds);
    [DllImport("user32.dll")] private static extern bool IsWindow(IntPtr handle);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr handle, out uint owner);
    [DllImport("user32.dll")] private static extern IntPtr GetWindowDpiAwarenessContext(IntPtr handle);
    [DllImport("user32.dll")] private static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
}
