package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.FeedReader;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.ModelRules;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;

final class Preferences {
    private final SharedPreferences store;

    Preferences(Context context) {
        store = context.getSharedPreferences("subscriptions", Context.MODE_PRIVATE);
    }

    Intake.Rule rule() {
        return new Intake.Rule(fromMask(Intake.Source.class, store.getInt("sources", -1)),
                fromMask(Intake.Kind.class, store.getInt("kinds", -1)), store.getInt("reminderHours", 24),
                store.getBoolean("notifyChanges", true), Intake.keywords(store.getString("keywords", "")),
                ModelRules.decodeScopes(store.getString("sourceScopes", "")), ModelRules.decodeGroups(store.getString("chatGroups", "")),
                ModelRules.decodeWebScopes(store.getString("webScopes", "")),
                new LinkedHashSet<>(FeedReader.addresses(store.getString("verifiedWebsites", ""))));
    }

    void saveRule(Intake.Rule rule, boolean startCapture, List<String> feeds) {
        rule = rule.keepWebScopes(feeds);
        var edit = store.edit().putInt("sources", mask(rule.sources())).putInt("kinds", mask(rule.kinds()))
                .putInt("reminderHours", rule.reminderHours()).putBoolean("notifyChanges", rule.notifyChanges())
                .putString("keywords", String.join("\n", rule.keywords()))
                .putString("sourceScopes", ModelRules.encodeScopes(rule))
                .putString("chatGroups", ModelRules.encodeGroups(rule))
                .putString("webScopes", ModelRules.encodeWebScopes(rule))
                .putString("verifiedWebsites", String.join("\n", rule.verifiedWebsites()))
                .putString("webFeeds", String.join("\n", feeds));
        if (startCapture) edit.putBoolean("captureEnabled", true);
        edit.apply();
    }

    List<String> webFeeds() { return FeedReader.addresses(store.getString("webFeeds", "")); }

    void saveWebFeeds(List<String> feeds) {
        var retained = rule().keepWebScopes(feeds);
        store.edit().putString("webFeeds", String.join("\n", feeds))
                .putString("webScopes", ModelRules.encodeWebScopes(retained))
                .putString("verifiedWebsites", String.join("\n", retained.verifiedWebsites())).apply();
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
