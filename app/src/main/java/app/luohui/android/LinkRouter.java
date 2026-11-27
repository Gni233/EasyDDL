package app.luohui.android;

import app.luohui.core.CourseLinks;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;


final class LinkRouter {
    private LinkRouter() {}

    static boolean open(Context context, String link) {
        if (CourseLinks.coursePage(link)) {
            context.startActivity(new Intent(context, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, link));
            return true;
        }
        return external(context, link);
    }

    static void connect(Context context, CourseLinks.Provider provider) {
        context.startActivity(new Intent(context, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, provider.login)
                .putExtra(CoursePageActivity.CONNECT, provider.name()));
    }

    static boolean external(Context context, String link) {
        if (link == null) return false;
        Uri target = Uri.parse(link);
        if (!"https".equalsIgnoreCase(target.getScheme()) || target.getHost() == null || target.getUserInfo() != null) {
            return false;
        }
        // Android resolves verified App Links to the applicable app and ordinary HTTPS links to a browser.
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, target).addCategory(Intent.CATEGORY_BROWSABLE));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

}
