package app.luohui.android;

import android.content.Context;
import android.content.Intent;
import app.luohui.core.Intake;

import java.util.LinkedHashMap;
import java.util.List;

final class InstalledNotificationApps {
    record App(String packageName, String label) {}

    private InstalledNotificationApps() {}

    static List<App> matching(Context context, String requested) {
        var manager = context.getPackageManager();
        var launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var name = Intake.normalize(requested);
        var matches = new LinkedHashMap<String, App>();
        for (var activity : manager.queryIntentActivities(launch, 0)) {
            if (activity.activityInfo == null) continue;
            var info = activity.activityInfo.applicationInfo;
            if (info == null || info.packageName.equals(context.getPackageName())
                    || NotificationCapture.builtInSource(info.packageName) != null) continue;
            String label = info.loadLabel(manager).toString().strip();
            if (!label.isEmpty() && (Intake.normalize(label).equals(name) || info.packageName.equals(name))) {
                matches.putIfAbsent(info.packageName, new App(info.packageName, label));
            }
        }
        var exact = matches.get(name);
        return exact == null ? List.copyOf(matches.values()) : List.of(exact);
    }
}
