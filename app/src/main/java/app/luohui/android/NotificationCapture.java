package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.CourseProgress;

import android.app.Notification;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class NotificationCapture extends NotificationListenerService {
    private static volatile NotificationCapture connected;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        connected = this;
        refreshActive();
        InboxStore.changed();
    }

    @Override public void onListenerDisconnected() {
        if (connected == this) {
            connected = null;
            InboxStore.changed();
        }
        super.onListenerDisconnected();
    }

    static boolean isConnected() { return connected != null; }

    static void refreshActive() {
        NotificationCapture listener = connected;
        if (listener != null) listener.enqueue(() -> listener.captureActive());
    }

    private void captureActive() {
        var preferences = new Preferences(this);
        if (connected != this || !preferences.capturing()) return;
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            var conversations = new LinkedHashMap<String, QqCourseGroups.Observation>();
            if (preferences.rule().currentQqCourses()) {
                var ranking = getCurrentRanking();
                for (var posted : active) {
                    var group = courseConversation(posted, ranking);
                    if (group != null) conversations.put(posted.getKey(), group);
                }
                QqCourseGroups.observe(this, new ArrayList<>(conversations.values()));
            }
            for (StatusBarNotification posted : active) capture(posted, true, conversations.get(posted.getKey()));
        } catch (RuntimeException unavailable) {
            Log.w("Luohui", "Active notifications unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification posted, RankingMap ranking) {
        enqueue(() -> {
            if (connected != this) return;
            var preferences = new Preferences(this);
            var conversation = preferences.capturing() && preferences.rule().currentQqCourses() ? courseConversation(posted, ranking) : null;
            if (conversation != null) QqCourseGroups.observe(this, Collections.singletonList(conversation));
            capture(posted, false, conversation);
        });
    }

    private void capture(StatusBarNotification posted, boolean backlog, QqCourseGroups.Observation courseConversation) {
        Intake.Source source = switch (posted.getPackageName()) {
            case "com.tencent.mobileqq", "com.tencent.tim" -> Intake.Source.QQ;
            case "com.tencent.mm" -> Intake.Source.WECHAT;
            case "com.chaoxing.mobile" -> Intake.Source.CHAOXING;
            default -> null;
        };
        if (source == null) return;
        Preferences preferences = new Preferences(this);
        if (!preferences.capturing() || !preferences.rule().sources().contains(source)) return;

        Notification notification = posted.getNotification();
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || notification.extras == null) return;
        Bundle extras = notification.extras;
        String conversation = text(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        String origin = conversation.isEmpty() ? text(extras.getCharSequence(Notification.EXTRA_TITLE)) : conversation;
        String group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) ? conversation : "";
        long timestamp = posted.getPostTime();
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            boolean seen = false;
            for (int i = backlog ? 0 : messages.length - 1; i < messages.length; i++) {
                if (!(messages[i] instanceof Bundle entry)) continue;
                String message = text(entry.getCharSequence("text"));
                if (message.isEmpty()) continue;
                long sentAt = entry.getLong("time", timestamp);
                record(source, origin, group, message, sentAt > 0 ? sentAt : timestamp, courseConversation);
                seen = true;
            }
            if (seen) return;
        }
        String body = text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (body.isEmpty()) body = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length == 1) body = text(lines[0]);
        }
        if (!body.isEmpty()) record(source, origin, group, body, timestamp, courseConversation);
    }

    private static QqCourseGroups.Observation courseConversation(StatusBarNotification posted, RankingMap ranking) {
        String app = posted.getPackageName();
        if (!app.equals("com.tencent.mobileqq") && !app.equals("com.tencent.tim")) return null;
        Notification notification = posted.getNotification();
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || notification.extras == null
                || !notification.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) return null;
        String group = text(notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (group.isEmpty()) return null;
        String id = notification.getShortcutId();
        if ((id == null || id.trim().isEmpty()) && Build.VERSION.SDK_INT >= 30 && ranking != null) {
            var entry = new Ranking();
            if (ranking.getRanking(posted.getKey(), entry) && entry.getChannel() != null) id = entry.getChannel().getConversationId();
        }
        if (id == null || id.trim().isEmpty()) return null;
        return new QqCourseGroups.Observation(group, CourseProgress.hash(app + '\n' + posted.getUser() + '\n' + id));
    }

    private void record(Intake.Source source, String origin, String group, String body, long timestamp, QqCourseGroups.Observation conversation) {
        if (!new Preferences(this).capturing()) return;
        try (InboxStore store = new InboxStore(this)) {
            store.captureNotification(source, origin, group, body, timestamp, conversation);
        } catch (RuntimeException error) {
            Log.w("Luohui", "Could not save a notification: " + error.getClass().getSimpleName());
        }
    }

    private void enqueue(Runnable event) {
        try { writer.execute(event); }
        catch (RejectedExecutionException disconnected) { }
    }

    @Override public void onDestroy() {
        if (connected == this) {
            connected = null;
            InboxStore.changed();
        }
        writer.shutdown();
        super.onDestroy();
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }
}
