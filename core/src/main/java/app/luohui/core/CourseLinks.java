package app.luohui.core;

import java.net.URI;
import java.util.ArrayList;
import java.util.Locale;

public final class CourseLinks {
    public static final String CHAOXING = "https://i.chaoxing.com/";
    public static final String UCAS = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
    public static final String UCAS_CATALOG = "https://mooc.ucas.edu.cn/courselist/mycourse";

    public enum Provider {
        CHAOXING("学习通", CourseLinks.CHAOXING, CourseLinks.CHAOXING),
        UCAS("国科大在线", CourseLinks.UCAS, UCAS_CATALOG);

        public final String label;
        public final String login;
        public final String catalog;

        Provider(String label, String login, String catalog) {
            this.label = label;
            this.login = login;
            this.catalog = catalog;
        }

        public boolean accepts(String address) {
            URI url = https(address);
            if (url == null || !coursePage(address)) return false;
            String host = url.getHost().toLowerCase(Locale.ROOT);
            boolean campus = host.equals("sep.ucas.ac.cn") || host.endsWith(".ucas.edu.cn");
            return (this == UCAS) == campus;
        }
    }

    private CourseLinks() {}

    public static boolean coursePage(String address) {
        URI url = https(address);
        if (url == null) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return host.equals("chaoxing.com") || host.endsWith(".chaoxing.com") || host.equals("mooc.ucas.edu.cn")
                || host.equals("mooc.mooc.ucas.edu.cn") || host.equals("sep.ucas.ac.cn");
    }

    public static boolean authenticationPage(String address) {
        URI url = https(address);
        if (url == null || !coursePage(address)) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        String path = url.getPath().toLowerCase(Locale.ROOT);
        return host.equals("sep.ucas.ac.cn") || host.matches("^(?:passport[0-9]*|sso|cas)\\..*")
                || path.matches(".*(?:login|signin|passport|captcha).*");
    }

    public static boolean studyPage(String address) {
        return coursePage(address) && !authenticationPage(address);
    }

    public static boolean assignmentList(String address) {
        URI url = https(address);
        return url != null && studyPage(address) && url.getPath().toLowerCase(Locale.ROOT)
                .matches(".*?/(?:work|homework)/(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./].*)?");
    }

    public static boolean catalogPage(String address) {
        URI url = https(address);
        return url != null && studyPage(address) && url.getPath().toLowerCase(Locale.ROOT)
                .matches(".*/courselist/(?:mycourse|courselist)(?:[./].*)?");
    }

    public static String secureCourseTarget(String address) {
        if (coursePage(address)) return address;
        if (address != null && address.regionMatches(true, 0, "http://", 0, 7)) {
            String secure = "https://" + address.substring(7);
            if (coursePage(secure)) return secure;
        }
        return null;
    }

    public static String assignmentKey(String address) {
        URI url = https(address);
        if (url == null || !coursePage(address) || url.getRawQuery() == null
                || !url.getPath().toLowerCase(Locale.ROOT).matches(".*?/(?:work|homework)/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)/?")) return null;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        var values = new ArrayList<String>();
        boolean identified = false;
        for (String field : url.getRawQuery().split("&")) {
            int separator = field.indexOf('=');
            if (separator == -1) continue;
            String name = field.substring(0, separator).toLowerCase(Locale.ROOT);
            String value = field.substring(separator + 1);
            if (!value.matches("[a-zA-Z0-9_-]{1,100}")) continue;
            if (name.matches("workid|answerid|workanswerid|workrelationid|homeworkid")) identified = true;
            else if (!name.matches("courseid|clazzid|classid")) continue;
            values.add(name + '=' + value);
        }
        if (!identified || host.startsWith("passport") || host.startsWith("sso.") || host.startsWith("cas.")) return null;
        values.sort(String::compareTo);
        return host + '|' + String.join("&", values);
    }

    private static URI https(String value) {
        if (value == null || value.length() > 4096) return null;
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443) ? uri : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
