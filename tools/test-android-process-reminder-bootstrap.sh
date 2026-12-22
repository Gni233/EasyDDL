#!/usr/bin/env bash
# Host regression for the application's actual cold-process entry point.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
source="${1:-$root/app/src/main/java/app/easyddl/android/EasyDdlApplication.java}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p android/{app,content/res} app/easyddl/android
cat >android/content/SharedPreferences.java <<'JAVA'
package android.content;
public interface SharedPreferences { interface OnSharedPreferenceChangeListener {} }
JAVA
cat >android/content/res/Configuration.java <<'JAVA'
package android.content.res;
public class Configuration {}
JAVA
cat >android/app/Application.java <<'JAVA'
package android.app;
import android.content.res.Configuration;
public class Application {
    public boolean created;
    public void onCreate() { created = true; }
    public void onConfigurationChanged(Configuration configuration) {}
}
JAVA
cat >app/easyddl/android/BackgroundDoubles.java <<'JAVA'
package app.easyddl.android;
import android.content.SharedPreferences;
class DeadlineWidget {
    static void requestRefresh(EasyDdlApplication app) {}
}
class InboxStore {
    static Runnable changed;
    static void subscribe(Runnable watcher) { changed = watcher; }
}
class HomeworkLearningJob {
    static int requests;
    static void request(EasyDdlApplication app) { requests++; }
}
class Preferences {
    Preferences(EasyDdlApplication app) {}
    SharedPreferences.OnSharedPreferenceChangeListener observeDeadlineRules(Runnable listener) {
        return new SharedPreferences.OnSharedPreferenceChangeListener() {};
    }
}
class Reminders {
    static int schedule;
    static int restore;
    static EasyDdlApplication app;
    static void schedule(EasyDdlApplication started) {
        if (!started.created || InboxStore.changed == null) throw new AssertionError("Application not initialized");
        schedule++;
        app = started;
    }
    static void restore(EasyDdlApplication started) { restore++; }
}
JAVA
cat >app/easyddl/android/ProcessReminderBootstrapTest.java <<'JAVA'
package app.easyddl.android;
import android.content.res.Configuration;
public class ProcessReminderBootstrapTest {
    static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        var first = new EasyDdlApplication();
        first.onCreate();
        check(Reminders.schedule == 1 && Reminders.app == first,
                "cold process without Activity must reconcile reminder alarms");
        check(Reminders.restore == 0 && HomeworkLearningJob.requests == 0,
                "cold reminder reconciliation must not take the broader source restoration path");

        first.onConfigurationChanged(new Configuration());
        InboxStore.changed.run();
        check(Reminders.schedule == 1, "warm callback must not repeat the new process-only alarm registration");
        check(HomeworkLearningJob.requests == 1, "existing inbox observer still works");

        // Recreate only the Android Application entry point, as for a service cold start.
        Reminders.schedule = 0;
        Reminders.app = null;
        InboxStore.changed = null;
        var restarted = new EasyDdlApplication();
        restarted.onCreate();
        check(Reminders.schedule == 1 && Reminders.app == restarted && Reminders.restore == 0,
                "a replacement process recovers its own local reminders without requiring an Activity");
        System.out.println("Android process reminder bootstrap host regression passed");
    }
}
JAVA
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
mapfile -t fixtures < <(find android app -name '*.java' | sort)
"${compiler[@]}" -source 17 -target 17 -d classes "$source" "${fixtures[@]}"
java -ea -cp classes app.easyddl.android.ProcessReminderBootstrapTest
