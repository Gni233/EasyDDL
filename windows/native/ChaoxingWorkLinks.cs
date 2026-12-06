using System;
using System.Collections.Generic;
using System.Collections.Specialized;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;
using System.Web;
using System.Web.Script.Serialization;
using Microsoft.Web.WebView2.Core;

internal sealed class ChaoxingWorkLinks
{
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("EasyDdl.CourseWorkLinks.v1");
    private static readonly string[] Ids = { "courseId", "clazzId", "classId", "cpi", "workId", "answerId", "workAnswerId", "workRelationId", "homeworkId" };
    private readonly string path;
    private readonly string listPath;
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();

    internal ChaoxingWorkLinks(string directory)
    {
        path = Path.Combine(directory, "course-work-links.dpapi");
        listPath = Path.Combine(directory, "course-work-lists.dpapi");
    }

    internal sealed class Target
    {
        internal readonly string Reference;
        internal readonly string Address;
        internal Target(string reference, string address) { Reference = reference; Address = address; }
    }

    internal async Task<Target> Resolve(CoreWebView2 view, string url)
    {
        Uri uri;
        if (!TryWorkUrl(url, out uri)) return null;
        var routes = await Task.Run(() => Read(path));
        var known = HttpUtility.ParseQueryString(uri.Query);
        if (Placeholder(known["answerId"]) || Placeholder(known["workAnswerId"]))
        {
            try
            {
                var current = await IssuedTarget(view, url, routes);
                if (current != null) return current;
            }
            catch (InvalidOperationException) { }
            catch (System.Runtime.InteropServices.COMException) { }
        }
        string signed;
        if (routes.TryGetValue(url, out signed) && SameWork(url, signed)) return new Target(url, signed);
        // A platform task URL requires the signed address published by its work list.
        return uri.AbsolutePath.EndsWith("/task", StringComparison.OrdinalIgnoreCase) ? null : new Target(url, url);
    }

    private async Task<Target> IssuedTarget(CoreWebView2 view, string reference, Dictionary<string, string> routes)
    {
        var lists = await Task.Run(() => Read(listPath));
        Target result = null;
        long lastSeen = 0;
        foreach (var route in routes)
        {
            string observed;
            if (!IssuedAnswerOf(reference, route.Key) || !SameWork(route.Key, route.Value) || !lists.TryGetValue(route.Key, out observed)) continue;
            var fields = ListFields(route.Key, observed);
            if (fields == null) continue;
            var work = new Uri(route.Key);
            var list = new Uri(fields[2]);
            if (!SameClass(HttpUtility.ParseQueryString(work.Query), HttpUtility.ParseQueryString(list.Query))
                || fields[1] != await SessionStamp(view, list)) continue;
            if (result != null && !(SameWork(result.Reference, route.Key, false) && SameWork(route.Key, result.Reference, false))) return null;
            long seen = long.Parse(fields[0]);
            if (seen <= lastSeen) continue;
            result = new Target(route.Key, route.Value);
            lastSeen = seen;
        }
        return result;
    }

    internal void Save(Dictionary<string, string> targets)
    {
        if (targets.Count == 0) return;
        Dictionary<string, string> stored = Read(path);
        bool changed = false;
        foreach (var target in targets)
        {
            string old;
            if (!SameWork(target.Key, target.Value) || stored.TryGetValue(target.Key, out old) && old == target.Value) continue;
            if (stored.Count >= 3000 && !stored.ContainsKey(target.Key)) continue;
            stored[target.Key] = target.Value;
            changed = true;
        }
        if (changed) Write(path, stored);
    }

    internal async Task<string> ObserveList(CoreWebView2 view, string url)
    {
        Uri list;
        if (!TryListUrl(url, out list)) return null;
        try
        {
            string session = await SessionStamp(view, list);
            return session == null ? null : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + "\t" + session + "\t" + list.AbsoluteUri;
        }
        catch (InvalidOperationException) { return null; }
        catch (System.Runtime.InteropServices.COMException) { return null; }
    }

    internal void SaveLists(Dictionary<string, string> targets)
    {
        if (targets.Count == 0) return;
        Dictionary<string, string> stored = Read(listPath);
        foreach (string key in stored.Keys.Where(key => ListFields(key, stored[key]) == null).ToArray()) stored.Remove(key);
        foreach (var target in targets)
        {
            if (ListFields(target.Key, target.Value) == null) continue;
            stored[target.Key] = target.Value;
        }
        if (stored.Count > 600)
            foreach (string key in stored.OrderBy(entry => entry.Value, StringComparer.Ordinal).Take(stored.Count - 600).Select(entry => entry.Key).ToArray())
                stored.Remove(key);
        try { Write(listPath, stored); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        catch (CryptographicException) { }
        catch (InvalidOperationException) { }
    }

    internal async Task<Uri> ReceiptList(CoreWebView2 view, string reference)
    {
        var stored = await Task.Run(() => Read(listPath));
        string value;
        if (!stored.TryGetValue(reference, out value)) return null;
        var fields = ListFields(reference, value);
        if (fields == null) return null;
        var list = new Uri(fields[2]);
        return fields[1] == await SessionStamp(view, list) ? list : null;
    }

    private static string[] ListFields(string reference, string value)
    {
        if (value == null) return null;
        var fields = value.Split('\t');
        Uri work, list;
        long seen;
        long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return fields.Length == 3 && long.TryParse(fields[0], out seen) && seen > 0 && seen <= now && now - seen <= 86400000L
            && fields[1].Length == 64 && TryWorkUrl(reference, out work) && TryListUrl(fields[2], out list)
            && work.IdnHost == list.IdnHost ? fields : null;
    }

    private static bool TryListUrl(string value, out Uri uri)
    {
        uri = null;
        return value != null && value.Length < 3000 && Uri.TryCreate(value, UriKind.Absolute, out uri) && IsProvider(uri)
            && System.Text.RegularExpressions.Regex.IsMatch(uri.AbsolutePath,
                @"/(?:work|homework)/(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./].*)?$",
                System.Text.RegularExpressions.RegexOptions.IgnoreCase);
    }

    internal static bool ReceiptListFor(string reference, Uri page)
    {
        Uri work, list;
        return TryWorkUrl(reference, out work) && page != null && TryListUrl(page.AbsoluteUri, out list)
            && work.IdnHost == list.IdnHost
            && SameClass(HttpUtility.ParseQueryString(work.Query), HttpUtility.ParseQueryString(list.Query));
    }

    internal static bool SameReceiptList(Uri first, Uri page)
    {
        Uri left, right;
        return first != null && page != null && TryListUrl(first.AbsoluteUri, out left) && TryListUrl(page.AbsoluteUri, out right)
            && left.IdnHost == right.IdnHost && left.AbsolutePath == right.AbsolutePath
            && SameClass(HttpUtility.ParseQueryString(left.Query), HttpUtility.ParseQueryString(right.Query));
    }

    private static async Task<string> SessionStamp(CoreWebView2 view, Uri list)
    {
        var cookies = await view.CookieManager.GetCookiesAsync(list.AbsoluteUri);
        if (cookies.Count == 0) return null;
        var fields = cookies.Select(cookie => cookie.Domain + "\t" + cookie.Path + "\t" + cookie.Name + "\t" + cookie.Value);
        using (var sha = SHA256.Create())
            return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(string.Join("\n", fields.OrderBy(value => value, StringComparer.Ordinal)))))
                .Replace("-", "");
    }

    private void Write(string path, Dictionary<string, string> stored)
    {
        string temporary = path + "." + Guid.NewGuid().ToString("N");
        byte[] clear = Encoding.UTF8.GetBytes(json.Serialize(stored));
        try
        {
            File.WriteAllBytes(temporary, ProtectedData.Protect(clear, Entropy, DataProtectionScope.CurrentUser));
            if (File.Exists(path)) File.Replace(temporary, path, null);
            else File.Move(temporary, path);
        }
        finally
        {
            Array.Clear(clear, 0, clear.Length);
            File.Delete(temporary);
        }
    }

    private Dictionary<string, string> Read(string path)
    {
        try
        {
            if (!File.Exists(path) || new FileInfo(path).Length > 3000000) return new Dictionary<string, string>();
            byte[] clear = ProtectedData.Unprotect(File.ReadAllBytes(path), Entropy, DataProtectionScope.CurrentUser);
            try { return json.Deserialize<Dictionary<string, string>>(Encoding.UTF8.GetString(clear)) ?? new Dictionary<string, string>(); }
            finally { Array.Clear(clear, 0, clear.Length); }
        }
        catch (IOException) { return new Dictionary<string, string>(); }
        catch (UnauthorizedAccessException) { return new Dictionary<string, string>(); }
        catch (CryptographicException) { return new Dictionary<string, string>(); }
        catch (ArgumentException) { return new Dictionary<string, string>(); }
        catch (InvalidOperationException) { return new Dictionary<string, string>(); }
    }

    internal static bool SameWork(string reference, string candidate, bool samePath = true)
    {
        Uri left, right;
        if (!TryWorkUrl(reference, out left) || !TryWorkUrl(candidate, out right) ||
            left.IdnHost != right.IdnHost || samePath && left.AbsolutePath != right.AbsolutePath) return false;
        var known = HttpUtility.ParseQueryString(left.Query);
        var target = HttpUtility.ParseQueryString(right.Query);
        foreach (string key in Ids) if (known[key] != null && known[key] != target[key]) return false;
        return true;
    }

    internal static bool IssuedAnswerOf(string reference, string candidate)
    {
        Uri left, right;
        if (!TryWorkUrl(reference, out left) || !TryWorkUrl(candidate, out right) || left.IdnHost != right.IdnHost) return false;
        var known = HttpUtility.ParseQueryString(left.Query);
        var target = HttpUtility.ParseQueryString(right.Query);
        if (!SameClass(known, target) ||
            !(SameAssigned(known["workId"], target["workId"]) || SameAssigned(known["homeworkId"], target["homeworkId"]))) return false;
        foreach (string key in new[] { "workId", "homeworkId", "workRelationId" })
            if (known[key] != null && target[key] != null && known[key] != target[key]) return false;
        bool issued = false;
        foreach (string key in new[] { "answerId", "workAnswerId" })
        {
            if (known[key] == null) continue;
            if (!Placeholder(known[key]) && known[key] != target[key]) return false;
            if (Placeholder(known[key]) && Assigned(target[key])) issued = true;
        }
        return issued;
    }

    private static bool SameClass(NameValueCollection left, NameValueCollection right)
    {
        return SameAssigned(left["courseId"], right["courseId"]) && SameAssigned(ClassId(left), ClassId(right));
    }

    private static string ClassId(NameValueCollection query)
    {
        string standard = query["classId"], legacy = query["clazzId"];
        return standard == null || legacy == null || standard == legacy ? standard ?? legacy : null;
    }

    private static bool SameAssigned(string left, string right) { return left == right && Assigned(left); }

    private static bool Assigned(string value)
    {
        return value != null && !Placeholder(value) && System.Text.RegularExpressions.Regex.IsMatch(value, @"\A[A-Za-z0-9_-]{1,100}\z");
    }

    private static bool Placeholder(string value)
    {
        return value == "0" || value == "-1" || string.Equals(value, "null", StringComparison.OrdinalIgnoreCase)
            || string.Equals(value, "undefined", StringComparison.OrdinalIgnoreCase);
    }

    internal static bool IsProvider(Uri uri)
    {
        if (uri == null || uri.Scheme != Uri.UriSchemeHttps || !uri.IsDefaultPort || uri.UserInfo.Length != 0) return false;
        string host = uri.IdnHost;
        return host == "chaoxing.com" || host.EndsWith(".chaoxing.com", StringComparison.Ordinal) ||
            host == "mooc.ucas.edu.cn" || host.EndsWith(".mooc.ucas.edu.cn", StringComparison.Ordinal) || host == "sep.ucas.ac.cn";
    }

    private static bool TryWorkUrl(string value, out Uri uri)
    {
        uri = null;
        return value != null && value.Length < 3000 && Uri.TryCreate(value, UriKind.Absolute, out uri) && IsWorkPage(uri);
    }

    internal static bool IsWorkPage(Uri uri)
    {
        if (!IsProvider(uri) || !System.Text.RegularExpressions.Regex.IsMatch(uri.AbsolutePath,
            @"/(?:work|homework)/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)/?$",
            System.Text.RegularExpressions.RegexOptions.IgnoreCase)) return false;
        var query = HttpUtility.ParseQueryString(uri.Query);
        for (int i = 4; i < Ids.Length; i++) if (!string.IsNullOrWhiteSpace(query[Ids[i]])) return true;
        return false;
    }

    internal static string ReceiptDocument(string source)
    {
        Uri work;
        if (!TryWorkUrl(source, out work)) return null;
        var query = HttpUtility.ParseQueryString(work.Query);
        var identity = new List<string>();
        foreach (string key in Ids)
        {
            if (key == "cpi" || query[key] == null) continue;
            if (!System.Text.RegularExpressions.Regex.IsMatch(query[key], @"\A[A-Za-z0-9_-]{1,100}\z")) return null;
            identity.Add(key + "=" + query[key]);
        }
        return work.GetLeftPart(UriPartial.Path) + "?" + string.Join("&", identity);
    }
}
