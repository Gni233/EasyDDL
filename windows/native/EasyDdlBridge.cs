using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows.Forms;
using Windows.UI.Notifications;
using Windows.UI.Notifications.Management;

internal static class EasyDdlBridge
{
    private const int NoPackage = 15700;
    private static readonly byte[] KeyEntropy = Encoding.UTF8.GetBytes("EasyDdl.Windows.Model.v1");
    private static readonly byte[] DraftEntropy = Encoding.UTF8.GetBytes("EasyDDL.Windows.AssignmentDraft.v1");

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetCurrentPackageFullName(ref uint length, StringBuilder packageName);

    [DllImport("user32.dll", EntryPoint = "SystemParametersInfoW")]
    private static extern bool SystemParametersInfo(uint action, uint parameter, out bool value, uint flags);

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            var utf8 = new UTF8Encoding(false);
            Console.SetIn(new StreamReader(Console.OpenStandardInput(), utf8));
            Console.SetOut(new StreamWriter(Console.OpenStandardOutput(), utf8) { AutoFlush = true });
            if (args.Length == 1 && args[0] == "ui-animations")
            {
                const uint getClientAreaAnimation = 0x1042;
                bool enabled;
                if (!SystemParametersInfo(getClientAreaAnimation, 0, out enabled, 0)) return 1;
                Console.WriteLine(enabled ? "1" : "0");
                return 0;
            }
            if (args.Length == 2 && args[0] == "key-read")
                return ReadProtected(args[1], KeyEntropy, 16384);
            if (args.Length == 2 && args[0] == "key-write")
                return WriteKey(args[1]);
            if (args.Length == 2 && args[0] == "draft-read")
                return ReadProtected(args[1], DraftEntropy, long.MaxValue);
            if (args.Length == 2 && args[0] == "draft-write")
                return WriteProtected(args[1], DraftEntropy, Console.In.ReadToEnd());
            if (args.Length == 3 && args[0] == "editor-drafts-read")
            {
                var drafts = new WindowsEditorDraftStore(args[1], args[2]).Read();
                Console.Write(WindowsEditorDraftStore.Json.Serialize(drafts.Values.Select(edit => new { edit.text, edit.files }).ToArray()));
                return 0;
            }
            if ((args.Length == 3 || args.Length == 4 && args[3] == "apps") && args[0] == "watch" &&
                (args[2] == "ask" || args[2] == "quiet" || args[2] == "ask-live" || args[2] == "quiet-live"))
                return Watch(int.Parse(args[1], CultureInfo.InvariantCulture), args[2].StartsWith("ask", StringComparison.Ordinal),
                    args.Length == 4 ? ReadWatchedApps() : null, !args[2].EndsWith("-live", StringComparison.Ordinal));
            if (args.Length == 2 && args[0] == "notification-snapshot")
                return Snapshot(args[1]);
            if (args.Length == 1 && args[0] == "notification-app-snapshot")
            {
                var apps = ReadWatchedApps();
                return apps.Count == 1 ? Snapshot(new HashSet<string>(StringComparer.Ordinal) { "APP" }, apps) : 2;
            }
            if (args.Length == 2 && args[0] == "chat-open" && (args[1] == "QQ" || args[1] == "WECHAT"))
                return ChatClientLaunch.Open(args[1]);
            if (args.Length >= 4 && args.Length <= 5 && args[0] == "ucas-lectures" && (args[2] == "background" || args[2] == "login")
                && (args[3] == "science" || args[3] == "humanities") && (args.Length == 4 || args[4] == "schedule" || args[4] == "list"))
                return UcasLectureWindow.Open(args[1], args[2] == "login", args[3] == "humanities", args.Length == 4 || args[4] == "schedule");
            if (args.Length >= 5 && args.Length <= 9 && args[0] == "chaoxing" && (args[4] == "interactive" || args[4] == "background")
                && (args.Length < 7 || args.Length == 7 && (args[6] == "catalog" || args[6] == "homework")
                    || args.Length == 8 && (args[6] == "review" || args[6] == "homework")
                        && Regex.IsMatch(args[7], @"\A" + ChaoxingWindow.CourseReviewPattern
                            + "(?:," + ChaoxingWindow.CourseReviewPattern + @"){0,119}\z")
                    || args.Length == 9 && args[6] == "homework"
                        && (args[7].Length == 0 || Regex.IsMatch(args[7], @"\A" + ChaoxingWindow.CourseReviewPattern
                            + "(?:," + ChaoxingWindow.CourseReviewPattern + @"){0,119}\z"))
                        && Regex.IsMatch(args[8], @"\A" + ChaoxingWindow.ExactCoursePattern
                            + "(?:," + ChaoxingWindow.ExactCoursePattern + @"){0,119}\z")))
                return ChaoxingWindow.Open(int.Parse(args[1], CultureInfo.InvariantCulture), args[2], args[3], args[4] == "background",
                    args.Length >= 6 ? args[5] : "", args.Length == 7 && args[6] == "catalog",
                    args.Length == 8 && args[6] == "review", args.Length >= 8 && args[7].Length > 0 ? args[7].Split(',') : new string[0],
                    args.Length == 9 ? args[8].Split(',') : new string[0]);
            if (args.Length >= 4 && args[0] == "assignment" && (args.Length == 4 || args.Length == 5
                && (args[4].Length == 0 || Regex.IsMatch(args[4], @"\A[A-Za-z0-9_-]{8,96}\z"))))
                return ChaoxingAssignmentWindow.Open(args[1], args[2], args[3], args.Length == 5 ? args[4] : "");
            if (args.Length == 3 && args[0] == "assignment-content")
                return ChaoxingWorkSummary.Read(args[1], args[2]);
            if (args.Length == 6 && args[0] == "assignment-inline")
                return ChaoxingAssignmentWindow.OpenEmbedded(args[1], args[2], new IntPtr(long.Parse(args[3], CultureInfo.InvariantCulture)),
                    uint.Parse(args[4], CultureInfo.InvariantCulture), args[5]);
            if (args.Length == 5 && args[0] == "course-media" && args[1] != "preview"
                && (args[1] == "image" || args[1] == "download" || args[1] == "download-preview"))
                return CourseMediaWindow.Run(args[1], args[2], args[3], args[4], IntPtr.Zero, 0);
            if (args.Length == 6 && args[0] == "course-media" && args[1] == "preview")
                return CourseMediaWindow.Run(args[1], args[2], args[3], "",
                    new IntPtr(long.Parse(args[4], CultureInfo.InvariantCulture)), uint.Parse(args[5], CultureInfo.InvariantCulture));
            bool qq = args.Length > 0 && args[0] == "qq-history";
            int depth = 3;
            bool extended = args.Length > 7 && int.TryParse(args[6], NumberStyles.None, CultureInfo.InvariantCulture, out depth);
            if (!extended) depth = 3;
            int termStart = extended ? 7 : 6;
            // The Java plan can include eight base terms, eight topic terms, and two learned homework cues.
            if (args.Length > termStart && args.Length <= termStart + 18 && (qq || args[0] == "wechat-history") &&
                depth >= 3 && depth <= 12 &&
                (args[1] == "auto" || args[1] == "manual" || args[1] == "focused") &&
                args.Skip(termStart).All(term => term.Length >= 1 && term.Length <= 40 && !term.Any(char.IsControl)))
            {
                var today = DateTime.ParseExact(args[2], "yyyy-MM-dd", CultureInfo.InvariantCulture);
                var scope = new ChatGroupScope(args[5]);
                var terms = ChatHistoryDates.SearchTerms(args.Skip(termStart).ToArray(), args[3]);
                bool automatic = args[1] != "manual";
                bool focused = args[1] == "focused";
                return qq ? QqSearchReader.Run(terms, automatic, focused, today, args[4], scope, depth) :
                    WechatSearchReader.Run(terms, automatic, focused, today, scope, depth);
            }
            return 2;
        }
        catch (Exception error)
        {
            if (args.Length > 0 && (args[0] == "watch" || args[0] == "notification-snapshot" || args[0] == "notification-app-snapshot"))
                Status("ERROR", error.GetType().Name + " 0x" + error.HResult.ToString("X8", CultureInfo.InvariantCulture));
            if (args.Length > 0 && args[0] == "chaoxing") Console.WriteLine("CHAO_ERROR");
            if (args.Length > 0 && (args[0] == "assignment" || args[0] == "assignment-inline")) Console.WriteLine("WORK_ERROR");
            if (args.Length > 0 && args[0] == "wechat-history") Console.WriteLine("WECHAT_STATE\tERROR");
            if (args.Length > 0 && args[0] == "qq-history") Console.WriteLine("QQ_STATE\tERROR");
            return 1;
        }
    }

    private static int ReadProtected(string path, byte[] entropy, long maximum)
    {
        if (!File.Exists(path))
            return 0;
        if (new FileInfo(path).Length > maximum)
            return 2;
        Console.Write(ReadProtectedText(path, entropy));
        Console.Out.Flush();
        return 0;
    }

    internal static string ReadProtectedText(string path, byte[] entropy)
    {
        byte[] clear = ProtectedData.Unprotect(File.ReadAllBytes(path), entropy, DataProtectionScope.CurrentUser);
        try
        {
            return Encoding.UTF8.GetString(clear);
        }
        finally
        {
            Array.Clear(clear, 0, clear.Length);
        }
    }

    private static int WriteKey(string path)
    {
        string secret = Console.In.ReadToEnd();
        if (secret.Length > 2048 || secret.IndexOf('\n') >= 0 || secret.IndexOf('\r') >= 0)
            return 2;
        return WriteProtected(path, KeyEntropy, secret);
    }

    internal static int WriteProtected(string path, byte[] entropy, string secret)
    {
        byte[] clear = Encoding.UTF8.GetBytes(secret);
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            string temporary = path + "." + Guid.NewGuid().ToString("N");
            try
            {
                File.WriteAllBytes(temporary, ProtectedData.Protect(clear, entropy, DataProtectionScope.CurrentUser));
                if (File.Exists(path))
                    File.Replace(temporary, path, null);
                else
                    File.Move(temporary, path);
            }
            finally
            {
                File.Delete(temporary);
            }
            return 0;
        }
        finally
        {
            Array.Clear(clear, 0, clear.Length);
        }
    }

    private static HashSet<string> ReadWatchedApps()
    {
        var apps = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        string line;
        while ((line = Console.ReadLine()) != null)
        {
            if (line.Length > 4096) throw new FormatException();
            string identity = Encoding.UTF8.GetString(Convert.FromBase64String(line));
            if (String.IsNullOrWhiteSpace(identity) || identity.Length > 512 || identity.Any(char.IsControl)) throw new FormatException();
            apps.Add(identity);
        }
        return apps;
    }

    private static int Watch(int parentId, bool ask, HashSet<string> apps, bool includeRetained)
    {
        if (!HasPackage())
        {
            Status("NEEDS_PACKAGE", "");
            return 0;
        }
        using (Process parent = Process.GetProcessById(parentId))
        {
            if (!ask) return RunQuiet(async delegate { await Receive(parent, null, false, apps, includeRetained); return 0; });
            Application.EnableVisualStyles();
            using (var consent = new Form())
            {
                consent.Text = "EasyDDL · 系统通知权限";
                consent.StartPosition = FormStartPosition.CenterScreen;
                consent.Width = 385;
                consent.Height = 122;
                consent.FormBorderStyle = FormBorderStyle.FixedDialog;
                consent.MaximizeBox = false;
                consent.MinimizeBox = false;
                consent.ShowInTaskbar = false;
                consent.Controls.Add(new Label
                {
                    Text = "请在 Windows 提示中选择是否允许 EasyDDL 监听通知。",
                    Dock = DockStyle.Fill,
                    TextAlign = System.Drawing.ContentAlignment.MiddleCenter
                });
                EasyDdlAppearance.Apply(consent);
                consent.Shown += async delegate
                {
                    try
                    {
                        await Receive(parent, consent, true, apps, includeRetained);
                    }
                    catch (Exception error)
                    {
                        Status("ERROR", error.GetType().Name + " 0x" + error.HResult.ToString("X8", CultureInfo.InvariantCulture));
                    }
                    finally
                    {
                        if (!consent.IsDisposed)
                            consent.Close();
                    }
                };
                Application.Run(consent);
            }
        }
        return 0;
    }

    private static bool HasPackage()
    {
        uint nameLength = 0;
        return GetCurrentPackageFullName(ref nameLength, null) != NoPackage;
    }

    private static int Snapshot(string requested)
    {
        var sources = new HashSet<string>(requested.Split(','), StringComparer.Ordinal);
        if (sources.Any(source => source != "QQ" && source != "WECHAT" && source != "CHAOXING"))
            return 2;
        return Snapshot(sources, null);
    }

    private static int Snapshot(HashSet<string> sources, HashSet<string> apps)
    {
        if (!HasPackage())
        {
            Status("NEEDS_PACKAGE", "");
            return 0;
        }
        return RunQuiet(() => ReadSnapshot(sources, apps));
    }

    private static int RunQuiet(Func<Task<int>> operation)
    {
        using (var dispatcher = new ApplicationContext())
        using (var tick = new System.Windows.Forms.Timer { Interval = 1 })
        {
            int exit = 1;
            tick.Tick += async delegate
            {
                tick.Stop();
                try { exit = await operation(); }
                catch (Exception error)
                {
                    Status("ERROR", error.GetType().Name + " 0x" + error.HResult.ToString("X8", CultureInfo.InvariantCulture));
                }
                finally { dispatcher.ExitThread(); }
            };
            tick.Start();
            Application.Run(dispatcher);
            return exit;
        }
    }

    private static async Task<int> ReadSnapshot(HashSet<string> sources, HashSet<string> apps)
    {
        const int maxPerSource = 100;
        var listener = UserNotificationListener.Current;
        var permission = listener.GetAccessStatus();
        if (permission != UserNotificationListenerAccessStatus.Allowed)
        {
            Status(permission == UserNotificationListenerAccessStatus.Denied ? "DENIED" : "NEEDS_PERMISSION", "");
            return 0;
        }
        Status("ALLOWED", "");
        var notifications = await listener.GetNotificationsAsync(NotificationKinds.Toast).AsTask();
        var emitted = sources.ToDictionary(source => source, source => new HashSet<Tuple<string, string>>(), StringComparer.Ordinal);
        var partial = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in notifications.OrderByDescending(item => item.CreationTime))
        {
            var toast = ReadToast(item, sources, apps);
            if (toast == null || partial.Contains(toast.Source)) continue;
            var deliveries = emitted[toast.Source];
            if (!deliveries.Add(Tuple.Create(toast.Key, toast.Title))) continue;
            if (deliveries.Count > maxPerSource)
            {
                partial.Add(toast.Source);
                continue;
            }
            WriteToast(toast);
        }
        if (listener.GetAccessStatus() != UserNotificationListenerAccessStatus.Allowed)
        {
            Status("DENIED", "");
            return 0;
        }
        Status("DONE", String.Join(",", partial.OrderBy(source => source, StringComparer.Ordinal)));
        return 0;
    }

    private static async Task Receive(Process parent, Form consent, bool ask, HashSet<string> apps, bool emit)
    {
        UserNotificationListener listener = UserNotificationListener.Current;
        UserNotificationListenerAccessStatus permission = listener.GetAccessStatus();
        if (ask && permission == UserNotificationListenerAccessStatus.Unspecified)
            permission = await listener.RequestAccessAsync().AsTask();
        if (consent != null) consent.Hide();
        if (permission != UserNotificationListenerAccessStatus.Allowed)
        {
            Status(permission == UserNotificationListenerAccessStatus.Denied ? "DENIED" : "NEEDS_PERMISSION", "");
            return;
        }
        long connectedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        Status("ALLOWED", "");
        var current = new HashSet<string>(StringComparer.Ordinal);
        while (!parent.HasExited)
        {
            if (listener.GetAccessStatus() != UserNotificationListenerAccessStatus.Allowed)
            {
                Status("DENIED", "");
                return;
            }
            IReadOnlyList<UserNotification> notifications = await listener.GetNotificationsAsync(NotificationKinds.Toast).AsTask();
            var upcoming = new HashSet<string>(StringComparer.Ordinal);
            foreach (UserNotification item in notifications.OrderBy(item => item.CreationTime))
            {
                var toast = ReadToast(item, null, apps);
                if (toast == null) continue;
                if (upcoming.Add(toast.Key) && !current.Contains(toast.Key) && (emit || toast.Stamp >= connectedAt))
                    WriteToast(toast);
            }
            current = upcoming;
            emit = true;
            await Task.Delay(5500);
        }
    }

    private sealed class Toast
    {
        public string Source;
        public long Stamp;
        public string Title;
        public string Body;
        public string Key;
        public string AppId;
    }

    private static Toast ReadToast(UserNotification item, HashSet<string> allowed, HashSet<string> apps = null)
    {
        string appId;
        string name;
        try
        {
            appId = item.AppInfo.AppUserModelId ?? "";
            if (apps != null && allowed != null && allowed.Contains("APP") && !apps.Contains(appId)) return null;
            name = item.AppInfo.DisplayInfo.DisplayName ?? "";
        }
        catch (COMException) { return null; }
        string source = Source(appId, name);
        if (source == null && apps != null && apps.Contains(appId)) source = "APP";
        if (source == null || allowed != null && !allowed.Contains(source)) return null;
        NotificationBinding binding = item.Notification.Visual.GetBinding(KnownNotificationBindings.ToastGeneric);
        if (binding == null) return null;
        var texts = binding.GetTextElements().Select(text => text.Text ?? "").Where(text => !String.IsNullOrWhiteSpace(text)).ToList();
        if (texts.Count == 0) return null;
        string body = String.Join("\n", texts.Skip(texts.Count > 1 ? 1 : 0));
        long stamp = item.CreationTime.ToUnixTimeMilliseconds();
        return new Toast
        {
            Source = source,
            AppId = appId,
            Stamp = stamp,
            Title = texts.Count > 1 ? texts[0] : name,
            Body = body,
            Key = appId + ":" + item.Id + ":" + stamp.ToString(CultureInfo.InvariantCulture) + ":" + body
        };
    }

    private static void WriteToast(Toast toast)
    {
        if (toast.Source == "APP")
            Console.WriteLine("APPTOAST\t{0}\t{1}\t{2}\t{3}", toast.Stamp.ToString(CultureInfo.InvariantCulture),
                Encode(toast.AppId, 512), Encode(toast.Title, 240), Encode(toast.Body, 12000));
        else
            Console.WriteLine("TOAST\t{0}\t{1}\t{2}\t{3}\t{4}", toast.Source, toast.Stamp.ToString(CultureInfo.InvariantCulture),
                Encode(toast.Title, 240), Encode(toast.Body, 12000), Encode(toast.Key, 12500));
        Console.Out.Flush();
    }

    private static string Source(string appId, string title)
    {
        string name = title.Trim();
        string application = appId.ToLowerInvariant();
        if (name.Equals("微信") || name.Equals("Weixin", StringComparison.OrdinalIgnoreCase) ||
            name.Equals("WeChat", StringComparison.OrdinalIgnoreCase) ||
            application.Contains("tencent.wechat") || application.Contains("tencent.weixin") ||
            application.EndsWith("weixin.exe") || application.EndsWith("wechat.exe"))
            return "WECHAT";
        if (name.Equals("QQ", StringComparison.OrdinalIgnoreCase) || name.Equals("TIM", StringComparison.OrdinalIgnoreCase) ||
            application.Contains("tencent.mobileqq") || application.EndsWith("qq.exe") || application.EndsWith("tim.exe"))
            return "QQ";
        if (name.Contains("学习通") || name.Contains("超星") || application.Contains("chaoxing"))
            return "CHAOXING";
        return null;
    }

    private static string Encode(string value, int maxLength)
    {
        string bounded = value.Length > maxLength ? value.Substring(0, maxLength) : value;
        return Convert.ToBase64String(Encoding.UTF8.GetBytes(bounded));
    }

    private static void Status(string code, string note)
    {
        Console.WriteLine("STATE\t{0}\t{1}", code, note);
        Console.Out.Flush();
    }
}
