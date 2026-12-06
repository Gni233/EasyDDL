package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The settings shared between devices and the local observation of confirmed public websites. */
public record SyncRules(Intake.Rule intake, ItemRules items, PublicWebSync.Observation publicWebsites) {
    public SyncRules(Intake.Rule intake, ItemRules items) {
        this(intake, items, new PublicWebSync.Observation(Map.of(), Set.of(), Set.of()));
    }

    public SyncRules {
        intake = withLocalWeb(intake, Map.of(), Set.of(), Map.of());
        java.util.Objects.requireNonNull(items);
        java.util.Objects.requireNonNull(publicWebsites);
    }

    public static SyncRules capture(Intake.Rule rule, ItemRules items, List<String> feeds, List<PendingWebsites.Pending> waiting,
                                    Set<String> rememberedWebsites) {
        return new SyncRules(rule, items, PublicWebSync.capture(rule, feeds, waiting, rememberedWebsites));
    }

    public Intake.Rule restoreIntake(Intake.Rule local) {
        return withLocalWeb(intake, local.webScopes(), local.verifiedWebsites(), local.websiteNames());
    }

    public record SourceChanges(Map<Intake.Source, String> notifications, boolean courses, boolean web) {
        public SourceChanges { notifications = Map.copyOf(notifications); }
    }

    public static SourceChanges sourceChanges(Intake.Rule before, Intake.Rule after, List<String> localFeeds) {
        return sourceChanges(before, after, localFeeds, false);
    }

    public static SourceChanges sourceChanges(Intake.Rule before, Intake.Rule after, List<String> localFeeds, boolean webConnectionsChanged) {
        if (before.equals(after)) return new SourceChanges(Map.of(), false, webConnectionsChanged);
        boolean web = webConnectionsChanged
                || before.sources().contains(Intake.Source.IMPORT) != after.sources().contains(Intake.Source.IMPORT)
                || localFeeds.stream().anyMatch(address -> before.usesWeb(address) != after.usesWeb(address)
                        || after.usesWeb(address) && !FeedRefresh.Target.from(before, address).matches(after));
        boolean courses = !CourseProgress.scope(before).equals(CourseProgress.scope(after));
        return new SourceChanges(NotificationReplay.changed(before, after), courses, web);
    }

    private static Intake.Rule withLocalWeb(Intake.Rule portable, Map<String, Intake.Scope> web,
                                           Set<String> verified, Map<String, PublicWebSuggestions.WebsiteName> names) {
        return new Intake.Rule(portable.sources(), portable.kinds(), portable.reminderHours(), portable.notifyChanges(),
                portable.keywords(), portable.scopes(), portable.chatGroups(), web, verified, portable.currentQqCourses(),
                portable.excludedKeywords(), portable.topicKeywords(), portable.chatAdditions(), names, portable.courseProviders(), portable.requireAllKeywords());
    }

    static boolean hasConjunctiveKeywords(Intake.Rule rule) {
        return rule.requireAllKeywords() || rule.scopes().values().stream().anyMatch(Intake.Scope::requireAllKeywords)
                || rule.chatAdditions().stream().anyMatch(addition -> addition.scope().requireAllKeywords());
    }

    static JSONObject encodeIntake(Intake.Rule rule) throws org.json.JSONException {
        var data = new JSONObject().put("sources", names(rule.sources())).put("kinds", names(rule.kinds()))
                .put("reminderHours", rule.reminderHours()).put("notifyChanges", rule.notifyChanges())
                .put("keywords", new JSONArray(rule.keywords())).put("exclude", new JSONArray(rule.excludedKeywords()))
                .put("topics", new JSONArray(rule.topicKeywords())).put("qqCurrentTerm", rule.currentQqCourses())
                .put("scopes", ModelRules.encodeScopes(rule)).put("chatGroups", ModelRules.encodeGroups(rule))
                .put("chatAdditions", ModelRules.encodeChatAdditions(rule)).put("courseProviders", names(rule.courseProviders()));
        if (rule.requireAllKeywords()) data.put("requireAllKeywords", true);
        return data;
    }

    static Intake.Rule decodeIntake(JSONObject data) throws org.json.JSONException {
        int hours = data.getInt("reminderHours");
        if (hours < 0 || hours > ReminderSchedule.MAX_MINUTES / 60) throw new IllegalArgumentException("Invalid reminder");
        return new Intake.Rule(readNames(Intake.Source.class, data.getJSONArray("sources")),
                readNames(Intake.Kind.class, data.getJSONArray("kinds")), hours, data.getBoolean("notifyChanges"),
                words(data.getJSONArray("keywords")), ModelRules.decodeScopes(data.getString("scopes")),
                ModelRules.decodeGroups(data.getString("chatGroups")), Map.of(), Set.of(), data.getBoolean("qqCurrentTerm"),
                words(data.getJSONArray("exclude")), words(data.getJSONArray("topics")),
                ModelRules.decodeChatAdditions(data.getString("chatAdditions")), Map.of(),
                readNames(CourseLinks.Provider.class, data.getJSONArray("courseProviders")),
                data.has("requireAllKeywords") && data.getBoolean("requireAllKeywords"));
    }

    private static JSONArray names(Set<? extends Enum<?>> values) {
        var result = new JSONArray();
        values.stream().map(Enum::name).sorted().forEach(result::put);
        return result;
    }

    private static <E extends Enum<E>> EnumSet<E> readNames(Class<E> type, JSONArray values) throws org.json.JSONException {
        var result = EnumSet.noneOf(type);
        for (int index = 0; index < values.length(); index++) {
            if (!result.add(Enum.valueOf(type, values.getString(index)))) throw new IllegalArgumentException("Duplicate setting");
        }
        return result;
    }

    private static List<String> words(JSONArray values) throws org.json.JSONException {
        if (values.length() > 8) throw new IllegalArgumentException("Too many keywords");
        var result = new ArrayList<String>();
        for (int index = 0; index < values.length(); index++) {
            String word = values.getString(index);
            if (word.isBlank() || word.length() > 40) throw new IllegalArgumentException("Invalid keyword");
            result.add(word);
        }
        return List.copyOf(result);
    }
}
