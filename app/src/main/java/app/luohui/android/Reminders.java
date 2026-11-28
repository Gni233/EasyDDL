package app.luohui.android;

import app.luohui.core.ItemActions;
import app.luohui.core.Intake;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class Reminders extends BroadcastReceiver {
    static final String OPEN_ENTRY = "entry_id";
    private static final String ALARM = "app.luohui.android.REMINDER";
    private static final String CHANNEL = "reminders";
    private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm", Locale.SIMPLIFIED_CHINESE);

    @Override public void onReceive(Context context, Intent intent) {
        if (ALARM.equals(intent.getAction())) {
            long now = System.currentTimeMillis();
            int hours = new Preferences(context).rule().reminderHours();
            if (hours > 0 && enabled(context)) {
                try (InboxStore store = new InboxStore(context)) {
                    for (InboxStore.Entry entry : store.pendingReminders(now)) {
                        if (entry.due() - hours * InboxStore.HOUR > now) break;
                        if (post(context, entry, entry.kind() == Intake.Kind.OTHER ? "事项时间将至" : "即将截止", false)) {
                            store.markReminded(entry.id(), entry.due());
                        }
                    }
                }
            }
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            WebFeedJob.schedule(context, false);
        }
        schedule(context);
    }

    static synchronized void schedule(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent pending = PendingIntent.getBroadcast(context, 100, new Intent(context, Reminders.class).setAction(ALARM),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(pending);
        int hours = new Preferences(context).rule().reminderHours();
        if (hours == 0 || !enabled(context)) return;
        long now = System.currentTimeMillis();
        try (InboxStore store = new InboxStore(context)) {
            var reminders = store.pendingReminders(now);
            if (!reminders.isEmpty()) {
                long trigger = Math.max(now + 1_000L, reminders.get(0).due() - hours * InboxStore.HOUR);
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pending);
            }
        }
    }

    static void postChange(Context context, InboxStore.Entry entry) {
        if (!entry.done() && enabled(context)) post(context, entry, ItemActions.changeHeading(entry.general().status()), true);
    }

    static void dismiss(Context context, long id) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.cancel("due:" + id, 1);
        notifications.cancel("change:" + id, 1);
    }

    static boolean enabled(Context context) {
        return context.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    static String date(long timestamp) {
        return DISPLAY_DATE.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()));
    }

    private static boolean post(Context context, InboxStore.Entry entry, String heading, boolean change) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "事项提醒", NotificationManager.IMPORTANCE_DEFAULT));
        Intent target = new Intent(context, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(OPEN_ENTRY, entry.id());
        PendingIntent content = PendingIntent.getActivity(context, Long.hashCode(entry.id()), target,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body = entry.title() + (entry.due() == null ? "" : " · " + date(entry.due()));
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_reminder).setContentTitle(heading).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setAutoCancel(true)
                .setContentIntent(content).setVisibility(Notification.VISIBILITY_PRIVATE).build();
        try {
            notifications.notify((change ? "change:" : "due:") + entry.id(), 1, notification);
            return true;
        } catch (SecurityException denied) {
            return false;
        }
    }
}
