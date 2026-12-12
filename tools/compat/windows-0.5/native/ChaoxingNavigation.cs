using System;
using System.Web;

internal static class ChaoxingNavigation
{
    internal const string UcasCourses = "https://mooc.ucas.edu.cn/courselist/mycourse";
    internal const string UcasPassport = "passport.mooc.ucas.edu.cn";

    internal static string SecureTarget(string address)
    {
        Uri uri;
        if (!Uri.TryCreate(address, UriKind.Absolute, out uri) || !uri.IsDefaultPort || uri.UserInfo.Length != 0 ||
            uri.IdnHost.Length == 0 || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)) return null;

        var target = new UriBuilder(uri);
        bool changed = false;
        if (uri.Scheme == Uri.UriSchemeHttp || uri.IdnHost == "ecourse.ucas.ac.cn")
        {
            target.Scheme = Uri.UriSchemeHttps;
            target.Port = -1;
            if (uri.IdnHost == "ecourse.ucas.ac.cn") target.Host = "mooc.ucas.edu.cn";
            changed = true;
        }

        if ((target.Host == "passport2.chaoxing.com" || target.Host == UcasPassport) && uri.AbsolutePath == "/login")
        {
            var query = HttpUtility.ParseQueryString(uri.Query);
            if (query["fid"] == "35014")
            {
                string refer = query["refer"];
                Uri redirect;
                bool campusReturn = Uri.TryCreate(refer, UriKind.Absolute, out redirect) && IsCampusCourseOrigin(redirect);
                if (string.IsNullOrWhiteSpace(refer) || campusReturn)
                {
                    if (target.Host != UcasPassport)
                    {
                        target.Host = UcasPassport;
                        changed = true;
                    }
                    // Use the campus cookie domain and keep a course-specific return supplied by the provider.
                    string courseReturn = campusReturn ? SecureTarget(redirect.AbsoluteUri) ?? redirect.AbsoluteUri : UcasCourses;
                    if (refer != courseReturn)
                    {
                        query["refer"] = courseReturn;
                        target.Query = query.ToString();
                        changed = true;
                    }
                }
            }
        }
        return changed ? target.Uri.AbsoluteUri : null;
    }

    private static bool IsCampusCourseOrigin(Uri uri)
    {
        return uri.IsDefaultPort && uri.UserInfo.Length == 0 && (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps) &&
            (uri.IdnHost == "mooc.ucas.edu.cn" || uri.IdnHost == "mooc.mooc.ucas.edu.cn" || uri.IdnHost == "ecourse.ucas.ac.cn");
    }
}
