using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Windows.UI.Notifications;
using Windows.UI.Notifications.Management;

internal static class LuohuiBridge
{
    private const int NoPackage = 15700;
    private static readonly byte[] KeyEntropy = Encoding.UTF8.GetBytes("Luohui.Windows.Model.v1");

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetCurrentPackageFullName(ref uint length, StringBuilder packageName);

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            var utf8 = new UTF8Encoding(false);
            Console.SetIn(new StreamReader(Console.OpenStandardInput(), utf8));
            Console.SetOut(new StreamWriter(Console.OpenStandardOutput(), utf8) { AutoFlush = true });
            if (args.Length == 2 && args[0] == "key-read")
                return ReadKey(args[1]);
            if (args.Length == 2 && args[0] == "key-write")
                return WriteKey(args[1]);
            if (args.Length == 3 && args[0] == "watch")
                return Watch(int.Parse(args[1], CultureInfo.InvariantCulture), args[2] == "ask");
            if ((args.Length == 5 || args.Length == 6) && args[0] == "chaoxing" && (args[4] == "interactive" || args[4] == "background"))
                return ChaoxingWindow.Open(int.Parse(args[1], CultureInfo.InvariantCulture), args[2], args[3], args[4] == "background",
                    args.Length == 6 ? args[5] : "");
            if (args.Length == 3 && args[0] == "assignment")
                return ChaoxingAssignmentWindow.Open(args[1], args[2]);
            bool qq = args.Length > 0 && args[0] == "qq-history";
            int depth = 3;
            bool extended = args.Length > 7 && int.TryParse(args[6], NumberStyles.None, CultureInfo.InvariantCulture, out depth);
            if (!extended) depth = 3;
            int termStart = extended ? 7 : 6;
            if (args.Length > termStart && args.Length <= termStart + 4 && (qq || args[0] == "wechat-history") &&
                depth >= 3 && depth <= 12 &&
                (args[1] == "auto" || args[1] == "manual") && args.Skip(termStart).All(term => term.Length >= 1 && term.Length <= 40 && !term.Any(char.IsControl)))
            {
                var today = DateTime.ParseExact(args[2], "yyyy-MM-dd", CultureInfo.InvariantCulture);
                DateTime? since = args[3] == "all" ? (DateTime?)null : DateTime.ParseExact(args[3], "yyyy-MM-dd", CultureInfo.InvariantCulture);
                var scope = new ChatGroupScope(args[5]);
                var terms = args.Skip(termStart).ToArray();
                return qq ? QqSearchReader.Run(terms, args[1] == "auto", today, since, args[4], scope, depth) :
                    WechatSearchReader.Run(terms, args[1] == "auto", today, since, scope, depth);
            }
            return 2;
        }
        catch (Exception error)
        {
            if (args.Length > 0 && args[0] == "watch")
                Status("ERROR", error.GetType().Name + " 0x" + error.HResult.ToString("X8", CultureInfo.InvariantCulture));
            if (args.Length > 0 && args[0] == "chaoxing") Console.WriteLine("CHAO_ERROR");
            if (args.Length > 0 && args[0] == "assignment") Console.WriteLine("WORK_ERROR");
            if (args.Length > 0 && args[0] == "wechat-history") Console.WriteLine("WECHAT_STATE\tERROR");
            if (args.Length > 0 && args[0] == "qq-history") Console.WriteLine("QQ_STATE\tERROR");
            return 1;
        }
    }

    private static int ReadKey(string path)
    {
        if (!File.Exists(path))
            return 0;
        byte[] encoded = File.ReadAllBytes(path);
        if (encoded.Length > 16384)
            return 2;
        byte[] clear = ProtectedData.Unprotect(encoded, KeyEntropy, DataProtectionScope.CurrentUser);
        try
        {
            Console.Write(Encoding.UTF8.GetString(clear));
            Console.Out.Flush();
            return 0;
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
        byte[] clear = Encoding.UTF8.GetBytes(secret);
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            string temporary = path + "." + Guid.NewGuid().ToString("N");
            try
            {
                File.WriteAllBytes(temporary, ProtectedData.Protect(clear, KeyEntropy, DataProtectionScope.CurrentUser));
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

    private static int Watch(int parentId, bool ask)
    {
        uint nameLength = 0;
        int state = GetCurrentPackageFullName(ref nameLength, null);
        if (state == NoPackage)
        {
            Status("NEEDS_PACKAGE", "");
            return 0;
        }
        Application.EnableVisualStyles();
        using (Process parent = Process.GetProcessById(parentId))
        using (Form consent = new Form())
        {
            consent.Text = "轻松汇 · 系统通知权限";
            consent.StartPosition = FormStartPosition.CenterScreen;
            consent.Width = 385;
            consent.Height = 122;
            consent.FormBorderStyle = FormBorderStyle.FixedDialog;
            consent.MaximizeBox = false;
            consent.MinimizeBox = false;
            consent.ShowInTaskbar = false;
            consent.Opacity = ask ? 1 : 0;
            consent.Controls.Add(new Label
            {
                Text = "请在 Windows 提示中选择是否允许轻松汇监听通知。",
                Dock = DockStyle.Fill,
                TextAlign = System.Drawing.ContentAlignment.MiddleCenter
            });
            consent.Shown += async delegate
            {
                try
                {
                    await Receive(parent, consent, ask);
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
        return 0;
    }

    private static async Task Receive(Process parent, Form consent, bool ask)
    {
        UserNotificationListener listener = UserNotificationListener.Current;
        UserNotificationListenerAccessStatus permission = listener.GetAccessStatus();
        if (ask && permission == UserNotificationListenerAccessStatus.Unspecified)
            permission = await listener.RequestAccessAsync().AsTask();
        consent.Hide();
        if (permission != UserNotificationListenerAccessStatus.Allowed)
        {
            Status(permission == UserNotificationListenerAccessStatus.Denied ? "DENIED" : "NEEDS_PERMISSION", "");
            return;
        }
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
            foreach (UserNotification item in notifications)
            {
                string appId;
                string name;
                try
                {
                    appId = item.AppInfo.AppUserModelId ?? "";
                    name = item.AppInfo.DisplayInfo.DisplayName ?? "";
                }
                catch (COMException)
                {
                    continue;
                }
                string source = Source(appId, name);
                if (source == null)
                    continue;
                NotificationBinding binding = item.Notification.Visual.GetBinding(KnownNotificationBindings.ToastGeneric);
                if (binding == null)
                    continue;
                List<string> texts = binding.GetTextElements().Select(text => text.Text ?? "")
                    .Where(text => !String.IsNullOrWhiteSpace(text)).ToList();
                if (texts.Count == 0)
                    continue;
                string title = texts.Count > 1 ? texts[0] : name;
                string body = String.Join("\n", texts.Skip(texts.Count > 1 ? 1 : 0));
                long stamp = item.CreationTime.ToUnixTimeMilliseconds();
                string key = appId + ":" + item.Id + ":" + stamp.ToString(CultureInfo.InvariantCulture) + ":" + body;
                upcoming.Add(key);
                if (current.Contains(key))
                    continue;
                Console.WriteLine("TOAST\t{0}\t{1}\t{2}\t{3}\t{4}", source, stamp.ToString(CultureInfo.InvariantCulture),
                    Encode(title, 240), Encode(body, 12000), Encode(key, 12500));
                Console.Out.Flush();
            }
            current = upcoming;
            await Task.Delay(5500);
        }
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
