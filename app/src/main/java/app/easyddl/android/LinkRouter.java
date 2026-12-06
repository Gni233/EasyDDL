package app.easyddl.android;

import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.AgendaSelection;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;


final class LinkRouter {
    static final int COURSE_WORK = 23;
    static final int COURSE_RECOVERY = 24;

    private LinkRouter() {}

    static boolean open(Activity context, String link) {
        if (CourseLinks.coursePage(link)) {
            var intent = new Intent(context, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, link);
            if (CourseLinks.assignmentKey(link) == null) context.startActivity(intent);
            else context.startActivityForResult(intent, COURSE_WORK);
            return true;
        }
        return external(context, link);
    }

    static void connect(Context context, CourseLinks.Provider provider) {
        if (!provider.active()) return;
        context.startActivity(new Intent(context, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, provider.login)
                .putExtra(CoursePageActivity.CONNECT, provider.name()));
    }

    static void connectForNotice(Activity activity, CourseBackfill.Target target, AgendaSelection.Ref ref, long now) {
        var provider = target.provider();
        if (!provider.active()) return;
        activity.startActivity(new Intent(activity, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, provider.login)
                .putExtra(CoursePageActivity.CONNECT, provider.name())
                .putExtra(CoursePageActivity.NOTICE, new AgendaSelection.Opened(ref, now).encode())
                .putExtra(CoursePageActivity.NOTICE_CLASS, target.course()));
    }

    static void recoverCourse(Activity activity, CourseLinks.Provider provider) {
        if (!provider.active()) return;
        String scope = CourseProgress.scope(new Preferences(activity).rule(), provider);
        activity.startActivityForResult(new Intent(activity, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, provider.login)
                .putExtra(CoursePageActivity.CONNECT, provider.name()).putExtra(CoursePageActivity.RECOVERY_SCOPE, scope), COURSE_RECOVERY);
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
