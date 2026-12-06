package app.easyddl.android;

import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.Intake;
import app.easyddl.core.Intake.Source;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

final class CourseChatGroups {
    record Observation(String title, String identity) {}

    private CourseChatGroups() {}

    static void observe(Context context, Source source, List<Observation> observed) {
        if (observed.isEmpty() || !ChatGroups.supports(source)) return;
        var rule = new Preferences(context).rule();
        var names = namedGroups(rule, source);
        boolean automatic = source == Source.QQ && rule.usesAutomaticQqCourses();
        if (!automatic && names.isEmpty()) return;
        var roster = roster(context);
        if (roster == null) return;
        boolean changed = automatic && remember(automaticQq(context), roster.scope(), roster.names(), observed,
                group -> rule.chatRoutes(source, group).stream().anyMatch(Intake.Rule::currentQqCourses) ? roster.courseForGroup(group) : null);
        if (!names.isEmpty()) changed |= remember(named(context, source), namedScope(roster, names), names, observed, group -> {
            String title = ChatGroups.key(group);
            return names.contains(title) && roster.courseForGroup(group) != null ? title : null;
        });
        if (changed) {
            InboxStore.changed();
            CourseSyncJob.schedule(context);
        }
    }

    private static synchronized boolean remember(SharedPreferences store, String scope, Iterable<String> labels, List<Observation> observed,
                                                 Function<String, String> groupLabel) {
        var checked = knownGroups(store, scope, labels);
        boolean changed = false;
        for (var group : observed) {
            if (group.identity().isEmpty()) continue;
            String label = groupLabel.apply(group.title());
            if (label == null) continue;
            var candidates = checked.computeIfAbsent(label, ignored -> new LinkedHashSet<>());
            if (candidates.size() < 16) changed |= candidates.add(group.identity());
        }
        if (changed) {
            var editor = store.edit().clear().putString("roster", CourseProgress.hash(scope));
            checked.forEach((course, identities) -> editor.putStringSet("course." + course, identities));
            editor.apply();
        }
        return changed;
    }

    static boolean verified(Context context, Observation group) {
        if (group.identity().isEmpty()) return false;
        var roster = roster(context);
        if (roster == null) return false;
        String course = roster.courseForGroup(group.title());
        if (course == null) return false;
        var checked = knownGroups(automaticQq(context), roster.scope(), roster.names());
        return checked.getOrDefault(course, Collections.emptySet()).equals(Collections.singleton(group.identity()))
                && uniqueIdentity(checked, group.identity());
    }

    static String coverage(Context context) {
        var roster = roster(context);
        if (roster == null) return "等待国科大在线课程目录";
        var checked = knownGroups(automaticQq(context), roster.scope(), roster.names());
        long verified = checked.values().stream().filter(ids -> ids.size() == 1 && uniqueIdentity(checked, ids.iterator().next())).count();
        long ambiguous = checked.size() - verified;
        String result = roster.term() + (verified == 0 ? " · 等待可核对的群通知" : " · 已核对 " + verified + " 个课程群");
        return ambiguous == 0 ? result : result + " · " + ambiguous + " 门课程的群待确认";
    }

    static CourseRoster roster(Context context) {
        return CourseRoster.read(context.getFilesDir().toPath(), System.currentTimeMillis());
    }

    static Map<String, String> verifiedTargets(Context context, Intake.Rule rule, CourseRoster roster) {
        if (roster == null || roster.targets().isEmpty()) return Map.of();
        var targets = new LinkedHashMap<String, String>();
        if (rule.usesAutomaticQqCourses()) addTargets(targets, Source.QQ, roster,
                knownGroups(automaticQq(context), roster.scope(), roster.names()), Function.identity());
        for (var source : List.of(Source.QQ, Source.WECHAT)) {
            var names = namedGroups(rule, source);
            if (!names.isEmpty()) addTargets(targets, source, roster,
                    knownGroups(named(context, source), namedScope(roster, names), names), roster::courseForGroup);
        }
        targets.values().removeIf(String::isEmpty);
        return Map.copyOf(targets);
    }

    private static void addTargets(Map<String, String> targets, Source source, CourseRoster roster, Map<String, Set<String>> checked,
                                   Function<String, String> courseName) {
        checked.forEach((label, ids) -> {
            String course = courseName.apply(label);
            String target = course == null ? null : roster.targets().get(course);
            if (target != null && ids.size() == 1) {
                String id = ids.iterator().next();
                if (uniqueIdentity(checked, id)) targets.merge(AgendaSource.conversationKey(source, id), target,
                        (previous, next) -> previous.equals(next) ? next : "");
            }
        });
    }

    private static boolean uniqueIdentity(Map<String, Set<String>> checked, String identity) {
        return checked.values().stream().filter(values -> values.contains(identity)).limit(2).count() == 1;
    }

    private static SharedPreferences automaticQq(Context context) {
        return context.getSharedPreferences("qq-course-groups", Context.MODE_PRIVATE);
    }

    private static SharedPreferences named(Context context, Source source) {
        return context.getSharedPreferences("course-groups-" + source.name(), Context.MODE_PRIVATE);
    }

    private static Set<String> namedGroups(Intake.Rule rule, Source source) {
        var names = new TreeSet<String>();
        rule.namedHomeworkGroups(source).forEach(group -> names.add(ChatGroups.key(group)));
        return names;
    }

    private static String namedScope(CourseRoster roster, Set<String> names) {
        return roster.scope() + "\n\n" + String.join("\n", names);
    }

    private static Map<String, Set<String>> knownGroups(SharedPreferences store, String scope, Iterable<String> labels) {
        var groups = new LinkedHashMap<String, Set<String>>();
        var saved = store.getAll();
        if (CourseProgress.hash(scope).equals(saved.get("roster"))) {
            for (String label : labels) {
                if (saved.get("course." + label) instanceof Set<?> values) {
                    var identities = new LinkedHashSet<String>();
                    for (Object value : values) if (value instanceof String identity) identities.add(identity);
                    if (!identities.isEmpty()) groups.put(label, identities);
                }
            }
        }
        return groups;
    }
}
