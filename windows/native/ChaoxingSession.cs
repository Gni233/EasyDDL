using System;
using System.Collections.Generic;
using System.Threading.Tasks;
using Microsoft.Web.WebView2.Core;

internal static class ChaoxingSession
{
    private static readonly string[] CampusHosts = { "mooc.ucas.edu.cn", "mooc.mooc.ucas.edu.cn", ChaoxingNavigation.UcasPassport };
    private static readonly string[] ChaoxingHosts = { "chaoxing.com", "i.chaoxing.com", "i.mooc.chaoxing.com", "passport2.chaoxing.com" };

    internal static async Task Remember(CoreWebView2 view, bool campus, Func<bool> enabled)
    {
        string[] hosts = campus ? CampusHosts : ChaoxingHosts;
        var allowed = new HashSet<string>(hosts, StringComparer.OrdinalIgnoreCase);
        CoreWebView2CookieManager manager = view.CookieManager;
        DateTime until = DateTime.UtcNow.AddDays(7);
        foreach (string host in hosts)
        {
            var cookies = await manager.GetCookiesAsync("https://" + host + "/");
            if (!enabled()) return;
            foreach (CoreWebView2Cookie cookie in cookies)
            {
                if (!cookie.IsSession || !allowed.Contains(cookie.Domain.TrimStart('.'))) continue;
                // Keep the provider's host, path, and cookie flags in the dedicated WebView profile.
                var persistent = manager.CopyCookie(cookie);
                persistent.Expires = until;
                manager.AddOrUpdateCookie(persistent);
            }
        }
    }
}
