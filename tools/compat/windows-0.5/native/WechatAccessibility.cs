using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Runtime.InteropServices;
using System.Windows.Automation;

internal static class WechatAccessibility
{
    private static readonly string[] CopyLabels = { "复制", "放大阅读", "搜一搜", "定位到聊天位置" };
    private static readonly string[] GroupLabels = { "群聊信息", "群聊成员", "群成员", "群聊人数" };

    internal static string TextAt(IntPtr window, Point position, Rectangle viewport)
    {
        if (!viewport.Contains(position)) return null;
        try
        {
            var root = AutomationElement.FromHandle(window);
            var element = AutomationElement.FromPoint(new System.Windows.Point(position.X, position.Y));
            if (element == null || root == null) return null;
            var label = element.Current;
            if (label.ProcessId != root.Current.ProcessId || label.IsOffscreen || label.ControlType != ControlType.Text
                || label.Name.Length > 12000 || !viewport.Contains(Center(label.BoundingRectangle))) return null;
            return label.Name;
        }
        catch (ElementNotAvailableException) { return null; }
        catch (InvalidOperationException) { return null; }
        catch (COMException) { return null; }
    }

    internal static Point? CopyMenu(IntPtr window, Rectangle area)
    {
        var labels = Labels(window, area, CopyLabels, true);
        var copies = labels.Where(label => label.Key == "复制" && labels.Any(other => other.Key != label.Key &&
            Math.Abs(other.Value.X - label.Value.X) < 90 && Math.Abs(other.Value.Y - label.Value.Y) < 125)).ToArray();
        return copies.Length == 1 ? copies[0].Value : (Point?)null;
    }

    internal static bool GroupHeader(IntPtr window, Rectangle area, string title)
    {
        var labels = Labels(window, area, GroupLabels.Concat(new[] { title }).ToArray(), false);
        return labels.Any(label => label.Key == title) && labels.Any(label => GroupLabels.Contains(label.Key));
    }

    private static List<KeyValuePair<string, Point>> Labels(IntPtr window, Rectangle area, string[] names, bool popup)
    {
        var labels = new List<KeyValuePair<string, Point>>();
        try
        {
            var root = AutomationElement.FromHandle(window);
            if (root == null) return labels;
            var process = new PropertyCondition(AutomationElement.ProcessIdProperty, root.Current.ProcessId);
            var namesFilter = new OrCondition(names.Select(label => (Condition)new PropertyCondition(AutomationElement.NameProperty, label)).ToArray());
            var filter = new AndCondition(process, namesFilter, new PropertyCondition(AutomationElement.IsOffscreenProperty, false));
            ReadLabels(root, area, filter, labels, popup);
            if (popup && labels.Count == 0)
            {
                foreach (var candidate in AutomationElement.RootElement.FindAll(TreeScope.Children, process).Cast<AutomationElement>().Take(12))
                {
                    if (candidate == root || !area.Contains(Center(candidate.Current.BoundingRectangle))) continue;
                    ReadLabels(candidate, area, filter, labels, true);
                }
            }
        }
        catch (ElementNotAvailableException) { }
        catch (InvalidOperationException) { }
        catch (COMException) { }
        return labels.Distinct().ToList();
    }

    private static void ReadLabels(AutomationElement root, Rectangle region, Condition filter, List<KeyValuePair<string, Point>> labels, bool menu)
    {
        foreach (var item in root.FindAll(TreeScope.Descendants, filter).Cast<AutomationElement>().Take(32))
        {
            var label = item.Current;
            if (label.BoundingRectangle.IsEmpty || menu && (!label.IsEnabled || label.ControlType != ControlType.MenuItem)) continue;
            Point center = Center(label.BoundingRectangle);
            if (region.Contains(center)) labels.Add(new KeyValuePair<string, Point>(label.Name, center));
        }
    }

    private static Point Center(System.Windows.Rect area)
    {
        return area.IsEmpty ? Point.Empty : new Point((int)(area.Left + area.Width / 2), (int)(area.Top + area.Height / 2));
    }
}
