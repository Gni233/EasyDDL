using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows.Forms;
using Windows.Globalization;
using Windows.Graphics.Imaging;
using Windows.Media.Ocr;
using Windows.Storage.Streams;

internal sealed class WechatSearchReader
{
    private const string MainTitle = "微信";
    private const string SearchTitle = "搜索聊天记录";
    private static readonly Regex ResultCount = new Regex(@"(?:共|从)\s*\d+.{0,7}聊\s*天\s*记(?:\s*录)?");
    private const string Clock = @"(?<hour>[0-9]{1,2})\s*[:：]\s*(?<minute>[0-9]{2})";
    private static readonly Regex Timestamp = new Regex(
        @"(?:(?<![0-9/.月])(?:(?<year>[0-9]{4})\s*[-/.年]\s*)?(?<month>[0-9]{1,2})\s*[-/.月]\s*(?<day>[0-9]{1,2})(?:\s*[日号]\s*|\s+|(?=$))(?:" + Clock + @")?" +
        @"|(?<relative>刚\s*刚|今\s*天|昨\s*天|前\s*天|(?:星\s*期|周)\s*[一二三四五六日天])\s*(?:" + Clock + @")?" +
        @"|(?<![0-9:：])" + Clock + @")\s*$");
    private readonly OcrEngine engine;
    private readonly bool automatic;
    private readonly DateTime today;
    private readonly DateTime? since;
    private WechatInputActivity activity;

    private WechatSearchReader(OcrEngine engine, bool automatic, DateTime today, DateTime? since)
    {
        this.engine = engine;
        this.automatic = automatic;
        this.today = today;
        this.since = since;
    }

    internal static int Run(string[] terms, bool automatic, DateTime today, DateTime? since)
    {
        OcrEngine engine = OcrEngine.TryCreateFromLanguage(new Language("zh-Hans-CN"));
        if (engine == null) { Console.WriteLine("WECHAT_STATE\tOCR_UNAVAILABLE"); return 0; }
        // Keep all screen geometry in physical pixels, including on monitors with different DPI.
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch (EntryPointNotFoundException) { }
        var reader = new WechatSearchReader(engine, automatic, today, since);
        return reader.Search(terms).GetAwaiter().GetResult();
    }

    private async Task<int> Search(string[] terms)
    {
        IntPtr main = Find(MainTitle);
        IntPtr window = Find(SearchTitle);
        if (main == IntPtr.Zero && window == IntPtr.Zero) { Console.WriteLine("WECHAT_STATE\tNOT_OPEN"); return 0; }
        uint inputTick = 0;
        if (automatic && (!LastInput(out inputTick) || unchecked((uint)Environment.TickCount - inputTick) < 60000U))
            { Console.WriteLine("WECHAT_STATE\tBUSY"); return 0; }
        IntPtr previousWindow = GetForegroundWindow();
        Point pointer = Point.Empty;
        bool restorePointer = automatic && GetCursorPos(out pointer);
        using (activity = automatic ? new WechatInputActivity() : null)
        {
            uint currentInputTick;
            if (automatic && (!activity.Available || !LastInput(out currentInputTick) || currentInputTick != inputTick))
                { Console.WriteLine("WECHAT_STATE\tBUSY"); return 0; }
            try { return await ScanWindows(terms, main, window); }
            finally
            {
                IntPtr active = GetForegroundWindow();
                if (CanContinue() && active != IntPtr.Zero && (active == main || active == Find(SearchTitle)))
                {
                    if (restorePointer) Send(new[] { PointerMove(pointer) });
                    if (previousWindow != IntPtr.Zero && previousWindow != active) SetForegroundWindow(previousWindow);
                }
            }
        }
    }

    private async Task<int> ScanWindows(string[] terms, IntPtr main, IntPtr window)
    {
        var groups = new HashSet<string>(StringComparer.Ordinal);
        int candidates = 0;
        bool partial = false;
        if (!CanContinue()) { Console.WriteLine("WECHAT_STATE\tBUSY"); return 0; }
        if (!await Focus(window == IntPtr.Zero ? main : window)) { Console.WriteLine("WECHAT_STATE\tFOCUS"); return 0; }
        foreach (string term in terms.Take(4))
        {
            IntPtr active = window == IntPtr.Zero ? main : window;
            if (!IsActive(active) || !CanContinue()) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
            Rectangle bounds = Bounds(active);
            if (bounds.Width < 480 || bounds.Height < 420) { partial = true; break; }
            if (window == IntPtr.Zero)
            {
                if (!Shortcut(active, 0x46)) { partial = true; break; }
                await Task.Delay(220);
                var dropdownTop = Rectangle.FromLTRB(bounds.Left, bounds.Top, bounds.Left + Math.Min(bounds.Width, 490),
                    bounds.Top + Math.Min(330, bounds.Height / 2));
                if (!(await Read(active, dropdownTop)).Any(line => Regex.IsMatch(line.Compact, @"搜索网络结果|网络结|最近在搜|聊天记录")))
                    { partial = true; break; }
            }
            else
            {
                if (!Click(active, new Point(bounds.Left + bounds.Width / 5, bounds.Top + Math.Min(70, bounds.Height / 8))))
                    { partial = true; break; }
            }
            if (!IsActive(active)) { partial = true; break; }
            if (!Shortcut(active, 0x41)) { partial = true; break; }
            if (!Type(active, term)) { partial = true; break; }
            await Task.Delay(1050);

            if (window == IntPtr.Zero)
            {
                var dropdown = Rectangle.FromLTRB(bounds.Left, bounds.Top, bounds.Left + Math.Min(bounds.Width, 520), bounds.Bottom);
                var lines = await Read(main, dropdown);
                var header = lines.FirstOrDefault(line => line.Compact == "聊天记录");
                if (header == null) { partial = true; continue; }
                var nextSection = lines.FirstOrDefault(line => line.Top > header.Top && Regex.IsMatch(line.Compact, @"^(聊天文件|联系人|收藏|相关小程序|搜索网络结果)$"));
                int lower = nextSection == null ? bounds.Bottom : nextSection.Top;
                var all = lines.FirstOrDefault(line => line.Top > header.Bottom && line.Bottom < lower && line.Compact.StartsWith("查看全部"));
                var first = lines.FirstOrDefault(line => line.Top > header.Bottom && line.Bottom < lower && ResultCount.IsMatch(line.Compact));
                Point? result = all != null ? all.Center : first != null ? first.Center : (Point?)null;
                if (!result.HasValue) { partial = true; continue; }
                if (!Click(main, result.Value)) { partial = true; break; }
                for (int attempt = 0; window == IntPtr.Zero && attempt < 12; attempt++)
                {
                    await Task.Delay(180);
                    window = Find(SearchTitle);
                }
                if (window == IntPtr.Zero || !IsActive(window)) { partial = true; break; }
            }

            bounds = Bounds(window);
            if (bounds.Width < 480 || bounds.Height < 420) { partial = true; break; }
            var columns = await Read(window, bounds);
            var marker = columns.FirstOrDefault(line => line.Center.X > bounds.Left + bounds.Width / 4 &&
                line.Center.Y < bounds.Top + bounds.Height / 3 && line.Compact.Contains("聊天记录") && line.Compact.Contains("条"));
            int split = marker != null ? marker.Left - 10 : bounds.Left + bounds.Width / 3;
            if (split < bounds.Left + bounds.Width / 5 || split > bounds.Left + bounds.Width / 2) split = bounds.Left + bounds.Width / 3;
            var menu = Rectangle.FromLTRB(bounds.Left + (split - bounds.Left) / 6, bounds.Top + bounds.Height / 5,
                split - 4, bounds.Bottom);
            var chats = Catalog(await Read(window, menu));
            if (chats.Count == 0) { partial = true; continue; }
            partial |= chats.Count > 7 || columns.Any(l => l.Compact.Contains("查看更多"));
            foreach (var chat in chats.Take(7))
            {
                if (!Click(window, chat.Position)) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
                await Task.Delay(610);
                if (!IsActive(window)) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
                var panel = Rectangle.FromLTRB(split + 4, bounds.Top + bounds.Height / 4, bounds.Right - 6, bounds.Bottom - 4);
                var messages = new List<Message>();
                var seen = new HashSet<string>(StringComparer.Ordinal);
                bool reachedStart = false;
                for (int page = 0; page < 3; page++)
                {
                    var slice = Messages(await Read(window, panel), panel, today);
                    int before = seen.Count;
                    foreach (Message message in slice)
                    {
                        string key = WireTime(message.Time) + "\n" + Regex.Replace(message.Body, @"\s+", "");
                        if (seen.Add(key)) messages.Add(message);
                    }
                    reachedStart = since.HasValue && ReachedStart(slice.Select(message => message.Time.Date).ToArray(), since.Value);
                    if (reachedStart || seen.Count == before || seen.Count >= chat.More || page == 2) break;
                    if (!Scroll(window, new Point(panel.Left + panel.Width * 3 / 4, panel.Top + panel.Height / 2))) break;
                    await Task.Delay(420);
                }
                bool verified = messages.Any(message => message.Body.Contains("群公告")) ||
                    messages.Where(message => message.Author.Length >= 2).Select(message => message.Author).Distinct().Count() >= 3;
                if (!verified) { partial = true; continue; }
                groups.Add(Regex.Replace(chat.Title, @"\s+", ""));
                partial |= !reachedStart && chat.More > messages.Count;
                foreach (var message in messages)
                {
                    if (message.Body.Length < 4 || (since.HasValue && message.Time.Date < since.Value)) continue;
                    Console.WriteLine("WECHAT_MSG\t{0}\t{1}\t{2}", Encode(chat.Title), Encode(WireTime(message.Time)), Encode(message.Body));
                    candidates++;
                }
            }
        }
        if (!CanContinue()) Console.WriteLine("WECHAT_STATE\tINTERRUPTED");
        else Console.WriteLine("WECHAT_DONE\t{0}\t{1}\t{2}", groups.Count, candidates, partial ? 1 : 0);
        return 0;
    }

    private static List<Chat> Catalog(List<Line> lines)
    {
        var result = new List<Chat>();
        int previous = 0;
        foreach (var line in lines)
        {
            Match count = ResultCount.Match(line.Compact);
            if (!count.Success) continue;
            var title = lines.FirstOrDefault(candidate => candidate.Top >= Math.Max(previous, line.Top - 65) &&
                candidate.Top < line.Top - 10 && candidate.Compact.Length >= 2);
            if (title != null)
            {
                string value = Regex.Replace(title.Text.Trim(), @"\s*(?:星期[一二三四五六日天]|昨天|今天|\d{1,2}[:：]\d{2})\s*$", "");
                int total;
                int.TryParse(Regex.Match(count.Value, @"\d+").Value, out total);
                if (value.Length >= 2) result.Add(new Chat { Title = value, Position = title.Center, More = total });
            }
            previous = line.Bottom + 4;
        }
        return result;
    }

    internal static bool ReachedStart(DateTime[] dates, DateTime since)
    {
        if (dates.Length == 0 || dates[dates.Length - 1] >= since) return false;
        for (int i = 1; i < dates.Length; i++) if (dates[i] > dates[i - 1]) return false;
        return true;
    }

    internal static bool TryTimestamp(string text, DateTime today, out DateTime time, out int start)
    {
        var match = Timestamp.Match(text);
        time = today;
        start = match.Index;
        if (!match.Success) return false;
        var relative = Regex.Replace(match.Groups["relative"].Value, @"\s+", "");
        int hour = match.Groups["hour"].Success ? int.Parse(match.Groups["hour"].Value, CultureInfo.InvariantCulture) : 0;
        int minute = match.Groups["minute"].Success ? int.Parse(match.Groups["minute"].Value, CultureInfo.InvariantCulture) : 0;
        if (hour > 23 || minute > 59) return false;
        try
        {
            if (match.Groups["month"].Success)
            {
                int month = int.Parse(match.Groups["month"].Value, CultureInfo.InvariantCulture);
                int day = int.Parse(match.Groups["day"].Value, CultureInfo.InvariantCulture);
                bool explicitYear = match.Groups["year"].Success;
                int year = explicitYear ? int.Parse(match.Groups["year"].Value, CultureInfo.InvariantCulture) : today.Year;
                if (!explicitYear && (month > today.Month || (month == today.Month && day > today.Day))) year--;
                time = new DateTime(year, month, day);
            }
            else if (relative == "昨天") time = today.AddDays(-1);
            else if (relative == "前天") time = today.AddDays(-2);
            else if (relative.StartsWith("周") || relative.StartsWith("星期"))
            {
                int day = ("日一二三四五六天".IndexOf(relative[relative.Length - 1])) % 7;
                time = today.AddDays(-((7 + (int)today.DayOfWeek - day) % 7));
            }
            if (time > today) return false;
            time = time.AddHours(hour).AddMinutes(minute);
            return true;
        }
        catch (ArgumentOutOfRangeException) { return false; }
    }

    private static string WireTime(DateTime time) { return time.ToString("yyyy-MM-dd'T'HH:mm", CultureInfo.InvariantCulture); }

    private static List<Message> Messages(List<Line> lines, Rectangle panel, DateTime today)
    {
        var dates = new List<MessageHeader>();
        foreach (var line in lines)
        {
            if (line.Right < panel.Left + panel.Width * 3 / 4 || line.Compact.Contains("截止")) continue;
            DateTime time;
            int start;
            if (TryTimestamp(line.Text, today, out time, out start) && (dates.Count == 0 || line.Top - dates[dates.Count - 1].Line.Top > 14))
                dates.Add(new MessageHeader { Line = line, Time = time, Start = start });
        }
        var result = new List<Message>();
        for (int i = 0; i < dates.Count; i++)
        {
            Line date = dates[i].Line;
            int stop = i + 1 < dates.Count ? dates[i + 1].Line.Top - 7 : panel.Bottom;
            var sameRow = lines.FirstOrDefault(line => Math.Abs(line.Top - date.Top) < 8 && line.Right < panel.Left + panel.Width * 2 / 3);
            string author = sameRow != null ? sameRow.Compact : Regex.Replace(date.Text.Substring(0, dates[i].Start), @"\s+", "");
            var body = lines.Where(line => line.Top > date.Top + 8 && line.Top < stop && line.Left < panel.Left + panel.Width * 2 / 3)
                .Select(line => Regex.Replace(line.Text, @"\s*定位到聊天位置\s*(?:预览)?\s*$", "").Trim()).Where(line => line.Length > 0);
            string content = string.Join("\n", body);
            result.Add(new Message { Author = author, Time = dates[i].Time, Body = content });
        }
        return result;
    }

    private async Task<List<Line>> Read(IntPtr window, Rectangle area)
    {
        if (!IsActive(window) || !CanContinue() || area.Width < 40 || area.Height < 30) return new List<Line>();
        byte[] image;
        using (var bitmap = new Bitmap(area.Width, area.Height, PixelFormat.Format24bppRgb))
        using (var graphics = Graphics.FromImage(bitmap))
        using (var enlarged = new Bitmap(area.Width * 2, area.Height * 2, PixelFormat.Format24bppRgb))
        using (var scaled = Graphics.FromImage(enlarged))
        using (var contrast = new ImageAttributes())
        using (var output = new MemoryStream())
        {
            graphics.CopyFromScreen(area.Location, Point.Empty, area.Size);
            Color sample = bitmap.GetPixel(area.Width * 7 / 8, area.Height / 3);
            if (sample.GetBrightness() < 0.42)
            {
                contrast.SetColorMatrix(new ColorMatrix(new[] {
                    new[] {-1f, 0f, 0f, 0f, 0f}, new[] {0f, -1f, 0f, 0f, 0f}, new[] {0f, 0f, -1f, 0f, 0f},
                    new[] {0f, 0f, 0f, 1f, 0f}, new[] {1f, 1f, 1f, 0f, 1f}
                }));
            }
            scaled.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
            scaled.DrawImage(bitmap, new Rectangle(0, 0, enlarged.Width, enlarged.Height), 0, 0, area.Width, area.Height, GraphicsUnit.Pixel, contrast);
            enlarged.Save(output, ImageFormat.Png);
            image = output.ToArray();
        }
        using (var stream = new InMemoryRandomAccessStream())
        {
            using (var writer = new DataWriter(stream))
            {
                writer.WriteBytes(image);
                await writer.StoreAsync().AsTask();
                writer.DetachStream();
            }
            stream.Seek(0);
            BitmapDecoder decoder = await BitmapDecoder.CreateAsync(stream).AsTask();
            using (SoftwareBitmap bitmap = await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore).AsTask())
            {
                OcrResult recognized = await engine.RecognizeAsync(bitmap).AsTask();
                var lines = new List<Line>();
                foreach (OcrLine line in recognized.Lines)
                {
                    if (line.Words.Count == 0) continue;
                    lines.Add(new Line {
                        Text = line.Text, Left = area.Left + (int)(line.Words.Min(word => word.BoundingRect.Left) / 2),
                        Top = area.Top + (int)(line.Words.Min(word => word.BoundingRect.Top) / 2),
                        Right = area.Left + (int)(line.Words.Max(word => word.BoundingRect.Right) / 2),
                        Bottom = area.Top + (int)(line.Words.Max(word => word.BoundingRect.Bottom) / 2)
                    });
                }
                return lines.OrderBy(line => line.Top).ThenBy(line => line.Left).ToList();
            }
        }
    }

    private static IntPtr Find(string title)
    {
        IntPtr found = IntPtr.Zero;
        EnumWindows(delegate(IntPtr window, IntPtr ignored)
        {
            if (!IsWindowVisible(window)) return true;
            var caption = new StringBuilder(64);
            GetWindowText(window, caption, caption.Capacity);
            if (caption.ToString() != title) return true;
            uint id;
            GetWindowThreadProcessId(window, out id);
            try
            {
                using (var process = Process.GetProcessById((int)id))
                {
                    if (process.ProcessName != "Weixin" && process.ProcessName != "WeChat") return true;
                }
            }
            catch (ArgumentException) { return true; }
            found = window;
            return false;
        }, IntPtr.Zero);
        return found;
    }

    private static Rectangle Bounds(IntPtr window)
    {
        NativeRect rect;
        if (DwmGetWindowAttribute(window, 9, out rect, Marshal.SizeOf(typeof(NativeRect))) != 0 && !GetWindowRect(window, out rect))
            return Rectangle.Empty;
        var result = Rectangle.FromLTRB(rect.Left, rect.Top, rect.Right, rect.Bottom);
        return Rectangle.Intersect(result, SystemInformation.VirtualScreen);
    }

    private static async Task<bool> Focus(IntPtr window)
    {
        if (IsActive(window)) return true;
        if (IsIconic(window)) ShowWindow(window, 9);
        SetForegroundWindow(window);
        for (int attempt = 0; attempt < 12; attempt++)
        {
            if (IsActive(window)) return true;
            await Task.Delay(50);
        }
        return false;
    }

    private static bool IsActive(IntPtr window) { return window != IntPtr.Zero && GetForegroundWindow() == window; }

    private bool CanContinue()
    {
        return !automatic || !activity.UserActive;
    }

    private static bool LastInput(out uint tick)
    {
        var info = new LastInputInfo { Size = (uint)Marshal.SizeOf(typeof(LastInputInfo)) };
        bool success = GetLastInputInfo(ref info);
        tick = info.Time;
        return success;
    }

    private bool Click(IntPtr window, Point point)
    {
        if (!IsActive(window) || !CanContinue() || !Bounds(window).Contains(point)) return false;
        return Send(new[] { PointerMove(point), MouseInput(0x0002, 0), MouseInput(0x0004, 0) });
    }

    private bool Type(IntPtr window, string value)
    {
        var inputs = new List<Input>(value.Length * 2);
        foreach (char character in value)
        {
            inputs.Add(KeyboardInput(0, character, 4));
            inputs.Add(KeyboardInput(0, character, 6));
        }
        return IsActive(window) && CanContinue() && Send(inputs.ToArray());
    }

    private bool Scroll(IntPtr window, Point point)
    {
        if (!IsActive(window) || !CanContinue() || !Bounds(window).Contains(point)) return false;
        return Send(new[] { PointerMove(point), MouseInput(0x0800, unchecked((uint)-360)) });
    }

    private bool Shortcut(IntPtr window, ushort key)
    {
        return IsActive(window) && CanContinue() && Send(new[] {
            KeyboardInput(0x11, 0, 0), KeyboardInput(key, 0, 0), KeyboardInput(key, 0, 2), KeyboardInput(0x11, 0, 2) });
    }

    private Input KeyboardInput(ushort key, ushort scan, uint flags)
    {
        return new Input { Type = 1, Data = new InputData { Keyboard = new Key { VirtualKey = key, Scan = scan, Flags = flags, Extra = WechatInputActivity.AutomationTag } } };
    }

    private Input MouseInput(uint flags, uint data, int x = 0, int y = 0)
    {
        return new Input { Data = new InputData { Mouse = new Mouse { X = x, Y = y, Flags = flags, Data = data, Extra = WechatInputActivity.AutomationTag } } };
    }

    private Input PointerMove(Point point)
    {
        Rectangle desktop = SystemInformation.VirtualScreen;
        int x = (int)(((long)(point.X - desktop.Left) * 65536 + desktop.Width / 2) / desktop.Width);
        int y = (int)(((long)(point.Y - desktop.Top) * 65536 + desktop.Height / 2) / desktop.Height);
        return MouseInput(0xC001, 0, x, y);
    }

    private static bool Send(Input[] inputs)
    {
        return SendInput((uint)inputs.Length, inputs, Marshal.SizeOf(typeof(Input))) == inputs.Length;
    }

    private static string Encode(string value)
    {
        return Convert.ToBase64String(Encoding.UTF8.GetBytes(value.Length <= 12000 ? value : value.Substring(0, 12000)));
    }

    private sealed class Line
    {
        internal string Text;
        internal int Left, Right, Top, Bottom;
        internal string Compact { get { return Regex.Replace(Text, @"\s+", ""); } }
        internal Point Center { get { return new Point((Left + Right) / 2, (Top + Bottom) / 2); } }
    }
    private sealed class Chat { internal string Title; internal Point Position; internal int More; }
    private sealed class Message { internal string Author, Body; internal DateTime Time; }
    private sealed class MessageHeader { internal Line Line; internal DateTime Time; internal int Start; }

    private delegate bool EnumWindow(IntPtr window, IntPtr extra);
    [StructLayout(LayoutKind.Sequential)] private struct NativeRect { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] private struct LastInputInfo { public uint Size, Time; }
    [StructLayout(LayoutKind.Sequential)] private struct Key { public ushort VirtualKey, Scan; public uint Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Sequential)] private struct Mouse { public int X, Y; public uint Data, Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Explicit, Size = 32)] private struct InputData { [FieldOffset(0)] public Key Keyboard; [FieldOffset(0)] public Mouse Mouse; }
    [StructLayout(LayoutKind.Sequential)] private struct Input { public uint Type; public InputData Data; }
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindow callback, IntPtr extra);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr window, StringBuilder value, int size);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint id);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr window);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr window, int command);
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr window, out NativeRect rect);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr window, uint attribute, out NativeRect rect, int size);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out Point point);
    [DllImport("user32.dll")] private static extern bool GetLastInputInfo(ref LastInputInfo info);
    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")] private static extern uint SendInput(uint count, Input[] data, int size);
}
