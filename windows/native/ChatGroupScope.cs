using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

internal sealed class ChatGroupScope
{
    internal sealed class Request
    {
        internal readonly string Name;
        internal readonly string PreviousTitle;
        internal Request(string name, string previousTitle) { Name = name; PreviousTitle = previousTitle; }
    }

    internal readonly List<Request> Requests = new List<Request>();
    internal bool Restricted { get { return Requests.Count > 0; } }

    internal ChatGroupScope(string encoded)
    {
        if (encoded.Length == 0) return;
        if (encoded.Length > 10000) throw new ArgumentException("Invalid group scope");
        var entries = Encoding.UTF8.GetString(Convert.FromBase64String(encoded)).Split('\n');
        if (entries.Length % 2 != 0 || entries.Length > 16) throw new ArgumentException("Invalid group scope");
        for (int i = 0; i < entries.Length; i += 2)
        {
            if (!Valid(entries[i], 60) || (entries[i + 1].Length > 0 && !Valid(entries[i + 1], 200)))
                throw new ArgumentException("Invalid group title");
            Requests.Add(new Request(entries[i], entries[i + 1]));
        }
    }

    private static bool Valid(string name, int maximum) { return name.Length >= 2 && name.Length <= maximum && !name.Any(char.IsControl); }

    internal static string Key(string value)
    {
        return Regex.Replace(value.Normalize(NormalizationForm.FormKC), @"\s+", "").ToLowerInvariant();
    }

    internal static string[] Candidates(Request request, IEnumerable<string> titles, bool allowQualified)
    {
        string expected = Key(request.PreviousTitle.Length == 0 ? request.Name : request.PreviousTitle);
        var exact = titles.Where(title => Valid(title, 200) && Key(title) == expected).Take(2).ToArray();
        return exact.Length > 0 || !allowQualified || request.PreviousTitle.Length > 0 ? exact :
            titles.Where(title => Valid(title, 200) && Key(title).Contains(expected)).Take(2).ToArray();
    }

    internal static void Bind(string protocol, Request request, string title)
    {
        Console.WriteLine("{0}_GROUP\t{1}\t{2}", protocol, ChatHistoryDates.Encode(request.Name), ChatHistoryDates.Encode(title));
    }

    internal static void Ambiguous(string protocol, Request request)
    {
        Console.WriteLine("{0}_AMBIGUOUS\t{1}", protocol, ChatHistoryDates.Encode(request.Name));
    }
}
