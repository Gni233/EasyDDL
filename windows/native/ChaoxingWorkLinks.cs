using System;
using System.Collections.Generic;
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
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("Luohui.CourseWorkLinks.v1");
    private static readonly string[] Ids = { "courseId", "clazzId", "classId", "cpi", "workId", "answerId", "workAnswerId", "workRelationId", "homeworkId" };
    private readonly string path;
    private readonly string listPath;
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();

    internal ChaoxingWorkLinks(string directory)
    {
        path = Path.Combine(directory, "course-work-links.dpapi");
        listPath = Path.Combine(directory, "course-work-lists.dpapi");
    }

    internal string Resolve(string url)
    {
        Uri uri;
        if (!TryWorkUrl(url, out uri)) return null;
        string signed;
        if (Read(path).TryGetValue(url, out signed) && SameWork(url, signed)) return signed;
        // A platform task URL requires the signed address published by its work list.
        return uri.AbsolutePath.EndsWith("/task", StringComparison.OrdinalIgnoreCase) ? null : url;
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
}
