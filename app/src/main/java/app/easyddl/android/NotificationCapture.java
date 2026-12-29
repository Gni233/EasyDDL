package app.easyddl.android;

import app.easyddl.core.Intake;
import app.easyddl.core.AppNotice;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.NotificationProfilePolicy;
import app.easyddl.core.SourceCoverage;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class NotificationCapture extends NotificationListenerService {
    private static final Object CONNECTION = new Object();
    private static final int ALL_RETAINED = Integer.MAX_VALUE;
    private static final Pattern FORWARDED_APPROVAL = Pattern.compile("(?im)^\\s*(?:[【\\[])?"
            + "(?:转发|合并转发|转述|引用|聊天记录|转寄|转载|forwarded|quoted)(?:[：:】\\]\\s]|$)");
    private static volatile NotificationCapture connected;
    private static NotificationReplay.NamedRequest namedRecovery;
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor();
    private final RetainedNotificationRetry<Intake.Source> activeRetry = new RetainedNotificationRetry<>(
            task -> writer.schedule(task, 1, TimeUnit.SECONDS), this::retryActive);

    private record Payload(Intake.Source source, String origin, String group, String text, long at,
                           CourseChatGroups.Observation conversation, boolean approvalEnvelope, boolean trustedMessageTime) {}

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        synchronized (CONNECTION) {
            if (writer.isShutdown()) return;
            if (connected != this) activeRetry.reset();
            connected = this;
            if (namedRecovery == null || namedRecovery.remaining(System.currentTimeMillis()) == 0) enqueue(this::captureAllActive);
        }
        InboxStore.changed();
    }

    @Override public void onListenerDisconnected() {
        detach();
        super.onListenerDisconnected();
    }

    static boolean isConnected() { return connected != null; }

    static boolean granted(Context context) {
        var listener = new ComponentName(context, NotificationCapture.class);
        if (Build.VERSION.SDK_INT >= 27) {
            return context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(listener);
        }
        String enabled = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        if (enabled != null) for (String component : enabled.split(":")) {
            if (listener.equals(ComponentName.unflattenFromString(component))) return true;
        }
        return false;
    }

    static void reconnect(Context context) {
        try { requestRebind(new ComponentName(context, NotificationCapture.class)); }
        catch (SecurityException revoked) { /* A revoked permission remains a local setup action. */ }
    }

    static void beginNamedRecovery(NotificationReplay.NamedRequest request) {
        synchronized (CONNECTION) { namedRecovery = request; }
    }

    static void endNamedRecovery(NotificationReplay.NamedRequest request) {
        synchronized (CONNECTION) {
            if (namedRecovery == request) namedRecovery = null;
        }
    }

    static void refreshActive() {
        var listener = connected;
        if (listener != null) listener.enqueue(listener::captureAllActive);
    }

    static void refreshActive(List<Intake.Source> sources) {
        NotificationCapture listener = connected;
        if (listener != null) listener.enqueue(() -> listener.captureActive(sources));
    }

    static void replayChanges(Context context, Map<Intake.Source, String> changed) {
        if (changed.isEmpty() || !new Preferences(context).capturing() || !granted(context)) return;
        synchronized (CONNECTION) {
            var listener = connected;
            if (listener != null) {
                listener.enqueue(() -> listener.replay(changed, NotificationReplay.MAX_MESSAGES_PER_SOURCE));
                return;
            }
        }
        reconnect(context);
    }

    static boolean recheck(Intake.Source source, String scope, Runnable finished) {
        var listener = connected;
        if (listener == null) return false;
        return listener.enqueue(() -> {
            try { listener.replay(Map.of(source, scope), NotificationReplay.MAX_MESSAGES_PER_SOURCE); }
            finally { finished.run(); }
        });
    }

    static CompletableFuture<NotificationReplay.Outcome> recheckAll(Context context, Map<Intake.Source, String> scopes,
                                                                    Map<String, AppNotice.Binding> applications) {
        var result = new CompletableFuture<NotificationReplay.Outcome>();
        if (!granted(context)) {
            result.complete(NotificationReplay.Outcome.UNAVAILABLE);
            return result;
        }
        var listener = connected;
        if (listener == null) {
            reconnect(context);
            result.complete(NotificationReplay.Outcome.UNAVAILABLE);
        } else if (!listener.enqueue(() -> {
            var outcome = NotificationReplay.Outcome.UNAVAILABLE;
            try { outcome = listener.recheckAll(scopes, applications); }
            catch (RuntimeException unavailable) { Log.w("EasyDdl", "Could not check the retained notification sources."); }
            finally { result.complete(outcome); }
        })) {
            result.complete(NotificationReplay.Outcome.UNAVAILABLE);
        }
        return result;
    }

    private NotificationReplay.Outcome recheckAll(Map<Intake.Source, String> scopes, Map<String, AppNotice.Binding> applications) {
        var preferences = new Preferences(this);
        if (connected != this || !preferences.capturing()) return NotificationReplay.Outcome.UNAVAILABLE;
        var active = getActiveNotifications();
        if (active == null) return NotificationReplay.Outcome.UNAVAILABLE;
        RankingMap ranking = null;
        try { if (!scopes.isEmpty()) ranking = getCurrentRanking(); }
        catch (RuntimeException unavailable) { /* The available notification bodies can still be read. */ }
        BooleanSupplier attached = () -> connected == this && preferences.capturing();
        var outcomes = new EnumMap<Intake.Source, NotificationReplay.Outcome>(Intake.Source.class);
        replayRetained(this, scopes, active, ranking, attached, NotificationReplay.MAX_MESSAGES_PER_SOURCE, outcomes);
        boolean appsChecked = replayAppNotices(this, preferences, applications, active, attached);
        if (!attached.getAsBoolean()) return NotificationReplay.Outcome.UNAVAILABLE;
        boolean complete = appsChecked && outcomes.size() == scopes.size()
                && outcomes.values().stream().allMatch(outcome -> outcome == NotificationReplay.Outcome.CHECKED);
        return complete ? NotificationReplay.Outcome.CHECKED : NotificationReplay.Outcome.PARTIAL;
    }

    static boolean recheckNamed(NotificationReplay.NamedRequest request, BooleanSupplier wanted,
                                Consumer<NotificationReplay.Check> finished) {
        var listener = connected;
        if (listener == null) return false;
        return listener.enqueue(() -> {
            NotificationReplay.Check result = null;
            try {
                var preferences = new Preferences(listener);
                var rule = preferences.rule();
                var apps = preferences.appNotices();
                if (!wanted.getAsBoolean() || !request.matches(rule, apps)) return;
                var named = request.named();
                RankingMap ranking = null;
                var active = listener.getActiveNotifications();
                if (named.chat() && active != null) {
                    try { ranking = listener.getCurrentRanking(); }
                    catch (RuntimeException unavailable) { /* Verified shortcut IDs can still be used. */ }
                }
                result = replayNamed(listener, named, rule, apps.get(named.identity()), active, ranking,
                        () -> connected == listener && wanted.getAsBoolean());
            } catch (RuntimeException unavailable) {
                Log.w("EasyDdl", "Could not recheck a named notification source.");
            } finally { finished.accept(result); }
        });
    }

    static NotificationReplay.Check replayNamed(Context context, SourceCoverage.Named named, Intake.Rule expected,
                                                  AppNotice.Binding binding, StatusBarNotification[] active,
                                                  RankingMap ranking, BooleanSupplier attached) {
        var preferences = new Preferences(context);
        var source = named.source();
        String scope = NotificationReplay.scope(expected, source);
        BooleanSupplier current = () -> attached.getAsBoolean() && preferences.capturing()
                && (named.chat() ? scope.equals(NotificationReplay.scope(preferences.rule(), source))
                        : binding.equals(preferences.appNotices().get(binding.identity()))
                                && expected.excludedKeywords().equals(preferences.rule().excludedKeywords()));
        if (active == null || named.key().isEmpty()
                || (named.chat() ? SourceCoverage.namedChatRoutes(expected, named).isEmpty()
                        : source != Intake.Source.APP || binding == null || !binding.identity().equals(named.identity())
                                || named.kind() != null && !binding.scope().kinds().contains(named.kind()))
                || !current.getAsBoolean()) return null;

        var retained = new LinkedHashSet<Payload>();
        var namedGroups = new LinkedHashSet<CourseChatGroups.Observation>();
        String group = named.chat() ? ChatGroups.key(named.identity()) : "";
        for (var posted : active) {
            if (!localProfile(posted)) continue;
            var actual = source(posted);
            if (named.chat() && actual == source) {
                var conversation = chatConversation(posted, ranking);
                if (conversation != null && localNamedIdentity(posted)
                        && (named.chatPlatform() || group.equals(ChatGroups.key(conversation.title())))) {
                    namedGroups.add(conversation);
                }
                for (var payload : payloads(posted, source, conversation)) {
                    if (named.chatPlatform() || group.equals(ChatGroups.key(payload.group))) retained.add(payload);
                }
            } else if (source == Intake.Source.APP && actual == null && named.identity().equals(posted.getPackageName())) {
                var messages = payloads(posted, source, null);
                if (named.kind() == null) observeAppNoticeBody(preferences, binding, posted, messages, current);
                retained.addAll(messages);
            }
        }
        if (!namedGroups.isEmpty() && !preferences.withNotificationScope(source, scope, () -> {
            if (attached.getAsBoolean()) NamedChatIdentities.observe(context, source, expected, namedGroups);
        })) return null;
        int limit = NotificationReplay.MAX_MESSAGES_PER_SOURCE;
        var recent = retained.stream().sorted(Comparator.comparingLong(Payload::at).reversed()).limit(limit)
                .sorted(Comparator.comparingLong(Payload::at)).collect(java.util.stream.Collectors.toList());
        int[] count = new int[2];
        var refs = new ArrayList<AgendaSelection.Ref>();
        boolean[] partial = {retained.size() > limit};
        try (var store = new InboxStore(context)) {
            for (var payload : recent) {
                if (!current.getAsBoolean()) { partial[0] = true; break; }
                Runnable save = () -> {
                    if (!attached.getAsBoolean() || !named.chat() && !expected.excludedKeywords().equals(preferences.rule().excludedKeywords())) {
                        partial[0] = true;
                        return;
                    }
                    count[0]++;
                    try {
                        InboxStore.Result result;
                        if (named.chat()) {
                            if (payload.conversation != null) CourseChatGroups.observe(context, source, List.of(payload.conversation));
                            result = store.captureNotification(source, payload.origin, payload.group, payload.text, payload.at,
                                    payload.conversation, named.kind(), named.chatPlatform(), payload.trustedMessageTime);
                        } else {
                            result = store.captureAppNotification(binding, payload.origin, payload.text, payload.at, named.kind(), payload.approvalEnvelope);
                        }
                        if (result.added()) count[1]++;
                        refs.addAll(result.refs());
                    } catch (RuntimeException unavailable) { partial[0] = true; }
                };
                boolean applied = named.chat() ? preferences.withNotificationScope(source, scope, save) : preferences.withAppNotice(binding, save);
                if (!applied) { partial[0] = true; break; }
            }
        }
        if (count[0] == 0 && !current.getAsBoolean()) return null;
        var outcome = partial[0] ? NotificationReplay.Outcome.PARTIAL : NotificationReplay.Outcome.CHECKED;
        var check = new NotificationReplay.Check(named.key(), System.currentTimeMillis(), outcome, new NotificationReplay.Count(count[0], count[1]), refs);
        if (named.kind() == null && current.getAsBoolean()) {
            if (named.chatPlatform()) {
                preferences.withNotificationScope(source, scope, () -> {
                    if (!current.getAsBoolean()) return;
                    try {
                        NotificationReplay.remember(context.getFilesDir().toPath(), source,
                                new NotificationReplay.Check(scope, check.at(), check.outcome(), check.count()));
                        InboxStore.changed();
                    } catch (java.io.IOException unavailable) {
                        Log.w("EasyDdl", "Could not save notification replay coverage.");
                    }
                });
            } else if (!named.chat()) {
                preferences.withAppNotice(binding, () -> {
                    if (!current.getAsBoolean()) return;
                    preferences.rememberAppNoticeCheck(preferences.appNoticeReview(binding, check.at()), check.count().readable(), !partial[0]);
                    InboxStore.changed();
                });
            }
        }
        return check;
    }

    private Map<Intake.Source, String> replay(Map<Intake.Source, String> scopes, int limit) {
        return replay(scopes, limit, () -> connected == this);
    }

    private Map<Intake.Source, String> replay(Map<Intake.Source, String> scopes, int limit, BooleanSupplier attached) {
        if (scopes.isEmpty() || !attached.getAsBoolean() || !new Preferences(this).capturing()) return Map.of();
        StatusBarNotification[] active;
        RankingMap ranking = null;
        try {
            active = getActiveNotifications();
        } catch (RuntimeException unavailable) {
            active = null;
        }
        if (active != null) {
            try { ranking = getCurrentRanking(); }
            catch (RuntimeException unavailable) { /* The available notification bodies can still be read. */ }
        }
        try { return replayRetained(this, scopes, active, ranking, attached, limit); }
        catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not recheck retained notifications.");
            return Map.of();
        }
    }

    static void replayRetained(Context context, Map<Intake.Source, String> expected, StatusBarNotification[] active,
                               RankingMap ranking, BooleanSupplier attached) {
        replayRetained(context, expected, active, ranking, attached, NotificationReplay.MAX_MESSAGES_PER_SOURCE);
    }

    private static Map<Intake.Source, String> replayRetained(Context context, Map<Intake.Source, String> expected, StatusBarNotification[] active,
                                                             RankingMap ranking, BooleanSupplier attached, int limit) {
        return replayRetained(context, expected, active, ranking, attached, limit, null);
    }

    private static Map<Intake.Source, String> replayRetained(Context context, Map<Intake.Source, String> expected, StatusBarNotification[] active,
                                                             RankingMap ranking, BooleanSupplier attached, int limit,
                                                             Map<Intake.Source, NotificationReplay.Outcome> outcomes) {
        var preferences = new Preferences(context);
        if (!attached.getAsBoolean() || !preferences.capturing()) return Map.of();
        var rule = preferences.rule();
        var selected = new EnumMap<Intake.Source, String>(Intake.Source.class);
        expected.forEach((source, scope) -> {
            if (scope.equals(NotificationReplay.scope(rule, source))) selected.put(source, scope);
        });
        if (selected.isEmpty()) return Map.of();
        var retained = new EnumMap<Intake.Source, Set<Payload>>(Intake.Source.class);
        var groups = new EnumMap<Intake.Source, Set<CourseChatGroups.Observation>>(Intake.Source.class);
        var namedGroups = new EnumMap<Intake.Source, Set<CourseChatGroups.Observation>>(Intake.Source.class);
        if (active != null) for (var posted : active) {
            if (!localProfile(posted)) continue;
            var source = source(posted);
            if (source == null || !selected.containsKey(source)) continue;
            var conversation = chatConversation(posted, ranking);
            if (conversation != null) {
                groups.computeIfAbsent(source, ignored -> new LinkedHashSet<>()).add(conversation);
                if (localNamedIdentity(posted)) namedGroups.computeIfAbsent(source, ignored -> new LinkedHashSet<>()).add(conversation);
            }
            retained.computeIfAbsent(source, ignored -> new LinkedHashSet<>()).addAll(payloads(posted, source, conversation));
        }
        if (attached.getAsBoolean()) {
            groups.forEach((source, observations) -> preferences.withNotificationScope(source, selected.get(source),
                    () -> CourseChatGroups.observe(context, source, List.copyOf(observations))));
            namedGroups.forEach((source, observations) -> preferences.withNotificationScope(source, selected.get(source), () -> {
                if (attached.getAsBoolean()) NamedChatIdentities.observe(context, source, rule, observations);
            }));
        }
        var batch = new ArrayList<Payload>();
        var counts = new EnumMap<Intake.Source, int[]>(Intake.Source.class);
        var partial = EnumSet.noneOf(Intake.Source.class);
        for (var source : selected.keySet()) {
            counts.put(source, new int[2]);
            var all = retained.getOrDefault(source, Set.of());
            if (all.size() <= limit) batch.addAll(all);
            else {
                partial.add(source);
                all.stream().sorted(Comparator.comparingLong(Payload::at).reversed()).limit(limit).forEach(batch::add);
            }
        }
        batch.sort(Comparator.comparingLong(Payload::at));
        var empty = new EnumMap<Intake.Source, String>(Intake.Source.class);
        try (var store = new InboxStore(context)) {
            for (var payload : batch) {
                if (!attached.getAsBoolean()) return Map.of();
                var source = payload.source;
                var count = counts.get(source);
                preferences.withNotificationScope(source, selected.get(source), () -> {
                    count[0]++;
                    try { if (save(store, payload)) count[1]++; }
                    catch (RuntimeException unavailable) { partial.add(source); }
                });
            }
            for (var entry : selected.entrySet()) {
                if (!attached.getAsBoolean()) return Map.of();
                var source = entry.getKey();
                var count = counts.get(source);
                var outcome = active == null ? NotificationReplay.Outcome.UNAVAILABLE : partial.contains(source)
                        ? NotificationReplay.Outcome.PARTIAL : NotificationReplay.Outcome.CHECKED;
                preferences.withNotificationScope(source, entry.getValue(), () -> {
                    if (count[0] == 0) empty.put(source, entry.getValue());
                    try {
                        NotificationReplay.remember(context.getFilesDir().toPath(), source, new NotificationReplay.Check(
                                entry.getValue(), System.currentTimeMillis(), outcome, new NotificationReplay.Count(count[0], count[1])));
                        if (outcomes != null) outcomes.put(source, outcome);
                    } catch (java.io.IOException unavailable) {
                        Log.w("EasyDdl", "Could not save notification replay coverage.");
                    }
                });
            }
        }
        InboxStore.changed();
        return empty;
    }

    private void captureActive(List<Intake.Source> sources) {
        long connection = activeRetry.connection();
        BooleanSupplier attached = () -> connected == this && activeRetry.current(connection);
        if (!attached.getAsBoolean()) return;
        var rule = new Preferences(this).rule();
        var scopes = new EnumMap<Intake.Source, String>(Intake.Source.class);
        for (var source : sources) {
            String scope = NotificationReplay.scope(rule, source);
            if (!scope.isEmpty()) scopes.put(source, scope);
        }
        var empty = replay(scopes, ALL_RETAINED, attached);
        // Android may populate individual apps' active notifications shortly after binding.
        activeRetry.update(connection, sources, empty);
    }

    private void retryActive(long connection, Map<Intake.Source, String> scopes) {
        replay(scopes, ALL_RETAINED, () -> connected == this && activeRetry.current(connection));
    }

    private void captureAllActive() {
        captureActive(NotificationReplay.SOURCES);
        var preferences = new Preferences(this);
        if (connected != this || !preferences.capturing() || preferences.appNotices().isEmpty()) return;
        try {
            replayAppNotices(this, getActiveNotifications(), () -> connected == this);
        } catch (RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not recheck application notifications.");
        }
    }

    static void replayAppNotices(Context context, StatusBarNotification[] active, BooleanSupplier attached) {
        var preferences = new Preferences(context);
        if (active == null || !attached.getAsBoolean() || !preferences.capturing()) return;
        replayAppNotices(context, preferences, preferences.appNotices(), active, attached);
    }

    private static boolean replayAppNotices(Context context, Preferences preferences, Map<String, AppNotice.Binding> approved,
                                            StatusBarNotification[] active, BooleanSupplier attached) {
        if (approved.isEmpty()) return true;
        var byApp = new java.util.LinkedHashMap<AppNotice.Binding, Set<Payload>>();
        for (var posted : active) {
            if (!localProfile(posted) || source(posted) != null) continue;
            var binding = approved.get(posted.getPackageName());
            if (binding == null) continue;
            var messages = payloads(posted, Intake.Source.APP, null);
            observeAppNoticeBody(preferences, binding, posted, messages, attached);
            byApp.computeIfAbsent(binding, ignored -> new LinkedHashSet<>()).addAll(messages);
        }
        boolean checked = true;
        for (var binding : approved.values()) {
            if (!attached.getAsBoolean()) return false;
            var review = preferences.appNoticeReview(binding, System.currentTimeMillis());
            var retained = byApp.getOrDefault(binding, Set.of());
            var recent = retained.stream().sorted(Comparator.comparingLong(Payload::at).reversed())
                    .limit(NotificationReplay.MAX_MESSAGES_PER_SOURCE).sorted(Comparator.comparingLong(Payload::at))
                    .collect(java.util.stream.Collectors.toList());
            boolean complete = saveAppNotices(context, preferences, binding, recent, attached) && retained.size() <= recent.size();
            if (!attached.getAsBoolean()) return false;
            preferences.rememberAppNoticeCheck(review, recent.size(), complete);
            checked &= complete;
        }
        InboxStore.changed();
        return checked && preferences.appNotices().entrySet().containsAll(approved.entrySet());
    }

    @Override public void onNotificationPosted(StatusBarNotification posted, RankingMap ranking) {
        if (localProfile(posted)) enqueue(() -> capturePosted(this, posted, ranking, () -> connected == this));
    }

    static void capturePosted(Context context, StatusBarNotification posted, RankingMap ranking, BooleanSupplier attached) {
        if (!localProfile(posted) || !attached.getAsBoolean()) return;
        var source = source(posted);
        var preferences = new Preferences(context);
        if (!preferences.capturing()) return;
        if (source == null) {
            var binding = preferences.appNotices().get(posted.getPackageName());
            if (binding != null) {
                var messages = payloads(posted, Intake.Source.APP, null);
                observeAppNoticeBody(preferences, binding, posted, messages, attached);
                saveAppNotices(context, preferences, binding, messages, attached);
            }
            return;
        }
        var conversation = chatConversation(posted, ranking);
        if (conversation != null) CourseChatGroups.observe(context, source, Collections.singletonList(conversation));
        var rule = preferences.rule();
        var scope = NotificationReplay.scope(rule, source);
        if (scope.isEmpty()) return;
        if (conversation != null && localNamedIdentity(posted)) {
            preferences.withNotificationScope(source, scope, () -> {
                if (attached.getAsBoolean()) NamedChatIdentities.observe(context, source, rule, List.of(conversation));
            });
        }
        var messages = payloads(posted, source, conversation);
        if ((posted.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) == 0) {
            preferences.withNotificationScope(source, scope, () -> {
                if (attached.getAsBoolean() && preferences.recordNotificationBody(source, scope, posted.getPostTime(), !messages.isEmpty())) {
                    InboxStore.changed();
                }
            });
        }
        if (messages.isEmpty()) return;
        try (var store = new InboxStore(context)) {
            for (var payload : messages) {
                if (!attached.getAsBoolean()) return;
                boolean current = preferences.withNotificationScope(source, scope, () -> {
                    try { save(store, payload); }
                    catch (RuntimeException error) {
                        preferences.recordNotificationSaveFailure();
                        Log.w("EasyDdl", "Could not save a notification: " + error.getClass().getSimpleName());
                    }
                });
                if (!current) return;
            }
        }
    }

    private static void observeAppNoticeBody(Preferences preferences, AppNotice.Binding binding, StatusBarNotification posted,
                                             List<Payload> messages, BooleanSupplier attached) {
        if ((posted.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        preferences.withAppNotice(binding, () -> {
            if (attached.getAsBoolean() && preferences.recordAppNoticeBody(binding, posted.getPostTime(), !messages.isEmpty())) {
                InboxStore.changed();
            }
        });
    }

    private static boolean saveAppNotices(Context context, Preferences preferences, AppNotice.Binding binding, List<Payload> messages,
                                          BooleanSupplier attached) {
        if (messages.isEmpty()) return true;
        boolean[] saved = {true};
        try (var store = new InboxStore(context)) {
            for (var payload : messages) {
                if (!attached.getAsBoolean()) return false;
                boolean current = preferences.withAppNotice(binding, () -> {
                    try { store.captureAppNotification(binding, payload.origin, payload.text, payload.at, null, payload.approvalEnvelope); }
                    catch (RuntimeException error) {
                        saved[0] = false;
                        preferences.recordNotificationSaveFailure();
                        Log.w("EasyDdl", "Could not save an application notification.");
                    }
                });
                if (!current) return false;
            }
        }
        return saved[0];
    }

    private static Intake.Source source(StatusBarNotification posted) {
        return builtInSource(posted.getPackageName());
    }

    static Intake.Source builtInSource(String packageName) {
        return switch (packageName) {
            case "com.tencent.mobileqq", "com.tencent.tim" -> Intake.Source.QQ;
            case "com.tencent.mm" -> Intake.Source.WECHAT;
            case "com.chaoxing.mobile" -> Intake.Source.CHAOXING;
            default -> null;
        };
    }

    private static List<Payload> payloads(StatusBarNotification posted, Intake.Source source,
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
            var read = new LinkedHashSet<Payload>();
            int first = Math.max(0, messages.length - Notification.MessagingStyle.MAXIMUM_RETAINED_MESSAGES);
            for (int i = first; i < messages.length; i++) {
                if (!(messages[i] instanceof Bundle entry)) continue;
                String message = text(entry.getCharSequence("text"));
                if (message.isEmpty()) continue;
                long sentAt = entry.getLong("time");
                boolean trustedTime = sentAt > 0 && sentAt <= timestamp;
                if (!trustedTime) {
                    // A repost's time only stands in for the newest message.
                    if (i != messages.length - 1) continue;
                    sentAt = timestamp;
                }
                read.add(new Payload(source, origin, group, message, sentAt, courseConversation, false, trustedTime));
            }
            if (!read.isEmpty()) {
                return read.stream().sorted(Comparator.comparingLong(Payload::at)).collect(java.util.stream.Collectors.toList());
            }
        }
        String body = text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (body.isEmpty()) body = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length == 1) body = text(lines[0]);
        }
        if (body.isEmpty()) return List.of();
        boolean directChild = notification.getGroup() == null && notification.getSortKey() == null
                && (!posted.isGroup() || posted.getOverrideGroupKey() != null);
        boolean approvalEnvelope = source == Intake.Source.APP && directChild && conversation.isEmpty()
                && (Build.VERSION.SDK_INT < 29 || posted.getPackageName().equals(posted.getOpPkg()))
                && !extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
                && !Notification.CATEGORY_MESSAGE.equals(notification.category)
                && !Notification.MessagingStyle.class.getName().equals(extras.getString(Notification.EXTRA_TEMPLATE))
                && !extras.containsKey(Notification.EXTRA_MESSAGES) && !extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)
                && !extras.containsKey(Notification.EXTRA_TEXT_LINES)
                && !FORWARDED_APPROVAL.matcher(origin).find() && !FORWARDED_APPROVAL.matcher(body).find()
                && !FORWARDED_APPROVAL.matcher(text(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))).find()
                && !FORWARDED_APPROVAL.matcher(text(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))).find();
        return List.of(new Payload(source, origin, group, body, timestamp, courseConversation, approvalEnvelope, false));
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

    private static boolean localProfile(StatusBarNotification posted) {
        return posted != null && NotificationProfilePolicy.local(android.os.Process.myUserHandle(), posted.getUser());
    }

    private static boolean localNamedIdentity(StatusBarNotification posted) {
        return localProfile(posted)
                && (Build.VERSION.SDK_INT < 29 || posted.getPackageName().equals(posted.getOpPkg()));
    }

    private static boolean save(InboxStore store, Payload payload) {
        return store.captureNotification(payload.source, payload.origin, payload.group, payload.text, payload.at,
                payload.conversation, null, false, payload.trustedMessageTime).added();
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
        writer.shutdown();
        detach();
        super.onDestroy();
    }

    private void detach() {
        synchronized (CONNECTION) {
            if (connected != this) return;
            connected = null;
            activeRetry.reset();
        }
        InboxStore.changed();
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }
}
