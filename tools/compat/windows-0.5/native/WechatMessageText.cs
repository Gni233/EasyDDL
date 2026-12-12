using System;
using System.Text;
using System.Text.RegularExpressions;

internal static class WechatMessageText
{
    internal static bool MatchesOriginal(string visible, string accessible, string copied)
    {
        if (string.IsNullOrWhiteSpace(copied) || copied.Length > 12000) return false;
        try { return MatchesText(visible, accessible, copied); }
        catch (ArgumentException) { return false; }
    }

    private static bool MatchesText(string visible, string accessible, string copied)
    {
        string original = Words(copied);
        string exposed = Words(accessible);
        if (exposed.Length >= 4) return original.IndexOf(exposed, StringComparison.Ordinal) >= 0 && SameVisibleNumbers(accessible, copied);
        string preview = Words(visible);
        if (preview.Length < 4 || !SameVisibleNumbers(visible, copied)) return false;
        if (original == preview || preview.Length >= 12 && original.IndexOf(preview, StringComparison.Ordinal) >= 0) return true;
        if (preview.Length < 12) return false;

        preview = preview.Substring(0, Math.Min(240, preview.Length));
        int start = -1;
        int end = 0;
        int letters = 0;
        for (int next = 0; next + 4 <= preview.Length; )
        {
            int match = original.IndexOf(preview.Substring(next, 4), end, StringComparison.Ordinal);
            if (match < 0) { next++; continue; }
            if (start < 0) start = match;
            end = match + 4;
            next += 4;
            letters += 4;
        }
        return letters >= Math.Max(8, preview.Length / 2) && end - start <= preview.Length * 2 + 24;
    }

    internal static bool GroupAnnouncement(string original)
    {
        return Regex.IsMatch(original.TrimStart(), @"^(?:微信)?群公告\s*(?:[:：]|[\r\n])\s*\S");
    }

    private static bool SameVisibleNumbers(string visible, string copied)
    {
        var actual = Regex.Matches(copied.Normalize(NormalizationForm.FormKC), "[0-9]+");
        int next = 0;
        foreach (Match expected in Regex.Matches(visible.Normalize(NormalizationForm.FormKC), "[0-9]+"))
        {
            while (next < actual.Count && actual[next].Value != expected.Value) next++;
            if (next == actual.Count) return false;
            next++;
        }
        return true;
    }

    private static string Words(string value)
    {
        if (string.IsNullOrWhiteSpace(value)) return "";
        var text = new StringBuilder();
        foreach (char letter in value.Normalize(NormalizationForm.FormKC))
            if (char.IsLetterOrDigit(letter)) text.Append(char.ToLowerInvariant(letter));
        return text.ToString();
    }
}
