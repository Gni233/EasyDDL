package app.luohui.android;

import app.luohui.core.Intake;

import android.app.Notification;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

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
        if (connected != this || !new Preferences(this).capturing()) return;
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification posted : active) capture(posted, true);
        } catch (RuntimeException unavailable) {
            Log.w("Luohui", "Active notifications unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification posted) {
        enqueue(() -> capture(posted, false));
    }

    private void capture(StatusBarNotification posted, boolean backlog) {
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
                record(source, origin, group, message, sentAt > 0 ? sentAt : timestamp);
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
        if (!body.isEmpty()) record(source, origin, group, body, timestamp);
    }

    private void record(Intake.Source source, String origin, String group, String body, long timestamp) {
        if (!new Preferences(this).capturing()) return;
        try (InboxStore store = new InboxStore(this)) {
            store.captureNotification(source, origin, group, body, timestamp);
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
