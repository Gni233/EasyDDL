package app.easyddl.android;

import app.easyddl.core.ItemActions;
import app.easyddl.core.Intake;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Reminders extends BroadcastReceiver {
    static final String OPEN_ENTRY = "entry_id";
    private static final String ALARM = "app.easyddl.android.REMINDER";
    private static final String CHANNEL = "reminders";
    private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm", Locale.SIMPLIFIED_CHINESE);
    private static final ExecutorService SCHEDULER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean ALARM_UPDATE_QUEUED = new AtomicBoolean();
    private static final AtomicBoolean DEADLINE_REVIEW_REQUESTED = new AtomicBoolean();

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean alarm = ALARM.equals(action);
        boolean clockChanged = Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
        if (!alarm && !clockChanged && !Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        Context app = context.getApplicationContext();
        PendingResult pending = goAsync();
        SCHEDULER.execute(() -> {
            try {
                // The clock can change reminder-rule weekdays without changing the stored deadline.
                // Replan alarms only; a time change is not a request for course/feed network sync.
                if (clockChanged) rescheduleAlarm(app);
                else refreshSchedules(app, alarm);
            } finally {
                pending.finish();
            }
        });
    }

    static void restore(Context context) {
        Context app = context.getApplicationContext();
        SCHEDULER.execute(() -> refreshSchedules(app, false));
    }

    static void schedule(Context context) {
        Context app = context.getApplicationContext();
        if (!ALARM_UPDATE_QUEUED.compareAndSet(false, true)) return;
        SCHEDULER.execute(() -> {
            ALARM_UPDATE_QUEUED.set(false);
            if (DEADLINE_REVIEW_REQUESTED.getAndSet(false)) reviewKnownDeadlines(app);
            rescheduleAlarm(app);
        });
    }

    static void deadlineEvidenceChanged(Context context) {
        DEADLINE_REVIEW_REQUESTED.set(true);
        schedule(context);
        HomeworkLearningJob.request(context);
    }

    private static void reviewKnownDeadlines(Context context) {
        var preferences = new Preferences(context);
        var previous = preferences.homeworkPatterns();
        var synced = preferences.syncedCutoffLabels();
        if (previous.cutoffLabels().isEmpty() && synced.isEmpty()) return;
        try (var inbox = new InboxStore(context)) {
            var reviewed = previous.reviewDeadlines(inbox.deadlineCorpus(), synced);
            if (!preferences.replaceHomeworkPatterns(previous, reviewed)) {
                deadlineEvidenceChanged(context);
            } else if (!previous.timing().equals(reviewed.timing())) {
                InboxStore.changed();
            }
        } catch (Exception unavailable) {
            Log.w("EasyDdl", "Deadline rule review failed: " + unavailable.getClass().getSimpleName());
        }
    }

    private static void refreshSchedules(Context context, boolean alarm) {
        try {
            boolean evidenceChanged = DEADLINE_REVIEW_REQUESTED.getAndSet(false);
            if (evidenceChanged || !alarm) reviewKnownDeadlines(context);
            if (alarm) notifyDue(context);
            else {
                HomeworkLearningJob.request(context);
                CourseSyncJob.schedule(context);
                WebFeedJob.schedule(context, false);
            }
        } catch (RuntimeException | IOException failure) {
            Log.w("EasyDdl", "Background scheduling failed: " + failure.getClass().getSimpleName());
        } finally {
            rescheduleAlarm(context);
        }
    }

    private static void notifyDue(Context context) throws IOException {
        var preferences = new Preferences(context);
        var settings = preferences.reminderSettings();
        if (!enabled(context)) return;
        var roster = settings.rules().rules().isEmpty() ? null : CourseChatGroups.roster(context);
        long now = System.currentTimeMillis();
        try (InboxStore store = new InboxStore(context)) {
            for (var reminder : store.dueReminders(now, settings, roster)) {
                if (!settings.equals(preferences.reminderSettings())) break;
                var entry = reminder.entry();
                String title = entry.title();
                if (!settings.rules().rules().isEmpty()) {
                    var day = Instant.ofEpochMilli(reminder.deadline()).atZone(ZoneId.systemDefault()).toLocalDate();
                    title = settings.rules().apply(store.itemFacts(entry, roster, day)).title();
                }
                String heading = entry.kind() == Intake.Kind.SCHEDULE ? "日程即将开始" : entry.kind() == Intake.Kind.OTHER ? "事项时间将至" : "即将截止";
                if (!post(context, entry, title, heading, reminder.deadline(), false)) continue;
                boolean recorded = false;
                try {
                    recorded = settings.equals(preferences.reminderSettings()) && store.markReminded(reminder, settings, roster);
                } finally {
                    if (!recorded) context.getSystemService(NotificationManager.class).cancel("due:" + entry.id(), 1);
                }
            }
        }
    }

    private static void rescheduleAlarm(Context context) {
        try {
            var settings = new Preferences(context).reminderSettings();
            Long at = null;
            long now = System.currentTimeMillis();
            if (enabled(context)) {
                var roster = settings.rules().rules().isEmpty() ? null : CourseChatGroups.roster(context);
                try (InboxStore store = new InboxStore(context)) { at = store.nextReminderAt(now, settings, roster); }
            }
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            PendingIntent pending = PendingIntent.getBroadcast(context, 100, new Intent(context, Reminders.class).setAction(ALARM),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (at == null) alarms.cancel(pending);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Math.max(now + 1_000L, at), pending);
        } catch (RuntimeException | IOException failure) {
            Log.w("EasyDdl", "Reminder scheduling failed: " + failure.getClass().getSimpleName());
        }
    }

    static void postChange(Context context, InboxStore.Entry entry) {
        if (!entry.done() && enabled(context)) post(context, entry, entry.title(), ItemActions.changeHeading(entry.kind(), entry.general().status()), entry.due(), true);
    }

    static void dismiss(Context context, long id) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.cancel("due:" + id, 1);
        notifications.cancel("change:" + id, 1);
    }

    static void dismissDeadline(Context context, long id) {
        context.getSystemService(NotificationManager.class).cancel("due:" + id, 1);
    }

    enum NotificationState { ALLOWED, PERMISSION_DENIED, APP_DISABLED, CHANNEL_DISABLED }

    static NotificationState notificationState(Context context) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return NotificationState.PERMISSION_DENIED;
        }
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        if (!notifications.areNotificationsEnabled()) return NotificationState.APP_DISABLED;
        if (Build.VERSION.SDK_INT >= 26) {
            var channel = notifications.getNotificationChannel(CHANNEL);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                return NotificationState.CHANNEL_DISABLED;
            }
        }
        return NotificationState.ALLOWED;
    }

    static boolean enabled(Context context) {
        return notificationState(context) == NotificationState.ALLOWED;
    }

    static Intent notificationSettings(Context context) {
        if (Build.VERSION.SDK_INT >= 26 && notificationState(context) == NotificationState.CHANNEL_DISABLED) {
            return new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL);
        }
        return new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
    }

    static String date(long timestamp) {
        return DISPLAY_DATE.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()));
    }

    private static boolean post(Context context, InboxStore.Entry entry, String title, String heading, Long deadline, boolean change) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "事项提醒", NotificationManager.IMPORTANCE_DEFAULT));
        Intent target = new Intent(context, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(OPEN_ENTRY, entry.id());
        PendingIntent content = PendingIntent.getActivity(context, Long.hashCode(entry.id()), target,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body = title + (deadline == null ? "" : " · " + date(deadline));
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
