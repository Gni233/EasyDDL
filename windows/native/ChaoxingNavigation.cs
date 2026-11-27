using System;
using System.Web;

internal static class ChaoxingNavigation
{
    internal const string UcasCourses = "https://mooc.ucas.edu.cn/courselist/mycourse";

    internal static string SecureTarget(string address)
    {
        Uri uri;
        if (!Uri.TryCreate(address, UriKind.Absolute, out uri) || !uri.IsDefaultPort || uri.UserInfo.Length != 0 ||
            uri.IdnHost.Length == 0 || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)) return null;

        var target = new UriBuilder(uri);
        bool changed = false;
        if (uri.Scheme == Uri.UriSchemeHttp)
        {
            target.Scheme = Uri.UriSchemeHttps;
            target.Port = -1;
            if (uri.IdnHost == "ecourse.ucas.ac.cn") target.Host = "mooc.ucas.edu.cn";
            changed = true;
        }

        if (target.Host == "passport2.chaoxing.com" && uri.AbsolutePath == "/login")
        {
            var query = HttpUtility.ParseQueryString(uri.Query);
            if (query["fid"] == "35014" && string.IsNullOrWhiteSpace(query["refer"]))
            {
                // The campus QR page otherwise supplies an HTTP personal-space address as its return destination.
                query["refer"] = UcasCourses;
                target.Query = query.ToString();
                changed = true;
            }
        }
        return changed ? target.Uri.AbsoluteUri : null;
    }
}
