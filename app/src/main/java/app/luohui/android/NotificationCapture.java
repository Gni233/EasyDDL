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

public final class NotificationCapture extends NotificationListenerService {
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    @Override public void onNotificationPosted(StatusBarNotification posted) {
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
        long timestamp = posted.getPostTime();
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0 && messages[messages.length - 1] instanceof Bundle newest) {
            String message = text(newest.getCharSequence("text"));
            if (!message.isEmpty()) {
                long sentAt = newest.getLong("time", timestamp);
                record(source, origin, message, sentAt > 0 ? sentAt : timestamp);
                return;
            }
        }
        String body = text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (body.isEmpty()) body = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length == 1) body = text(lines[0]);
        }
        if (!body.isEmpty()) record(source, origin, body, timestamp);
    }

    private void record(Intake.Source source, String origin, String body, long timestamp) {
        writer.execute(() -> {
            if (!new Preferences(this).capturing()) return;
            try (InboxStore store = new InboxStore(this)) {
                store.capture(source, origin, body, timestamp, null, false);
            } catch (RuntimeException error) {
                Log.w("Luohui", "Could not save a notification: " + error.getClass().getSimpleName());
            }
        });
    }

    @Override public void onDestroy() {
        writer.shutdown();
        super.onDestroy();
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }
}
