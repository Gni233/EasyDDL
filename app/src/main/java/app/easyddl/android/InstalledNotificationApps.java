package app.easyddl.android;

import android.content.Context;
import android.content.Intent;
import app.easyddl.core.Intake;

import java.util.LinkedHashMap;
import java.util.List;

final class InstalledNotificationApps {
    record App(String packageName, String label) {}

    private InstalledNotificationApps() {}

    static List<App> matching(Context context, String requested) {
        return matching(catalog(context), requested);
    }

    static List<App> catalog(Context context) {
        var manager = context.getPackageManager();
        var launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var catalog = new LinkedHashMap<String, App>();
        for (var activity : manager.queryIntentActivities(launch, 0)) {
            if (activity.activityInfo == null) continue;
            var info = activity.activityInfo.applicationInfo;
            if (info == null || info.packageName.equals(context.getPackageName())
                    || NotificationCapture.builtInSource(info.packageName) != null) continue;
            String label = info.loadLabel(manager).toString().strip();
            if (!label.isEmpty()) catalog.putIfAbsent(info.packageName, new App(info.packageName, label));
        }
        return List.copyOf(catalog.values());
    }

    static List<App> matching(List<App> catalog, String requested) {
        var name = Intake.normalize(requested);
        for (var app : catalog) if (app.packageName().equals(name)) return List.of(app);
        return catalog.stream().filter(app -> Intake.normalize(app.label()).equals(name)).collect(java.util.stream.Collectors.toList());
    }
}
