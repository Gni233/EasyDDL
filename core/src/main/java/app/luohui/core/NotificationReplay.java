package app.luohui.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

public final class NotificationReplay {
    public static final int MAX_MESSAGES_PER_SOURCE = 100;
    public static final long REQUEST_LIFETIME = 5 * 60_000L;
    public static final List<Intake.Source> SOURCES = List.of(Intake.Source.QQ, Intake.Source.WECHAT, Intake.Source.CHAOXING);

    public enum Outcome { CHECKED, PARTIAL, UNAVAILABLE }

    public record Count(int readable, int added) {
        public static final Count NONE = new Count(0, 0);
        public Count {
            if (readable < 0 || added < 0 || added > readable) throw new IllegalArgumentException("通知补查统计无效。");
        }
    }

    public record Check(String scope, long at, Outcome outcome, Count count, List<AgendaSelection.Ref> refs) {
        public Check { refs = List.copyOf(refs); }
        public Check(String scope, long at, Outcome outcome, Count count) { this(scope, at, outcome, count, List.of()); }
        public String describe(LongFunction<String> date) {
            return switch (outcome) {
                case CHECKED -> "重读系统保留通知 · " + date.apply(at) + " · 有正文 " + count.readable + " 条 · 新增来源 " + count.added + " 条";
                case PARTIAL -> "已重读部分系统通知 · " + date.apply(at) + " · 有正文 " + count.readable + " 条 · 新增来源 " + count.added + " 条";
                case UNAVAILABLE -> "上次暂未能读取系统保留的通知 · " + date.apply(at);
            };
        }
    }

    public record ApplicationCoverage(Check latest, long lastBodyReadAt) {}
    public record Coverage(Check latest, long lastBodyReadAt) {}

    public record NamedRequest(SourceCoverage.Named named, String scope, long startedAt) {
        public static NamedRequest begin(SourceCoverage.Named named, Intake.Rule rule, Map<String, AppNotice.Binding> apps, long now) {
            String current = namedScope(named, rule, apps);
            return current.isEmpty() ? null : new NamedRequest(named, current, now);
        }

        public long remaining(long now) {
            return now < startedAt ? 0 : Math.max(0, REQUEST_LIFETIME - (now - startedAt));
        }

        public boolean matches(Intake.Rule rule, Map<String, AppNotice.Binding> apps) {
            return !scope.isEmpty() && scope.equals(namedScope(named, rule, apps));
        }
    }

    private NotificationReplay() {}

    private static String namedScope(SourceCoverage.Named named, Intake.Rule rule, Map<String, AppNotice.Binding> apps) {
        String key = named.key();
        if (key.isEmpty()) return "";
        var text = new StringBuilder(key).append('\n').append(named.kind()).append('\n').append(String.join("\t", rule.excludedKeywords()));
        if (named.chat()) {
            var routes = SourceCoverage.namedChatRoutes(rule, named);
            if (routes.isEmpty()) return "";
            for (var route : routes) append(text, route, named.source());
        } else if (named.source() == Intake.Source.APP) {
            var binding = apps.get(named.identity());
            if (binding == null || named.kind() != null && !binding.scope().kinds().contains(named.kind())) return "";
            text.append('\n').append(binding.label());
            append(text, binding.route(rule.excludedKeywords()).forSource(Intake.Source.APP), Intake.Source.APP);
        } else return "";
        return CourseProgress.hash(text.toString());
    }

    public static Map<Intake.Source, String> changed(Intake.Rule before, Intake.Rule after) {
        var selected = new EnumMap<Intake.Source, String>(Intake.Source.class);
        for (var source : SOURCES) {
            String current = scope(after, source);
            if (!current.isEmpty() && !current.equals(scope(before, source))) selected.put(source, current);
        }
        return selected;
    }

    public static Map<Intake.Source, String> learnedHomework(Intake.Rule rule, HomeworkPatterns.Rules before, HomeworkPatterns.Rules after) {
        if (before.recognitionShapes().containsAll(after.recognitionShapes())) return Map.of();
        var selected = new EnumMap<Intake.Source, String>(Intake.Source.class);
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            if (rule.chatRoutes(source).stream().anyMatch(route -> route.kinds().contains(Intake.Kind.HOMEWORK))) {
                selected.put(source, scope(rule, source));
            }
        }
        return selected;
    }

    public static String scope(Intake.Rule rule, Intake.Source source) {
        if (!rule.usesSource(source)) return "";
        var text = new StringBuilder(source.name());
        append(text, rule.forSource(source), source);
        for (var addition : rule.chatAdditions()) {
            if (addition.source() != source) continue;
            text.append('\n').append(addition.exclusive()).append('\n').append(String.join("\t", addition.groups())).append('\n')
                    .append(addition.scope().kinds()).append('\n').append(String.join("\t", addition.scope().keywords())).append('\n')
                    .append(String.join("\t", addition.scope().excludedKeywords())).append('\n')
                    .append(String.join("\t", addition.scope().topicKeywords()));
            if (addition.requiresCourseMatch()) text.append("\ncurrent-course");
            if (addition.scope().requireAllKeywords()) text.append("\nall-keywords");
        }
        text.append('\n').append(String.join("\t", rule.excludedKeywords()));
        return CourseProgress.hash(text.toString());
    }

    private static void append(StringBuilder text, Intake.Rule rule, Intake.Source source) {
        text.append('\n').append(rule.sources()).append('\n').append(rule.kinds()).append('\n')
                .append(String.join("\t", rule.keywords())).append('\n').append(String.join("\t", rule.excludedKeywords())).append('\n')
                .append(String.join("\t", rule.topicKeywords())).append('\n').append(String.join("\t", rule.groups(source))).append('\n')
                .append(rule.currentQqCourses());
        if (rule.requireAllKeywords()) text.append("\nall-keywords");
    }

    public static Check checked(Path directory, Intake.Rule rule, Intake.Source source) {
        var coverage = checkedCoverage(directory, rule, source);
        return coverage == null ? null : coverage.latest;
    }

    public static Coverage checkedCoverage(Path directory, Intake.Rule rule, Intake.Source source) {
        return readCoverage(file(directory, source), scope(rule, source));
    }

    private static Coverage readCoverage(Path path, String scope) {
        if (scope.isEmpty()) return null;
        try (var input = Files.newBufferedReader(path)) {
            String line = input.readLine();
            if (line == null) return null;
            var parts = line.split("\t", -1);
            if (parts.length == 2 && scope.equals(parts[0])) {
                long body = bodyTime(parts[1]);
                return body == 0 ? null : new Coverage(null, body);
            }
            if (parts.length != 5) return null;
            var check = parseCheck(parts, scope);
            return check == null ? null : new Coverage(check, Math.max(readTime(check), bodyTime(input.readLine())));
        } catch (IOException | IllegalArgumentException invalid) { return null; }
    }

    private static long bodyTime(String value) {
        if (value == null) return 0;
        try { return Math.max(0, Long.parseLong(value)); }
        catch (NumberFormatException invalid) { return 0; }
    }

    private static long readTime(Check check) {
        return check == null || check.outcome == Outcome.UNAVAILABLE || check.count.readable == 0 ? 0 : check.at;
    }

    public static ApplicationCoverage checkedApplication(Path directory, NamedRequest request) {
        if (!wholeApplication(request)) return null;
        try (var input = Files.newBufferedReader(applicationFile(directory, request))) {
            String line = input.readLine();
            if (line == null) return null;
            var parts = line.split("\t", -1);
            if (parts.length != 6) return null;
            var check = parseCheck(parts, request.scope);
            long bodyRead = Long.parseLong(parts[5]);
            return check == null || bodyRead < 0 || bodyRead > check.at ? null : new ApplicationCoverage(check, bodyRead);
        } catch (IOException | IllegalArgumentException invalid) { return null; }
    }

    public static void rememberApplication(Path directory, NamedRequest request, Check check) throws IOException {
        if (!wholeApplication(request) || !request.named.key().equals(check.scope) || check.at <= 0) return;
        var previous = checkedApplication(directory, request);
        if (previous != null && previous.latest.at > check.at) return;
        long bodyRead = check.outcome == Outcome.CHECKED && check.count.readable > 0 ? check.at
                : previous == null ? 0 : previous.lastBodyReadAt;
        write(applicationFile(directory, request), wire(request.scope, check) + "\t" + bodyRead);
    }

    private static boolean wholeApplication(NamedRequest request) {
        return request != null && request.named.source() == Intake.Source.APP && request.named.kind() == null
                && AppNotice.validIdentity(request.named.identity()) && !request.scope.isEmpty();
    }

    private static Check parseCheck(String[] parts, String scope) {
        if (!scope.equals(parts[0])) return null;
        long at = Long.parseLong(parts[1]);
        return at <= 0 ? null : new Check(scope, at, Outcome.valueOf(parts[2]),
                new Count(Integer.parseInt(parts[3]), Integer.parseInt(parts[4])));
    }

    public static synchronized void remember(Path directory, Intake.Source source, Check check) throws IOException {
        var path = file(directory, source);
        if (check.scope.isEmpty() || check.at <= 0) return;
        var previous = readCoverage(path, check.scope);
        var latest = previous == null ? null : previous.latest;
        long body = Math.max(readTime(check), previous == null ? 0 : previous.lastBodyReadAt);
        if (latest == null || latest.at <= check.at) writeCoverage(path, check.scope, check, body);
        else if (body > previous.lastBodyReadAt) writeCoverage(path, check.scope, latest, body);
    }

    public static synchronized void rememberBody(Path directory, Intake.Source source, String scope, long at) throws IOException {
        if (scope.isEmpty() || at <= 0) return;
        var path = file(directory, source);
        var previous = readCoverage(path, scope);
        if (previous == null || at > previous.lastBodyReadAt) {
            writeCoverage(path, scope, previous == null ? null : previous.latest, at);
        }
    }

    private static void writeCoverage(Path path, String scope, Check latest, long body) throws IOException {
        write(path, latest == null ? scope + "\t" + body : wire(scope, latest) + "\n" + body);
    }

    private static String wire(String scope, Check check) {
        return scope + "\t" + check.at + "\t" + check.outcome.name() + "\t" + check.count.readable + "\t" + check.count.added;
    }

    private static void write(Path destination, String contents) throws IOException {
        var temporary = Files.createTempFile(destination.getParent(), "notification-replay-", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(temporary)) { output.write(contents); }
            try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private static Path file(Path directory, Intake.Source source) {
        return directory.resolve("notification-replay-" + source.name().toLowerCase(java.util.Locale.ROOT) + ".txt");
    }

    private static Path applicationFile(Path directory, NamedRequest request) {
        return directory.resolve("application-notification-replay-" + request.named.key() + ".txt");
    }
}
