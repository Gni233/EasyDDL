package app.luohui.core;

import java.net.URI;
import java.util.ArrayList;
import java.util.Locale;

public final class CourseLinks {
    public static final String CHAOXING = "https://i.chaoxing.com/";
    public static final String UCAS = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";

    private CourseLinks() {}

    public static boolean coursePage(String address) {
        URI url = https(address);
        if (url == null) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return host.equals("chaoxing.com") || host.endsWith(".chaoxing.com") || host.equals("mooc.ucas.edu.cn")
                || host.equals("mooc.mooc.ucas.edu.cn") || host.equals("sep.ucas.ac.cn");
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
