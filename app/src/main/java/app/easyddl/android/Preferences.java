package app.easyddl.android;

import app.easyddl.core.Intake;
import app.easyddl.core.AppNotice;
import app.easyddl.core.AppAgenda;
import app.easyddl.core.AgendaItemQuery;
import app.easyddl.core.AgendaHabits;
import app.easyddl.core.AgendaQuery;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.FeedReader;
import app.easyddl.core.FeedRefresh;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.HomeworkTiming;
import app.easyddl.core.ModelRules;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.PendingWebsites;
import app.easyddl.core.PublicWebSync;
import app.easyddl.core.PendingWebAddress;
import app.easyddl.core.IntakeConnections;
import app.easyddl.core.ItemRules;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.InstructionMemory;
import app.easyddl.core.SavedAgendaQuery;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.SyncRules;
import app.easyddl.core.SyncState;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

final class Preferences {
    private static final Object WEB_SETTINGS = new Object();
    private static final Object HOMEWORK_PATTERNS = new Object();
    private final SharedPreferences store;
    record RuleEdit(Intake.Rule before, Intake.Rule after) {}
    record ReminderSettings(int defaultMinutes, ItemRules rules) {}
    /** One coalesced settings transition, persisted with the settings it describes. */
    record ReminderPlanChange(String token, long at, ReminderSettings before, ReminderSettings after) {}
    private static final String REMINDER_PLAN_CHANGE = "reminderPlanChange";

    Preferences(Context context) {
        // Use the existing file so upgrades keep the user's intake settings.
        store = context.getSharedPreferences("subscriptions", Context.MODE_PRIVATE);
    }

    /** Reuses the existing one-time key so upgrades never replay the old notification explanation. */
    boolean onboardingCompleted() { return store.getBoolean("notificationIntroShown", false); }

    boolean markOnboardingCompleted() {
        return store.edit().putBoolean("notificationIntroShown", true).commit();
    }

    boolean widgetRecommendationHandled() { return store.getBoolean("widgetRecommendationHandled", false); }

    void markWidgetRecommendationHandled() {
        store.edit().putBoolean("widgetRecommendationHandled", true).apply();
    }

    /** Safe resumable step for the four-point guide; written synchronously for process kills. */
    String onboardingStep() {
        return store.getString("onboardingStep", "");
    }

    boolean setOnboardingStep(String step) {
        return store.edit().putString("onboardingStep", step == null ? "" : step).commit();
    }

    /** Keeps the unfinished guide resumable even after the first homework creates the inbox. */
    boolean onboardingInProgress() {
        return store.getBoolean("onboardingInProgress", false);
    }

    boolean setOnboardingInProgress(boolean inProgress) {
        return store.edit().putBoolean("onboardingInProgress", inProgress).commit();
    }

    Intake.Rule rule() {
        synchronized (WEB_SETTINGS) {
            var sources = fromMask(Intake.Source.class, store.getInt("sources", -1));
            sources.retainAll(Intake.Source.standard());
            return new Intake.Rule(sources,
                    fromMask(Intake.Kind.class, store.getInt("kinds", -1)), reminderHours(),
                    store.getBoolean("notifyChanges", true), Intake.keywords(store.getString("keywords", "")),
                    ModelRules.decodeScopes(store.getString("sourceScopes", "")), ModelRules.decodeGroups(store.getString("chatGroups", "")),
                    ModelRules.decodeWebScopes(store.getString("webScopes", "")),
                    new LinkedHashSet<>(FeedReader.addresses(store.getString("verifiedWebsites", ""))),
                    store.getBoolean("currentQqCourses", false), Intake.keywords(store.getString("excludedKeywords", "")),
                    Intake.keywords(store.getString("topicKeywords", "")), ModelRules.decodeChatAdditions(store.getString("chatAdditions", "")),
                    ModelRules.decodeWebsiteNames(store.getString("websiteNames", "")),
                    IntakeConnections.decodeCourseProviders(store.getString("courseProviders", "")), store.getBoolean("requireAllKeywords", false));
        }
    }

    int reminderHours() { return store.getInt("reminderHours", 24); }

    ItemRules itemRules() { return ItemRules.stored(store.getString("itemRules", "")); }

    SharedPreferences.OnSharedPreferenceChangeListener observeDeadlineRules(Runnable changed) {
        SharedPreferences.OnSharedPreferenceChangeListener listener = (preferences, key) -> {
            if (key == null || key.equals("itemRules") || key.equals("homeworkPatterns") || key.equals("syncedCutoffLabels")) {
                changed.run();
            }
        };
        store.registerOnSharedPreferenceChangeListener(listener);
        return listener;
    }

    ReminderSettings reminderSettings() {
        synchronized (WEB_SETTINGS) {
            return new ReminderSettings(reminderHours() * 60, itemRules());
        }
    }

    ReminderPlanChange pendingReminderPlanChange() {
        synchronized (WEB_SETTINGS) {
            String saved = store.getString(REMINDER_PLAN_CHANGE, "");
            if (saved.isEmpty()) return null;
            try {
                var json = new JSONObject(saved);
                return new ReminderPlanChange(json.getString("token"), json.getLong("at"),
                        new ReminderSettings(json.getInt("beforeMinutes"), ItemRules.stored(json.getString("beforeRules"))),
                        new ReminderSettings(json.getInt("afterMinutes"), ItemRules.stored(json.getString("afterRules"))));
            } catch (org.json.JSONException invalid) {
                throw new IllegalStateException("Invalid reminder plan transition", invalid);
            }
        }
    }

    /** Called under the settings lock: no database work or notification delivery here. */
    private boolean stageReminderPlanChange(SharedPreferences.Editor editor, ReminderSettings after) {
        var before = reminderSettings();
        if (before.equals(after)) return false;
        var pending = pendingReminderPlanChange();
        if (pending != null) before = pending.before();
        if (before.equals(after)) {
            editor.remove(REMINDER_PLAN_CHANGE);
            return true;
        }
        try {
            var json = new JSONObject();
            json.put("token", java.util.UUID.randomUUID().toString());
            json.put("at", System.currentTimeMillis());
            json.put("beforeMinutes", before.defaultMinutes());
            json.put("beforeRules", before.rules().json().toString());
            json.put("afterMinutes", after.defaultMinutes());
            json.put("afterRules", after.rules().json().toString());
            editor.putString(REMINDER_PLAN_CHANGE, json.toString());
            return true;
        } catch (Exception unavailable) {
            throw new IllegalStateException("Cannot stage reminder plan transition", unavailable);
        }
    }

    void acknowledgeReminderPlanChange(ReminderPlanChange change) throws IOException {
        synchronized (WEB_SETTINGS) {
            var current = pendingReminderPlanChange();
            if (current != null && current.token().equals(change.token())
                    && !store.edit().remove(REMINDER_PLAN_CHANGE).commit()) {
                throw new IOException("Cannot acknowledge reminder plan transition");
            }
        }
    }

    boolean includesWeb() { return (store.getInt("sources", -1) & (1 << Intake.Source.IMPORT.ordinal())) != 0; }

    @FunctionalInterface
    interface SettingsAction<T, E extends Exception> { T call() throws E; }

    <T, E extends Exception> T withSyncSettings(SettingsAction<T, E> action) throws E {
        synchronized (WEB_SETTINGS) { return action.call(); }
    }

    String syncAgendaReceipt() { return store.getString("syncAgendaReceipt", ""); }

    private Set<String> rememberedPublicWebsites() {
        return PublicWebSync.decodeRemembered(store.getString("rememberedPublicWebsites", ""));
    }

    SyncRules syncRules() {
        return SyncRules.capture(rule(), itemRules(), webFeeds(), pendingWebsites(), rememberedPublicWebsites());
    }

    void applySyncSettings(SyncState state, String agendaReceipt) throws Exception {
        var updates = state.rules();
        var localRule = rule();
        var feeds = webFeeds();
        var waiting = pendingWebsites();
        var remembered = rememberedPublicWebsites();
        var nextRule = updates == null ? localRule : updates.restoreIntake(localRule);
        var nextItems = updates == null ? itemRules() : updates.items();
        var websites = PublicWebSync.restore(state.publicWebsites(), nextRule, feeds, waiting, remembered);
        boolean settingsChanged = !websites.rule().equals(localRule) || !nextItems.equals(itemRules())
                || !websites.feeds().equals(feeds) || !websites.pending().equals(waiting) || !websites.remembered().equals(remembered);
        boolean newLabels = !state.cutoffLabels().equals(syncedCutoffLabels());
        if (!settingsChanged && !newLabels && agendaReceipt.isEmpty()) return;
        var editor = settingsChanged ? ruleEditor(websites.rule(), false, websites.feeds(), websites.pending())
                .putString("itemRules", nextItems.json().toString())
                .putString("rememberedPublicWebsites", PublicWebSync.encodeRemembered(websites.remembered())) : store.edit();
        if (newLabels) editor.putString("syncedCutoffLabels", HomeworkTiming.encodeLabels(state.cutoffLabels()).toString());
        if (!agendaReceipt.isEmpty()) {
            editor.putString("instructionMemory", state.restoreMemory(instructionMemory()).encoded())
                    .putString("syncAgendaReceipt", agendaReceipt);
        }
        stageReminderPlanChange(editor, new ReminderSettings(websites.rule().reminderHours() * 60, nextItems));
        if (!editor.commit()) {
            throw new IllegalStateException("无法保存同步的汇入设置。");
        }
    }

    Set<HomeworkTiming.Label> syncedCutoffLabels() {
        String saved = store.getString("syncedCutoffLabels", "");
        if (saved.isEmpty()) return Set.of();
        try { return HomeworkTiming.decodeLabels(new org.json.JSONArray(saved)); }
        catch (org.json.JSONException | IllegalArgumentException invalid) { return Set.of(); }
    }

    private void saveRule(Intake.Rule rule, boolean startCapture, List<String> feeds, List<PendingWebsites.Pending> waiting, boolean durable) {
        var edit = ruleEditor(rule, startCapture, feeds, waiting);
        boolean reminderChanged = stageReminderPlanChange(edit, new ReminderSettings(rule.reminderHours() * 60, itemRules()));
        if (!durable && !reminderChanged) edit.apply();
        else if (!edit.commit()) throw new IllegalStateException("无法保存汇入设置，请重试。");
    }

    private SharedPreferences.Editor ruleEditor(Intake.Rule rule, boolean startCapture, List<String> feeds, List<PendingWebsites.Pending> waiting) {
        rule = rule.keepWebScopes(feeds);
        var edit = store.edit().putInt("sources", mask(rule.sources())).putInt("kinds", mask(rule.kinds()))
                .putInt("reminderHours", rule.reminderHours()).putBoolean("notifyChanges", rule.notifyChanges())
                .putString("keywords", String.join("\n", rule.keywords()))
                .putBoolean("requireAllKeywords", rule.requireAllKeywords())
                .putString("excludedKeywords", String.join("\n", rule.excludedKeywords()))
                .putString("topicKeywords", String.join("\n", rule.topicKeywords()))
                .putString("sourceScopes", ModelRules.encodeScopes(rule))
                .putString("chatGroups", ModelRules.encodeGroups(rule))
                .putString("chatAdditions", ModelRules.encodeChatAdditions(rule))
                .putBoolean("currentQqCourses", rule.currentQqCourses())
                .putString("webScopes", ModelRules.encodeWebScopes(rule))
                .putString("verifiedWebsites", String.join("\n", rule.verifiedWebsites()))
                .putString("websiteNames", ModelRules.encodeWebsiteNames(rule))
                .putString("courseProviders", IntakeConnections.encodeCourseProviders(rule))
                .putString("webFeeds", String.join("\n", feeds))
                .putString("pendingWebsites", PendingWebsites.encode(waiting));
        if (startCapture) edit.putBoolean("captureEnabled", true);
        return edit;
    }

    InstructionPlan.Snapshot ruleSnapshot() {
        synchronized (WEB_SETTINGS) {
            var applications = appNotices().values().stream().collect(java.util.stream.Collectors.toMap(
                    AppNotice.Binding::identity, AppNotice.Binding::label));
            var current = rule();
            boolean implicitDefaults = current.equals(Intake.Rule.defaults()) && !store.contains("sources")
                    && !store.contains("captureEnabled") && !store.contains("appNotices");
            return new InstructionPlan.Snapshot(current, webFeeds(), pendingWebsites(), itemRules(), instructionMemory().confirmed(),
                    calendarAddressPending(), pendingWebAddresses(), applications, implicitDefaults);
        }
    }

    InstructionMemory instructionMemory() {
        return InstructionMemory.stored(store.getString("instructionMemory", ""));
    }

    AgendaQuery recentAgenda() { return AgendaQuery.stored(store.getString("recentAgenda", "")); }
    AgendaSelection agendaSelection() { return AgendaSelection.stored(store.getString("agendaSelection", "")); }
    AgendaSelection.Opened recentlyOpened() { return rememberedItem("recentlyOpened"); }
    AgendaSelection.Opened recentlyDiscussed() {
        var discussion = discussion();
        return discussion == null ? null : discussion.item();
    }

    AgendaItemQuery.Discussion discussion() {
        return AgendaItemQuery.Discussion.stored(store.getString("recentlyDiscussed", ""));
    }

    private AgendaSelection.Opened rememberedItem(String key) {
        return AgendaSelection.Opened.stored(store.getString(key, ""));
    }

    void rememberOpened(AgendaSelection.Ref ref, long now) { rememberItem("recentlyOpened", ref, now); }
    void rememberDiscussed(AgendaSelection.Ref ref, long now, List<AgendaItemQuery.Field> fields) throws Exception {
        synchronized (WEB_SETTINGS) {
            var previous = discussion();
            if (previous == null || !previous.repeated(ref, now, fields)) {
                var next = new AgendaItemQuery.Discussion(new AgendaSelection.Opened(ref, now), fields);
                store.edit().putString("recentlyDiscussed", next.encoded()).apply();
            }
        }
    }

    private void rememberItem(String key, AgendaSelection.Ref ref, long now) {
        if (ref == null) return;
        synchronized (WEB_SETTINGS) {
            var previous = rememberedItem(key);
            if (previous == null || !previous.repeated(ref, now)) {
                store.edit().putString(key, new AgendaSelection.Opened(ref, now).encode()).apply();
            }
        }
    }

    void rememberAgenda(AgendaQuery query, AgendaSelection selection) throws Exception {
        rememberAgenda(query, selection, null, null);
    }

    boolean rememberAgenda(AgendaQuery query, AgendaSelection selection, AgendaHabits.Candidate habit, LocalDate today) throws Exception {
        synchronized (WEB_SETTINGS) {
            var current = instructionMemory();
            var memory = current.observeAgenda(habit, today);
            if (!query.equals(recentAgenda()) || !selection.equals(agendaSelection()) || memory != current) {
                var editor = store.edit().putString("recentAgenda", query.json().toString()).putString("agendaSelection", selection.encoded());
                if (memory != current) editor.putString("instructionMemory", memory.encoded());
                editor.apply();
            }
            return habit != null && habit.suggestedBy(memory, today);
        }
    }

    void rememberAgendaDeparture(AgendaSelection.Ref ref, long now) throws Exception {
        synchronized (WEB_SETTINGS) {
            var selection = agendaSelection();
            if (selection == null || recentAgenda() == null) return;
            var next = selection.departing(ref, now);
            if (next != selection && !store.edit().putString("agendaSelection", next.encoded()).commit()) {
                throw new IllegalStateException("无法保存查询位置。");
            }
        }
    }

    void dismissAgendaDefault(AgendaHabits.Candidate habit, LocalDate today) throws Exception {
        synchronized (WEB_SETTINGS) {
            var memory = instructionMemory();
            writeInstructionMemory(memory, memory.dismissAgendaDefault(habit, today));
        }
    }

    InstructionPlan agendaDefaultPreview(AgendaHabits.Candidate habit, LocalDate today) {
        synchronized (WEB_SETTINGS) {
            return habit.preview(ruleSnapshot(), instructionMemory(), today);
        }
    }

    void clearInstructionMemory() {
        synchronized (WEB_SETTINGS) {
            if (!store.edit().remove("instructionMemory").remove("recentAgenda").remove("agendaSelection")
                    .remove("recentlyOpened").remove("recentlyDiscussed").commit()) {
                throw new IllegalStateException("无法清除记忆，请重试。");
            }
        }
    }

    String editInstructionMemory(InstructionMemory.NoteEdit edit) throws Exception {
        synchronized (WEB_SETTINGS) {
            var current = instructionMemory();
            var next = current.edit(edit);
            boolean changed = next != current;
            writeInstructionMemory(current, next);
            return edit.result(changed);
        }
    }

    void editSavedQuery(SavedAgendaQuery expected, SavedAgendaQuery updated) throws Exception {
        synchronized (WEB_SETTINGS) {
            var current = instructionMemory();
            writeInstructionMemory(current, current.editSavedQuery(expected, updated));
        }
    }

    void followUpdates(SavedAgendaQuery focus) throws Exception {
        synchronized (WEB_SETTINGS) {
            var current = instructionMemory();
            writeInstructionMemory(current, current.followUpdates(focus));
        }
    }

    private void writeInstructionMemory(InstructionMemory previous, InstructionMemory next) throws Exception {
        if (next != previous && !store.edit().putString("instructionMemory", next.encoded()).commit()) {
            throw new IllegalStateException("无法保存记忆，请重试。");
        }
    }

    boolean applyPlan(InstructionPlan plan, IntakeConnections.Setup preview) throws Exception {
        return applyPlan(plan, preview, List.of());
    }

    boolean applyPlan(InstructionPlan plan, IntakeConnections.Setup preview, List<AppNotice.Change> changes) throws Exception {
        synchronized (WEB_SETTINGS) {
            if (!ruleSnapshot().equals(plan.before())) return false;
            var editor = preview == null ? store.edit() : ruleEditor(preview.rule(), preview.connections().notifications() || !changes.isEmpty(),
                    preview.feeds(), preview.pending());
            if (!changes.isEmpty() && !stageAppNotices(editor, changes)) return false;
            if (preview != null) editor.putBoolean("calendarAddressPending", plan.calendarAddressPendingAfter())
                    .putString("pendingWebAddress", PendingWebAddress.encode(plan.pendingWebAddressesAfter()));
            if (plan.items() != null) editor.putString("itemRules", plan.items().json().toString());
            var nextRule = preview == null ? rule() : preview.rule();
            stageReminderPlanChange(editor, new ReminderSettings(nextRule.reminderHours() * 60,
                    plan.items() == null ? itemRules() : plan.items()));
            var current = instructionMemory();
            var memory = plan.remember(preview).retainObservations(current);
            if (!memory.equals(current)) editor.putString("instructionMemory", memory.encoded());
            if (!editor.commit()) throw new IllegalStateException("无法保存规则，请重试。");
            return true;
        }
    }

    List<String> webFeeds() { return FeedReader.addresses(store.getString("webFeeds", "")); }

    boolean calendarAddressPending() { return store.getBoolean("calendarAddressPending", false); }
    List<PendingWebAddress.Entry> pendingWebAddresses() { return PendingWebAddress.decode(store.getString("pendingWebAddress", "")); }

    interface WebWrite { void save(List<String> configured) throws IOException, InterruptedException; }

    boolean withCurrentWebScope(FeedRefresh.Target target, WebWrite action) throws IOException, InterruptedException {
        synchronized (WEB_SETTINGS) {
            var configured = webFeeds();
            if (!configured.contains(target.address()) || !target.matches(rule())) return false;
            action.save(configured);
            return true;
        }
    }

    <T> T withCurrentCourseScope(app.easyddl.core.CourseLinks.Provider provider, String expected,
                                 java.util.function.Supplier<T> action, T unavailable) {
        synchronized (WEB_SETTINGS) {
            var current = rule();
            return current.courseHomework(provider)
                    && (expected == null || expected.equals(app.easyddl.core.CourseProgress.scope(current, provider)))
                    ? action.get() : unavailable;
        }
    }

    <T> T withCurrentCourseReview(app.easyddl.core.CourseLinks.Provider provider, String expected, java.util.Set<String> courses,
                                 java.util.function.Supplier<T> action, T unavailable) {
        synchronized (WEB_SETTINGS) {
            var current = rule();
            return !courses.isEmpty() && !current.courseHomework(provider)
                    && expected.equals(app.easyddl.core.CourseReview.scope(current, provider, courses))
                    ? action.get() : unavailable;
        }
    }

    List<PendingWebsites.Pending> pendingWebsites() { return PendingWebsites.decode(store.getString("pendingWebsites", "")); }

    RuleEdit editCommon(EnumSet<Intake.Source> sources, EnumSet<Intake.Kind> kinds, int hours, boolean changes,
                        List<String> words, List<String> excluded, boolean clearAdditions) {
        synchronized (WEB_SETTINGS) {
            var previous = rule();
            var edited = previous.editCommon(sources, kinds, hours, changes, words, excluded);
            if (clearAdditions) edited = edited.withChatAdditions(List.of());
            saveRule(edited, false, webFeeds(), pendingWebsites(), false);
            return new RuleEdit(previous, edited);
        }
    }

    void saveWebFeeds(List<String> feeds) {
        synchronized (WEB_SETTINGS) {
            var waiting = PendingWebsites.approve(pendingWebsites(), java.util.Collections.emptyList(), feeds, feeds);
            saveRule(rule(), false, feeds, waiting, true);
        }
    }

    void editPendingWebsite(String id, boolean retry) {
        synchronized (WEB_SETTINGS) {
            var before = pendingWebsites();
            var waiting = PendingWebsites.edit(before, id, retry);
            if (!before.equals(waiting) && !store.edit().putString("pendingWebsites", PendingWebsites.encode(waiting)).commit()) {
                throw new IllegalStateException("无法保存网页核对设置，请重试。");
            }
        }
    }

    boolean completeWebsite(PendingWebsites.Attempt result, long now) {
        synchronized (WEB_SETTINGS) {
            var update = PendingWebsites.complete(rule(), webFeeds(), pendingWebsites(), result, now);
            if (update == null) return false;
            saveRule(update.rule(), false, update.feeds(), update.pending(), true);
            return update.connected();
        }
    }

    boolean capturing() {
        return store.getBoolean("captureEnabled", false);
    }

    void setCapturing(boolean enabled) {
        synchronized (WEB_SETTINGS) { store.edit().putBoolean("captureEnabled", enabled).apply(); }
    }

    boolean withNotificationScope(Intake.Source source, String scope, Runnable effect) {
        synchronized (WEB_SETTINGS) {
            if (!capturing() || !scope.equals(app.easyddl.core.NotificationReplay.scope(rule(), source))) return false;
            effect.run();
            return true;
        }
    }

    java.util.Map<String, AppNotice.Binding> appNotices() {
        try { return AppNotice.decode(store.getString("appNotices", "")); }
        catch (Exception invalid) { return java.util.Map.of(); }
    }

    Map<String, String> appNoticeNames() {
        return AppNotice.names(store.getString("appNoticeNames", ""), appNotices());
    }

    Map<String, String> appQueryLinks() {
        return AppAgenda.storedLinks(store.getString("appQueryLinks", ""));
    }

    void linkQuerySource(AgendaSource source, String identity) {
        synchronized (WEB_SETTINGS) {
            var next = AppAgenda.changeLink(appQueryLinks(), source, identity, appNoticeNames());
            if (!store.edit().putString("appQueryLinks", new JSONObject(next).toString()).commit()) {
                throw new IllegalStateException("无法保存本机应用对应关系。");
            }
        }
    }

    boolean changeAppNotice(AppNotice.Binding before, AppNotice.Binding after) throws Exception {
        return changeAppNotices(List.of(new AppNotice.Change(before, after)));
    }

    boolean changeAppNotices(List<AppNotice.Change> changes) throws Exception {
        synchronized (WEB_SETTINGS) {
            var editor = store.edit();
            if (!stageAppNotices(editor, changes)) return false;
            if (!editor.commit()) {
                throw new IllegalStateException("无法保存应用通知范围。");
            }
            return true;
        }
    }

    private boolean stageAppNotices(SharedPreferences.Editor editor, List<AppNotice.Change> changes) throws Exception {
        var next = AppNotice.Settings.read(store.getString("appNotices", ""), store.getString("appNoticeNames", "")).change(changes);
        if (next == null) return false;
        editor.putString("appNotices", AppNotice.encode(next.bindings())).putString("appNoticeNames", new JSONObject(next.names()).toString());
        for (var change : changes) if (change.after() == null) {
            String body = "appNoticeBody." + change.identity();
            editor.remove(body).remove(body + ".scope").remove(body + ".readable").remove("appNoticeCheck." + change.identity());
        }
        return true;
    }

    boolean withAppNotice(AppNotice.Binding binding, Runnable effect) {
        synchronized (WEB_SETTINGS) {
            if (!capturing() || !binding.equals(appNotices().get(binding.identity()))) return false;
            effect.run();
            return true;
        }
    }

    long lastNotification(Intake.Source source, Intake.Rule rule) {
        return scopedStamp("notification." + source.name(), NotificationReplay.scope(rule, source));
    }

    void recordNotification(Intake.Source source, long timestamp) {
        String key = "notification." + source.name();
        if (source == Intake.Source.APP) store.edit().putLong(key, timestamp).apply();
        else {
            String scope = NotificationReplay.scope(rule(), source);
            synchronized (WEB_SETTINGS) {
                if (!scope.isEmpty() && timestamp > scopedStamp(key, scope)) {
                    store.edit().putLong(key, timestamp).putString(key + ".scope", scope).apply();
                }
            }
        }
    }

    long lastNotificationBody(Intake.Source source, Intake.Rule rule) {
        return scopedStamp("notificationBody." + source.name(), NotificationReplay.scope(rule, source));
    }

    boolean recordNotificationBody(Intake.Source source, String scope, long timestamp, boolean readable) {
        return saveBodyStamp("notificationBody." + source.name(), scope, timestamp, readable);
    }

    void recordNotificationSaveFailure() {
        synchronized (WEB_SETTINGS) {
            int count = store.getInt("notificationSaveFailures", 0);
            store.edit().putInt("notificationSaveFailures", count + 1)
                    .putLong("notificationSaveFailureAt", System.currentTimeMillis()).apply();
        }
    }

    int notificationSaveFailures() {
        synchronized (WEB_SETTINGS) {
            long at = store.getLong("notificationSaveFailureAt", 0);
            long now = System.currentTimeMillis();
            if (at <= 0 || now - at > 7L * 24 * 60 * 60_000) return 0;
            return store.getInt("notificationSaveFailures", 0);
        }
    }

    private long scopedStamp(String key, String scope) {
        synchronized (WEB_SETTINGS) {
            return !scope.isEmpty() && scope.equals(store.getString(key + ".scope", "")) ? store.getLong(key, 0) : 0;
        }
    }

    record NotificationBody(long latest, long lastReadAt) {
        static final NotificationBody EMPTY = new NotificationBody(0, 0);
    }

    NotificationBody notificationBody(Intake.Source source, Intake.Rule rule) {
        return scopedBody("notificationBody." + source.name(), NotificationReplay.scope(rule, source));
    }

    private NotificationBody scopedBody(String key, String scope) {
        synchronized (WEB_SETTINGS) {
            long previous = scopedStamp(key, scope);
            return previous == 0 ? NotificationBody.EMPTY
                    : new NotificationBody(previous, Math.max(previous, store.getLong(key + ".readable", 0)));
        }
    }

    private boolean saveBodyStamp(String key, String scope, long timestamp, boolean readable) {
        if (scope.isEmpty() || timestamp <= 0) return false;
        synchronized (WEB_SETTINGS) {
            var previous = scopedBody(key, scope);
            long lastRead = readable ? Math.max(timestamp, previous.lastReadAt()) : previous.lastReadAt();
            long latest = timestamp > Math.abs(previous.latest()) ? (readable ? timestamp : -timestamp) : previous.latest();
            if (latest == previous.latest() && lastRead == previous.lastReadAt()) return false;
            store.edit().putLong(key, latest).putLong(key + ".readable", lastRead).putString(key + ".scope", scope).apply();
            return true;
        }
    }

    boolean appNoticeMissingBody(String identity) {
        var binding = appNotices().get(identity);
        return binding != null && lastAppNoticeBody(appNoticeReview(binding, System.currentTimeMillis())) < 0;
    }

    long lastAppNoticeBody(NotificationReplay.NamedRequest review) {
        return appNoticeBody(review).latest();
    }

    NotificationBody appNoticeBody(NotificationReplay.NamedRequest review) {
        return review == null ? NotificationBody.EMPTY : scopedBody("appNoticeBody." + review.named().identity(), review.scope());
    }

    record AppNoticeCheck(long at, long lastBodyReadAt, int readable, boolean complete) {}

    NotificationReplay.NamedRequest appNoticeReview(AppNotice.Binding binding, long now) {
        var named = new SourceCoverage.Named(Intake.Source.APP, binding.identity(), binding.label());
        return NotificationReplay.NamedRequest.begin(named, rule(), Map.of(binding.identity(), binding), now);
    }

    AppNoticeCheck appNoticeCheck(NotificationReplay.NamedRequest review) {
        if (review == null) return null;
        var parts = store.getString("appNoticeCheck." + review.named().identity(), "").split("\t", -1);
        if (parts.length != 5) return null;
        boolean legacy = review.scope().equals(parts[0]);
        if (!legacy && !("body:" + review.scope()).equals(parts[0])) return null;
        try {
            long at = Long.parseLong(parts[1]);
            int readable = Integer.parseInt(parts[3]);
            long body = legacy ? (readable > 0 ? at : 0) : Long.parseLong(parts[2]);
            return at > 0 && body >= 0 && body <= at && readable >= 0 ? new AppNoticeCheck(at, body, readable, "1".equals(parts[4])) : null;
        } catch (NumberFormatException invalid) { return null; }
    }

    void rememberAppNoticeCheck(NotificationReplay.NamedRequest review, int readable, boolean complete) {
        synchronized (WEB_SETTINGS) {
            if (review == null || !capturing() || !review.matches(rule(), appNotices())) return;
            var previous = appNoticeCheck(review);
            long at = System.currentTimeMillis();
            if (previous != null && previous.at() > at) return;
            long body = readable > 0 ? at : previous == null ? 0 : previous.lastBodyReadAt();
            store.edit().putString("appNoticeCheck." + review.named().identity(),
                    "body:" + review.scope() + "\t" + at + "\t" + body + "\t" + readable + (complete ? "\t1" : "\t0")).apply();
        }
    }

    boolean recordAppNoticeBody(AppNotice.Binding binding, long timestamp, boolean hasBody) {
        var review = appNoticeReview(binding, timestamp);
        return review != null && saveBodyStamp("appNoticeBody." + binding.identity(), review.scope(), timestamp, hasBody);
    }

    private String homeworkPatternText = "";
    private HomeworkPatterns.Rules decodedHomeworkPatterns = HomeworkPatterns.Rules.empty();

    synchronized HomeworkPatterns.Rules homeworkPatterns() {
        String saved = store.getString("homeworkPatterns", "");
        if (!homeworkPatternText.equals(saved)) {
            decodedHomeworkPatterns = HomeworkPatterns.Rules.read(saved);
            homeworkPatternText = saved;
        }
        return decodedHomeworkPatterns;
    }

    void saveHomeworkPatterns(HomeworkPatterns.Rules rules) throws Exception {
        synchronized (HOMEWORK_PATTERNS) {
            if (!store.edit().putString("homeworkPatterns", rules.json().toString()).commit()) {
                throw new IllegalStateException("无法保存作业规则，请重试。");
            }
        }
    }

    boolean replaceHomeworkPatterns(HomeworkPatterns.Rules expected, HomeworkPatterns.Rules rules) throws Exception {
        synchronized (HOMEWORK_PATTERNS) {
            if (!homeworkPatterns().equals(expected)) return false;
            if (!expected.equals(rules)) saveHomeworkPatterns(rules);
            return true;
        }
    }

    private static <E extends Enum<E>> EnumSet<E> fromMask(Class<E> type, int mask) {
        EnumSet<E> set = EnumSet.noneOf(type);
        for (E value : type.getEnumConstants()) {
            if ((mask & 1 << value.ordinal()) != 0) set.add(value);
        }
        return set;
    }

    private static int mask(EnumSet<?> set) {
        int mask = 0;
        for (Enum<?> value : set) mask |= 1 << value.ordinal();
        return mask;
    }
}
