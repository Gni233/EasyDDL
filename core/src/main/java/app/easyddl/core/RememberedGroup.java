package app.easyddl.core;

import app.easyddl.core.Intake.Rule;
import app.easyddl.core.Intake.Scope;
import app.easyddl.core.Intake.Source;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public record RememberedGroup(Source source, String group, Scope scope, ChatGroups.Addition addition) {
    private static final Pattern REFERENCE = Pattern.compile("(?:刚才|方才|上次|之前|前面)(?:\\s*(?:说的|提到的|确认的|接入的|汇入的|追加的|设置的|的))?"
            + "\\s*(?:那个|这个|那条|这一条|该)?\\s*(qq|微信)?\\s*(?:群聊|群)(?:的汇入范围)?", Pattern.CASE_INSENSITIVE);

    public record Change(RememberedGroup group, Scope scope) {
        public String preview() {
            return group.source.label + "群「" + group.group + "」 · " + scope.summary();
        }

        public boolean exclusive(Rule after) { return after.chatOverride(group.source, group.group) != null; }
    }

    static boolean referred(String text) { return REFERENCE.matcher(text).find(); }

    static RememberedGroup named(Rule rule, Source source, String name) {
        var matches = configured(rule).stream().filter(target -> target.source == source && ChatGroups.key(target.group).equals(ChatGroups.key(name)))
                .distinct().collect(java.util.stream.Collectors.toList());
        if (matches.size() != 1) throw new IllegalArgumentException(source.label + "群「" + name + "」"
                + (matches.isEmpty() ? "当前没有可核对的汇入范围。" : "有多个汇入范围，请从来源设置选定要调整的一条。"));
        return matches.get(0);
    }

    static String configuredName(Rule rule, Source source, String name) {
        return configured(rule).stream().filter(target -> target.source == source && ChatGroups.key(target.group).equals(ChatGroups.key(name)))
                .map(RememberedGroup::group).findFirst().orElseThrow(() -> new IllegalArgumentException(source.label + "群「" + name
                        + "」当前没有可核对的汇入范围。"));
    }

    static RememberedGroup resolve(InstructionPlan.Snapshot before, String instruction) {
        var available = configured(before.intake());
        var turns = before.memory().turns();
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            List<RememberedGroup> matches;
            if (turn.chatIds().isEmpty()) {
                if (!turn.applied().contains("汇入范围")) continue;
                matches = available.stream().filter(target -> ChatGroups.mentioned(target.source, target.group, turn.requirement()))
                        .collect(java.util.stream.Collectors.toList());
                if (matches.isEmpty()) continue;
            } else {
                if (turn.chatIds().size() > 1) throw ambiguous();
                matches = available.stream().filter(target -> turn.chatIds().contains(target.identity()))
                        .collect(java.util.stream.Collectors.toList());
                if (matches.isEmpty()) throw identify();
            }
            if (matches.size() != 1) throw ambiguous();
            var target = matches.get(0);
            var requested = REFERENCE.matcher(instruction);
            if (requested.find() && requested.group(1) != null
                    && (requested.group(1).equalsIgnoreCase("qq") ? Source.QQ : Source.WECHAT) != target.source) throw identify();
            return target;
        }
        throw identify();
    }

    private static List<RememberedGroup> configured(Rule rule) {
        var targets = new ArrayList<RememberedGroup>();
        for (Source source : List.of(Source.QQ, Source.WECHAT)) {
            var route = rule.forSource(source);
            if (!route.kinds().isEmpty()) {
                var local = rule.scopes().get(source);
                var scope = new Scope(route.kinds(), route.keywords(), local == null ? List.of() : local.excludedKeywords(), route.topicKeywords(),
                        false, route.requireAllKeywords());
                for (String group : route.groups(source)) if (rule.chatOverride(source, group) == null) {
                    targets.add(new RememberedGroup(source, group, scope, null));
                }
            }
        }
        for (var addition : rule.chatAdditions()) {
            for (String name : addition.groups()) {
                var exclusive = rule.chatOverride(addition.source(), name);
                if (exclusive == null || rule.chatAdditions().indexOf(addition) >= rule.chatAdditions().indexOf(exclusive)) {
                    targets.add(new RememberedGroup(addition.source(), name, addition.scope(), addition));
                }
            }
        }
        return targets;
    }

    private boolean overlapping(Rule rule) {
        int matching = 0;
        if (rule.sources().contains(source) && ChatGroups.allowsGroup(rule.forSource(source), source, group)) matching++;
        for (var extra : rule.chatAdditions()) {
            if (extra.source() == source && extra.groups().stream().anyMatch(name -> ChatGroups.key(name).equals(ChatGroups.key(group)))) matching++;
        }
        return matching > 1;
    }

    Rule apply(Rule current, Scope updated) {
        if (!configured(current).contains(this)) throw identify();
        var additions = new ArrayList<>(current.chatAdditions());
        var existing = current.chatOverride(source, group);
        if (existing != null && addition != null && current.chatRoutes(source, group).stream().anyMatch(Rule::currentQqCourses)) {
            return replaceAddition(current, additions, updated);
        }
        if (existing != null || overlapping(current)) {
            if (existing != null) additions.remove(existing);
            additions.add(new ChatGroups.Addition(source, List.of(group), updated, true));
            return current.withChatAdditions(additions);
        }
        if (addition != null) return replaceAddition(current, additions, updated);
        var scopes = new EnumMap<Source, Scope>(Source.class);
        scopes.putAll(current.scopes());
        var groups = current.updatedGroups(current.sources(), java.util.Collections.emptyMap());
        var members = new ArrayList<>(groups.get(source));
        if (members.size() == 1) scopes.put(source, updated);
        else {
            members.remove(group);
            groups.put(source, members);
            additions.add(new ChatGroups.Addition(source, List.of(group), updated));
        }
        var kinds = current.kinds();
        if (current.groups(source).size() == 1 && !kinds.containsAll(updated.kinds())) {
            for (var other : current.sources()) if (other != source && !scopes.containsKey(other)) {
                scopes.put(other, new Scope(kinds, current.keywords(), List.of(), current.topicKeywords(), false, current.requireAllKeywords()));
            }
            kinds.addAll(updated.kinds());
        }
        return new Rule(current.sources(), kinds, current.reminderHours(), current.notifyChanges(), current.keywords(),
                scopes, groups, current.webScopes(), current.verifiedWebsites(), current.currentQqCourses(), current.excludedKeywords(),
                current.topicKeywords(), additions, current.websiteNames(), current.courseProviders(), current.requireAllKeywords());
    }

    private Rule replaceAddition(Rule current, ArrayList<ChatGroups.Addition> additions, Scope updated) {
        int index = additions.indexOf(addition);
        var members = new ArrayList<>(addition.groups());
        members.remove(group);
        var replacement = new ChatGroups.Addition(source, List.of(group), updated, addition.exclusive(),
                addition.requiresCourseMatch() && updated.kinds().contains(Intake.Kind.HOMEWORK));
        if (members.isEmpty()) additions.set(index, replacement);
        else {
            additions.set(index, new ChatGroups.Addition(source, members, scope, false, addition.requiresCourseMatch()));
            additions.add(index + 1, replacement);
        }
        return current.withChatAdditions(additions);
    }

    static List<String> confirmed(ModelRules.Draft draft, String instruction, Rule previous, Rule applied, Change change) {
        var changed = new LinkedHashSet<String>();
        var mentioned = new LinkedHashSet<String>();
        var prior = configured(previous);
        for (var target : configured(applied)) {
            if (change != null && target.source == change.group.source && target.group.equals(change.group.group)) {
                changed.add(target.identity());
            } else if (draft != null && draft.stop() == null && ChatGroups.mentioned(target.source, target.group, instruction)) {
                mentioned.add(target.identity());
                if (!prior.contains(target)) changed.add(target.identity());
            }
        }
        return new ArrayList<>(changed.isEmpty() ? mentioned : changed);
    }

    static List<String> identities(Rule rule, Source source, String group, Scope scope) {
        return configured(rule).stream().filter(target -> target.source == source && ChatGroups.key(target.group).equals(ChatGroups.key(group))
                        && target.scope.equals(scope))
                .map(RememberedGroup::identity).distinct().collect(java.util.stream.Collectors.toList());
    }

    static List<String> identities(Rule rule, ChatGroups.Filter filter) {
        return Collections.unmodifiableList(configured(rule).stream().filter(target -> target.source == filter.source()
                        && ChatGroups.key(target.group).equals(ChatGroups.key(filter.group())) && !filter.selected(target.scope.kinds()).isEmpty())
                .map(RememberedGroup::identity).distinct().collect(Collectors.toList()));
    }

    private String identity() {
        return CourseProgress.hash("chat-scope\n" + source + "\n" + ChatGroups.key(group) + "\n" + (addition != null)
                + "\n" + scope.kinds() + "\n" + String.join("\n", scope.keywords()) + "\t" + String.join("\n", scope.excludedKeywords())
                + "\t" + String.join("\n", scope.topicKeywords())
                + (scope.requireAllKeywords() ? "\nall-keywords" : "")
                + (addition != null && addition.requiresCourseMatch() ? "\ncurrent-course" : ""));
    }

    private static IllegalArgumentException ambiguous() { return new IllegalArgumentException("上次确认了多个群聊范围。请写明 QQ 群或微信群的名称。"); }
    private static IllegalArgumentException identify() { return new IllegalArgumentException("记忆里没有当前可核对的群聊范围。请写明 QQ 群或微信群的名称。"); }
}
