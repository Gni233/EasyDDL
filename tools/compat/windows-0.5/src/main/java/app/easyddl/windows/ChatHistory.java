package app.easyddl.windows;

import app.easyddl.core.Intake;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.ChatNoticeParts;
import app.easyddl.core.Intake.Kind;
import app.easyddl.core.Intake.Rule;
import app.easyddl.windows.DesktopInbox.Channel;
import app.easyddl.windows.DesktopInbox.Input;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

final class ChatHistory {
    static final long INTERVAL = TimeUnit.MINUTES.toMillis(30);
    private static final long FOLLOW_UP = TimeUnit.MINUTES.toMillis(2);
    private static final int FIRST_DEPTH = 3;
    private static final int MAX_DEPTH = 12;
    private static final int MAX_TERMS = 8;
    private static final int MAX_TOPIC_TERMS = 8;
    private static final int MAX_LEARNED_TERMS = 2;
    private static final long MODEL_RETRY = TimeUnit.HOURS.toMillis(1);

    record Query(String term, boolean homework) {}
    private static final List<Query> COURSE_DELIVERABLE_TERMS = List.of(new Query("论文", true), new Query("实验报告", true));

    record Plan(String scope, List<Query> baseTerms, boolean usedModel, long retryModelAfter, Set<String> learnedShapes) {
        Plan {
            baseTerms = List.copyOf(baseTerms);
            learnedShapes = Set.copyOf(learnedShapes);
        }
        Plan(String scope, List<Query> terms, boolean usedModel, long retryModelAfter) {
            this(scope, terms, usedModel, retryModelAfter, Set.of());
        }
        boolean matches(Rule rule, String course) { return matches(rule, course, null); }
        boolean matches(Rule rule, String course, CourseRoster roster) { return scope.equals(scopeOf(rule, course, roster)); }

        Plan withLearning(Rule rule, HomeworkPatterns.Rules learned) {
            return new Plan(scope, baseTerms, usedModel, retryModelAfter, activeShapes(rule, learned));
        }

        boolean currentLearning(Rule rule, HomeworkPatterns.Rules learned) {
            return learnedShapes.equals(activeShapes(rule, learned));
        }

        List<Query> terms() {
            if (learnedShapes.isEmpty()) return baseTerms;
            var terms = new ArrayList<>(baseTerms);
            HomeworkPatterns.searchCues(learnedShapes).stream().map(word -> new Query(word, true))
                    .filter(word -> baseTerms.stream().noneMatch(original -> original.term().equals(word.term())))
                    .limit(MAX_LEARNED_TERMS).forEach(terms::add);
            return List.copyOf(terms);
        }
    }

    private static Set<String> activeShapes(Rule rule, HomeworkPatterns.Rules learned) {
        return rule.kinds().contains(Kind.HOMEWORK) ? learned.recognitionShapes() : Set.of();
    }

    record Pass(LocalDate through, String since, int next, List<Integer> depths) {
        int finished() { return (int) depths.stream().filter(depth -> depth == -1).count(); }

        Pass record(boolean complete, boolean wasRead) {
            var updated = new ArrayList<>(depths);
            if (complete) updated.set(next, -1);
            else if (wasRead) updated.set(next, Math.min(MAX_DEPTH, depths.get(next) + FIRST_DEPTH));
            int cursor = next;
            do { cursor = (cursor + 1) % updated.size(); }
            while (cursor != next && updated.get(cursor) == -1);
            return new Pass(through, since, cursor, List.copyOf(updated));
        }
    }

    record Saved(Plan plan, long checkedAt, Map<String, String> bindings, Set<String> ambiguous, Set<String> missing,
                 long newest, LocalDate coveredThrough, Pass pass, long nextCheckAt, String state, int checkedGroups, boolean lastPartial,
                 WechatCoverage wechatCoverage, boolean foregroundOnly) {
        Saved {
            foregroundOnly |= state.equals("FOCUS");
        }
        Saved(Plan plan, long checkedAt, Map<String, String> bindings, Set<String> ambiguous, Set<String> missing,
              long newest, LocalDate coveredThrough, Pass pass, long nextCheckAt, String state, int checkedGroups, boolean lastPartial,
              WechatCoverage wechatCoverage) {
            this(plan, checkedAt, bindings, ambiguous, missing, newest, coveredThrough, pass, nextCheckAt, state, checkedGroups,
                    lastPartial, wechatCoverage, false);
        }
        Saved(Plan plan, long checkedAt, Map<String, String> bindings, Set<String> ambiguous, Set<String> missing,
              long newest, LocalDate coveredThrough, Pass pass, long nextCheckAt, String state, int checkedGroups, boolean lastPartial) {
            this(plan, checkedAt, bindings, ambiguous, missing, newest, coveredThrough, pass, nextCheckAt, state, checkedGroups, lastPartial, null);
        }
        Saved(Plan plan, long checkedAt) { this(plan, checkedAt, Map.of(), Set.of(), Set.of(), 0, null, null, 0, "", -1, false); }
        boolean needsClient() { return state.equals("NOT_OPEN") || state.equals("LOGIN_REQUIRED"); }
        long lastCheck(Rule rule, String course) { return plan != null && plan.matches(rule, course) ? checkedAt : 0; }

        Map<String, String> verifiedCourseGroups(Intake.Source source, Rule full, Rule route, CourseRoster roster) {
            if (!route.kinds().contains(Kind.HOMEWORK) || checkedAt <= 0 || !state.equals("DONE") || plan == null
                    || !plan.matches(route, "", roster)) return Map.of();
            var named = route.groups(source).stream().map(ChatGroups::key).collect(java.util.stream.Collectors.toSet());
            var groups = new LinkedHashMap<String, String>();
            bindings.forEach((name, exactTitle) -> {
                if (ambiguous.contains(name) || missing.contains(name)) return;
                String course = roster.courseForGroup(exactTitle);
                if (course == null || (route.currentQqCourses() ? !ChatGroups.key(course).equals(name) : !named.contains(name))
                        || !full.acceptsChatRoute(source, exactTitle, route)) return;
                String target = roster.targets().get(course);
                if (target != null) groups.put(AgendaSource.groupKey(source, exactTitle), target);
            });
            return Map.copyOf(groups);
        }
        boolean due(Rule rule, String course, long now) {
            return due(rule, course, null, now);
        }
        boolean due(Rule rule, String course, CourseRoster roster, long now) {
            if (plan == null || !plan.matches(rule, course, roster)) return true;
            long allowed = nextCheckAt > 0 ? nextCheckAt : checkedAt + INTERVAL;
            return allowed <= now || allowed > now + INTERVAL;
        }

        boolean newHomeworkShapes(Rule rule, HomeworkPatterns.Rules learned) {
            return plan != null && !plan.learnedShapes().containsAll(activeShapes(rule, learned));
        }

        boolean due(Rule rule, String course, CourseRoster roster, long now, HomeworkPatterns.Rules learned) {
            return newHomeworkShapes(rule, learned) || due(rule, course, roster, now);
        }
    }

    record WechatCoverage(int originals, int unread, int unclearRooms) {
        static WechatCoverage parse(String originals, String unread, String unclearRooms) {
            try {
                return new WechatCoverage(Integer.parseInt(originals), Integer.parseInt(unread), Integer.parseInt(unclearRooms));
            } catch (IllegalArgumentException invalid) { return null; }
        }

        WechatCoverage {
            if (originals < 0 || unread < 0 || unclearRooms < 0) throw new IllegalArgumentException("Invalid WeChat coverage");
        }

        String summary() {
            return "最近读取原文 " + originals + " 条" + (unread == 0 ? "" : " · " + unread + " 条原文待核对")
                    + (unclearRooms == 0 ? "" : " · " + unclearRooms + " 个会话待确认");
        }
    }

    record Scan(List<Input> messages, int groups, boolean partial, String state, Saved progress,
                List<app.easyddl.core.IntakeFeedback.Signal> feedback) {}

    static Path historyFile(Path directory, Intake.Source source) {
        return directory.resolve(source == Intake.Source.QQ ? "qq-history.properties" : "wechat-history.properties");
    }

    static Path coverageFile(Path historyFile, Rule route, Rule base) {
        return route.equals(base) ? historyFile
                : historyFile.resolveSibling(historyFile.getFileName() + "." + CourseProgress.hash(scopeOf(route, "")));
    }

    static Map<String, String> verifiedCourseGroups(Rule rule, CourseRoster roster,
                                                     BiFunction<Intake.Source, Rule, Saved> coverage) {
        if (roster == null || roster.targets().isEmpty()) return Map.of();
        var groups = new LinkedHashMap<String, String>();
        for (var source : List.of(Intake.Source.WECHAT, Intake.Source.QQ)) {
            for (var route : rule.chatRoutes(source)) {
                if (!route.currentQqCourses() && route.groups(source).isEmpty()) continue;
                groups.putAll(coverage.apply(source, route).verifiedCourseGroups(source, rule, route, roster));
            }
        }
        return Map.copyOf(groups);
    }

    private ChatHistory() {}

    static String scopeOf(Rule rule, String course) {
        return scopeOf(rule, course, null);
    }

    private static String scopeOf(Rule rule, String course, CourseRoster roster) {
        return "4\n" + rule.kinds() + "\n" + String.join("\n", rule.keywords())
                + (rule.requireAllKeywords() ? "\n同时包含" : "")
                + "\n\n" + String.join("\n", rule.chatGroups().values().stream().flatMap(List::stream).toList())
                + (rule.excludedKeywords().isEmpty() ? "" : "\n排除\n" + String.join("\n", rule.excludedKeywords()))
                + (rule.topicKeywords().isEmpty() ? "" : "\n主题\n" + String.join("\n", rule.topicKeywords()))
                + (course.isBlank() ? "" : "\nQQ课程=" + course)
                + (rule.currentQqCourses() ? "\nQQ本学期=" + (roster == null ? "" : CourseProgress.hash(roster.scope())) : "");
    }

    static Saved read(Path file) {
        try (var input = Files.newInputStream(file)) {
            var values = new Properties();
            values.load(input);
            int count = Integer.parseInt(values.getProperty("count"));
            String scope = values.getProperty("scope");
            if (scope == null || count < 1 || count > MAX_TERMS + MAX_TOPIC_TERMS) return new Saved(null, 0);
            var terms = new ArrayList<Query>(count);
            for (int i = 0; i < count; i++) {
                String term = values.getProperty("term." + i, "");
                if (!validTerm(term)) return new Saved(null, 0);
                terms.add(new Query(term, Boolean.parseBoolean(values.getProperty("homework." + i))));
            }
            String rawShapes = values.getProperty("learnedShapes", "");
            var shapes = rawShapes.isBlank() || rawShapes.length() > 1200 ? Set.<String>of()
                    : new HashSet<>(List.of(rawShapes.split("\n")));
            var plan = new Plan(scope, terms, Boolean.parseBoolean(values.getProperty("model")),
                    Long.parseLong(values.getProperty("retryModelAfter", "0")), shapes);
            int planned = plan.terms().size();
            var bindings = new LinkedHashMap<String, String>();
            var ambiguous = new HashSet<String>();
            var missing = new HashSet<String>();
            for (int i = 0; i < 120; i++) {
                String requested = values.getProperty("group." + i, "");
                if (requested.isEmpty()) continue;
                String title = values.getProperty("title." + i, "");
                String request = ChatGroups.key(requested);
                if (validTitle(title)) bindings.put(request, title);
                if (Boolean.parseBoolean(values.getProperty("ambiguous." + i))) ambiguous.add(request);
                if (Boolean.parseBoolean(values.getProperty("missing." + i))) missing.add(request);
            }
            String covered = values.getProperty("coveredThrough", "");
            Pass pass = null;
            if (values.containsKey("pass.through")) {
                var depths = java.util.Arrays.stream(values.getProperty("pass.depths", "").split(",")).map(Integer::valueOf).toList();
                int next = Integer.parseInt(values.getProperty("pass.next", "0"));
                String since = values.getProperty("pass.since", "");
                if (depths.size() == planned && next >= 0 && next < planned && depths.get(next) != -1
                        && depths.stream().allMatch(depth -> depth == -1 || depth >= FIRST_DEPTH && depth <= MAX_DEPTH)) {
                    if (!since.equals("all")) LocalDate.parse(since);
                    pass = new Pass(LocalDate.parse(values.getProperty("pass.through")), since, next, depths);
                }
            }
            return new Saved(plan, Long.parseLong(values.getProperty("checkedAt", "0")), Map.copyOf(bindings), Set.copyOf(ambiguous), Set.copyOf(missing),
                    Long.parseLong(values.getProperty("newest", "0")), covered.isBlank() ? null : LocalDate.parse(covered), pass,
                    Long.parseLong(values.getProperty("nextCheckAt", "0")), values.getProperty("state", ""),
                    Integer.parseInt(values.getProperty("checkedGroups", "-1")), Boolean.parseBoolean(values.getProperty("lastPartial")),
                    WechatCoverage.parse(values.getProperty("wechat.originals"), values.getProperty("wechat.unread"), values.getProperty("wechat.unclearRooms")),
                    Boolean.parseBoolean(values.getProperty("foregroundOnly")));
        } catch (IOException | IllegalArgumentException | DateTimeException invalid) {
            return new Saved(null, 0);
        }
    }

    static void save(Path file, Saved saved) throws IOException {
        var values = new Properties();
        var plan = saved.plan();
        values.setProperty("scope", plan.scope());
        values.setProperty("count", Integer.toString(plan.baseTerms().size()));
        for (int i = 0; i < plan.baseTerms().size(); i++) {
            var term = plan.baseTerms().get(i);
            values.setProperty("term." + i, term.term());
            values.setProperty("homework." + i, Boolean.toString(term.homework()));
        }
        values.setProperty("model", Boolean.toString(plan.usedModel()));
        values.setProperty("retryModelAfter", Long.toString(plan.retryModelAfter()));
        if (!plan.learnedShapes().isEmpty()) {
            values.setProperty("learnedShapes", String.join("\n", new java.util.TreeSet<>(plan.learnedShapes())));
        }
        values.setProperty("checkedAt", Long.toString(saved.checkedAt()));
        var names = new LinkedHashSet<>(saved.bindings().keySet());
        names.addAll(saved.ambiguous());
        names.addAll(saved.missing());
        int group = 0;
        for (String name : names) {
            values.setProperty("group." + group, name);
            if (saved.bindings().containsKey(name)) values.setProperty("title." + group, saved.bindings().get(name));
            if (saved.ambiguous().contains(name)) values.setProperty("ambiguous." + group, "true");
            if (saved.missing().contains(name)) values.setProperty("missing." + group, "true");
            group++;
        }
        if (saved.newest() != 0) values.setProperty("newest", Long.toString(saved.newest()));
        if (saved.coveredThrough() != null) values.setProperty("coveredThrough", saved.coveredThrough().toString());
        values.setProperty("nextCheckAt", Long.toString(saved.nextCheckAt()));
        values.setProperty("state", saved.state());
        if (saved.foregroundOnly()) values.setProperty("foregroundOnly", "true");
        values.setProperty("checkedGroups", Integer.toString(saved.checkedGroups()));
        values.setProperty("lastPartial", Boolean.toString(saved.lastPartial()));
        if (saved.wechatCoverage() != null) {
            values.setProperty("wechat.originals", Integer.toString(saved.wechatCoverage().originals()));
            values.setProperty("wechat.unread", Integer.toString(saved.wechatCoverage().unread()));
            values.setProperty("wechat.unclearRooms", Integer.toString(saved.wechatCoverage().unclearRooms()));
        }
        if (saved.pass() != null) {
            var pass = saved.pass();
            values.setProperty("pass.through", pass.through().toString());
            values.setProperty("pass.since", pass.since());
            values.setProperty("pass.next", Integer.toString(pass.next()));
            values.setProperty("pass.depths", pass.depths().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        }
        Path temporary = Files.createTempFile(file.getParent(), "chat-plan-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean validTerm(String word) {
        return !word.isBlank() && word.length() <= 40 && word.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean validTitle(String title) {
        return !title.isBlank() && title.length() <= 200 && title.codePoints().noneMatch(Character::isISOControl);
    }

    static Plan plan(DesktopModel model, Channel channel, Rule rule, String course, Plan cached, long now) throws InterruptedException {
        return plan(model, channel, rule, course, null, cached, now);
    }

    private static Plan plan(DesktopModel model, Channel channel, Rule rule, String course, CourseRoster roster, Plan cached, long now) throws InterruptedException {
        if (cached != null && rule.kinds().contains(Kind.HOMEWORK) && !cached.baseTerms().containsAll(COURSE_DELIVERABLE_TERMS)) {
            cached = null;
        }
        if (cached != null && cached.matches(rule, course, roster) && cached.usedModel()) return cached;
        var suggestions = new DesktopModel.SearchTerms(List.of(), List.of());
        boolean configured = false;
        try {
            var configuration = model.configuration();
            configured = configuration.configured();
            if (cached != null && cached.matches(rule, course, roster) && (now < cached.retryModelAfter() || !configured)) return cached;
            if (configured) suggestions = model.chatSearchTerms(configuration, channel.label, rule, course);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            // Use the confirmed intake rule when the model is temporarily unavailable.
        }
        var plan = buildPlan(rule, course, suggestions, configured, now);
        return new Plan(scopeOf(rule, course, roster), plan.terms(), plan.usedModel(), plan.retryModelAfter());
    }

    static Plan buildPlan(Rule rule, String course, DesktopModel.SearchTerms suggestions, boolean configured, long now) {
        boolean homework = rule.kinds().contains(Kind.HOMEWORK);
        boolean general = !homework || rule.kinds().size() > 1;
        var queries = new LinkedHashSet<Query>();
        if (homework) queries.add(new Query("作业", true));
        if (rule.kinds().contains(Kind.EVENT)) queries.add(new Query("报名", false));
        if (rule.kinds().contains(Kind.REFERENCE)) queries.add(new Query("资料", false));
        var topics = rule.topicKeywords().stream().filter(ChatHistory::validTerm).limit(MAX_TOPIC_TERMS).toList();
        topics.forEach(word -> queries.add(new Query(word, false)));
        if (queries.isEmpty()) queries.add(new Query("群公告", false));

        var required = new LinkedHashSet<>(queries);
        if (homework) {
            required.addAll(COURSE_DELIVERABLE_TERMS);
            required.add(new Query("补交", true));
        }
        if (rule.kinds().contains(Kind.EVENT)) {
            required.add(new Query("取消", false));
            required.add(new Query("改期", false));
        }
        var proposed = new LinkedHashSet<Query>();
        if (homework) addSuggestions(proposed, suggestions.homework(), true);
        if (general) addSuggestions(proposed, suggestions.general(), false);
        boolean usedModel = !proposed.isEmpty();
        proposed.removeAll(required);
        for (boolean academic : List.of(true, false)) {
            proposed.stream().filter(query -> query.homework() == academic).findFirst().ifPresent(queries::add);
        }
        rule.keywords().stream().filter(ChatHistory::validTerm).findFirst()
                .ifPresent(word -> queries.add(new Query(word, !general)));
        queries.addAll(required);
        queries.addAll(proposed);
        rule.keywords().stream().filter(ChatHistory::validTerm).limit(MAX_TERMS).forEach(word -> queries.add(new Query(word, !general)));
        var terms = queries.stream().limit(MAX_TERMS + topics.size()).toList();
        return new Plan(scopeOf(rule, course), terms, usedModel, configured && !usedModel ? now + MODEL_RETRY : 0);
    }

    private static void addSuggestions(Set<Query> target, List<String> suggestions, boolean homework) {
        suggestions.stream().filter(word -> word.length() <= 10 && validTerm(word))
                .limit(3).forEach(word -> target.add(new Query(word, homework)));
    }

    static Scan sync(DesktopModel model, Channel channel, Rule rule, String course, ZoneId zone, Saved saved,
                     HomeworkPatterns.Rules learned, boolean automatic) throws Exception {
        return sync(model, channel, rule, course, null, zone, saved, learned, automatic);
    }

    static Scan sync(DesktopModel model, Channel channel, Rule rule, String course, CourseRoster roster, ZoneId zone, Saved saved,
                     HomeworkPatterns.Rules learned, boolean automatic) throws Exception {
        return sync(model, channel, rule, course, roster, zone, saved, learned, automatic, false);
    }

    static Scan sync(DesktopModel model, Channel channel, Rule rule, String course, CourseRoster roster, ZoneId zone, Saved saved,
                     HomeworkPatterns.Rules learned, boolean automatic, boolean exactGroupNames) throws Exception {
        return sync(model, channel, rule, course, roster, zone, saved, learned, automatic, exactGroupNames, false);
    }

    static Scan sync(DesktopModel model, Channel channel, Rule rule, String course, CourseRoster roster, ZoneId zone, Saved saved,
                     HomeworkPatterns.Rules learned, boolean automatic, boolean exactGroupNames, boolean fullHomeworkHistory) throws Exception {
        Plan plan = plan(model, channel, rule, course, roster, saved.plan(), System.currentTimeMillis()).withLearning(rule, learned);
        var terms = plan.terms();
        LocalDate today = LocalDate.now(zone);
        LocalDate homeworkSince = today.minusMonths(4);
        boolean homework = rule.kinds().contains(Kind.HOMEWORK);
        boolean sameScope = saved.plan() != null && saved.plan().scope().equals(plan.scope());
        boolean samePlan = sameScope && saved.plan().baseTerms().equals(plan.baseTerms());
        boolean foregroundOnly = sameScope && saved.foregroundOnly();
        boolean retainsCoverage = samePlan && !saved.newHomeworkShapes(rule, learned);
        LocalDate covered = retainsCoverage ? saved.coveredThrough() : null;
        String searchSince = homework ? homeworkStart(today, fullHomeworkHistory ? null : covered).toString() : "all";
        Pass pass = retainsCoverage && saved.plan().terms().equals(terms) ? saved.pass() : null;
        if (automatic && (pass == null || pass.through().isAfter(today) || pass.through().isBefore(today.minusDays(2)))) {
            pass = new Pass(today, searchSince, 0, java.util.Collections.nCopies(terms.size(), FIRST_DEPTH));
        }
        if (automatic && homework && !pass.since().equals("all")) {
            // An in-progress pass can cross midnight. Keep its cursor while enforcing today's homework window in the client.
            LocalDate resumedSince = LocalDate.parse(pass.since());
            searchSince = resumedSince.isBefore(homeworkSince) ? homeworkSince.toString() : pass.since();
        }
        String commandName = channel == Channel.QQ ? "qq-history" : "wechat-history";
        String protocol = channel.name();
        boolean courseScoped = channel == Channel.QQ && rule.currentQqCourses();
        var jobs = automatic ? List.of(terms.get(pass.next())) : terms;
        boolean checksCourseGroups = courseScoped && jobs.stream().anyMatch(Query::homework);
        List<String> requests = courseScoped ? courseRequests(roster, rule.groups(channel.source)) : rule.groups(channel.source);
        var names = new LinkedHashMap<String, String>();
        for (String request : requests) names.put(ChatGroups.key(request), request);
        var existing = new LinkedHashMap<String, String>();
        if (!courseScoped || samePlan) names.keySet().forEach(key -> {
            String bound = saved.bindings().get(key);
            if (bound != null && (!exactGroupNames || key.equals(ChatGroups.key(bound)))) existing.put(key, bound);
        });
        var selection = new ArrayList<String>();
        if (courseScoped) selection.add("current:" + (roster == null ? "" : roster.term()));
        for (var request : names.entrySet()) {
            if (courseScoped && !checksCourseGroups) break;
            selection.add(request.getValue());
            selection.add(courseScoped ? "" : exactGroupNames ? request.getValue() : existing.getOrDefault(request.getKey(), ""));
        }
        String scope = Base64.getEncoder().encodeToString(String.join("\n", selection).getBytes(StandardCharsets.UTF_8));
        String mode = !automatic ? "manual" : foregroundOnly ? "focused" : "auto";
        var command = new ArrayList<>(List.of(commandName, mode, today.toString(), searchDates(jobs, searchSince),
                requests.isEmpty() && jobs.stream().allMatch(Query::homework) ? course : "", scope,
                Integer.toString(automatic ? pass.depths().get(pass.next()) : MAX_DEPTH)));
        jobs.forEach(job -> command.add(job.term()));
        Process capture = WindowsBridge.start(command.toArray(String[]::new));
        var messages = new ArrayList<Input>();
        var received = new ArrayList<String[]>();
        var confirmed = new LinkedHashMap<String, String>();
        var ambiguous = new HashSet<String>();
        var unclearWechatRooms = new HashSet<String>();
        WechatCoverage wechatCoverage = null;
        int groups = 0;
        boolean partial = true;
        String state = "ERROR";
        capture.getOutputStream().close();
        try (var reader = new BufferedReader(new InputStreamReader(capture.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                String[] fields = line.split("\t", 4);
                if (fields[0].equals(protocol + "_MSG") && fields.length == 4 && line.length() < 60_000) {
                    received.add(fields);
                } else if (fields[0].equals(protocol + "_GROUP") && fields.length == 3) {
                    String name = ChatGroups.key(text(fields[1]));
                    String title = text(fields[2]);
                    String expected = ChatGroups.key(existing.getOrDefault(name, name));
                    boolean qualified = channel == Channel.QQ && !exactGroupNames && !existing.containsKey(name);
                    String submittedTitle = ChatGroups.key(title);
                    String matchedCourse = courseScoped && roster != null ? roster.courseForGroup(title) : null;
                    boolean titleMatches = courseScoped ? matchedCourse != null && ChatGroups.key(matchedCourse).equals(name)
                            && ChatGroups.allowsGroup(rule, channel.source, title)
                            : qualified ? submittedTitle.contains(expected) : submittedTitle.equals(expected);
                    if (names.containsKey(name) && validTitle(title) && titleMatches) {
                        String previous = confirmed.putIfAbsent(name, title);
                        if (previous != null && !ChatGroups.key(previous).equals(ChatGroups.key(title))) ambiguous.add(name);
                    }
                } else if (fields[0].equals(protocol + "_AMBIGUOUS") && fields.length == 2) {
                    String name = ChatGroups.key(text(fields[1]));
                    if (names.containsKey(name)) ambiguous.add(name);
                } else if (channel == Channel.WECHAT && fields[0].equals("WECHAT_ROOM_UNCLEAR") && fields.length == 2 && line.length() < 1500) {
                    String room = text(fields[1]);
                    if (validTitle(room)) unclearWechatRooms.add(ChatGroups.key(room));
                } else if (channel == Channel.WECHAT && fields[0].equals("WECHAT_COVERAGE") && fields.length == 4) {
                    wechatCoverage = WechatCoverage.parse(fields[1], fields[2], fields[3]);
                } else if (fields[0].equals(protocol + "_DONE") && fields.length == 4) {
                    groups = Integer.parseInt(fields[1]);
                    partial = !fields[3].equals("0");
                    state = "DONE";
                } else if (fields[0].equals(protocol + "_STATE") && fields.length == 2) {
                    state = fields[1];
                }
            }
        } finally {
            if (capture.isAlive()) capture.destroy();
        }
        if (!unclearWechatRooms.isEmpty()) {
            for (String name : names.keySet()) {
                String bound = confirmed.getOrDefault(name, existing.get(name));
                if (bound != null && unclearWechatRooms.contains(ChatGroups.key(bound))) ambiguous.add(name);
            }
        }
        ambiguous.forEach(confirmed::remove);
        confirmed.entrySet().removeIf(entry -> unclearWechatRooms.contains(ChatGroups.key(entry.getValue())));
        if (checksCourseGroups && state.equals("DONE")) existing.clear();
        existing.putAll(confirmed);
        var allowed = new HashSet<String>();
        confirmed.values().forEach(title -> allowed.add(ChatGroups.key(title)));
        partial |= courseScoped ? checksCourseGroups && (confirmed.isEmpty() || !ambiguous.isEmpty()) : confirmed.size() < requests.size();
        partial |= !unclearWechatRooms.isEmpty() || wechatCoverage != null && (wechatCoverage.unread() > 0 || wechatCoverage.unclearRooms() > 0);
        long newest = samePlan ? saved.newest() : 0;
        var feedback = new ArrayList<app.easyddl.core.IntakeFeedback.Signal>();
        java.util.function.BiConsumer<String, app.easyddl.core.IntakeFeedback.Signal> observe = state.equals("DONE") && rule.requireAllKeywords()
                ? (group, signal) -> {
                    if (signal != null && allowed.contains(ChatGroups.key(group)) && feedback.size() < 256) feedback.add(signal);
                } : null;
        for (var fields : received) {
            Input input = message(fields, channel, rule, requests.isEmpty() ? course : "", zone, homeworkSince, learned, observe);
            if (input != null && !unclearWechatRooms.contains(ChatGroups.key(input.origin()))
                    && (courseScoped ? input.chosen() != Kind.HOMEWORK || allowed.contains(ChatGroups.key(input.origin()))
                    : requests.isEmpty() || allowed.contains(ChatGroups.key(input.origin())))) {
                messages.add(input.withChatRoute(rule));
                newest = Math.max(newest, input.time());
            }
        }
        long lastCheck = state.equals("DONE") ? System.currentTimeMillis() : samePlan ? saved.checkedAt() : 0;
        boolean complete = state.equals("DONE") && !partial;
        if (automatic) {
            if (state.equals("DONE")) pass = pass.record(complete, true);
            else if (courseScoped && state.equals("GROUP_SCOPE_PENDING")) pass = pass.record(false, false);
            if (homework && homeworkCovered(terms, pass)) covered = pass.through();
            if (pass.finished() == terms.size()) {
                pass = null;
            }
        } else if (complete) {
            if (homework) covered = today;
            pass = null;
        }
        var missing = new HashSet<String>();
        if ((!courseScoped || checksCourseGroups) && (state.equals("DONE") || state.equals("GROUP_SCOPE_PENDING"))) {
            missing.addAll(names.keySet());
        } else {
            names.keySet().stream().filter(saved.ambiguous()::contains).filter(name -> !confirmed.containsKey(name)).forEach(ambiguous::add);
            names.keySet().stream().filter(saved.missing()::contains).forEach(missing::add);
        }
        missing.removeAll(confirmed.keySet());
        missing.removeAll(ambiguous);
        boolean atLimit = pass != null && pass.depths().stream().allMatch(depth -> depth == -1 || depth == MAX_DEPTH);
        long nextCheck = System.currentTimeMillis() + (pass == null && complete || atLimit || state.equals("LOGIN_REQUIRED")
                ? INTERVAL : FOLLOW_UP);
        int checkedGroups = state.equals("DONE") ? groups : samePlan ? saved.checkedGroups() : -1;
        boolean lastPartial = state.equals("DONE") ? partial : samePlan && saved.lastPartial();
        if (!state.equals("DONE")) wechatCoverage = samePlan ? saved.wechatCoverage() : null;
        var progress = new Saved(plan, lastCheck, Map.copyOf(existing), Set.copyOf(ambiguous), Set.copyOf(missing), newest, covered,
                pass, nextCheck, state, checkedGroups, lastPartial, wechatCoverage, foregroundOnly && pass != null);
        return new Scan(List.copyOf(messages), groups, partial, state, progress, List.copyOf(feedback));
    }

    static String searchDates(List<Query> terms, String homeworkStart) {
        return terms.stream().map(term -> term.homework() ? homeworkStart : "all").collect(java.util.stream.Collectors.joining(","));
    }

    static LocalDate homeworkStart(LocalDate today, LocalDate covered) {
        var cutoff = today.minusMonths(4);
        if (covered == null || covered.isAfter(today)) return cutoff;
        var overlap = covered.minusDays(2);
        return overlap.isAfter(cutoff) ? overlap : cutoff;
    }

    private static List<String> courseRequests(CourseRoster roster, List<String> groups) {
        if (roster == null) return List.of();
        if (groups.isEmpty()) return roster.names();
        return groups.stream().map(roster::courseForGroup).filter(java.util.Objects::nonNull).distinct().toList();
    }

    private static boolean homeworkCovered(List<Query> terms, Pass pass) {
        for (int i = 0; i < terms.size(); i++) {
            if (terms.get(i).homework() && pass.depths().get(i) != -1) return false;
        }
        return true;
    }

    static Input message(String[] fields, Channel channel, Rule rule, String course, ZoneId zone, LocalDate homeworkSince,
                         HomeworkPatterns.Rules learned) {
        return message(fields, channel, rule, course, zone, homeworkSince, learned, null);
    }

    private static Input message(String[] fields, Channel channel, Rule rule, String course, ZoneId zone, LocalDate homeworkSince,
                         HomeworkPatterns.Rules learned, java.util.function.BiConsumer<String, app.easyddl.core.IntakeFeedback.Signal> observe) {
        try {
            String origin = text(fields[1]).strip();
            String body = text(fields[3]).strip();
            if (origin.isBlank() || origin.length() > 200 || body.isBlank() || body.length() > 12_000) return null;
            if ((channel == Channel.WECHAT || rule.currentQqCourses()) && !ChatGroups.allowsGroup(rule, channel.source, origin)) return null;
            LocalDateTime sentAt = LocalDateTime.parse(text(fields[2]));
            long received = sentAt.atZone(zone).toInstant().toEpochMilli();
            var check = app.easyddl.core.IntakeProbe.history(rule, channel.source, origin, body, received, zone, homeworkSince, learned);
            if (!check.included()) {
                for (var part : ChatNoticeParts.split(channel.source, origin, body, received, zone)) {
                    var match = app.easyddl.core.IntakeProbe.history(rule, channel.source, origin, part.body(), received, zone, homeworkSince, learned);
                    if (match.included()) {
                        check = match;
                        break;
                    }
                }
            }
            var candidate = check.candidate();
            if (observe != null) observe.accept(origin, app.easyddl.core.IntakeFeedback.chat(rule, channel.source, origin, candidate,
                    origin, body, check.included(), received));
            if (!check.included() || candidate.kind() == Kind.HOMEWORK && !groupMatchesCourse(channel, origin, course)) return null;
            return new Input(channel, origin, body, received, candidate.kind(), false,
                    evidenceKey(channel == Channel.QQ ? "qq-history" : "wechat-copy", origin, body, received));
        } catch (DateTimeException | IllegalArgumentException malformed) {
            return null;
        }
    }

    static String evidenceKey(String protocol, String origin, String body, long time) {
        return protocol + ":2:" + origin.replaceAll("\\s+", "") + '\n' + time + '\n'
                + body.strip().replaceAll("\\s+", " ");
    }

    static String legacyEvidenceKey(String protocol, String origin, String body, long time) {
        return protocol + ':' + origin.replaceAll("\\s+", "") + '\n' + time + '\n' + body.replaceAll("\\s+", "");
    }

    static boolean groupMatchesCourse(Channel channel, String origin, String course) {
        return channel != Channel.QQ || course.isBlank() || ChatGroups.key(origin).contains(ChatGroups.key(course));
    }

    private static String text(String base64) { return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8); }
}
