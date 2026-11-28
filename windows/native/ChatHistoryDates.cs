using System;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

internal static class ChatHistoryDates
{
    internal sealed class SearchTerm
    {
        internal readonly string Text;
        internal readonly DateTime? Since;
        internal SearchTerm(string text, DateTime? since) { Text = text; Since = since; }
    }

    internal static SearchTerm[] SearchTerms(string[] terms, string range)
    {
        string[] dates = range.Split(',');
        if (dates.Length != 1 && dates.Length != terms.Length) throw new ArgumentException("Invalid search ranges");
        var result = new SearchTerm[terms.Length];
        for (int index = 0; index < terms.Length; index++)
        {
            string date = dates[dates.Length == 1 ? 0 : index];
            DateTime? since = date == "all" ? (DateTime?)null : DateTime.ParseExact(date, "yyyy-MM-dd", CultureInfo.InvariantCulture);
            result[index] = new SearchTerm(terms[index], since);
        }
        return result;
    }

    private const string Clock = @"(?<hour>[0-9]{1,2})\s*[:：]\s*(?<minute>[0-9]{2})";
    private static readonly Regex Timestamp = new Regex(
        @"(?:(?<![0-9/.月])(?:(?<year>[0-9]{4})\s*[-/.年]\s*)?(?<month>[0-9]{1,2})\s*[-/.月]\s*(?<day>[0-9]{1,2})(?:\s*[日号]\s*|\s+|(?=$))(?:" + Clock + @")?" +
        @"|(?<relative>刚\s*刚|今\s*天|昨\s*天|前\s*天|(?:星\s*期|周)\s*[一二三四五六日天])\s*(?:" + Clock + @")?" +
        @"|(?<![0-9:：])" + Clock + @")\s*$");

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

    internal static string WireTime(DateTime time) { return time.ToString("yyyy-MM-dd'T'HH:mm", CultureInfo.InvariantCulture); }

    internal static string Encode(string value)
    {
        return Convert.ToBase64String(Encoding.UTF8.GetBytes(value.Length <= 12000 ? value : value.Substring(0, 12000)));
    }
}
