#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
python3 - "$work/ReminderReceiverCheck.java" <<'PY'
import sys
from pathlib import Path
import xml.etree.ElementTree as ET
ns = "{http://schemas.android.com/apk/res/android}"
manifest = ET.parse("app/src/main/AndroidManifest.xml").getroot()
assert any(p.get(ns+"name") == "android.permission.RECEIVE_BOOT_COMPLETED" for p in manifest.findall("uses-permission"))
receiver, = [r for r in manifest.findall("./application/receiver") if r.get(ns+"name") == ".Reminders"]
assert receiver.get(ns+"exported") == "false"
actions = {a.get(ns+"name") for a in receiver.findall("./intent-filter/action")}
assert actions == {"android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED"}

source = Path("app/src/main/java/app/easyddl/android/Reminders.java").read_text()
def between(start, end):
    i = source.index(start)
    return source[i:source.index(end, i)]
bodies = (between("    @Override public void onReceive(", "    static void restore(")
          + between("    private static void refreshSchedules(", "    private static void notifyDue(")
          + between("    private static void rescheduleAlarm(", "    static void postChange("))
Path(sys.argv[1]).write_text('''
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

class ReminderReceiverCheck {
    static class Intent {
        static final String ACTION_BOOT_COMPLETED="android.intent.action.BOOT_COMPLETED";
        static final String ACTION_MY_PACKAGE_REPLACED="android.intent.action.MY_PACKAGE_REPLACED";
        String action;
        Intent(String action){this.action=action;}
        Intent(Context c, Class<?> receiver){}
        String getAction(){return action;}
        Intent setAction(String action){this.action=action;return this;}
    }
    static class Context {
        Context app=this;
        final AlarmManager alarms=new AlarmManager();
        boolean allowed=true;
        boolean unavailable;
        Long next=System.currentTimeMillis()+90_000;
        int review, notifications;
        Context getApplicationContext(){return app;}
        <T> T getSystemService(Class<T> type){return type.cast(alarms);}
    }
    record PendingIntent(int id, String action) {
        static final int FLAG_UPDATE_CURRENT=1, FLAG_IMMUTABLE=2;
        static PendingIntent getBroadcast(Context app,int id,Intent intent,int flags) {
            if (app!=app.app || flags!=3) throw new AssertionError("unexpected PendingIntent context or flags");
            return new PendingIntent(id,intent.action);
        }
    }
    static class AlarmManager {
        static final int RTC_WAKEUP=0;
        Long at;
        int sets, cancels;
        PendingIntent last;
        void setAndAllowWhileIdle(int type,long when,PendingIntent pending) {
            if (type!=RTC_WAKEUP) throw new AssertionError("unexpected alarm type");
            at=when; last=pending; sets++;
        }
        void cancel(PendingIntent pending){at=null; last=pending; cancels++;}
    }
    record Rules(List<String> rules){}
    record ReminderSettings(Rules rules){}
    record Preferences(Context app) {
        ReminderSettings reminderSettings(){return new ReminderSettings(new Rules(List.of()));}
    }
    record InboxStore(Context app) implements AutoCloseable {
        Long nextReminderAt(long now,ReminderSettings settings,Object roster) throws IOException{return app.next;}
        public void close(){}
    }
    static class CourseChatGroups {static Object roster(Context c){throw new AssertionError("unconfigured roster used");}}
    static class HomeworkLearningJob {static void request(Context c){}}
    static class CourseSyncJob {static void schedule(Context c){}}
    static class WebFeedJob {static void schedule(Context c,boolean changed){}}
    static class Log {static void w(String tag,String msg){}}
    static class BroadcastReceiver {
        static class PendingResult {
            int finishes;
            void finish(){finishes++;}
        }
        PendingResult result;
        PendingResult goAsync(){return result=new PendingResult();}
        public void onReceive(Context context,Intent intent){}
    }
    static class Reminders extends BroadcastReceiver {
        static final String ALARM="app.easyddl.android.REMINDER";
        static final AtomicBoolean DEADLINE_REVIEW_REQUESTED=new AtomicBoolean();
        static final ArrayDeque<Runnable> queued=new ArrayDeque<>();
        static final java.util.concurrent.Executor SCHEDULER=queued::add;
        static void reviewKnownDeadlines(Context app){app.review++; if(app.unavailable) throw new IllegalStateException();}
        static void notifyDue(Context app) throws IOException{app.notifications++;}
        static boolean enabled(Context app){return app.allowed;}
''' + bodies + '''
    }
    static void check(String action, boolean allowed, boolean unavailable, boolean eligible) {
        var app=new Context();
        app.allowed=allowed;
        app.unavailable=unavailable;
        if (!eligible) app.next=null;
        var receiver=new Reminders();
        var shell=new Context(); shell.app=app;
        receiver.onReceive(shell,new Intent(action));
        if (receiver.result==null || receiver.result.finishes!=0 || app.alarms.last!=null || Reminders.queued.size()!=1)
            throw new AssertionError("Android completion must wait for queued work");
        Reminders.queued.remove().run();
        var alarm=app.alarms;
        if (receiver.result.finishes!=1 || app.review!=1 || app.notifications!=0 || shell.alarms.last!=null
                || !new PendingIntent(100,Reminders.ALARM).equals(alarm.last))
            throw new AssertionError("restore processed incorrectly: "+action);
        if (allowed && eligible) {
            if (!app.next.equals(alarm.at) || alarm.sets!=1 || alarm.cancels!=0) throw new AssertionError("failed to re-register");
        } else if (alarm.at!=null || alarm.sets!=0 || alarm.cancels!=1) throw new AssertionError("unexpected alarm");
    }

    public static void main(String[] args) {
        for (String action : new String[]{Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED}) {
            check(action,true,false,true);
            check(action,false,false,true);
            check(action,true,true,true);
            check(action,true,false,false);
        }
        var unrelated=new Reminders();
        unrelated.onReceive(new Context(),new Intent("other"));
        if (unrelated.result!=null || !Reminders.queued.isEmpty()) throw new AssertionError("unrelated event was scheduled");
        System.out.println("Boot and package replacement restore: async completion, alarm re-registration/cancel, and no immediate post passed");
    }
}
''')
PY
java "$work/ReminderReceiverCheck.java"
