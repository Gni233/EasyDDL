package app.easyddl.android;

import android.content.Context;
import android.content.SharedPreferences;

import app.easyddl.core.ChatGroups;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.Intake;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Local identity checks for a group explicitly named in a notification scope. */
final class NamedChatIdentities {
    private static final String AMBIGUOUS = "multiple";
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");

    private NamedChatIdentities() {}

    static void observe(Context context, Intake.Source source, Intake.Rule rule,
                        Collection<CourseChatGroups.Observation> observed) {
        if (observed.isEmpty() || !ChatGroups.supports(source)) return;
        var store = store(context, source);
        var saved = store.getAll();
        var current = remember(source, rule, saved, observed);
        if (current.equals(saved)) return;
        var edit = store.edit().clear();
        current.forEach(edit::putString);
        edit.apply();
    }

    static Map<String, String> remember(Intake.Source source, Intake.Rule rule, Map<String, ?> saved,
                                         Collection<CourseChatGroups.Observation> observed) {
        var names = new HashSet<String>();
        for (var route : rule.chatRoutes(source)) {
            for (String title : route.groups(source)) names.add(key(title));
        }
        var current = new LinkedHashMap<String, String>();
        for (String group : names) {
            Object state = saved.get(group);
            if (state instanceof String known && (AMBIGUOUS.equals(known) || FINGERPRINT.matcher(known).matches())) {
                current.put(group, known);
            }
        }
        for (var notice : observed) {
            String group = key(notice.title());
            if (!names.contains(group)) continue;
            String combined = after(current.getOrDefault(group, ""), notice.identity());
            if (!combined.isEmpty()) current.put(group, combined);
        }
        return current;
    }

    static Predicate<Intake.Rule> allowed(Context context, Intake.Source source, String title) {
        String state = state(context, source, title);
        return route -> permits(state, route, source);
    }

    static boolean ambiguous(Context context, Intake.Source source, String title) {
        return AMBIGUOUS.equals(state(context, source, title));
    }

    static boolean permits(String state, Intake.Rule route, Intake.Source source) {
        return !AMBIGUOUS.equals(state) || route.groups(source).isEmpty();
    }

    private static String after(String prior, String publishedIdentity) {
        if (!FINGERPRINT.matcher(publishedIdentity).matches() || AMBIGUOUS.equals(prior) || prior.equals(publishedIdentity)) return prior;
        return prior.isEmpty() ? publishedIdentity : AMBIGUOUS;
    }

    private static String key(String name) {
        return CourseProgress.hash("named-chat-title\n" + ChatGroups.key(name));
    }

    private static String state(Context context, Intake.Source source, String title) {
        return title == null || title.isBlank() ? "" : store(context, source).getString(key(title), "");
    }

    private static SharedPreferences store(Context context, Intake.Source source) {
        return context.getSharedPreferences("named-chat-identities-" + source.name(), Context.MODE_PRIVATE);
    }
}
