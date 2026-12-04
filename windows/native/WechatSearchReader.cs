using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using Windows.Globalization;
using Windows.Graphics.Imaging;
using Windows.Media.Ocr;
using Windows.Storage.Streams;

internal sealed class WechatSearchReader : ChatWindowInteraction
{
    private const string MainTitle = "微信";
    private const string SearchTitle = "搜索聊天记录";
    private static readonly Regex ResultCount = new Regex(@"(?:共|从)\s*\d+.{0,7}聊\s*天\s*记(?:\s*录)?");
    private readonly OcrEngine engine;
    private readonly DateTime today;
    private readonly ChatGroupScope scope;
    private readonly int depth;

    private WechatSearchReader(OcrEngine engine, bool automatic, bool focused, DateTime today, ChatGroupScope scope, int depth) : base(automatic, focused)
    {
        this.engine = engine;
        this.today = today;
        this.scope = scope;
        this.depth = depth;
    }

    internal static int Run(ChatHistoryDates.SearchTerm[] terms, bool automatic, bool focused, DateTime today, ChatGroupScope scope, int depth)
    {
        var main = Find(MainTitle);
        var search = Find(SearchTitle);
        if (main == IntPtr.Zero && search == IntPtr.Zero) { Console.WriteLine("WECHAT_STATE\tNOT_OPEN"); return 0; }
        if (focused && !IsActive(main) && !IsActive(search)) { Console.WriteLine("WECHAT_STATE\tFOCUS"); return 0; }
        if (SignInVisible(main, "进入微信", "切换账号", "扫码登录", "请在手机上确认")) {
            Console.WriteLine("WECHAT_STATE\tLOGIN_REQUIRED");
            return 0;
        }
        OcrEngine engine = OcrEngine.TryCreateFromLanguage(new Language("zh-Hans-CN"));
        if (engine == null) { Console.WriteLine("WECHAT_STATE\tOCR_UNAVAILABLE"); return 0; }
        SetScreenCoordinates();
        var reader = new WechatSearchReader(engine, automatic, focused, today, scope, depth);
        return reader.InSession("WECHAT", active => active == main || active == Find(SearchTitle),
            () => reader.CopyFromWindows(terms, main, search)).GetAwaiter().GetResult();
    }

    private static IntPtr Find(string title) { return FindWindow(title, "Weixin", "WeChat"); }

    private async Task<int> CopyFromWindows(ChatHistoryDates.SearchTerm[] terms, IntPtr main, IntPtr window)
    {
        using (var clipboard = ClipboardBorrow.Capture())
        {
            if (clipboard == null) { Console.WriteLine("WECHAT_STATE\tCLIPBOARD_UNAVAILABLE"); return 0; }
            return await ScanWindows(terms, main, window, clipboard);
        }
    }

    private async Task<int> ScanWindows(ChatHistoryDates.SearchTerm[] terms, IntPtr main, IntPtr window, ClipboardBorrow clipboard)
    {
        var groups = new HashSet<string>(StringComparer.Ordinal);
        var unverifiedGroups = new HashSet<string>(StringComparer.Ordinal);
        var repeatedNames = new HashSet<string>(StringComparer.Ordinal);
        var ambiguous = new HashSet<ChatGroupScope.Request>();
        var submitted = new HashSet<string>(StringComparer.Ordinal);
        int candidates = 0;
        int unreadCount = 0;
        int attempts = 0;
        int copyLimit = Math.Min(120, 16 * depth);
        bool partial = false;
        if (!CanContinue()) { Console.WriteLine("WECHAT_STATE\tBUSY"); return 0; }
        if (!await FocusForScan(window == IntPtr.Zero ? main : window))
        {
            Console.WriteLine(CanContinue() ? "WECHAT_STATE\tFOCUS" : "WECHAT_STATE\tINTERRUPTED");
            return 0;
        }
        for (int index = 0; index < terms.Length; index++)
        {
            var term = terms[index];
            int remainingTerms = terms.Length - index;
            // Share the copy budget so a common term cannot starve later queries.
            int termLimit = attempts + (copyLimit - attempts + remainingTerms - 1) / remainingTerms;
            DateTime? since = term.Since;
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
            if (!Type(active, term.Text)) { partial = true; break; }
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
            var repeated = new HashSet<string>(chats.GroupBy(chat => ChatGroupScope.Key(chat.Title))
                .Where(titles => titles.Count() > 1).Select(titles => titles.Key), StringComparer.Ordinal);
            unverifiedGroups.UnionWith(repeated);
            foreach (string name in repeated)
                if (repeatedNames.Add(name)) Console.WriteLine("WECHAT_ROOM_UNCLEAR\t" + ChatHistoryDates.Encode(name));
            partial |= repeated.Count > 0;
            var accepted = new Dictionary<Chat, List<ChatGroupScope.Request>>();
            foreach (var request in scope.Requests)
            {
                var matches = ChatGroupScope.Candidates(request, chats.Select(chat => chat.Title), false);
                if (matches.Length > 1 && ambiguous.Add(request)) ChatGroupScope.Ambiguous("WECHAT", request);
                if (matches.Length != 1 || ambiguous.Contains(request)) continue;
                var room = chats.First(chat => chat.Title == matches[0]);
                List<ChatGroupScope.Request> requests;
                if (!accepted.TryGetValue(room, out requests)) accepted.Add(room, requests = new List<ChatGroupScope.Request>());
                requests.Add(request);
            }
            chats = chats.Where(chat => !repeatedNames.Contains(ChatGroupScope.Key(chat.Title)) && (!scope.Restricted || accepted.ContainsKey(chat))).ToList();
            foreach (var chat in chats.Take(7))
            {
                if (!Click(window, chat.Position)) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
                await Task.Delay(610);
                if (!IsActive(window)) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
                var panel = Rectangle.FromLTRB(split + 4, bounds.Top + bounds.Height / 4, bounds.Right - 6, bounds.Bottom - 4);
                var heading = Rectangle.FromLTRB(panel.Left, bounds.Top + 18, panel.Right, panel.Top);
                bool groupHeader = WechatAccessibility.GroupHeader(window, heading, chat.Title);
                var originals = new List<Message>();
                var unread = new HashSet<string>(StringComparer.Ordinal);
                var views = new HashSet<string>(StringComparer.Ordinal);
                var seen = new HashSet<string>(StringComparer.Ordinal);
                bool reachedStart = false;
                for (int page = 0; page < depth; page++)
                {
                    var slice = Messages(await Read(window, panel), panel, today);
                    if (slice.Count == 0) { partial = true; break; }
                    if (!views.Add(string.Join("\n", slice.Select(Locator)))) break;
                    foreach (Message message in slice)
                    {
                        string key = Locator(message);
                        bool known = seen.Add(key);
                        if (since.HasValue && message.Time.Date < since.Value) continue;
                        if (!known && !unread.Contains(key)) continue;
                        if (message.Position.IsEmpty) { unread.Add(key); continue; }
                        if (attempts >= termLimit) { partial = true; break; }
                        if (!CanContinue() || !IsActive(window) || !clipboard.Available) { Console.WriteLine("WECHAT_STATE\tINTERRUPTED"); return 0; }
                        string accessible = WechatAccessibility.TextAt(window, message.Position, panel);
                        string author = WechatAccessibility.TextAt(window, message.AuthorPosition, panel) ?? message.Author;
                        attempts++;
                        string copy = await CopyOriginal(window, message.Position, clipboard);
                        if (!WechatMessageText.MatchesOriginal(message.Body, accessible, copy)) { unread.Add(key); continue; }
                        unread.Remove(key);
                        originals.Add(new Message { Time = message.Time, Body = copy, Author = author });
                    }
                    reachedStart = since.HasValue && ChatHistoryDates.ReachedStart(slice.Select(message => message.Time.Date).ToArray(), since.Value);
                    if (reachedStart || attempts >= termLimit || seen.Count >= chat.More || page == depth - 1) break;
                    if (!Scroll(window, new Point(panel.Left + panel.Width * 3 / 4, panel.Top + panel.Height / 2))) break;
                    await Task.Delay(420);
                }
                unreadCount += unread.Count;
                partial |= unread.Count > 0;
                string room = ChatGroupScope.Key(chat.Title);
                bool verified = groupHeader || originals.Any(message => WechatMessageText.GroupAnnouncement(message.Body)) ||
                    originals.Where(message => message.Author.Length >= 2).Select(message => ChatGroupScope.Key(message.Author)).Distinct().Count() >= 3;
                if (!verified) { unverifiedGroups.Add(room); partial = true; continue; }
                groups.Add(room);
                unverifiedGroups.Remove(room);
                if (scope.Restricted)
                    foreach (var request in accepted[chat]) ChatGroupScope.Bind("WECHAT", request, chat.Title);
                partial |= !reachedStart && chat.More > seen.Count;
                foreach (var message in originals)
                {
                    if (!submitted.Add(room + "\n" + ChatHistoryDates.WireTime(message.Time) + "\n" + message.Body)) continue;
                    Console.WriteLine("WECHAT_MSG\t{0}\t{1}\t{2}", ChatHistoryDates.Encode(chat.Title), ChatHistoryDates.Encode(ChatHistoryDates.WireTime(message.Time)), ChatHistoryDates.Encode(message.Body));
                    candidates++;
                }
                if (attempts >= termLimit) { partial = true; break; }
            }
            if (attempts >= copyLimit) break;
        }
        if (!CanContinue()) Console.WriteLine("WECHAT_STATE\tINTERRUPTED");
        else
        {
            Console.WriteLine("WECHAT_COVERAGE\t{0}\t{1}\t{2}", candidates, unreadCount, unverifiedGroups.Count);
            Console.WriteLine("WECHAT_DONE\t{0}\t{1}\t{2}", groups.Count, candidates, partial ? 1 : 0);
        }
        return 0;
    }

    private static string Locator(Message message)
    {
        return ChatHistoryDates.WireTime(message.Time) + "\n" + message.Author + "\n" + Regex.Replace(message.Body.Trim(), @"\s+", " ");
    }

    private async Task<string> CopyOriginal(IntPtr window, Point point, ClipboardBorrow clipboard)
    {
        if (!Click(window, point, true)) return null;
        await Task.Delay(130);
        var area = Rectangle.Intersect(Bounds(window), Rectangle.FromLTRB(point.X - 230, point.Y - 290, point.X + 270, point.Y + 320));
        if (!CanContinue() || !IsActive(window)) return null;
        Point? target = WechatAccessibility.CopyMenu(window, area);
        bool menuVisible = target.HasValue;
        if (!target.HasValue)
        {
            var lines = await Read(window, area);
            var matches = lines.Where(row => row.Compact == "复制" && lines.Any(neighbor =>
                Math.Abs(neighbor.Left - row.Left) < 34 && Math.Abs(neighbor.Top - row.Top) < 125 &&
                (neighbor.Compact == "放大阅读" || neighbor.Compact == "搜一搜" || neighbor.Compact == "定位到聊天位置"))).ToArray();
            if (matches.Length == 1) target = matches[0].Center;
            menuVisible = lines.Any(row => row.Compact == "复制" || row.Compact == "定位到聊天位置" || row.Compact == "放大阅读");
        }
        if (!target.HasValue || !clipboard.Available || !Click(window, target.Value))
        {
            if (menuVisible) Escape(window);
            return null;
        }
        for (int attempt = 0; attempt < 10; attempt++)
        {
            await Task.Delay(45);
            string copied = clipboard.ReadCopiedText(window);
            if (copied != null) return copied;
        }
        return null;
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

    private static List<Message> Messages(List<Line> lines, Rectangle panel, DateTime today)
    {
        var dates = new List<MessageHeader>();
        foreach (var line in lines)
        {
            if (line.Right < panel.Left + panel.Width * 3 / 4 || line.Compact.Contains("截止")) continue;
            DateTime time;
            int start;
            if (ChatHistoryDates.TryTimestamp(line.Text, today, out time, out start) && (dates.Count == 0 || line.Top - dates[dates.Count - 1].Line.Top > 14))
                dates.Add(new MessageHeader { Line = line, Time = time, Start = start });
        }
        var result = new List<Message>();
        for (int i = 0; i < dates.Count; i++)
        {
            Line date = dates[i].Line;
            int stop = i + 1 < dates.Count ? dates[i + 1].Line.Top - 7 : panel.Bottom;
            var sameRow = lines.FirstOrDefault(line => Math.Abs(line.Top - date.Top) < 8 && line.Right < panel.Left + panel.Width * 2 / 3);
            string author = sameRow != null ? sameRow.Compact : Regex.Replace(date.Text.Substring(0, dates[i].Start), @"\s+", "");
            var bodyLines = lines.Where(line => line.Top > date.Top + 8 && line.Top < stop && line.Left < panel.Left + panel.Width * 2 / 3).ToArray();
            var body = bodyLines.Select(line => Regex.Replace(line.Text, @"\s*定位到聊天位置\s*(?:预览)?\s*$", "").Trim()).Where(line => line.Length > 0);
            string content = string.Join("\n", body);
            result.Add(new Message { Author = author, Time = dates[i].Time, Body = content,
                Position = bodyLines.Length == 0 ? Point.Empty : bodyLines[0].Center, AuthorPosition = sameRow == null ? Point.Empty : sameRow.Center });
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

    private sealed class Line
    {
        internal string Text;
        internal int Left, Right, Top, Bottom;
        internal string Compact { get { return Regex.Replace(Text, @"\s+", ""); } }
        internal Point Center { get { return new Point((Left + Right) / 2, (Top + Bottom) / 2); } }
    }
    private sealed class Chat { internal string Title; internal Point Position; internal int More; }
    private sealed class Message { internal string Author, Body; internal DateTime Time; internal Point Position, AuthorPosition; }
    private sealed class MessageHeader { internal Line Line; internal DateTime Time; internal int Start; }

}
