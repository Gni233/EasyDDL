using System;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;

internal static class ChaoxingWorkSummary
{
    internal static int Read(string profile, string reference)
    {
        using (var owner = new Form())
        using (var context = new ApplicationContext())
        using (var timeout = new Timer { Interval = 12000 })
        {
            var handle = owner.Handle;
            CoreWebView2Controller controller = null;
            owner.Disposed += delegate
            {
                try { if (controller != null) controller.Close(); }
                finally { context.ExitThread(); }
            };
            timeout.Tick += delegate { Console.Error.WriteLine("Assignment content timed out."); owner.Dispose(); };
            timeout.Start();
            EventHandler start = null;
            start = async delegate
            {
                Application.Idle -= start;
                try
                {
                    var environment = await CoreWebView2Environment.CreateAsync(null, profile);
                    if (owner.IsDisposed) return;
                    var created = await environment.CreateCoreWebView2ControllerAsync(handle);
                    if (owner.IsDisposed) { created.Close(); return; }
                    controller = created;
                    controller.IsVisible = false;
                    controller.Bounds = new Rectangle(0, 0, 900, 660);
                    var view = controller.CoreWebView2;
                    var links = new ChaoxingWorkLinks(Path.GetDirectoryName(profile));
                    var target = await links.Resolve(view, reference);
                    if (owner.IsDisposed) return;
                    if (target == null) { Console.Error.WriteLine("Assignment entry unavailable."); owner.Dispose(); return; }
                    ReadPage(owner, view, target);
                }
                catch (Exception unavailable)
                {
                    Console.Error.WriteLine("Assignment content initialization: " + unavailable.GetType().Name + " " + unavailable.HResult);
                    if (!owner.IsDisposed) owner.Dispose();
                }
            };
            Application.Idle += start;
            Application.Run(context);
        }
        return 0;
    }

    private static void ReadPage(Form owner, CoreWebView2 view, ChaoxingWorkLinks.Target target)
    {
        var json = new JavaScriptSerializer();
        string script = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "chaoxing-work-detail.js"), Encoding.UTF8);
        view.NewWindowRequested += delegate(object sender, CoreWebView2NewWindowRequestedEventArgs args) { args.Handled = true; };
        view.DownloadStarting += delegate(object sender, CoreWebView2DownloadStartingEventArgs args) { args.Cancel = true; };
        view.AddWebResourceRequestedFilter("*", CoreWebView2WebResourceContext.All);
        view.WebResourceRequested += delegate(object sender, CoreWebView2WebResourceRequestedEventArgs args)
        {
            Uri resource;
            if (args.Request.Method != "GET" && args.Request.Method != "HEAD"
                || !Uri.TryCreate(args.Request.Uri, UriKind.Absolute, out resource) || !ChaoxingWorkLinks.IsProvider(resource))
                args.Response = view.Environment.CreateWebResourceResponse(Stream.Null, 403, "Blocked", "");
        };
        view.NavigationStarting += delegate(object sender, CoreWebView2NavigationStartingEventArgs args)
        {
            if (SameSummaryWork(target.Reference, args.Uri)) return;
            Console.Error.WriteLine("Assignment page redirected outside the verified work.");
            args.Cancel = true;
            owner.BeginInvoke(new Action(owner.Dispose));
        };
        view.NavigationCompleted += async delegate(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            try
            {
                if (!args.IsSuccess || owner.IsDisposed)
                {
                    Console.Error.WriteLine("Assignment content navigation: " + args.WebErrorStatus);
                    return;
                }
                string source = view.Source;
                string page = ChaoxingWorkLinks.ReceiptDocument(source);
                if (page == null || !SameSummaryWork(target.Reference, source)) return;
                string work = null;
                for (int attempt = 0; attempt < 9 && !owner.IsDisposed && view.Source == source; attempt++)
                {
                    string value = await view.ExecuteScriptAsync(script);
                    if (owner.IsDisposed || view.Source != source) return;
                    var detail = ChaoxingAssignmentWindow.ParseReceiptPage(value);
                    if (detail != null)
                    {
                        work = value;
                        object prompts, scanned;
                        if (detail.TryGetValue("prompts", out prompts) && !string.IsNullOrWhiteSpace(prompts as string)
                            && detail.TryGetValue("attachmentsScanned", out scanned) && true.Equals(scanned)) break;
                    }
                    await Task.Delay(350);
                }
                if (work != null && !owner.IsDisposed && view.Source == source)
                {
                    string payload = "{\"page\":" + json.Serialize(page) + ",\"work\":" + work + "}";
                    Console.WriteLine(Convert.ToBase64String(Encoding.UTF8.GetBytes(payload)));
                }
                else Console.Error.WriteLine("Assignment page did not contain recognized questions.");
            }
            catch (Exception unavailable)
            {
                if (!WindowsCourseEditor.IsRecoverable(unavailable)) throw;
                Console.Error.WriteLine("Assignment content reading: " + unavailable.GetType().Name + " " + unavailable.HResult);
            }
            finally { if (!owner.IsDisposed) owner.Dispose(); }
        };
        view.Navigate(target.Address);
    }

    private static bool SameSummaryWork(string reference, string address)
    {
        string left = ChaoxingWorkLinks.ReceiptDocument(reference);
        string right = ChaoxingWorkLinks.ReceiptDocument(address);
        return left != null && right != null && (ChaoxingWorkLinks.SameWork(left, right, false)
            || ChaoxingWorkLinks.IssuedAnswerOf(left, right));
    }
}
