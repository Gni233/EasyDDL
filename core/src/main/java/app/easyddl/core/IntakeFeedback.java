package app.easyddl.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;

/** Local observations about a single, explicitly configured keyword rule. */
public final class IntakeFeedback {
    public static final String REVIEW = "预览任一词匹配";
    public static final String KEEP = "保持现有规则";
    private static final int MINIMUM = 3;
    private static final int MAX_EVENTS = 256;
    private static final int MAX_KEPT = 128;
    private static final long WINDOW = Duration.ofDays(7).toMillis();
    private static final String FILE = "intake-feedback.txt";

    private record Target(Intake.Source source, String identity, String label, Intake.Kind kind, Intake.Rule rule) {
        String signature() {
            String name = source == Intake.Source.APP ? identity : ChatGroups.key(identity);
            var scope = rule.filterScope();
            return CourseProgress.hash(new JSONArray().put(source.name()).put(name).put(kind.name())
                    .put(new JSONArray(scope.kinds().stream().map(Enum::name).collect(java.util.stream.Collectors.toList()))).put(new JSONArray(scope.keywords()))
                    .put(new JSONArray(scope.excludedKeywords())).put(new JSONArray(scope.topicKeywords())).put(scope.requireAllKeywords()).toString());
        }
    }

    public record Signal(String scope, String item, String missing, long at) {
        String identity() { return scope + item; }
    }

    private record Observations(Map<String, Signal> events, Map<String, Long> kept) {}

    public static final class Suggestion {
        private final Target target;
        private final AppNotice.Binding binding;
        private final String missing;

        private Suggestion(Target target, AppNotice.Binding binding, String missing) {
            this.target = target;
            this.binding = binding;
            this.missing = missing;
        }

        public String message() {
            return target.label + " · 近期三条" + target.kind.label + "都缺少「" + missing + "」，按当前规则跳过。";
        }

        public boolean application() { return binding != null; }

        public AppNotice.Change applicationChange(Map<String, AppNotice.Binding> apps, Intake.Rule rules) {
            var current = apps.get(binding.identity());
            if (!binding.equals(current) || !target.signature().equals(appTarget(current, rules, target.kind).signature())) return null;
            var scope = binding.scope();
            return new AppNotice.Change(binding, new AppNotice.Binding(binding.identity(), binding.label(),
                    new Intake.Scope(scope.kinds(), scope.keywords(), scope.excludedKeywords(), scope.topicKeywords())));
        }

        public InstructionPlan groupPlan(InstructionPlan.Snapshot before) {
            var active = chatTarget(before.intake(), target.source, target.identity, target.kind);
            if (active == null || !active.signature().equals(target.signature())) return null;
            var filter = new ChatGroups.Filter(target.source, target.identity, EnumSet.of(target.kind), List.of(), active.rule.keywords(), false);
            return new InstructionPlan(before, null, "", null).withChatFilters(List.of(filter),
                    target.label + "的" + target.kind.label + "改为匹配任一关键词");
        }
    }

    private IntakeFeedback() {}

    public static Signal application(AppNotice.Binding binding, Intake.Rule full, IntakeProbe.Match match,
                                     String context, String body, long time) {
        if (match.candidate() == null || !binding.scope().requireAllKeywords()) return null;
        var target = appTarget(binding, full, match.candidate().kind());
        return signal(target, match.candidate(), context, body, match.included(), match.cause() == IntakeProbe.Cause.REQUIRED_WORD, time);
    }

    public static Signal chat(Intake.Rule full, Intake.Source source, String group, Intake.Candidate candidate,
                              String context, String body, boolean passed, long time) {
        if (candidate == null || group == null || group.isBlank()) return null;
        var target = chatTarget(full, source, group, candidate.kind());
        if (target == null) return null;
        var check = target.rule.admission(source, candidate.kind(), context, body, "");
        return signal(target, candidate, context, body, passed, check.exclusion() == Intake.Exclusion.REQUIRED_WORD, time);
    }

    private static Signal signal(Target target, Intake.Candidate candidate, String context, String body,
                                 boolean passed, boolean required, long time) {
        if (candidate.isChange() || target.rule.keywords().size() < 2 || !(passed || required)) return null;
        String missing = "";
        if (!passed) {
            String searchable = Intake.normalize(context + "\n" + body);
            var absent = target.rule.keywords().stream().filter(word -> !searchable.contains(Intake.normalize(word)))
                    .collect(java.util.stream.Collectors.toList());
            if (absent.size() != 1) return null;
            missing = CourseProgress.hash(Intake.normalize(absent.get(0)));
        }
        String identity = candidate.key() == null ? candidate.title() : candidate.key();
        return new Signal(target.signature(), CourseProgress.hash(Intake.normalize(identity)), missing, time);
    }

    private static Target appTarget(AppNotice.Binding app, Intake.Rule full, Intake.Kind kind) {
        return new Target(Intake.Source.APP, app.identity(), app.label(), kind, app.route(full.excludedKeywords()).forSource(Intake.Source.APP));
    }

    private static Target chatTarget(Intake.Rule full, Intake.Source source, String group, Intake.Kind kind) {
        if (kind == Intake.Kind.HOMEWORK || !ChatGroups.supports(source)) return null;
        var routes = full.chatRoutes(source, group).stream().filter(route -> route.kinds().contains(kind))
                .collect(java.util.stream.Collectors.toList());
        if (routes.size() != 1) return null;
        var route = routes.get(0);
        if (!route.requireAllKeywords() || route.groups(source).stream().noneMatch(name -> ChatGroups.key(name).equals(ChatGroups.key(group)))) return null;
        return new Target(source, group, source.label + "群「" + group + "」", kind, route);
    }

    public static synchronized void observe(Path directory, Signal signal, long now) {
        if (signal == null) return;
        observe(directory, List.of(signal), now);
    }

    public static synchronized void observe(Path directory, List<Signal> incoming, long now) {
        if (incoming.isEmpty()) return;
        var state = read(directory, now);
        boolean changed = false;
        for (var signal : incoming) {
            long keptAt = state.kept.getOrDefault(signal.scope, 0L);
            if (!recent(signal.at, now) || signal.at <= keptAt) continue;
            var old = state.events.get(signal.identity());
            if (old != null && (old.at >= signal.at || old.missing.equals(signal.missing)
                    || old.at <= keptAt && !signal.missing.isEmpty())) continue;
            state.events.put(signal.identity(), signal);
            changed = true;
        }
        if (changed) write(directory, state);
    }

    public static synchronized boolean keep(Path directory, Suggestion suggestion, long now) {
        var state = read(directory, now);
        state.kept.merge(suggestion.target.signature(), now, Math::max);
        return write(directory, state);
    }

    private static boolean write(Path directory, Observations state) {
        try {
            var temporary = Files.createTempFile(directory, "intake-feedback-", ".tmp");
            try {
                var lines = new ArrayList<String>();
                state.events.values().stream().sorted(Comparator.comparingLong(Signal::at).reversed()).limit(MAX_EVENTS)
                        .map(row -> row.scope + "\t" + row.item + "\t" + row.missing + "\t" + row.at).forEach(lines::add);
                state.kept.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(MAX_KEPT)
                        .map(entry -> "keep\t" + entry.getKey() + "\t" + entry.getValue()).forEach(lines::add);
                Files.write(temporary, lines);
                var destination = directory.resolve(FILE);
                try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING); }
            } finally { Files.deleteIfExists(temporary); }
            return true;
        } catch (IOException unavailable) { return false; }
    }

    public static Suggestion suggestion(Path directory, Intake.Rule rules, Map<String, AppNotice.Binding> apps, long now) {
        return suggestion(directory, rules, apps, null, now);
    }

    public static synchronized Suggestion suggestion(Path directory, Intake.Rule rules, Map<String, AppNotice.Binding> apps,
                                                     SourceCoverage.Named named, long now) {
        var state = read(directory, now);
        var events = state.events.values().stream().filter(row -> row.at > state.kept.getOrDefault(row.scope, 0L))
                .sorted(Comparator.comparingLong(Signal::at).reversed()).collect(java.util.stream.Collectors.toList());
        if (events.size() < MINIMUM) return null;
        var targets = new LinkedHashMap<Target, AppNotice.Binding>();
        for (var app : apps.values()) if (app.scope().requireAllKeywords()) {
            for (var kind : app.scope().kinds()) targets.put(appTarget(app, rules, kind), app);
        }
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            var groups = new java.util.LinkedHashSet<>(rules.groups(source));
            for (var addition : rules.chatAdditions()) if (addition.source() == source) groups.addAll(addition.groups());
            for (var group : groups) for (var kind : Intake.Kind.values()) {
                var target = chatTarget(rules, source, group, kind);
                if (target != null) targets.put(target, null);
            }
        }
        Suggestion result = null;
        long latest = 0;
        for (var entry : targets.entrySet()) {
            var target = entry.getKey();
            if (named != null && (named.source() != target.source || named.kind() != null && named.kind() != target.kind || !(named.chat()
                    ? ChatGroups.key(named.identity()).equals(ChatGroups.key(target.identity)) : named.identity().equals(target.identity)))) continue;
            String signature = target.signature();
            var last = events.stream().filter(row -> row.scope.equals(signature)).limit(MINIMUM)
                    .collect(java.util.stream.Collectors.toList());
            if (last.size() != MINIMUM) continue;
            var newest = last.get(0);
            if (newest.at <= latest) continue;
            String missing = newest.missing;
            if (missing.isEmpty() || last.stream().anyMatch(row -> !row.missing.equals(missing))) continue;
            for (String word : target.rule.keywords()) if (CourseProgress.hash(Intake.normalize(word)).equals(missing)) {
                result = new Suggestion(target, entry.getValue(), word);
                latest = newest.at;
                break;
            }
        }
        return result;
    }

    private static Observations read(Path directory, long now) {
        var state = new Observations(new LinkedHashMap<>(), new LinkedHashMap<>());
        var path = directory.resolve(FILE);
        try {
            if (Files.size(path) > 80_000) return state;
            for (String line : Files.readAllLines(path)) {
                String[] fields = line.split("\t", -1);
                if (fields.length == 3 && fields[0].equals("keep") && fields[1].matches("[a-f0-9]{64}")) {
                    long keptAt = time(fields[2]);
                    if (recent(keptAt, now)) state.kept.merge(fields[1], keptAt, Math::max);
                    continue;
                }
                if (fields.length != 4 || !fields[0].matches("[a-f0-9]{64}") || !fields[1].matches("[a-f0-9]{64}")
                        || !fields[2].matches("(?:[a-f0-9]{64})?")) continue;
                var row = new Signal(fields[0], fields[1], fields[2], time(fields[3]));
                if (recent(row.at, now)) state.events.putIfAbsent(row.identity(), row);
            }
        } catch (IOException unavailable) { /* Observations are optional. */ }
        return state;
    }

    private static long time(String value) {
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { return 0; }
    }

    private static boolean recent(long at, long now) { return at > 0 && at <= now && at >= now - WINDOW; }
}
