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
    internal readonly string CourseTerm;
    internal bool CourseScoped { get { return CourseTerm != null; } }

    internal ChatGroupScope(string encoded)
    {
        if (encoded.Length == 0) return;
        if (encoded.Length > 160000) throw new ArgumentException("Invalid group scope");
        var entries = Encoding.UTF8.GetString(Convert.FromBase64String(encoded)).Split('\n');
        int start = 0;
        if (entries[0].StartsWith("current:", StringComparison.Ordinal))
        {
            CourseTerm = entries[0].Substring(8);
            if (CourseTerm != "" && !Regex.IsMatch(CourseTerm, @"^20\d{2}-20\d{2}[秋春夏冬]季学期$"))
                throw new ArgumentException("Invalid academic term");
            start = 1;
        }
        if ((entries.Length - start) % 2 != 0 || entries.Length - start > (CourseScoped ? 240 : 16)) throw new ArgumentException("Invalid group scope");
        for (int i = start; i < entries.Length; i += 2)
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

    internal string[] CourseCandidates(Request request, IEnumerable<string> titles)
    {
        string course = Key(request.Name);
        var term = Regex.Match(CourseTerm ?? "", @"^(20\d{2})-(20\d{2})([秋春夏冬])季学期$");
        if (!term.Success) return new string[0];
        string season = term.Groups[3].Value;
        string year = term.Groups[season == "春" || season == "夏" ? 2 : 1].Value;
        string academic = "(?:" + Regex.Escape(CourseTerm) + "|" + year + "年?" + season + "(?:季|季学期)?|" + year.Substring(2) + "年?" + season + "(?:季|季学期)?)";
        const string punctuation = @"[-_·:()【】\[\]]*";
        string name = course == "c语言" ? @"(?:c(?:语言(?:程序设计(?:基础)?)?|程序设计(?:基础)?)|程序设计基础与实验\(c语言\))" : Regex.Escape(course);
        string group = "(?:教学群|课程群|作业群|班级群|群)?";
        string prefix = academic + punctuation;
        string suffix = punctuation + academic + @"\)?";
        string section = "(?:[0-9]{1,2}班)?" + group;
        var expected = new Regex("^(?:" + name + group + "|" + prefix + name + section + "(?:" + suffix + ")?|" + name + section + suffix + ")$");
        return titles.Where(title => Valid(title, 200) && expected.IsMatch(Key(title))).Take(2).ToArray();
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
