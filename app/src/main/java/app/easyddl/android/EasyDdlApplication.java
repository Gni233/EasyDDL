package app.easyddl.android;

import android.app.Application;
import android.content.SharedPreferences;
import android.content.res.Configuration;

public final class EasyDdlApplication extends Application {
    // SharedPreferences holds its listeners weakly. Keep this one for the process lifetime.
    private SharedPreferences.OnSharedPreferenceChangeListener deadlineRules;

    @Override public void onCreate() {
        super.onCreate();
        Runnable changed = () -> DeadlineWidget.requestRefresh(this);
        InboxStore.subscribe(() -> {
            changed.run();
            HomeworkLearningJob.request(this);
        });
        deadlineRules = new Preferences(this).observeDeadlineRules(changed);
        // A service can recreate the process without an activity or boot broadcast.
        // Recheck local reminder alarms, not capture, network feeds, or model work.
        Reminders.schedule(this);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        DeadlineWidget.requestRefresh(this);
    }
}
