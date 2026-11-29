package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.CourseProgress;
import app.luohui.core.NotificationReplay;

import android.app.Notification;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class NotificationCapture extends NotificationListenerService {
    private static final Object CONNECTION = new Object();
    private static final int MAX_REPLAY = 100;
    private static final Map<Intake.Source, String> pendingReplay = new EnumMap<>(Intake.Source.class);
    private static volatile NotificationCapture connected;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    private record Payload(Intake.Source source, String origin, String group, String text, long at,
                           CourseChatGroups.Observation conversation) {}

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        synchronized (CONNECTION) {
            connected = this;
            var pending = Map.copyOf(pendingReplay);
            pendingReplay.clear();
            enqueue(() -> {
                if (!pending.isEmpty()) replay(pending);
                captureActive();
            });
        }
        InboxStore.changed();
    }

    @Override public void onListenerDisconnected() {
        detach();
        super.onListenerDisconnected();
    }

    static boolean isConnected() { return connected != null; }

    static void refreshActive() {
        NotificationCapture listener = connected;
        if (listener != null) listener.enqueue(() -> listener.captureActive());
    }

    static void replayChanges(Map<Intake.Source, String> changed) {
        if (changed.isEmpty()) return;
        synchronized (CONNECTION) {
            var listener = connected;
            if (listener == null) pendingReplay.putAll(changed);
            else listener.enqueue(() -> listener.replay(changed));
        }
    }

    static boolean recheck(Intake.Source source, String scope, Runnable finished) {
        var listener = connected;
        if (listener == null) return false;
        return listener.enqueue(() -> {
            try { listener.replay(Map.of(source, scope)); }
            finally { finished.run(); }
        });
    }

    private void replay(Map<Intake.Source, String> changed) {
        if (connected != this || !new Preferences(this).capturing()) return;
        StatusBarNotification[] active;
        RankingMap ranking;
        try {
            active = getActiveNotifications();
            ranking = getCurrentRanking();
        } catch (RuntimeException unavailable) {
            active = null;
            ranking = null;
        }
        try { replayRetained(this, changed, active, ranking, () -> connected == this); }
        catch (RuntimeException unavailable) { Log.w("Luohui", "Could not recheck retained notifications."); }
    }

    static void replayRetained(Context context, Map<Intake.Source, String> expected, StatusBarNotification[] active,
                               RankingMap ranking, BooleanSupplier attached) {
        var preferences = new Preferences(context);
        if (!attached.getAsBoolean() || !preferences.capturing()) return;
        var rule = preferences.rule();
        var selected = new EnumMap<Intake.Source, String>(Intake.Source.class);
        expected.forEach((source, scope) -> {
            if (scope.equals(NotificationReplay.scope(rule, source))) selected.put(source, scope);
        });
        if (selected.isEmpty()) return;
        var retained = new EnumMap<Intake.Source, List<Payload>>(Intake.Source.class);
        var groups = new EnumMap<Intake.Source, List<CourseChatGroups.Observation>>(Intake.Source.class);
        if (active != null) for (var posted : active) {
            var source = source(posted);
            if (source == null || !selected.containsKey(source)) continue;
            var conversation = chatConversation(posted, ranking);
            if (conversation != null) groups.computeIfAbsent(source, ignored -> new ArrayList<>()).add(conversation);
            retained.computeIfAbsent(source, ignored -> new ArrayList<>()).addAll(payloads(posted, source, true, conversation));
        }
        if (attached.getAsBoolean()) {
            groups.forEach((source, observations) -> preferences.withNotificationScope(source, selected.get(source),
                    () -> CourseChatGroups.observe(context, source, observations)));
        }
        try (var store = new InboxStore(context)) {
            for (var entry : selected.entrySet()) {
                if (!attached.getAsBoolean()) return;
                var source = entry.getKey();
                var all = retained.getOrDefault(source, List.of());
                var batch = all.stream().sorted(Comparator.comparingLong(Payload::at).reversed()).limit(MAX_REPLAY)
                        .sorted(Comparator.comparingLong(Payload::at)).collect(java.util.stream.Collectors.toList());
                int[] saved = {0, 0};
                boolean[] partial = {all.size() > MAX_REPLAY};
                for (var payload : batch) {
                    if (!attached.getAsBoolean()) return;
                    if (!preferences.withNotificationScope(source, entry.getValue(), () -> {
                        saved[0]++;
                        try { if (save(store, payload)) saved[1]++; }
                        catch (RuntimeException unavailable) { partial[0] = true; }
                    })) break;
                }
                if (!attached.getAsBoolean()) return;
                var outcome = active == null ? NotificationReplay.Outcome.UNAVAILABLE : partial[0]
                        ? NotificationReplay.Outcome.PARTIAL : NotificationReplay.Outcome.CHECKED;
                preferences.withNotificationScope(source, entry.getValue(), () -> {
                    try {
                        NotificationReplay.remember(context.getFilesDir().toPath(), source, new NotificationReplay.Check(
                                entry.getValue(), System.currentTimeMillis(), outcome, new NotificationReplay.Count(saved[0], saved[1])));
                    } catch (java.io.IOException unavailable) {
                        Log.w("Luohui", "Could not save notification replay coverage.");
                    }
                });
            }
        }
        InboxStore.changed();
    }

    private void captureActive() {
        var preferences = new Preferences(this);
        if (connected != this || !preferences.capturing()) return;
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            var conversations = new LinkedHashMap<String, CourseChatGroups.Observation>();
            RankingMap ranking;
            try { ranking = getCurrentRanking(); } catch (RuntimeException unavailable) { ranking = null; }
            var groups = new EnumMap<Intake.Source, List<CourseChatGroups.Observation>>(Intake.Source.class);
            for (var posted : active) {
                var group = chatConversation(posted, ranking);
                if (group == null) continue;
                conversations.put(posted.getKey(), group);
                groups.computeIfAbsent(source(posted), ignored -> new ArrayList<>()).add(group);
            }
            groups.forEach((source, observed) -> CourseChatGroups.observe(this, source, observed));
            java.util.Arrays.sort(active, Comparator.comparingLong(StatusBarNotification::getPostTime));
            for (StatusBarNotification posted : active) capture(posted, true, conversations.get(posted.getKey()));
        } catch (RuntimeException unavailable) {
            Log.w("Luohui", "Active notifications unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification posted, RankingMap ranking) {
        enqueue(() -> {
            if (connected != this) return;
            var preferences = new Preferences(this);
            if (!preferences.capturing()) return;
            var conversation = chatConversation(posted, ranking);
            if (conversation != null) {
                CourseChatGroups.observe(this, source(posted), Collections.singletonList(conversation));
            }
            capture(posted, false, conversation);
        });
    }

    private void capture(StatusBarNotification posted, boolean backlog, CourseChatGroups.Observation courseConversation) {
        var source = source(posted);
        if (source == null) return;
        var preferences = new Preferences(this);
        if (!preferences.capturing() || !preferences.rule().usesSource(source)) return;
        for (var payload : payloads(posted, source, backlog, courseConversation)) record(payload);
    }

    private static Intake.Source source(StatusBarNotification posted) {
        return switch (posted.getPackageName()) {
            case "com.tencent.mobileqq", "com.tencent.tim" -> Intake.Source.QQ;
            case "com.tencent.mm" -> Intake.Source.WECHAT;
            case "com.chaoxing.mobile" -> Intake.Source.CHAOXING;
            default -> null;
        };
    }

    private static List<Payload> payloads(StatusBarNotification posted, Intake.Source source, boolean backlog,
                                          CourseChatGroups.Observation courseConversation) {
        Notification notification = posted.getNotification();
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || notification.extras == null) return List.of();
        Bundle extras = notification.extras;
        String conversation = text(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        String origin = conversation.isEmpty() ? text(extras.getCharSequence(Notification.EXTRA_TITLE)) : conversation;
        String group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) ? conversation : "";
        long timestamp = posted.getPostTime();
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            var read = new ArrayList<Payload>();
            for (int i = backlog ? 0 : messages.length - 1; i < messages.length; i++) {
                if (!(messages[i] instanceof Bundle entry)) continue;
                String message = text(entry.getCharSequence("text"));
                if (message.isEmpty()) continue;
                long sentAt = entry.getLong("time", timestamp);
                read.add(new Payload(source, origin, group, message, sentAt > 0 ? sentAt : timestamp, courseConversation));
            }
            if (!read.isEmpty()) return read;
        }
        String body = text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (body.isEmpty()) body = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length == 1) body = text(lines[0]);
        }
        return body.isEmpty() ? List.of() : List.of(new Payload(source, origin, group, body, timestamp, courseConversation));
    }

    private static CourseChatGroups.Observation chatConversation(StatusBarNotification posted, RankingMap ranking) {
        String app = posted.getPackageName();
        var source = source(posted);
        if (source != Intake.Source.QQ && source != Intake.Source.WECHAT) return null;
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
        return new CourseChatGroups.Observation(group, CourseProgress.hash(app + '\n' + posted.getUser() + '\n' + id));
    }

    private static boolean save(InboxStore store, Payload payload) {
        return store.captureNotification(payload.source, payload.origin, payload.group, payload.text, payload.at, payload.conversation).added();
    }

    private void record(Payload payload) {
        if (!new Preferences(this).capturing()) return;
        try (InboxStore store = new InboxStore(this)) {
            save(store, payload);
        } catch (RuntimeException error) {
            Log.w("Luohui", "Could not save a notification: " + error.getClass().getSimpleName());
        }
    }

    private boolean enqueue(Runnable event) {
        try {
            writer.execute(event);
            return true;
        } catch (RejectedExecutionException disconnected) {
            return false;
        }
    }

    @Override public void onDestroy() {
        detach();
        writer.shutdown();
        super.onDestroy();
    }

    private void detach() {
        synchronized (CONNECTION) {
            if (connected != this) return;
            connected = null;
        }
        InboxStore.changed();
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }
}
