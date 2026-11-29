package app.luohui.android;

import app.luohui.core.CourseProgress;
import app.luohui.core.CourseRoster;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class QqCourseGroups {
    record Observation(String title, String identity) {}

    private QqCourseGroups() {}

    static synchronized void observe(Context context, List<Observation> observed) {
        if (observed.isEmpty()) return;
        var roster = roster(context);
        if (roster == null) return;
        var store = preferences(context);
        var checked = knownGroups(roster, store);
        boolean changed = false;
        for (var group : observed) {
            if (group.identity().isEmpty()) continue;
            String course = roster.courseForGroup(group.title());
            if (course == null) continue;
            var candidates = checked.computeIfAbsent(course, ignored -> new LinkedHashSet<>());
            if (candidates.size() < 16) changed |= candidates.add(group.identity());
        }
        if (!changed) return;
        var editor = store.edit().clear().putString("roster", CourseProgress.hash(roster.scope()));
        checked.forEach((course, identities) -> editor.putStringSet("course." + course, identities));
        editor.apply();
        InboxStore.changed();
        CourseSyncJob.schedule(context);
    }

    static boolean verified(Context context, Observation group) {
        if (group.identity().isEmpty()) return false;
        var roster = roster(context);
        if (roster == null) return false;
        String course = roster.courseForGroup(group.title());
        if (course == null) return false;
        var checked = knownGroups(roster, preferences(context));
        return checked.getOrDefault(course, Collections.emptySet()).equals(Collections.singleton(group.identity()))
                && uniqueIdentity(checked, group.identity());
    }

    static String coverage(Context context) {
        var roster = roster(context);
        if (roster == null) return "等待国科大在线课程目录";
        var checked = knownGroups(roster, preferences(context));
        long verified = checked.values().stream().filter(ids -> ids.size() == 1 && uniqueIdentity(checked, ids.iterator().next())).count();
        long ambiguous = checked.size() - verified;
        String result = roster.term() + (verified == 0 ? " · 等待可核对的群通知" : " · 已核对 " + verified + " 个课程群");
        return ambiguous == 0 ? result : result + " · " + ambiguous + " 门课程的群待确认";
    }

    static CourseRoster roster(Context context) {
        return CourseRoster.read(context.getFilesDir().toPath(), System.currentTimeMillis());
    }

    static String conversationKey(String identity) {
        return CourseProgress.hash("agenda-conversation\nQQ\n" + identity);
    }

    static Map<String, String> verifiedTargets(Context context, CourseRoster roster) {
        if (roster == null || roster.targets().isEmpty()) return Map.of();
        var checked = knownGroups(roster, preferences(context));
        var targets = new LinkedHashMap<String, String>();
        checked.forEach((course, ids) -> {
            String target = roster.targets().get(course);
            if (target != null && ids.size() == 1) {
                String id = ids.iterator().next();
                if (uniqueIdentity(checked, id)) targets.put(conversationKey(id), target);
            }
        });
        return Map.copyOf(targets);
    }

    private static boolean uniqueIdentity(Map<String, Set<String>> checked, String identity) {
        return checked.values().stream().filter(values -> values.contains(identity)).limit(2).count() == 1;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("qq-course-groups", Context.MODE_PRIVATE);
    }

    private static Map<String, Set<String>> knownGroups(CourseRoster roster, SharedPreferences store) {
        var groups = new LinkedHashMap<String, Set<String>>();
        var saved = store.getAll();
        if (CourseProgress.hash(roster.scope()).equals(saved.get("roster"))) {
            for (String course : roster.names()) {
                if (saved.get("course." + course) instanceof Set<?> values) {
                    var identities = new LinkedHashSet<String>();
                    for (Object value : values) if (value instanceof String identity) identities.add(identity);
                    if (!identities.isEmpty()) groups.put(course, identities);
                }
            }
        }
        return groups;
    }
}
