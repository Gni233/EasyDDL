using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows.Automation;

internal sealed class QqSearchReader : ChatWindowInteraction
{
    private const string MainTitle = "QQ";
    private const string SearchTitle = "本地搜索";
    private static readonly Regex RosterHeading = new Regex(@"^(置顶群聊|未命名的群聊|我创建的群聊|我管理的群聊|我加入的群聊)\s*([0-9]+)$");
    private static readonly Regex MemberCount = new Regex(@"^(?<title>.+?)\s*\(\s*[0-9]+\s*人\s*\)(?:\s|$)");
    private static readonly Condition TextControl = new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Text);
    private readonly DateTime today;
    private readonly string course;
    private readonly string courseQuery;
    private readonly ChatGroupScope scope;
    private readonly int depth;

    private QqSearchReader(bool automatic, bool focused, DateTime today, string course, ChatGroupScope scope, int depth) : base(automatic, focused)
    {
        this.today = today;
        this.courseQuery = course;
        this.course = Compact(course);
        this.scope = scope;
        this.depth = depth;
    }

    internal static int Run(ChatHistoryDates.SearchTerm[] terms, bool automatic, bool focused, DateTime today, string course, ChatGroupScope scope, int depth)
    {
        SetScreenCoordinates();
        var main = FindWindow(MainTitle, "QQ");
        if (main == IntPtr.Zero) return State("NOT_OPEN");
        if (focused && !IsActive(main) && !IsActive(FindWindow(SearchTitle, "QQ"))) return State("FOCUS");
        if (SignInVisible(main, "自动登录", "扫码登录", "一键登录", "使用密码登录")) return State("LOGIN_REQUIRED");
        var reader = new QqSearchReader(automatic, focused, today, course, scope, depth);
        return reader.InSession("QQ", active => active == main || active == FindWindow(SearchTitle, "QQ"),
            () => reader.Search(main, terms)).GetAwaiter().GetResult();
    }

    private async Task<int> Search(IntPtr main, ChatHistoryDates.SearchTerm[] terms)
    {
        if (!await FocusForScan(main)) return State(CanContinue() ? "FOCUS" : "INTERRUPTED");
        bool coursework = terms.Any(term => term.Since.HasValue);
        bool general = terms.Any(term => !term.Since.HasValue);
        var roster = scope.CourseScoped && !coursework ? new HashSet<string>() : scope.Restricted || scope.CourseScoped ? await ResolveScope(main) :
            course.Length == 0 ? await ReadRoster(main) : new HashSet<string>((await SearchGroups(main, courseQuery)).Select(Compact), StringComparer.OrdinalIgnoreCase);
        var broad = scope.CourseScoped && general ? await ReadRoster(main) : roster;
        if (!scope.Restricted && !scope.CourseScoped && roster.Count == 0 && course.Length != 0 && CanContinue()) roster = await ReadRoster(main);
        if (!CanContinue()) return State("INTERRUPTED");
        if ((scope.Restricted || scope.CourseScoped && !general) && roster.Count == 0) return State("GROUP_SCOPE_PENDING");
        if (broad.Count == 0 && roster.Count == 0) return State(course.Length == 0 ? "GROUPS_UNAVAILABLE" : "COURSE_NOT_FOUND");

        var groups = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        int candidates = 0;
        bool partial = false;
        IntPtr window = FindWindow(SearchTitle, "QQ");
        foreach (var term in terms)
        {
            var allowed = scope.CourseScoped && !term.Since.HasValue ? broad : roster;
            if (allowed.Count == 0) { partial = true; continue; }
            IntPtr active = window == IntPtr.Zero ? main : window;
            if (!CanContinue()) return State("INTERRUPTED");
            if (!await FocusForScan(active)) return State(CanContinue() ? "FOCUS" : "INTERRUPTED");
            if (!await SearchFor(active, term.Text, window == IntPtr.Zero)) { partial = true; continue; }
            if (window == IntPtr.Zero)
            {
                window = await OpenHistory(main);
                if (window == IntPtr.Zero) { partial = true; continue; }
                if (!await FocusForScan(window)) return State(CanContinue() ? "FOCUS" : "INTERRUPTED");
            }
            var inspected = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            // The list is virtualized. A bounded number of pages keeps a broad query responsive.
            int listPages = Math.Max(4, depth);
            int roomLimit = 14 + (depth - 3) * 2;
            for (int page = 0; page < listPages; page++)
            {
                if (!IsActive(window) || !CanContinue()) return State("INTERRUPTED");
                var left = LeftResults(window);
                if (left == null)
                {
                    partial |= Find(window, "未找到相关聊天记录", ControlType.Text) == null &&
                        Find(window, "暂无搜索结果", ControlType.Text) == null;
                    break;
                }
                var viewport = Rectangle.Intersect(Bounds(window), ElementBounds(left));
                if (viewport.IsEmpty) { partial = true; break; }
                var rows = FindGroups(left, viewport, allowed);
                int before = inspected.Count;
                foreach (var row in rows)
                {
                    if (!inspected.Add(Compact(row.Title))) continue;
                    if (inspected.Count > roomLimit) { partial = true; break; }
                    if (!Click(window, Center(row.Position))) return State("INTERRUPTED");
                    await Task.Delay(290);
                    var found = await ReadResults(window, row.Total, term.Since);
                    if (!IsActive(window) || !CanContinue()) return State("INTERRUPTED");
                    if (found == null) { partial = true; continue; }
                    groups.Add(Compact(row.Title));
                    partial |= found.Partial;
                    foreach (var message in found.Messages)
                    {
                        if (message.Body.Length < 4 || (term.Since.HasValue && message.Time.Date < term.Since.Value)) continue;
                        Console.WriteLine("QQ_MSG\t{0}\t{1}\t{2}", ChatHistoryDates.Encode(row.Title),
                            ChatHistoryDates.Encode(ChatHistoryDates.WireTime(message.Time)), ChatHistoryDates.Encode(message.Body));
                        candidates++;
                    }
                }
                bool restricted = scope.CourseScoped ? term.Since.HasValue : scope.Restricted || course.Length != 0;
                if (inspected.Count > roomLimit || restricted && inspected.Count >= allowed.Count) break;
                if (page == listPages - 1) { partial = true; break; }
                if (!Scroll(window, Center(viewport), -360)) return State("INTERRUPTED");
                await Task.Delay(240);
                var next = LeftResults(window);
                if (next == null) break;
                var nextGroups = FindGroups(next, viewport, allowed);
                if (inspected.Count == before && nextGroups.Count > 0 && nextGroups.All(row => inspected.Contains(Compact(row.Title)))) break;
            }
        }
        if (!CanContinue()) return State("INTERRUPTED");
        if (window == IntPtr.Zero) return State("SEARCH_UNAVAILABLE");
        Console.WriteLine("QQ_DONE\t{0}\t{1}\t{2}", groups.Count, candidates, partial ? 1 : 0);
        return 0;
    }

    private async Task<HashSet<string>> ResolveScope(IntPtr main)
    {
        var matches = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var current = scope.CourseScoped && scope.Restricted ? await ReadRoster(main) : null;
        foreach (var request in scope.Requests)
        {
            if (!CanContinue()) break;
            string query = request.PreviousTitle.Length == 0 ? request.Name : request.PreviousTitle;
            if (current != null)
            {
                var known = scope.CourseCandidates(request, current);
                if (known.Length > 1) ChatGroupScope.Ambiguous("QQ", request);
                if (known.Length != 1) continue;
                query = known[0];
            }
            var visible = await SearchGroups(main, query);
            var candidates = scope.CourseScoped ? scope.CourseCandidates(request, visible) : ChatGroupScope.Candidates(request, visible, true);
            if (candidates.Length > 1) ChatGroupScope.Ambiguous("QQ", request);
            if (candidates.Length != 1) continue;
            matches.Add(Compact(candidates[0]));
            ChatGroupScope.Bind("QQ", request, candidates[0]);
        }
        return matches;
    }

    private async Task<List<string>> SearchGroups(IntPtr main, string query)
    {
        var matches = new List<string>();
        if (!await SearchFor(main, query, true)) return matches;
        var heading = Find(main, "群聊", ControlType.Text);
        var groupList = heading == null ? null : TreeWalker.ControlViewWalker.GetNextSibling(heading);
        if (groupList == null || groupList.Current.ControlType != ControlType.Group) return matches;
        var items = groupList.FindAll(TreeScope.Descendants, new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.ListItem));
        foreach (AutomationElement item in items)
        {
            var match = MemberCount.Match(item.Current.Name);
            if (!match.Success) continue;
            string title = match.Groups["title"].Value.Trim();
            if (Compact(title).IndexOf(Compact(query), StringComparison.OrdinalIgnoreCase) >= 0) matches.Add(title);
        }
        return matches;
    }

    private async Task<HashSet<string>> ReadRoster(IntPtr main)
    {
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        bool returnToMessages = Find(main, "会话列表", null) != null;
        try
        {
            if (!ClickElement(main, Find(main, "联系人", ControlType.Button))) return names;
            await Task.Delay(230);
            if (!ClickElement(main, Find(main, "群聊", ControlType.TabItem))) return names;
            await Task.Delay(260);
            var pane = Find(main, "联系人列表", null);
            if (pane == null) return names;
            var viewport = Rectangle.Intersect(Bounds(main), ElementBounds(pane));
            if (viewport.IsEmpty || !await ResetRoster(main, viewport)) return names;
            var expanded = new HashSet<string>();
            string previous = null;
            for (int page = 0; page < 25 && IsActive(main) && CanContinue(); page++)
            {
                pane = Find(main, "联系人列表", null);
                if (pane == null) break;
                var rows = RosterRows(pane);
                bool opening = false;
                for (int i = 0; i < rows.Length; i++)
                {
                    string name = rows[i].Name;
                    var section = RosterHeading.Match(name);
                    if (!section.Success)
                    {
                        if (name.Length != 0 && (course.Length == 0 || Compact(name).IndexOf(course, StringComparison.OrdinalIgnoreCase) >= 0)) names.Add(Compact(name));
                        continue;
                    }
                    string heading = section.Groups[1].Value;
                    if (section.Groups[2].Value == "0" || expanded.Contains(heading)) continue;
                    if (i + 1 < rows.Length && !RosterHeading.IsMatch(rows[i + 1].Name)) { expanded.Add(heading); continue; }
                    if (!rows[i].Visible || !viewport.Contains(Center(rows[i].Position)) || !Click(main, Center(rows[i].Position))) continue;
                    expanded.Add(heading);
                    opening = true;
                    break;
                }
                if (opening) { await Task.Delay(220); continue; }
                string signature = string.Join("\n", rows.Select(row => row.Name));
                if (signature == previous || !Scroll(main, Center(viewport), -360)) break;
                previous = signature;
                await Task.Delay(190);
            }
            return names;
        }
        finally
        {
            if (returnToMessages && CanContinue() && IsActive(main)) ClickElement(main, Find(main, "消息", ControlType.Button));
        }
    }

    private async Task<bool> ResetRoster(IntPtr main, Rectangle viewport)
    {
        for (int step = 0; step < 16; step++)
        {
            if (!CanContinue() || !IsActive(main)) return false;
            var pane = Find(main, "联系人列表", null);
            if (pane == null) return false;
            var firstHeading = RosterRows(pane).FirstOrDefault(row => row.Name.StartsWith("置顶群聊", StringComparison.Ordinal));
            if (firstHeading != null && firstHeading.Visible && viewport.Contains(Center(firstHeading.Position))) return true;
            if (!Scroll(main, Center(viewport), 720)) return false;
            await Task.Delay(170);
        }
        return IsActive(main) && CanContinue();
    }

    private static RosterRow[] RosterRows(AutomationElement pane)
    {
        var cache = new CacheRequest();
        cache.Add(AutomationElement.NameProperty);
        cache.Add(AutomationElement.BoundingRectangleProperty);
        cache.Add(AutomationElement.IsOffscreenProperty);
        using (cache.Activate())
        {
            var rows = pane.FindAll(TreeScope.Children, new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Button));
            return rows.Cast<AutomationElement>().Select(row => new RosterRow {
                Name = row.Cached.Name.Trim(), Position = ToRectangle(row.Cached.BoundingRectangle), Visible = !row.Cached.IsOffscreen
            }).ToArray();
        }
    }

    private async Task<bool> SearchFor(IntPtr window, string term, bool main)
    {
        if (!CanContinue() || !IsActive(window)) return false;
        var edit = Find(window, "搜索", ControlType.Edit);
        if (edit == null && main)
        {
            var bounds = Bounds(window);
            var header = Rectangle.FromLTRB(bounds.Left + 35, bounds.Top + 24, bounds.Left + bounds.Width / 3, bounds.Top + 105);
            edit = SearchEditIn(window, header);
        }
        if (edit == null) return false;
        if (main)
        {
            Rectangle original = ElementBounds(edit);
            if (!ClickElement(window, edit)) return false;
            await Task.Delay(150);
            edit = SearchEditIn(window, original);
            if (edit == null) return false;
        }
        object pattern;
        if (!CanContinue() || !IsActive(window) || !edit.TryGetCurrentPattern(ValuePattern.Pattern, out pattern)) return false;
        var value = (ValuePattern)pattern;
        if (value.Current.IsReadOnly) return false;
        value.SetValue(term);
        await Task.Delay(780);
        return CanContinue() && IsActive(window);
    }

    private static AutomationElement SearchEditIn(IntPtr window, Rectangle area)
    {
        return Root(window).FindAll(TreeScope.Descendants, new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Edit))
            .Cast<AutomationElement>().FirstOrDefault(element => !element.Current.IsOffscreen && area.Contains(Center(ElementBounds(element))));
    }

    private async Task<IntPtr> OpenHistory(IntPtr main)
    {
        var label = Find(main, "聊天记录", ControlType.Text);
        var more = label == null ? null : TreeWalker.ControlViewWalker.GetNextSibling(label);
        if (more == null || more.Current.ControlType != ControlType.Button || more.Current.Name != "更多" || !ClickElement(main, more))
            return IntPtr.Zero;
        for (int attempt = 0; attempt < 12 && CanContinue(); attempt++)
        {
            var window = FindWindow(SearchTitle, "QQ");
            if (window != IntPtr.Zero) return window;
            await Task.Delay(120);
        }
        return IntPtr.Zero;
    }

    private async Task<Results> ReadResults(IntPtr window, int expected, DateTime? since)
    {
        var result = new Results();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        for (int page = 0; page < depth; page++)
        {
            var panel = Root(window).FindFirst(TreeScope.Descendants, new PropertyCondition(AutomationElement.AutomationIdProperty, "record-panel-root"));
            if (panel == null) return null;
            var slice = ReadMessages(panel);
            int before = seen.Count;
            foreach (var message in slice)
            {
                if (seen.Add(ChatHistoryDates.WireTime(message.Time) + "\n" + message.Body)) result.Messages.Add(message);
            }
            bool reachedStart = since.HasValue && ChatHistoryDates.ReachedStart(slice.Select(row => row.Time.Date).ToArray(), since.Value);
            if (reachedStart || (expected > 0 && seen.Count >= expected)) return result;
            if (page == depth - 1 || seen.Count == before) break;
            var viewport = Rectangle.Intersect(Bounds(window), ElementBounds(panel));
            if (viewport.IsEmpty || !Scroll(window, Center(viewport), -360)) break;
            await Task.Delay(240);
        }
        result.Partial = expected > result.Messages.Count;
        return result;
    }

    private List<Message> ReadMessages(AutomationElement panel)
    {
        var result = new List<Message>();
        foreach (var row in Children(panel))
        {
            var inner = Children(row).FirstOrDefault();
            if (inner == null) continue;
            var fields = Children(inner);
            for (int index = 2; index + 1 < fields.Length; index++)
            {
                DateTime time;
                int start;
                if (fields[index].Current.ControlType != ControlType.Text ||
                    !ChatHistoryDates.TryTimestamp(fields[index].Current.Name.Trim(), today, out time, out start) || start != 0) continue;
                var body = fields[index + 1];
                string text = body.Current.ControlType == ControlType.Text ? body.Current.Name : string.Concat(TextNodes(body));
                result.Add(new Message { Time = time, Body = text });
                break;
            }
        }
        return result;
    }

    private static List<GroupRow> FindGroups(AutomationElement pane, Rectangle viewport, HashSet<string> roster)
    {
        var rows = new List<GroupRow>();
        foreach (var row in Children(pane))
        {
            var position = Rectangle.Intersect(viewport, ElementBounds(row));
            if (position.IsEmpty || position.Height < 18) continue;
            var texts = TextNodes(row).Take(2).ToArray();
            if (texts.Length == 0 || !roster.Contains(Compact(texts[0]))) continue;
            var count = texts.Length > 1 ? Regex.Match(texts[1], @"^([0-9]+)条相关聊天记录$") : Match.Empty;
            int total = count.Success ? int.Parse(count.Groups[1].Value) : 1;
            rows.Add(new GroupRow { Title = texts[0], Position = position, Total = total });
        }
        return rows;
    }

    private static AutomationElement LeftResults(IntPtr window)
    {
        return Root(window).FindAll(TreeScope.Descendants, new PropertyCondition(AutomationElement.NameProperty, "聊天记录列表"))
            .Cast<AutomationElement>().FirstOrDefault(element => element.Current.AutomationId != "record-panel-root");
    }

    private bool ClickElement(IntPtr window, AutomationElement element)
    {
        if (element == null || element.Current.IsOffscreen || !element.Current.IsEnabled) return false;
        var box = Rectangle.Intersect(Bounds(window), ElementBounds(element));
        return !box.IsEmpty && Click(window, Center(box));
    }

    private static AutomationElement Root(IntPtr window) { return AutomationElement.FromHandle(window); }

    private static AutomationElement Find(IntPtr window, string name, ControlType type)
    {
        Condition condition = new PropertyCondition(AutomationElement.NameProperty, name);
        if (type != null) condition = new AndCondition(condition, new PropertyCondition(AutomationElement.ControlTypeProperty, type));
        return Root(window).FindFirst(TreeScope.Descendants, condition);
    }

    private static AutomationElement[] Children(AutomationElement element)
    {
        return element.FindAll(TreeScope.Children, Condition.TrueCondition).Cast<AutomationElement>().ToArray();
    }

    private static IEnumerable<string> TextNodes(AutomationElement element)
    {
        return element.FindAll(TreeScope.Descendants, TextControl).Cast<AutomationElement>().Select(text => text.Current.Name);
    }

    private static Rectangle ElementBounds(AutomationElement element) { return ToRectangle(element.Current.BoundingRectangle); }
    private static Rectangle ToRectangle(System.Windows.Rect rect) { return rect.IsEmpty ? Rectangle.Empty : Rectangle.FromLTRB((int)rect.Left, (int)rect.Top, (int)rect.Right, (int)rect.Bottom); }

    private static Point Center(Rectangle rectangle) { return new Point(rectangle.Left + rectangle.Width / 2, rectangle.Top + rectangle.Height / 2); }
    private static string Compact(string text) { return Regex.Replace(text.Normalize(NormalizationForm.FormKC), @"\s+", ""); }
    private static int State(string state) { Console.WriteLine("QQ_STATE\t" + state); return 0; }

    private sealed class GroupRow { internal string Title; internal Rectangle Position; internal int Total; }
    private sealed class RosterRow { internal string Name; internal Rectangle Position; internal bool Visible; }
    private sealed class Message { internal DateTime Time; internal string Body; }
    private sealed class Results { internal readonly List<Message> Messages = new List<Message>(); internal bool Partial; }
}
