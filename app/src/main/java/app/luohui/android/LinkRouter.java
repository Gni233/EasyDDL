package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.CourseLinks;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.Locale;

final class LinkRouter {
    private LinkRouter() {}

    static boolean open(Context context, String link) {
        if (CourseLinks.coursePage(link)) {
            context.startActivity(new Intent(context, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, link));
            return true;
        }
        return external(context, link);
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

    static String actionLabel(InboxStore.Entry entry) {
        if (entry.kind() != Intake.Kind.HOMEWORK) return entry.kind().action;
        if (CourseLinks.assignmentKey(entry.link()) != null) return "作业详情与提交";
        Uri uri = Uri.parse(entry.link());
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        boolean chaoxing = host.equals("chaoxing.com") || host.endsWith(".chaoxing.com");
        if (chaoxing && (path.contains("work") || path.contains("assignment"))) return entry.kind().action;
        if (chaoxing && (path.isEmpty() || path.equals("/"))) return "打开学习通首页";
        return "打开作业原链接";
    }
}
