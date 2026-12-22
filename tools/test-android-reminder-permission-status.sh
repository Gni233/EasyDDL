#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
python3 - "$work/ReminderPermissionStatusTest.java" <<'PY'
from pathlib import Path
import sys

source = Path("app/src/main/java/app/easyddl/android/MainActivity.java").read_text()
i = source.index("    @Override public void onRequestPermissionsResult(")
method = source[i:source.index("    private void openLink(", i)]
Path(sys.argv[1]).write_text('''
class ActivityStub {
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {}
}

class ReminderPermissionStatusTest extends ActivityStub {
    static final int REMINDER_PERMISSION=7;
    static final class Reminders {
        enum NotificationState { ALLOWED, PERMISSION_DENIED, APP_DISABLED, CHANNEL_DISABLED }
        static NotificationState notificationState(ReminderPermissionStatusTest self) { return self.state; }
        static void schedule(ReminderPermissionStatusTest self) { self.schedules++; }
    }
    Reminders.NotificationState state;
    boolean settingsOpen;
    int schedules, redraws;
    String message = "";
    void toast(String value) { message = value; }
    void render(boolean keepPosition) {
        if (!keepPosition) throw new AssertionError("settings scroll position lost");
        redraws++;
    }

''' + method + '''
    void check(Reminders.NotificationState now, int[] result, String expected, boolean inSettings) {
        state = now;
        settingsOpen = inSettings;
        schedules = redraws = 0;
        message = "";
        onRequestPermissionsResult(REMINDER_PERMISSION, new String[]{"post"}, result);
        if (!message.contains(expected) || schedules != 1 || redraws != (inSettings ? 1 : 0))
            throw new AssertionError(now + ": " + message + ", schedules=" + schedules + ", redraws=" + redraws);
    }

    public static void main(String[] args) {
        var self = new ReminderPermissionStatusTest();
        self.onRequestPermissionsResult(99, new String[0], new int[0]);
        if (self.schedules != 0 || self.redraws != 0 || !self.message.isEmpty())
            throw new AssertionError("other permissions were affected");
        self.check(Reminders.NotificationState.ALLOWED, new int[]{0}, "已开启", true);
        self.check(Reminders.NotificationState.CHANNEL_DISABLED, new int[]{0}, "频道已关闭", true);
        self.check(Reminders.NotificationState.APP_DISABLED, new int[]{0}, "系统已关闭", false);
        self.check(Reminders.NotificationState.PERMISSION_DENIED, new int[]{-1}, "未开启", true);
        self.check(Reminders.NotificationState.ALLOWED, new int[0], "已开启", false);
        System.out.println("Android reminder permission callback: effective state, reschedule, and isolated request passed");
    }
}
''')
PY
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${compiler[@]}" -source 17 -target 17 -d "$work" "$work/ReminderPermissionStatusTest.java"
java -cp "$work" ReminderPermissionStatusTest
