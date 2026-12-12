package app.easyddl.core;

import java.net.URI;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class Intake {
    public enum Kind {
        HOMEWORK("作业", "去提交作业"), EVENT("报名", "前往报名"),
        REFERENCE("资料", "打开资料"), OTHER("其他主题", "打开原链接"), SCHEDULE("日程", "打开日程链接");

        public final String label;
        public final String action;

        Kind(String label, String action) {
            this.label = label;
            this.action = action;
        }
    }

    public enum Source {
        QQ("QQ"), WECHAT("微信"), CHAOXING("学习通"), IMPORT("手动导入"), APP("应用通知");

        public final String label;

        Source(String label) {
            this.label = label;
        }

        public static EnumSet<Source> standard() { return EnumSet.of(QQ, WECHAT, CHAOXING, IMPORT); }

    }

    public enum Exclusion {
        SOURCE, KIND, EXCLUDED_WORD, REQUIRED_WORD, TOPIC
    }

    public record Admission(Exclusion exclusion, String word) {
        private static final Admission INCLUDED = new Admission(null, "");
        public boolean included() { return exclusion == null; }
    }

    public record Scope(EnumSet<Kind> kinds, List<String> keywords, List<String> excludedKeywords, List<String> topicKeywords,
                        boolean calendar, boolean requireAllKeywords) {
        public Scope {
            kinds = kinds.clone();
            keywords = Collections.unmodifiableList(new ArrayList<>(keywords));
            requireAllKeywords &= !keywords.isEmpty();
            excludedKeywords = List.copyOf(excludedKeywords);
            topicKeywords = kinds.contains(Kind.OTHER) ? List.copyOf(topicKeywords) : List.of();
            if (kinds.isEmpty()) throw new IllegalArgumentException("来源至少需要一种事项类别。");
            if (calendar && !kinds.equals(EnumSet.of(Kind.SCHEDULE))) throw new IllegalArgumentException("日历范围只能包含日程。");
        }

        public Scope(EnumSet<Kind> kinds, List<String> keywords, List<String> excludedKeywords, List<String> topicKeywords, boolean calendar) {
            this(kinds, keywords, excludedKeywords, topicKeywords, calendar, false);
        }

        public Scope(EnumSet<Kind> kinds, List<String> keywords, List<String> excludedKeywords, List<String> topicKeywords) {
            this(kinds, keywords, excludedKeywords, topicKeywords, false);
        }

        public Scope(EnumSet<Kind> kinds, List<String> keywords, List<String> excludedKeywords) {
            this(kinds, keywords, excludedKeywords, List.of());
        }

        public Scope(EnumSet<Kind> kinds, List<String> keywords) { this(kinds, keywords, List.of()); }

        @Override public EnumSet<Kind> kinds() { return kinds.clone(); }

        public String summary() {
            return kinds.stream().map(kind -> kind.label).collect(Collectors.joining("、"))
                    + (keywords.isEmpty() ? "" : " · " + (requireAllKeywords ? "同时包含 " : "关键词 ") + String.join("、", keywords))
                    + (topicKeywords.isEmpty() ? "" : " · 主题词 " + String.join("、", topicKeywords))
                    + (excludedKeywords.isEmpty() ? "" : " · 排除 " + String.join("、", excludedKeywords));
        }
    }

    public record Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                       List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                       Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses,
                       List<String> excludedKeywords, List<String> topicKeywords, List<ChatGroups.Addition> chatAdditions,
                       Map<String, PublicWebSuggestions.WebsiteName> websiteNames, Set<CourseLinks.Provider> courseProviders,
                       boolean requireAllKeywords) {
        public Rule {
            sources = sources.clone();
            kinds = kinds.clone();
            keywords = Collections.unmodifiableList(new ArrayList<>(keywords));
            requireAllKeywords &= !keywords.isEmpty();
            excludedKeywords = List.copyOf(excludedKeywords);
            topicKeywords = kinds.contains(Kind.OTHER) ? List.copyOf(topicKeywords) : List.of();
            chatAdditions = List.copyOf(new LinkedHashSet<>(chatAdditions));
            if (chatAdditions.size() > 16) throw new IllegalArgumentException("最多保存 16 条追加群聊范围。");
            var exclusiveGroups = new LinkedHashSet<String>();
            for (var addition : chatAdditions) if (addition.exclusive()
                    && !exclusiveGroups.add(addition.source().name() + '\n' + ChatGroups.key(addition.groups().get(0)))) {
                throw new IllegalArgumentException("一个群只能保存一条专属范围。");
            }
            Map<Source, Scope> copy = new EnumMap<>(Source.class);
            copy.putAll(scopes);
            scopes = Collections.unmodifiableMap(copy);
            Map<Source, List<String>> groups = new EnumMap<>(Source.class);
            for (var entry : chatGroups.entrySet()) {
                if (!ChatGroups.supports(entry.getKey()) || !sources.contains(entry.getKey())) {
                    throw new IllegalArgumentException("群聊范围超出汇入来源。");
                }
                List<String> names = ChatGroups.names(entry.getValue());
                if (!names.isEmpty()) groups.put(entry.getKey(), names);
            }
            chatGroups = Collections.unmodifiableMap(groups);
            webScopes = Collections.unmodifiableMap(new LinkedHashMap<>(webScopes));
            verifiedWebsites = Collections.unmodifiableSet(new LinkedHashSet<>(verifiedWebsites));
            var names = new LinkedHashMap<>(websiteNames);
            names.keySet().retainAll(verifiedWebsites);
            websiteNames = Collections.unmodifiableMap(names);
            courseProviders = Set.copyOf(courseProviders);
            Scope qq = scopes.get(Source.QQ);
            currentQqCourses &= sources.contains(Source.QQ) && (qq == null ? kinds : qq.kinds).contains(Kind.HOMEWORK);
            for (var entry : scopes.entrySet()) {
                if (!sources.contains(entry.getKey()) || !kinds.containsAll(entry.getValue().kinds)) {
                    throw new IllegalArgumentException("来源专属规则超出汇入范围。");
                }
            }
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses,
                    List<String> excludedKeywords, List<String> topicKeywords, List<ChatGroups.Addition> chatAdditions,
                    Map<String, PublicWebSuggestions.WebsiteName> websiteNames, Set<CourseLinks.Provider> courseProviders) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, websiteNames, courseProviders, false);
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses,
                    List<String> excludedKeywords, List<String> topicKeywords, List<ChatGroups.Addition> chatAdditions,
                    Map<String, PublicWebSuggestions.WebsiteName> websiteNames) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, websiteNames, Set.of());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses,
                    List<String> excludedKeywords, List<String> topicKeywords, List<ChatGroups.Addition> chatAdditions) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, Map.of());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses,
                    List<String> excludedKeywords, List<String> topicKeywords) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes,
                    verifiedWebsites, currentQqCourses, excludedKeywords, topicKeywords, List.of());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses, List<String> excludedKeywords) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes,
                    verifiedWebsites, currentQqCourses, excludedKeywords, List.of());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites, boolean currentQqCourses) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, Collections.emptyList());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes, Set<String> verifiedWebsites) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites, false);
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups,
                    Map<String, Scope> webScopes) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, Collections.emptySet());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes, Map<Source, List<String>> chatGroups) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, Collections.emptyMap());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges,
                    List<String> keywords, Map<Source, Scope> scopes) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, scopes, Collections.emptyMap());
        }

        public Rule(EnumSet<Source> sources, EnumSet<Kind> kinds, int reminderHours, boolean notifyChanges, List<String> keywords) {
            this(sources, kinds, reminderHours, notifyChanges, keywords, Collections.emptyMap());
        }

        @Override public EnumSet<Source> sources() { return sources.clone(); }
        @Override public EnumSet<Kind> kinds() { return kinds.clone(); }

        public List<String> groups(Source source) { return chatGroups.getOrDefault(source, Collections.emptyList()); }

        public boolean usesSource(Source source) {
            return sources.contains(source) || chatAdditions.stream().anyMatch(addition -> addition.source() == source);
        }

        public boolean includesKind(Kind kind) {
            return kinds.contains(kind) || chatAdditions.stream().anyMatch(addition -> addition.scope().kinds.contains(kind));
        }

        public List<Rule> chatRoutes(Source source) {
            var routes = new ArrayList<Rule>();
            if (sources.contains(source)) routes.add(forSource(source));
            for (int index = 0; index < chatAdditions.size(); index++) {
                var addition = chatAdditions.get(index);
                if (addition.source() != source) continue;
                int position = index;
                if (!addition.exclusive() && addition.groups().stream().allMatch(group -> {
                    var override = chatOverride(source, group);
                    return override != null && chatAdditions.indexOf(override) > position;
                })) continue;
                var route = chatRoute(addition);
                if (!routes.contains(route)) routes.add(route);
            }
            return List.copyOf(routes);
        }

        public boolean hasExclusiveChatScope(Source source) {
            return chatAdditions.stream().anyMatch(addition -> addition.source() == source && addition.exclusive());
        }

        ChatGroups.Addition chatOverride(Source source, String group) {
            if (group == null || group.isBlank()) return null;
            String key = ChatGroups.key(group);
            for (var addition : chatAdditions) if (addition.source() == source && addition.exclusive()
                    && ChatGroups.key(addition.groups().get(0)).equals(key)) return addition;
            return null;
        }

        public List<Rule> chatRoutes(Source source, String group) {
            var exclusive = chatOverride(source, group);
            if (exclusive != null) {
                var routes = new LinkedHashSet<Rule>();
                int first = chatAdditions.indexOf(exclusive);
                String key = ChatGroups.key(group);
                for (int index = first; index < chatAdditions.size(); index++) {
                    var addition = chatAdditions.get(index);
                    if (addition.source() == source && addition.groups().stream().anyMatch(name -> ChatGroups.key(name).equals(key))) {
                        routes.add(chatRoute(addition));
                    }
                }
                return List.copyOf(routes);
            }
            if ((group == null || group.isBlank()) && hasExclusiveChatScope(source)) return List.of();
            return chatRoutes(source).stream().filter(route -> ChatGroups.allowsGroup(route, source, group))
                    .collect(java.util.stream.Collectors.toList());
        }

        public boolean acceptsChatRoute(Source source, String confirmedGroup, Rule route) {
            // The base QQ route may already be bound to a longer verified group title.
            if (source == Source.QQ && route.equals(forSource(source)) && chatOverride(source, confirmedGroup) == null) {
                return chatRoutes(source).contains(route);
            }
            return chatRoutes(source, confirmedGroup).contains(route);
        }

        private Rule chatRoute(ChatGroups.Addition addition) {
            Source source = addition.source();
            Scope scope = addition.scope();
            return new Rule(EnumSet.of(source), scope.kinds, reminderHours, notifyChanges, scope.keywords,
                    Map.of(), Map.of(source, addition.groups()), Map.of(), Set.of(), addition.requiresCourseMatch(),
                    exclusions(scope), scope.topicKeywords, List.of(), Map.of(), Set.of(), scope.requireAllKeywords);
        }

        Rule appendChat(List<ChatGroups.Addition> added) {
            var updated = new ArrayList<>(chatAdditions);
            for (var addition : added) {
                var route = forSource(addition.source());
                Scope scope = addition.scope();
                boolean overridden = addition.groups().stream().anyMatch(group -> chatOverride(addition.source(), group) != null);
                if (!overridden && route.groups(addition.source()).equals(addition.groups()) && route.kinds.equals(scope.kinds)
                        && route.keywords.equals(scope.keywords) && route.topicKeywords.equals(scope.topicKeywords)
                        && route.requireAllKeywords == scope.requireAllKeywords
                        && route.excludedKeywords.equals(exclusions(scope)) && route.currentQqCourses() == addition.requiresCourseMatch()) continue;
                if (overridden) updated.remove(addition);
                updated.add(addition);
            }
            return withChatAdditions(updated);
        }

        public Rule withChatAdditions(List<ChatGroups.Addition> additions) {
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups,
                    webScopes, verifiedWebsites, currentQqCourses, excludedKeywords, topicKeywords, additions, websiteNames, courseProviders, requireAllKeywords);
        }

        Rule preserveUnmentionedSources(Rule previous, String instruction, boolean hasWebsiteSuggestions) {
            String text = normalize(FeedReader.withoutLinks(instruction));
            if (text.contains("全部来源") || text.contains("所有来源") || text.matches(".*(?:只|仅)\\s*(?:收|汇入|保留).*")) return this;
            var edited = mentionedSources(normalize(instruction), previous.websiteNames);
            if (hasWebsiteSuggestions) edited.add(Source.IMPORT);
            if (edited.isEmpty()) return this;
            var selected = previous.sources();
            selected.removeAll(edited);
            for (Source source : edited) if (sources.contains(source)) selected.add(source);
            var allKinds = previous.kinds();
            var retainedScopes = new EnumMap<Source, Scope>(Source.class);
            var retainedGroups = new EnumMap<Source, List<String>>(Source.class);
            for (Source source : selected) {
                Rule owner = edited.contains(source) ? this : previous;
                var route = owner.forSource(source);
                allKinds.addAll(route.kinds);
                if (!route.kinds.isEmpty()) {
                    retainedScopes.put(source, route.filterScope());
                }
                if (!route.groups(source).isEmpty()) retainedGroups.put(source, route.groups(source));
            }
            return new Rule(selected, allKinds, reminderHours, notifyChanges, previous.keywords, retainedScopes, retainedGroups,
                    webScopes, verifiedWebsites, edited.contains(Source.QQ) ? currentQqCourses : previous.currentQqCourses,
                    previous.excludedKeywords, previous.topicKeywords, chatAdditions, websiteNames, courseProviders, previous.requireAllKeywords);
        }

        public Rule forSource(Source source) {
            if (!sources.contains(source)) return new Rule(EnumSet.noneOf(Source.class), EnumSet.noneOf(Kind.class), reminderHours, notifyChanges, Collections.emptyList());
            Scope scope = scopes.get(source);
            return new Rule(EnumSet.of(source), scope == null ? kinds : scope.kinds, reminderHours, notifyChanges,
                    scope == null ? keywords : scope.keywords, Collections.emptyMap(),
                    chatGroups.containsKey(source) ? Collections.singletonMap(source, groups(source)) : Collections.emptyMap(),
                    Collections.emptyMap(), Collections.emptySet(), currentQqCourses && source == Source.QQ, exclusions(scope), topics(scope),
                    List.of(), Map.of(), Set.of(), scope == null ? requireAllKeywords : scope.requireAllKeywords);
        }

        public Rule forWeb(String address) {
            Scope scope = webScopes.get(address);
            if (scope == null || !usesWeb(address)) return forSource(Source.IMPORT);
            var excluded = new LinkedHashSet<>(exclusions(scopes.get(Source.IMPORT)));
            excluded.addAll(scope.excludedKeywords);
            return new Rule(EnumSet.of(Source.IMPORT), scope.kinds, reminderHours, notifyChanges, scope.keywords,
                    Map.of(), Map.of(), Map.of(), Set.of(), false, List.copyOf(excluded), topics(scope),
                    List.of(), Map.of(), Set.of(), scope.requireAllKeywords);
        }

        public boolean calendarFeed(String address) {
            Scope scope = webScopes.get(address);
            return scope != null && scope.calendar;
        }

        public boolean usesWeb(String address) { return sources.contains(Source.IMPORT) || calendarFeed(address); }

        public List<String> activeWebFeeds(List<String> addresses) {
            return addresses.stream().filter(this::usesWeb).collect(Collectors.toList());
        }

        String webSummary(String address) {
            var effective = forWeb(address);
            return effective.kinds.isEmpty() ? "" : effective.filterScope().summary();
        }

        public Scope filterScope() {
            return new Scope(kinds, keywords, excludedKeywords, topicKeywords, false, requireAllKeywords);
        }

        Rule withWebScopes(Map<String, Scope> web) {
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, web, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, websiteNames, courseProviders, requireAllKeywords);
        }

        Rule withVerifiedWebsites(Set<String> websites) {
            return withWebsiteVerification(websites, websiteNames);
        }

        Rule withWebsiteVerification(Set<String> websites, Map<String, PublicWebSuggestions.WebsiteName> names) {
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, websites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, names, courseProviders, requireAllKeywords);
        }

        Rule withFilterWords(List<String> excluded, List<String> topics) {
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes,
                    verifiedWebsites, currentQqCourses, excluded, topics, chatAdditions, websiteNames, courseProviders, requireAllKeywords);
        }

        public Rule keepWebScopes(List<String> addresses) {
            if (addresses.containsAll(webScopes.keySet()) && addresses.containsAll(verifiedWebsites)) return this;
            var web = new LinkedHashMap<>(webScopes);
            var verified = new LinkedHashSet<>(verifiedWebsites);
            web.keySet().retainAll(addresses);
            verified.retainAll(addresses);
            return withWebScopes(web).withVerifiedWebsites(verified);
        }

        Rule withCourseHomework() {
            var previous = forSource(Source.CHAOXING);
            if (previous.kinds.contains(Kind.HOMEWORK)) return this;
            var selected = sources();
            selected.add(Source.CHAOXING);
            var types = kinds();
            types.add(Kind.HOMEWORK);
            var updated = new EnumMap<Source, Scope>(Source.class);
            updated.putAll(scopes);
            if (!types.equals(kinds) && !kinds.isEmpty()) {
                for (var source : sources) {
                    if (source != Source.CHAOXING) updated.putIfAbsent(source,
                            new Scope(kinds, keywords, List.of(), topicKeywords, false, requireAllKeywords));
                }
            }
            var existing = scopes.get(Source.CHAOXING);
            var work = previous.kinds();
            work.add(Kind.HOMEWORK);
            updated.put(Source.CHAOXING, new Scope(work, previous.keywords, existing == null ? List.of() : existing.excludedKeywords,
                    previous.topicKeywords, false, previous.requireAllKeywords));
            return new Rule(selected, types, reminderHours, notifyChanges, keywords, updated, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, websiteNames, courseProviders, requireAllKeywords);
        }

        public boolean courseHomework() {
            Scope course = scopes.get(Source.CHAOXING);
            return sources.contains(Source.CHAOXING) && (course == null ? kinds : course.kinds).contains(Kind.HOMEWORK);
        }

        public boolean courseHomework(CourseLinks.Provider provider) {
            return courseHomework() && (courseProviders.isEmpty() || courseProviders.contains(provider));
        }

        public boolean courseCatalogOnly(CourseLinks.Provider provider) {
            return provider == CourseLinks.Provider.UCAS && !courseHomework(provider)
                    && (usesAutomaticQqCourses() || !namedHomeworkGroups(Source.QQ).isEmpty() || !namedHomeworkGroups(Source.WECHAT).isEmpty());
        }

        public boolean usesAutomaticQqCourses() {
            return currentQqCourses || chatRoutes(Source.QQ).stream().anyMatch(Rule::currentQqCourses);
        }

        public Set<String> namedHomeworkGroups(Source source) {
            if (!ChatGroups.supports(source)) return Set.of();
            var groups = new LinkedHashSet<String>();
            for (var route : chatRoutes(source)) if (route.kinds.contains(Kind.HOMEWORK) && !route.currentQqCourses()) groups.addAll(route.groups(source));
            groups.removeIf(group -> chatRoutes(source, group).stream()
                    .noneMatch(route -> route.kinds.contains(Kind.HOMEWORK) && !route.groups(source).isEmpty() && !route.currentQqCourses()));
            return Set.copyOf(groups);
        }

        public boolean courseGroup(Source source, String group) {
            return ChatGroups.supports(source) && group != null && !group.isBlank() && chatRoutes(source, group).stream()
                    .anyMatch(route -> route.kinds.contains(Kind.HOMEWORK) && (route.currentQqCourses() || !route.groups(source).isEmpty()));
        }

        Rule withCourseProviders(Set<CourseLinks.Provider> providers) {
            if (courseProviders.equals(providers)) return this;
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes, chatGroups, webScopes, verifiedWebsites,
                    currentQqCourses, excludedKeywords, topicKeywords, chatAdditions, websiteNames, providers, requireAllKeywords);
        }

        public Rule editCommon(EnumSet<Source> selected, EnumSet<Kind> types, int hours, boolean changes, List<String> words) {
            return editCommon(selected, types, hours, changes, words, excludedKeywords);
        }

        public Rule editCommon(EnumSet<Source> selected, EnumSet<Kind> types, int hours, boolean changes, List<String> words, List<String> excluded) {
            boolean sameScope = sources.equals(selected) && kinds.equals(types) && keywords.equals(words);
            var kept = sameScope ? scopes : retainFilters(Collections.emptyMap(), scopes, selected, types, words, keywords.equals(words));
            return new Rule(selected, types, hours, changes, words, kept,
                    updatedGroups(selected, Collections.emptyMap()), webScopes, verifiedWebsites, currentQqCourses, excluded, topicKeywords,
                    chatAdditions.stream().filter(addition -> selected.contains(addition.source()) || !sources.contains(addition.source()))
                            .collect(Collectors.toList()),
                    websiteNames, courseProviders, requireAllKeywords && keywords.equals(words));
        }

        Rule withChatSelection(Rule previous, Map<Source, List<String>> changes, String instruction) {
            boolean automatic = ChatGroups.currentQqCourses(instruction) && !changes.containsKey(Source.QQ);
            if (automatic) changes.put(Source.QQ, Collections.emptyList());
            return new Rule(sources, kinds, reminderHours, notifyChanges, keywords, scopes,
                    previous.updatedGroups(sources, changes), webScopes, verifiedWebsites,
                    automatic || previous.currentQqCourses && !changes.containsKey(Source.QQ), excludedKeywords, topicKeywords,
                    previous.chatAdditions.stream().filter(addition -> !explicitlyReplaces(instruction, addition.source()))
                            .collect(Collectors.toList()),
                    websiteNames, previous.courseProviders, requireAllKeywords);
        }

        Map<Source, List<String>> updatedGroups(EnumSet<Source> selected, Map<Source, List<String>> changes) {
            var groups = new EnumMap<Source, List<String>>(Source.class);
            for (Source source : selected) {
                var names = changes.getOrDefault(source, groups(source));
                if (!names.isEmpty()) groups.put(source, names);
            }
            return groups;
        }

        public String courseSourceLabel() {
        if (!courseHomework()) return "课程作业";
        var providers = courseProviders.isEmpty() ? CourseLinks.ACTIVE_PROVIDERS
                : courseProviders.stream().sorted().collect(java.util.stream.Collectors.toList());
        return providers.stream().map(provider -> provider.label + (provider.active() ? "" : "（已暂停）"))
                .collect(Collectors.joining("、"));
    }

    public List<String> sourceSummaries() {
            var lines = sources.stream().map(source -> {
                Rule effective = forSource(source);
                String name = source == Source.IMPORT ? (webScopes.isEmpty() ? "网页 / 导入" : "网页 / 导入默认范围") : source.label;
                if (source == Source.CHAOXING) name = courseSourceLabel();
                return name + " · " + effective.filterScope().summary()
                        + (effective.groups(source).isEmpty() ? "" : " · 群聊「" + String.join("」「", effective.groups(source)) + "」")
                        + (effective.currentQqCourses ? " · 作业按本学期课程群自动匹配" : "");
            }).collect(Collectors.toList());
            for (var addition : chatAdditions) {
                lines.add((addition.exclusive() ? "专属 · " : "追加 · ") + addition.source().label
                        + " · 群聊「" + String.join("」「", addition.groups()) + "」 · " + addition.summary());
            }
            return lines;
        }

        public static Rule defaults() {
            return new Rule(Source.standard(), EnumSet.allOf(Kind.class), 24, true, Collections.emptyList());
        }

        public boolean accepts(Source source, Kind kind, String context, String body) {
            return accepts(source, kind, context, body, "");
        }

        public boolean acceptsTopic(Source source, String context, String body) {
            return !topics(scopes.get(source)).isEmpty() && accepts(source, Kind.OTHER, context, body);
        }

        public boolean accepts(Source source, Kind kind, String context, String body, String relatedTitle) {
            return admission(source, kind, context, body, relatedTitle).included();
        }

        public Admission admission(Source source, Kind kind, String context, String body, String relatedTitle) {
            if (!sources.contains(source)) return new Admission(Exclusion.SOURCE, "");
            Scope scope = scopes.get(source);
            if (!(scope == null ? kinds : scope.kinds).contains(kind)) return new Admission(Exclusion.KIND, "");
            List<String> words = scope == null ? keywords : scope.keywords;
            boolean all = scope == null ? requireAllKeywords : scope.requireAllKeywords;
            boolean topic = kind == Kind.OTHER && !topics(scope).isEmpty();
            if (!topic && words.isEmpty() && excludedKeywords.isEmpty() && (scope == null || scope.excludedKeywords.isEmpty())) return Admission.INCLUDED;
            String incoming = normalize(context + "\n" + body);
            String excluded = matchingWord(excludedKeywords, incoming);
            if (excluded == null && scope != null) excluded = matchingWord(scope.excludedKeywords, incoming);
            if (excluded != null) return new Admission(Exclusion.EXCLUDED_WORD, excluded);
            if (topic) {
                if (!matchesAny(topics(scope), normalize(URL.matcher(body).replaceAll(" ")))) return new Admission(Exclusion.TOPIC, "");
                if (source != Source.APP && !all) return Admission.INCLUDED;
            }
            String searchable = incoming + "\n" + normalize(relatedTitle);
            if (all) {
            String missing = missingWord(words, searchable);
            return missing == null ? Admission.INCLUDED : new Admission(Exclusion.REQUIRED_WORD, missing);
            }
            return words.isEmpty() || matchesAny(words, searchable) ? Admission.INCLUDED
                    : new Admission(Exclusion.REQUIRED_WORD, "");
        }

        private List<String> topics(Scope scope) { return scope == null || scope.topicKeywords.isEmpty() ? topicKeywords : scope.topicKeywords; }

        private List<String> exclusions(Scope scope) {
            if (scope == null || scope.excludedKeywords.isEmpty()) return excludedKeywords;
            var words = new LinkedHashSet<>(excludedKeywords);
            words.addAll(scope.excludedKeywords);
            return List.copyOf(words);
        }
    }

    private static boolean explicitlyReplaces(String instruction, Source source) {
        for (String clause : PublicSources.clauses(normalize(FeedReader.withoutLinks(instruction)))) {
            if (!clause.matches(".*(?:只|仅)(?:收|汇入|保留).*")) continue;
            var selected = mentionedSources(clause, Map.of());
            if (selected.isEmpty() || selected.contains(source) || !mentionedSources(normalize(instruction), Map.of()).contains(source)) return true;
        }
        return false;
    }

    static String missingWord(List<String> words, String normalizedText) {
        for (var word : words) if (!normalizedText.contains(normalize(word))) return word;
        return null;
    }

    static boolean matchesAny(List<String> words, String text) {
        return matchingWord(words, text) != null;
    }

    private static String matchingWord(List<String> words, String text) {
        for (var word : words) if (text.contains(normalize(word))) return word;
        return null;
    }

    static Map<Source, Scope> retainFilters(Map<Source, Scope> draft, Map<Source, Scope> previous,
                                               Set<Source> sources, EnumSet<Kind> kinds, List<String> keywords,
                                               boolean keepKeywordCondition) {
        var result = new EnumMap<Source, Scope>(Source.class);
        result.putAll(draft);
        for (var entry : previous.entrySet()) {
            var prior = entry.getValue();
            boolean all = keepKeywordCondition && prior.requireAllKeywords;
            if (sources.contains(entry.getKey()) && (all || !prior.excludedKeywords.isEmpty()
                    || kinds.contains(Kind.OTHER) && !prior.topicKeywords.isEmpty())) {
                result.putIfAbsent(entry.getKey(), new Scope(kinds, all ? prior.keywords : keywords, prior.excludedKeywords,
                        prior.topicKeywords, false, all));
            }
        }
        return result;
    }

    public record Candidate(Kind kind, String title, String key, String link, Long due, boolean isChange) {}

    private static final Pattern URL = Pattern.compile("https://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIGNUP_URL = Pattern.compile("(?:^|[\\r\\n。；;，,])\\s*" + GeneralItems.SIGNUP_LABEL
            + "\\s*(?:[:：]\\s*|[\\r\\n]+\\s*|[ \\t]+)(" + URL.pattern() + ")", Pattern.CASE_INSENSITIVE);
    private static final Pattern EVENT = Pattern.compile("报名|报满|招募|名额|注册截止");
    private static final Pattern HOMEWORK = Pattern.compile("作业|课后练习|习题|实验报告|提交实验|交实验");
    private static final Pattern COURSE_DELIVERABLE = Pattern.compile(
            "(?:(?:课程|期末|结课)[小大]?论文|课程报告|课程设计)[\\s\\S]{0,48}(?:要求|布置|截止|截至|提交|上交|选题|完成)"
            + "|(?:撰写|写一篇|上交|交至|交到)[\\s\\S]{0,24}论文|论文[\\s\\S]{0,32}(?:上交|交至|交到|请[^。！？]{0,15}提交)");
    private static final Pattern REFERENCE = Pattern.compile("资料|文档|附件|讲义|指南|手册|教程");
    private static final Pattern COURSE = Pattern.compile("【([^】]{1,24})】|《([^》]{1,24})》\\s*(?:第|作业|实验)");
    private static final Pattern NUMBER = Pattern.compile("第\\s*([0-9一二两三四五六七八九十]{1,4})\\s*次\\s*作业|作业\\s*([0-9一二两三四五六七八九十]{1,4})(?!点|月|日)|实验\\s*([0-9一二两三四五六七八九十]{1,4})");
    private static final Pattern CHANGE = Pattern.compile("延期|延后|改期|截止(?:时间)?(?:改为|变更|调整)");
    private static final Pattern CHANGE_TARGET = Pattern.compile("(?:延期|延后|改期|变更)(?:至|到|为)|改(?:为|到|至)|调整(?:到|至|为)");
    private static final Pattern SIGNUP_CHANGE = Pattern.compile("(?:报名|登记)(?:截止(?:时间)?)?\\s*(?:延期|延后|调整|改为|变更)");
    private static final Pattern DEADLINE = Pattern.compile("截止|截至|到期|最晚|报名结束|[点时分\\d]\\s*前|前\\s*(?:交|提交|完成|填|报名)");
    // Exclude only explicitly labelled textbook numbers. A bare 8.2 may mean August 2.
    private static final String SECTION_NUMBER = "\\d{1,3}(?:\\.\\d{1,3}){1,3}";
    private static final Pattern TEXTBOOK_SECTION = Pattern.compile("第\\h*" + SECTION_NUMBER + "\\h*[章节题]"
            + "|(?:习题|§)\\h*" + SECTION_NUMBER + "(?=\\h*第\\h*\\d)");
    private static final Pattern OTHER_EVENT_TIME = Pattern.compile("^(?:发布|转发|活动(?:开始|举行|举办|时间)|会议(?:开始|时间)|开场|签到|报到|报名(?:开始|开放))");
    private static final Pattern TOPIC_TIME = Pattern.compile("截止|截至|到期|最晚|开始时间|开始于|生效时间|生效于|(?:开始|启动)(?:维护|检修)|(?:维护|检修)将?于");
    private static final Pattern UNCERTAIN_TIME = Pattern.compile("暂定|待定|可能|预计|是否|示例|如果");
    private static final Pattern DATE = Pattern.compile("(?:(\\d{4})\\s*[年/.-]\\s*)?(\\d{1,2})\\s*[月/.-]\\s*(\\d{1,2})(?:\\s*[日号])?(?!\\d)");
    private static final Pattern WEEKDAY = Pattern.compile("([上下本这])?(?:周|星期)([一二三四五六日天])");
    private static final String TIME_NUMBER = "(?:\\d{1,2}|[零一二两三四五六七八九十]{1,3})";
    static final String CLOCK_TEXT = "(?:凌晨|早上|上午|中午|下午|晚上|晚)?[ \\t]*(?:\\d{1,2}:\\d{1,2}(?::\\d{2})?(?!\\d|:)|"
            + TIME_NUMBER + "[点时](?:[ \\t]*" + TIME_NUMBER + "[ \\t]*分?|半|整)?)";
    private static final Pattern TIME = Pattern.compile("(凌晨|早上|上午|中午|下午|晚上|晚)?\\s*(" + TIME_NUMBER
            + ")(?::(\\d{1,2})(?::(\\d{2}))?|[点时](?:\\s*(" + TIME_NUMBER + ")\\s*分?|(半)|整)?)");
    private static final Pattern REMINDER = Pattern.compile("(?:提前|截止(?:时间)?前|到期前)\\s*([0-9一二两三四五六七八九十]{1,4})\\s*(个?小时|天|日)");
    private static final Pattern KEYWORDS = Pattern.compile("(?:关键词|包含)\\s*[：:]?\\s*[「“\"]?([^，,。；;」”\"]+)");
    private static final Pattern EXCLUSION = Pattern.compile("不收|别收|不要收|排除|屏蔽");
    static final Pattern QQ_SOURCE = Pattern.compile("(?<![a-z0-9_./-])qq(?![a-z0-9_./-])");

    private Intake() {}

    static boolean courseDeliverable(String text) { return COURSE_DELIVERABLE.matcher(text).find(); }

    public static Rule interpret(String instruction, Rule current) {
        instruction = ChatGroups.intakeTargets(instruction);
        String phrase = normalize(instruction);
        if (phrase.isEmpty()) throw new IllegalArgumentException("请输入汇入要求。");
        if (ChatGroups.stopping(instruction)) return ChatGroups.stopRequest(current, instruction).localTarget().applyTo(current);
        if (ChatGroups.adding(instruction)) return current.appendChat(List.of(localChatAddition(instruction)));
        if (EXCLUSION.matcher(phrase).find()) throw new IllegalArgumentException("请用模型生成排除条件，或在编辑规则中设置通用排除词。");
        var websites = PublicSources.requested(instruction, current.websiteNames());
        if (PublicSources.onlyRemembered(instruction, websites, current.websiteNames())) {
            return WebIntake.bind(current, current, instruction, Collections.emptyMap());
        }
        EnumSet<Source> sources = mentionedSources(phrase, current.websiteNames());
        boolean allSources = phrase.contains("全部来源") || phrase.contains("所有来源");
        EnumSet<Kind> kinds = mentionedKinds(phrase);
        boolean allKinds = phrase.contains("全部类型") || phrase.contains("全部信息") || phrase.contains("所有信息");
        Matcher reminder = REMINDER.matcher(phrase);
        boolean hasReminder = reminder.find();
        boolean disableReminder = phrase.contains("不提醒") || phrase.contains("关闭截止提醒") || phrase.contains("不用提醒");
        boolean change = CHANGE.matcher(phrase).find();
        boolean clearKeywords = phrase.contains("不限关键词") || phrase.contains("清除关键词");
        Matcher wordGroup = KEYWORDS.matcher(phrase);
        boolean hasKeywords = !clearKeywords && wordGroup.find();
        if (sources.isEmpty() && kinds.isEmpty() && !allSources && !allKinds && !hasReminder && !disableReminder && !change
                && !hasKeywords && !clearKeywords) {
            throw new IllegalArgumentException("可以试试“只收微信的报名通知，截止前一天提醒”。");
        }
        int hours = current.reminderHours;
        if (hasReminder) {
            hours = number(reminder.group(1)) * (reminder.group(2).contains("小时") ? 1 : 24);
            if (hours < 1 || hours > 168) throw new IllegalArgumentException("提醒时间支持 1 小时至 7 天。");
        }
        boolean namedWeb = Arrays.stream(PublicSources.clauses(phrase))
                .anyMatch(clause -> !PublicSources.namedClause(clause).isEmpty());
        List<String> explicitWords = hasKeywords ? keywords(wordGroup.group(1)) : clearKeywords ? Collections.emptyList() : null;
        boolean webOnlyWords = explicitWords != null && PublicSources.requested(instruction, current.websiteNames()).stream()
                .anyMatch(target -> explicitWords.equals(explicitKeywords(target.clause())));
        boolean clearInheritedWords = clearKeywords && !webOnlyWords || namedWeb && sources.equals(EnumSet.of(Source.IMPORT));
        List<String> words = clearInheritedWords ? Collections.emptyList() : current.keywords;
        if (hasKeywords && !webOnlyWords) words = explicitWords;
        EnumSet<Source> selected = allSources ? Source.standard() : sources.isEmpty() ? current.sources : sources;
        Map<Source, Scope> scopes = Collections.emptyMap();
        if (!allSources && !allKinds && sources.size() > 1) scopes = clauseScopes(phrase, sources, kinds, words,
                !hasKeywords || webOnlyWords, current.websiteNames());
        if (kinds.isEmpty() && !allKinds && !hasKeywords && !clearKeywords) {
            scopes = new EnumMap<>(Source.class);
            for (Source source : selected) if (current.scopes.containsKey(source)) scopes.put(source, current.scopes.get(source));
        }
        var types = allKinds ? EnumSet.allOf(Kind.class) : kinds.isEmpty() ? current.kinds : kinds;
        var scopedDraft = new EnumMap<Source, Scope>(Source.class);
        scopedDraft.putAll(scopes);
        boolean keepKeywordCondition = explicitWords == null || webOnlyWords;
        scopedDraft.replaceAll((source, scope) -> {
            var before = current.scopes.get(source);
            if (before == null) return scope;
            boolean keepAll = before.requireAllKeywords && keepKeywordCondition;
            return new Scope(scope.kinds, keepAll ? before.keywords : scope.keywords, before.excludedKeywords, before.topicKeywords, false, keepAll);
        });
        scopes = retainFilters(scopedDraft, current.scopes, selected, types, words, keepKeywordCondition);
        var proposed = new Rule(selected, types,
                disableReminder ? 0 : hours,
                change ? !phrase.matches(".*(?:不|关闭)(?:发送)?(?:改期|延期).*") : current.notifyChanges,
                words, scopes, Map.of(), Map.of(), Set.of(), false, current.excludedKeywords, current.topicKeywords,
                List.of(), Map.of(), Set.of(), keepKeywordCondition && current.requireAllKeywords)
                .withChatSelection(current, ChatGroups.localChanges(instruction), instruction);
        return WebIntake.bind(current, proposed, instruction, Collections.emptyMap());
    }

    static ChatGroups.Addition localChatAddition(String instruction) {
        var text = normalize(FeedReader.withoutLinks(ChatGroups.withoutGroupNames(instruction)));
        var groups = ChatGroups.localChanges(instruction);
        var types = literalKinds(text);
        if (groups.size() != 1 || types.isEmpty() || EXCLUSION.matcher(text).find()) {
            throw new IllegalArgumentException("请用模型识别要追加的群聊范围。");
        }
        var entry = groups.entrySet().iterator().next();
        var words = explicitKeywords(text);
        return new ChatGroups.Addition(entry.getKey(), entry.getValue(), new Scope(types, words == null ? List.of() : words));
    }

    static EnumSet<Source> mentionedSources(String phrase, Map<String, PublicWebSuggestions.WebsiteName> remembered) {
        EnumSet<Source> sources = EnumSet.noneOf(Source.class);
        String text = FeedReader.withoutLinks(phrase);
        if (QQ_SOURCE.matcher(text).find()) sources.add(Source.QQ);
        if (text.contains("微信")) sources.add(Source.WECHAT);
        if (text.contains("学习通") || text.contains("超星") || text.contains("国科大在线")) sources.add(Source.CHAOXING);
        if (text.contains("导入") || text.contains("分享") || text.contains("rss") || text.contains("atom")
                || text.contains("网页") || text.contains("网站") || !PublicSources.requested(phrase, remembered).isEmpty()) {
            sources.add(Source.IMPORT);
        }
        return sources;
    }

    private static EnumSet<Kind> mentionedKinds(String phrase) {
        EnumSet<Kind> kinds = literalKinds(FeedReader.withoutLinks(phrase));
        for (String clause : PublicSources.clauses(phrase)) {
            if (!literalKinds(FeedReader.withoutLinks(clause)).isEmpty()) continue;
            for (var target : PublicSources.namedClause(clause)) kinds.addAll(target.defaultKinds());
        }
        return kinds;
    }

    static EnumSet<Kind> literalKinds(String phrase) {
        EnumSet<Kind> kinds = EnumSet.noneOf(Kind.class);
        if (HOMEWORK.matcher(phrase).find()) kinds.add(Kind.HOMEWORK);
        if (EVENT.matcher(phrase).find() || phrase.contains("活动")) kinds.add(Kind.EVENT);
        if (REFERENCE.matcher(phrase).find()) kinds.add(Kind.REFERENCE);
        if (phrase.contains("日程") || ScheduleMatch.requested(phrase)) kinds.add(Kind.SCHEDULE);
        return kinds;
    }

    static List<String> explicitKeywords(String phrase) {
        if (phrase.contains("不限关键词") || phrase.contains("清除关键词")) return Collections.emptyList();
        var words = KEYWORDS.matcher(phrase);
        return words.find() ? keywords(words.group(1)) : null;
    }

    private static Map<Source, Scope> clauseScopes(String phrase, EnumSet<Source> sources, EnumSet<Kind> kinds, List<String> words,
                                                  boolean resetNamedWebKeywords, Map<String, PublicWebSuggestions.WebsiteName> remembered) {
        Map<Source, Scope> scopes = new EnumMap<>(Source.class);
        for (String clause : PublicSources.clauses(phrase)) {
            var from = mentionedSources(clause, remembered);
            var types = mentionedKinds(clause);
            if (from.size() != 1 || types.isEmpty()) continue;
            Source source = from.iterator().next();
            Scope before = scopes.get(source);
            if (before != null) types.addAll(before.kinds);
            boolean namedWeb = source == Source.IMPORT && resetNamedWebKeywords && !PublicSources.namedClause(clause).isEmpty();
            scopes.put(source, new Scope(types, namedWeb ? Collections.emptyList() : words));
        }
        var covered = EnumSet.noneOf(Kind.class);
        for (Scope scope : scopes.values()) covered.addAll(scope.kinds);
        if (scopes.keySet().equals(sources) && !covered.equals(kinds)) {
            throw new IllegalArgumentException("请在每段写明来源和事项类别，或请模型理解这段要求。");
        }
        return scopes.keySet().equals(sources) ? scopes : Collections.emptyMap();
    }

    public static List<String> keywords(String input) {
        ArrayList<String> values = new ArrayList<>();
        for (String piece : input.split("[、,，\\r\\n]+")) {
            String value = piece.trim();
            if (!value.isEmpty() && !values.contains(value)) {
                if (value.length() > 40 || values.size() >= 8) {
                    throw new IllegalArgumentException("最多 8 个关键词，每个不超过 40 字。");
                }
                values.add(value);
            }
        }
        return values;
    }

    public static Candidate parse(Source source, String context, String body, long received, ZoneId zone, Kind chosen) {
        String link = extractLink(body);
        String text = Normalizer.normalize(URL.matcher(body).replaceAll(""), Normalizer.Form.NFKC).trim();
        String subject = itemTitle(text);
        String scheduleTitle = ScheduleMatch.headline(text, subject);
        Long begins = ScheduleMatch.announcedStart(scheduleTitle, text, received, zone);
        Kind kind = chosen;
        if (kind == null) {
            if (GeneralItems.announceEvent(text, link) || source == Source.IMPORT && EVENT.matcher(text).find() && !GeneralItems.question(text)) kind = Kind.EVENT;
            else if (HOMEWORK.matcher(text).find() || courseDeliverable(text)) kind = Kind.HOMEWORK;
            else if (begins != null) kind = Kind.SCHEDULE;
            else if (REFERENCE.matcher(text).find() || link != null && source == Source.IMPORT) kind = Kind.REFERENCE;
            else if (source == Source.IMPORT) kind = Kind.OTHER;
            else return null;
        }
        boolean changed = kind != Kind.REFERENCE && CHANGE.matcher(text).find() || kind == Kind.EVENT && SIGNUP_CHANGE.matcher(text).find();
        Long due = null;
        var assignments = kind == Kind.HOMEWORK ? assignmentLinks(body) : List.<String>of();
        boolean combinedHomework = kind == Kind.HOMEWORK && ChatGroups.supports(source)
                && (assignments.size() > 1 || HomeworkNoticeParts.hasDistinctHeadings(body));
        if (combinedHomework) {
            subject = "多项作业通知";
            changed = false;
            link = null;
        } else if (kind == Kind.HOMEWORK) {
            if (ChatGroups.supports(source)) {
                String explicit = HomeworkTitle.explicitTitle(body);
                if (!explicit.isEmpty()) subject = explicit;
            }
            var revision = HomeworkDates.revision(body, received, zone);
            changed = revision != null;
            if (changed) due = revision.exactTime();
            else if (!HomeworkDates.revisionCue(text)) {
                if (source == Source.QQ || source == Source.WECHAT) {
                    var notice = HomeworkDates.noticeDeadline(body, received, zone);
                    if (notice != null) due = notice.exactTime();
                } else if (DEADLINE.matcher(text).find()) {
                    due = deadline(TEXTBOOK_SECTION.matcher(text).replaceAll(" "), received, zone);
                }
            }
            if (assignments.size() > 1) link = null;
            else if (!assignments.isEmpty()) link = assignments.get(0);
        }
        if (kind == Kind.EVENT && !GeneralItems.question(text)) {
            var signup = signupLinks(body);
            if (signup.size() > 1) link = null;
            else if (!signup.isEmpty()) link = signup.get(0);
            if (changed) due = revisedEventDeadline(text, received, zone);
            else if (!changed) due = eventDeadline(text, received, zone);
        }
        if (kind == Kind.SCHEDULE) return new Candidate(kind, scheduleTitle, null, link, begins, false);
        String key = combinedHomework ? null : identity(kind, text, subject, context, link);
        return new Candidate(kind, subject, key, link, due, changed);
    }

    public static Candidate applyTopic(Rule rule, Source source, String context, String body, long received, ZoneId zone, Candidate classified) {
        if (classified != null && (classified.kind == Kind.HOMEWORK
                || (classified.kind == Kind.EVENT || classified.kind == Kind.SCHEDULE) && rule.accepts(source, classified.kind, context, body))
                || !rule.acceptsTopic(source, context, body)) return classified;
        String plain = normalize(URL.matcher(body).replaceAll(" "));
        String link = topicLink(body);
        String title = classified == null ? itemTitle(URL.matcher(body).replaceAll(" ")) : classified.title;
        String key = GeneralItems.linkKey(link);
        return new Candidate(Kind.OTHER, title, key == null ? null : "OTHER:link:" + key, link, topicTime(plain, received, zone), false);
    }

    private static Long topicTime(String text, long received, ZoneId zone) {
        if (GeneralItems.question(text)) return null;
        Long due = null;
        for (String clause : text.split("[\\r\\n，,。；;]+")) {
            if (!TOPIC_TIME.matcher(clause).find() || UNCERTAIN_TIME.matcher(clause).find()) continue;
            Long time = deadline(clause, received, zone);
            if (time == null) continue;
            if (due != null && !due.equals(time)) return null;
            due = time;
        }
        return due;
    }

    private static String topicLink(String body) {
        String unique = null;
        String identity = null;
        var links = URL.matcher(body);
        while (links.find()) {
            String address = httpsLink(links.group());
            String key = GeneralItems.linkKey(address);
            if (key == null) continue;
            if (identity != null && !identity.equals(key)) return null;
            if (unique == null) { unique = address; identity = key; }
        }
        return unique == null ? extractLink(body) : unique;
    }

    public static String extractLink(String text) {
        Matcher matches = URL.matcher(text);
        while (matches.find()) {
            String link = httpsLink(matches.group());
            if (link != null) return link;
        }
        return null;
    }

    static String withoutLinks(String text) { return URL.matcher(text).replaceAll(" "); }

    static boolean onlyActionLink(String text, String action) {
        var matches = URL.matcher(text);
        while (matches.find()) {
            if (action == null || !action.equals(GeneralItems.linkKey(httpsLink(matches.group())))) return false;
        }
        return true;
    }

    private static String httpsLink(String value) {
        String raw = value.replaceFirst("[）)\\]】}>.,;!?]+$", "");
        try {
            URI uri = URI.create(raw);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null ? raw : null;
        } catch (IllegalArgumentException ignored) { return null; }
    }

    public static List<String> assignmentLinks(String body) {
        var links = assignmentAddresses(body);
        return CourseLinks.distinctAssignments(links.keySet()).stream().map(links::get).collect(Collectors.toList());
    }

    static Map<String, String> assignmentAddresses(String body) {
        var links = new java.util.LinkedHashMap<String, String>();
        var matches = URL.matcher(body);
        while (matches.find()) {
            String address = matches.group().replaceFirst("[）)\\]】}>.,;!?]+$", "");
            String key = CourseLinks.assignmentKey(address);
            if (key != null) links.putIfAbsent(key, address);
        }
        return links;
    }

    static List<String> signupLinks(String body) {
        var links = new java.util.LinkedHashMap<String, String>();
        var matches = SIGNUP_URL.matcher(body);
        while (matches.find()) {
            String address = matches.group(1).replaceFirst("[）)\\]】}>.,;!?]+$", "");
            String key = GeneralItems.signupKey(address);
            if (key != null) links.putIfAbsent(key, address);
        }
        return List.copyOf(links.values());
    }

    static String itemTitle(String text) {
        String plain = URL.matcher(text).replaceAll("").replaceFirst("^\\s*【[^】]+】\\s*", "").trim();
        String first = plain.split("[\\r\\n，,。；;]", 2)[0].trim();
        if (first.isEmpty()) first = "分享的链接";
        return first.length() <= 72 ? first : first.substring(0, 71) + "…";
    }

    private static String identity(Kind kind, String text, String title, String context, String link) {
        if (kind == Kind.HOMEWORK) {
            Matcher tagged = COURSE.matcher(text);
            String course = tagged.find() ? tagged.group(1) == null ? tagged.group(2) : tagged.group(1) : null;
            if (course == null && normalize(context).matches(".*(?:高等数学|高数|计组|计算机组成原理|大学英语).*")) {
                course = context;
            }
            Matcher ordinal = NUMBER.matcher(text);
            if (course != null && ordinal.find()) {
                String value = ordinal.group(1) != null ? ordinal.group(1) :
                        ordinal.group(2) != null ? ordinal.group(2) : ordinal.group(3);
                String normalizedCourse = normalize(course).replace("高等数学", "高数")
                        .replace("计算机组成原理", "计组").replaceFirst("(班)?群$", "");
                return "course:" + normalizedCourse + ":" + (ordinal.group(3) != null ? "lab:" : "work:") + number(value);
            }
        }
        if (link != null) {
            if (GeneralItems.supported(kind)) {
                String key = GeneralItems.linkKey(link);
                if (key != null) return kind.name() + ":link:" + key;
                return null;
            }
            URI uri = URI.create(link);
            if (kind != Kind.HOMEWORK || !uri.getPath().isEmpty() && !uri.getPath().equals("/") || uri.getQuery() != null) {
                return kind.name() + ":link:" + link.split("#", 2)[0];
            }
        }
        String titleKey = normalize(title).replaceAll("[\\s:：·【】《》]+", "");
        if ((kind == Kind.EVENT || kind == Kind.REFERENCE) && !CHANGE.matcher(title).find() && titleKey.length() >= 9) {
            return kind.name() + ":title:" + titleKey;
        }
        return null;
    }

    private static Long eventDeadline(String text, long received, ZoneId zone) {
        var field = AnnouncementDetails.chatSignupCutoff(text, received, zone);
        if (field != null) return field.date() == null ? null : field.date().exactTime();
        Long date = null;
        for (String clause : text.split("[\\r\\n，,。；;]+")) {
            if (OTHER_EVENT_TIME.matcher(clause.strip()).find() || !DEADLINE.matcher(clause).find()) continue;
            Long candidate = deadline(clause, received, zone);
            if (candidate == null) continue;
            if (date != null && !date.equals(candidate)) return null;
            date = candidate;
        }
        return date;
    }

    static boolean legacySignupTimeFromOtherField(String text, long received, ZoneId zone, Long saved) {
        var clauses = text.split("[\\r\\n，,。；;]+");
        boolean empty = false;
        boolean other = false;
        Long earlier = null;
        for (String clause : clauses) {
            String field = clause.strip();
            empty |= AnnouncementDetails.emptySignupCutoff(field);
            boolean otherField = OTHER_EVENT_TIME.matcher(field).find();
            Long reading = otherField || DEADLINE.matcher(field).find() ? deadline(field, received, zone) : null;
            if (reading == null) continue;
            if (otherField) other |= saved.equals(reading);
            if (!DEADLINE.matcher(field).find()) continue;
            if (!otherField || earlier != null && !earlier.equals(reading)) return false;
            earlier = reading;
        }
        // The earlier parser searched the whole notice when the cutoff clauses contained no time.
        return empty && other && saved.equals(earlier == null ? deadline(text, received, zone) : earlier);
    }

    private static Long revisedEventDeadline(String text, long received, ZoneId zone) {
        Long date = null;
        for (String clause : text.split("[\\r\\n，,。；;]+")) {
            if (OTHER_EVENT_TIME.matcher(clause.strip()).find() || clause.indexOf('?') >= 0
                    || !DEADLINE.matcher(clause).find() && !SIGNUP_CHANGE.matcher(clause).find()) continue;
            var change = CHANGE_TARGET.matcher(clause);
            if (!change.find()) continue;
            var changed = deadline(clause.substring(change.end()), received, zone);
            if (changed == null || date != null && !date.equals(changed)) return null;
            date = changed;
        }
        return date;
    }

    static Long deadline(String text, long reference, ZoneId zone) {
        Matcher hours = TIME.matcher(text);
        try {
            LocalDate date = deadlineDay(text, reference, zone);
            if (date == null) return null;
            if (!hours.find()) return null;
            String period = hours.group(1);
            int hour = number(hours.group(2));
            String minuteText = hours.group(3) == null ? hours.group(5) : hours.group(3);
            int minute = hours.group(6) != null ? 30 : minuteText == null ? 0 : number(minuteText);
            int second = hours.group(4) == null ? 0 : Integer.parseInt(hours.group(4));
            if (hour < 12 && ("下午".equals(period) || "晚上".equals(period) || "晚".equals(period)
                    || "中午".equals(period) && hour <= 2)) hour += 12;
            if (hour == 12 && "凌晨".equals(period)) hour = 0;
            if (hours.find()) return null;
            if (hour == 24 && minute == 0 && second == 0 && period == null) return date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            return date.atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant().toEpochMilli();
        } catch (DateTimeException | NumberFormatException ignored) {
            return null;
        }
    }

    static LocalDate deadlineDay(String text, long reference, ZoneId zone) {
        LocalDate today = Instant.ofEpochMilli(reference).atZone(zone).toLocalDate();
        Matcher calendar = DATE.matcher(text);
        try {
            if (calendar.find()) {
                int year = calendar.group(1) == null ? today.getYear() : Integer.parseInt(calendar.group(1));
                var date = LocalDate.of(year, Integer.parseInt(calendar.group(2)), Integer.parseInt(calendar.group(3)));
                if (calendar.group(1) == null && date.isBefore(today.minusDays(180))) date = date.plusYears(1);
                return calendar.find() ? null : date;
            }
        } catch (DateTimeException | NumberFormatException invalid) { return null; }
        if (text.contains("后天")) return today.plusDays(2);
        if (text.contains("明天") || text.contains("明晚")) return today.plusDays(1);
        if (text.contains("今天") || text.contains("今晚")) return today;
        Matcher week = WEEKDAY.matcher(text);
        if (!week.find()) return null;
        String modifier = week.group(1);
        int day = "一二三四五六日天".indexOf(week.group(2)) + 1;
        if (week.find()) return null;
        DayOfWeek weekday = DayOfWeek.of(Math.min(day, 7));
        if (modifier == null) return today.with(TemporalAdjusters.nextOrSame(weekday));
        int weekOffset = "下".equals(modifier) ? 1 : "上".equals(modifier) ? -1 : 0;
        return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(weekOffset).with(weekday);
    }

    static boolean hasCalendarDate(String text) { return DATE.matcher(text).find(); }

    static int number(String input) {
        if (input.chars().allMatch(Character::isDigit)) return Integer.parseInt(input);
        int ten = input.indexOf('十');
        String symbols = "零一二三四五六七八九";
        if (ten >= 0) {
            int tens = ten == 0 ? 1 : symbols.indexOf(input.charAt(0));
            int units = ten == input.length() - 1 ? 0 : symbols.indexOf(input.charAt(input.length() - 1));
            return Math.max(tens, 0) * 10 + Math.max(units, 0);
        }
        return "两".equals(input) ? 2 : Math.max(symbols.indexOf(input.charAt(0)), 0);
    }

    public static String normalize(String input) {
        return Normalizer.normalize(input, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }
}
