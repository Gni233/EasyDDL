package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.FeedReader;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.ModelRules;
import app.luohui.core.PendingWebsites;
import app.luohui.core.IntakeConnections;
import app.luohui.core.ItemRules;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;

final class Preferences {
    private static final Object WEB_SETTINGS = new Object();
    private final SharedPreferences store;
    record RuleEdit(Intake.Rule before, Intake.Rule after) {}

    Preferences(Context context) {
        // Use the existing file so upgrades keep the user's intake settings.
        store = context.getSharedPreferences("subscriptions", Context.MODE_PRIVATE);
    }

    Intake.Rule rule() {
        synchronized (WEB_SETTINGS) {
            return new Intake.Rule(fromMask(Intake.Source.class, store.getInt("sources", -1)),
                    fromMask(Intake.Kind.class, store.getInt("kinds", -1)), reminderHours(),
                    store.getBoolean("notifyChanges", true), Intake.keywords(store.getString("keywords", "")),
                    ModelRules.decodeScopes(store.getString("sourceScopes", "")), ModelRules.decodeGroups(store.getString("chatGroups", "")),
                    ModelRules.decodeWebScopes(store.getString("webScopes", "")),
                    new LinkedHashSet<>(FeedReader.addresses(store.getString("verifiedWebsites", ""))),
                    store.getBoolean("currentQqCourses", false), Intake.keywords(store.getString("excludedKeywords", "")),
                    Intake.keywords(store.getString("topicKeywords", "")), ModelRules.decodeChatAdditions(store.getString("chatAdditions", "")),
                    ModelRules.decodeWebsiteNames(store.getString("websiteNames", "")));
        }
    }

    int reminderHours() { return store.getInt("reminderHours", 24); }

    ItemRules itemRules() { return ItemRules.stored(store.getString("itemRules", "")); }

    void saveItemRules(ItemRules before, ItemRules after) throws Exception {
        synchronized (WEB_SETTINGS) {
            if (!itemRules().equals(before)) throw new IllegalStateException("事项规则已变化，请重新生成。");
            if (!store.edit().putString("itemRules", after.json().toString()).commit()) {
                throw new IllegalStateException("无法保存事项规则，请重试。");
            }
        }
    }

    boolean includesWeb() { return (store.getInt("sources", -1) & (1 << Intake.Source.IMPORT.ordinal())) != 0; }

    private void saveRule(Intake.Rule rule, boolean startCapture, List<String> feeds, List<PendingWebsites.Pending> waiting, boolean durable) {
        rule = rule.keepWebScopes(feeds);
        var edit = store.edit().putInt("sources", mask(rule.sources())).putInt("kinds", mask(rule.kinds()))
                .putInt("reminderHours", rule.reminderHours()).putBoolean("notifyChanges", rule.notifyChanges())
                .putString("keywords", String.join("\n", rule.keywords()))
                .putString("excludedKeywords", String.join("\n", rule.excludedKeywords()))
                .putString("topicKeywords", String.join("\n", rule.topicKeywords()))
                .putString("sourceScopes", ModelRules.encodeScopes(rule))
                .putString("chatGroups", ModelRules.encodeGroups(rule))
                .putString("chatAdditions", ModelRules.encodeChatAdditions(rule))
                .putBoolean("currentQqCourses", rule.currentQqCourses())
                .putString("webScopes", ModelRules.encodeWebScopes(rule))
                .putString("verifiedWebsites", String.join("\n", rule.verifiedWebsites()))
                .putString("websiteNames", ModelRules.encodeWebsiteNames(rule))
                .putString("webFeeds", String.join("\n", feeds))
                .putString("pendingWebsites", PendingWebsites.encode(waiting));
        if (startCapture) edit.putBoolean("captureEnabled", true);
        if (!durable) edit.apply();
        else if (!edit.commit()) throw new IllegalStateException("无法保存汇入设置，请重试。");
    }

    List<String> webFeeds() { return FeedReader.addresses(store.getString("webFeeds", "")); }

    List<PendingWebsites.Pending> pendingWebsites() { return PendingWebsites.decode(store.getString("pendingWebsites", "")); }

    IntakeConnections.Setup confirm(Intake.Rule previous, List<String> existing, ModelRules.Draft draft, String instruction) {
        synchronized (WEB_SETTINGS) {
            if (!previous.equals(rule()) || !existing.equals(webFeeds())) return null;
            var setup = IntakeConnections.prepare(previous, draft, existing, pendingWebsites(), instruction);
            saveRule(setup.rule(), setup.connections().notifications(), setup.feeds(), setup.pending(), true);
            return setup;
        }
    }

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
            var waiting = PendingWebsites.edit(pendingWebsites(), id, retry);
            store.edit().putString("pendingWebsites", PendingWebsites.encode(waiting)).apply();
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
        store.edit().putBoolean("captureEnabled", enabled).apply();
    }

    long lastNotification(Intake.Source source) {
        return store.getLong("notification." + source.name(), 0);
    }

    void recordNotification(Intake.Source source, long timestamp) {
        store.edit().putLong("notification." + source.name(), timestamp).apply();
    }

    HomeworkPatterns.Rules homeworkPatterns() { return HomeworkPatterns.Rules.read(store.getString("homeworkPatterns", "")); }

    void saveHomeworkPatterns(HomeworkPatterns.Rules rules) throws Exception {
        store.edit().putString("homeworkPatterns", rules.json().toString()).apply();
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
