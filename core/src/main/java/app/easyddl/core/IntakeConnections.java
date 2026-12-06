package app.easyddl.core;

import app.easyddl.core.Intake.Kind;
import app.easyddl.core.Intake.Rule;
import app.easyddl.core.Intake.Source;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public record IntakeConnections(boolean notifications, Course course, boolean web, boolean needsFeedAddress,
                                List<String> feedAddresses, String feedPreview, boolean needsCalendarAddress) {
    public enum Course { NONE, CHOOSE, CHAOXING, UCAS }
    public static final String ADD_COURSE = "纳入课程作业";
    public static final String CHAOXING_PAUSED = "学习通暂未开放汇入，目前可连接国科大在线。";
    private static final Pattern COURSE_ADDITION = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*)?(?:(?:(?:也|再|同时)\\s*)?(?:汇入|收录|接入)|纳入|加上|加入)\\s*"
            + "(学习通|超星|国科大在线|ucas|课程平台|课程)\\s*(?:的\\s*)?作业[。！!]?$");
    private static final Pattern COURSE_SCOPE = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*)?(?:并且?\\s*)?(?:(也|再|同时|只|仅)\\s*)?"
            + "(?:汇入|收录|收集|接入|纳入|加上|加入|保留|收)\\s*(.+作业.*)$");
    public record Setup(Rule rule, List<String> feeds, List<PendingWebsites.Pending> pending, IntakeConnections connections) {}

    public IntakeConnections(boolean notifications, Course course, boolean web, boolean needsFeedAddress,
                             List<String> feedAddresses, String feedPreview) {
        this(notifications, course, web, needsFeedAddress, feedAddresses, feedPreview, false);
    }

    public IntakeConnections withNotifications() {
        return notifications ? this : new IntakeConnections(true, course, web, needsFeedAddress, feedAddresses, feedPreview, needsCalendarAddress);
    }

    public static Course courseAddition(String text) {
        var match = COURSE_ADDITION.matcher(Intake.normalize(text));
        if (!match.matches()) return Course.NONE;
        return switch (match.group(1)) {
            case "学习通", "超星" -> Course.CHAOXING;
            case "国科大在线", "ucas" -> Course.UCAS;
            default -> Course.CHOOSE;
        };
    }

    public static String courseAdditionInstruction(Course course) {
        return switch (course) {
            case UCAS -> "也汇入国科大在线作业";
            case CHAOXING -> "也汇入学习通作业";
            default -> ADD_COURSE;
        };
    }

    public static String encodeCourseProviders(Rule rule) {
        return rule.courseProviders().stream().sorted().map(Enum::name).collect(java.util.stream.Collectors.joining(","));
    }

    public static Set<CourseLinks.Provider> decodeCourseProviders(String value) {
        var providers = EnumSet.noneOf(CourseLinks.Provider.class);
        for (var provider : CourseLinks.Provider.values()) {
            if (List.of(value.split(",")).contains(provider.name())) providers.add(provider);
        }
        return providers;
    }

    public static String homeworkMergeSummary(Rule rule) {
        long chats = List.of(Source.QQ, Source.WECHAT).stream()
                .filter(source -> rule.chatRoutes(source).stream().anyMatch(route -> route.kinds().contains(Kind.HOMEWORK)))
                .count();
        long courses = CourseLinks.ACTIVE_PROVIDERS.stream().filter(rule::courseHomework).count();
        return chats + courses >= 2 ? "能核对为同一份的作业会自动合并，保留各渠道原文。" : "";
    }

    public static String courseAdditionPreview(Course course, Rule rule) {
        if (course == Course.CHAOXING && !CourseLinks.Provider.CHAOXING.active()) return CHAOXING_PAUSED;
        String platform = switch (course) {
            case UCAS -> CourseLinks.Provider.UCAS.label;
            case CHAOXING -> CourseLinks.Provider.CHAOXING.label;
            default -> "课程平台";
        };
        var scope = rule.forSource(Source.CHAOXING);
        return ADD_COURSE + " · " + platform
                + (scope.keywords().isEmpty() ? "" : "\n" + (scope.requireAllKeywords() ? "同时包含 " : "关键词 ") + String.join("、", scope.keywords()))
                + (scope.excludedKeywords().isEmpty() ? "" : "\n排除 " + String.join("、", scope.excludedKeywords()))
                + "\n\n确认后进入课程平台，登录后持续汇入符合范围的作业。";
    }

    public static Setup prepare(Rule previous, ModelRules.Draft draft, List<String> existing, List<PendingWebsites.Pending> pending,
                                String instruction) {
        var calendar = draft.calendar();
        if (CalendarFeed.requested(instruction)) {
            var addresses = calendarAddresses(instruction);
            return addCalendars(new Setup(previous, existing, pending, new IntakeConnections(false, Course.NONE, false, false, List.of(), "")),
                    new CalendarFeed.IntakeRequest(addresses, false));
        }
        var setup = prepareOtherSources(previous, draft, existing, pending, instruction);
        return calendar == null ? setup : addCalendars(setup, calendar);
    }

    private static Setup prepareOtherSources(Rule previous, ModelRules.Draft draft, List<String> existing, List<PendingWebsites.Pending> pending,
                                            String instruction) {
        Course addition = courseAddition(instruction);
        if (addition != Course.NONE) {
            return new Setup(courseScope(previous, previous.withCourseHomework(), instruction), existing, pending,
                    new IntakeConnections(false, addition, false, false, List.of(), ""));
        }
        if (draft.stop() == null) return prepare(previous, draft.rule(), existing, pending, instruction, draft.suggestions());
        boolean addedChat = !previous.chatAdditions().containsAll(draft.rule().chatAdditions());
        var connections = new IntakeConnections(addedChat, Course.NONE, false, false, List.of(), "");
        return new Setup(draft.rule(), existing, pending, connections);
    }

    private static Setup addCalendars(Setup setup, CalendarFeed.IntakeRequest calendar) {
        var addresses = calendar.addresses();
        var scopes = new LinkedHashMap<>(setup.rule.webScopes());
        for (String address : addresses) {
            var prior = scopes.get(address);
            if (prior == null || !prior.calendar()) scopes.put(address, new Intake.Scope(EnumSet.of(Kind.SCHEDULE),
                    prior == null ? List.of() : prior.keywords(), prior == null ? List.of() : prior.excludedKeywords(), List.of(),
                    true, prior != null && prior.requireAllKeywords()));
        }
        var plan = setup.connections;
        var preview = new ArrayList<String>();
        if (!plan.feedPreview().isEmpty()) preview.add(plan.feedPreview());
        addresses.forEach(address -> preview.add("日历 · " + FeedReader.address(address).getHost()));
        if (calendar.needsAddress()) preview.add("日历 · 待提供 HTTPS 地址");
        var connections = new IntakeConnections(plan.notifications(), plan.course(), plan.web() || !addresses.isEmpty(), plan.needsFeedAddress(),
                List.copyOf(FeedReader.addAddresses(plan.feedAddresses(), addresses)), String.join("\n", preview), calendar.needsAddress());
        var feeds = FeedReader.addAddresses(setup.feeds, addresses);
        return new Setup(setup.rule.withWebScopes(scopes), feeds, setup.pending, connections);
    }

    static List<String> calendarAddresses(String instruction) {
        var addresses = FeedReader.mentionedAddresses(instruction);
        if (addresses.isEmpty()) throw new IllegalArgumentException(CalendarFeed.ADDRESS_REQUIRED);
        return addresses;
    }

    public static Setup prepare(Rule previous, Rule draft, List<String> existing, List<PendingWebsites.Pending> pending,
                                String instruction, List<PublicWebSuggestions.Candidate> suggestions) {
        draft = draft.withWebsiteVerification(previous.verifiedWebsites(), previous.websiteNames());
        draft = courseScope(previous, draft, instruction);
        var plan = afterConfirmation(previous, draft, instruction);
        if (plan.course() == Course.UCAS && draft.courseHomework() && !draft.courseProviders().contains(CourseLinks.Provider.UCAS)) {
            var providers = EnumSet.of(CourseLinks.Provider.UCAS);
            providers.addAll(draft.courseProviders());
            draft = draft.withCourseProviders(providers);
        }
        if (!suggestions.isEmpty()) {
            var defaults = previous.forSource(Source.IMPORT);
            draft = WebIntake.withDefaultFilters(draft, defaults.keywords(), WebIntake.websiteExclusions(previous),
                    defaults.topicKeywords(), defaults.requireAllKeywords());
            plan = new IntakeConnections(plan.notifications(), plan.course(), true, false, plan.feedAddresses(), plan.feedPreview());
        }
        var feeds = FeedReader.addAddresses(existing, plan.feedAddresses());
        var waiting = PendingWebsites.approve(pending, suggestions, plan.feedAddresses(), feeds);
        return new Setup(plan.preserveOtherWebScopes(previous, draft, existing, !suggestions.isEmpty()), feeds, waiting, plan);
    }

    private static Rule courseScope(Rule previous, Rule draft, String instruction) {
        var named = EnumSet.noneOf(CourseLinks.Provider.class);
        boolean replaces = false;
        if (draft.courseHomework()) for (String clause : PublicSources.clauses(Intake.normalize(FeedReader.withoutLinks(instruction)))) {
            if (!PublicSources.requested(clause, previous.websiteNames()).isEmpty()) continue;
            var match = COURSE_SCOPE.matcher(clause);
            if (!match.matches()) continue;
            String target = match.group(2);
            if (target.contains("学习通") || target.contains("超星")) named.add(CourseLinks.Provider.CHAOXING);
            if (target.contains("国科大在线") || target.contains("ucas")) named.add(CourseLinks.Provider.UCAS);
            replaces |= "只".equals(match.group(1)) || "仅".equals(match.group(1));
        }
        if (named.isEmpty()) return draft.withCourseProviders(previous.courseProviders());
        if (!replaces) named.addAll(previous.courseProviders());
        return draft.withCourseProviders(named);
    }

    public static IntakeConnections afterConfirmation(Rule previous, Rule applied, String instruction) {
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        var requestedFeeds = PublicSources.requested(instruction, previous.websiteNames());
        boolean namedOnly = PublicSources.onlyRemembered(instruction, requestedFeeds, previous.websiteNames());
        boolean scopeChanged = !previous.sources().equals(applied.sources()) || !previous.kinds().equals(applied.kinds())
                || !previous.keywords().equals(applied.keywords()) || !previous.scopes().equals(applied.scopes())
                || !previous.excludedKeywords().equals(applied.excludedKeywords()) || !previous.topicKeywords().equals(applied.topicKeywords());
        boolean campusNamed = false;
        for (String clause : PublicSources.clauses(text)) {
            if ((clause.contains("国科大") || clause.contains("ucas")) && PublicSources.requested(clause, previous.websiteNames()).isEmpty()) {
                campusNamed = true;
                break;
            }
        }
        boolean chaoxingNamed = text.contains("学习通") || text.contains("超星");
        boolean courseNamed = campusNamed || chaoxingNamed || text.contains("课程平台");
        boolean chatNamed = Intake.QQ_SOURCE.matcher(text).find() || text.contains("微信");
        boolean webNamed = text.contains("网页") || text.contains("网站") || text.contains("官网") || text.contains("博客")
                || text.contains("rss") || text.contains("atom") || text.contains("日历")
                || !requestedFeeds.isEmpty();
        boolean allSourcesNamed = text.contains("全部来源") || text.contains("所有来源");
        var sources = applied.sources();
        boolean usesNotifications = NotificationReplay.SOURCES.stream().anyMatch(applied::usesSource);
        boolean notifications = !namedOnly && usesNotifications && (scopeChanged || chatNamed || courseNamed || allSourcesNamed
                || !previous.chatAdditions().equals(applied.chatAdditions()));

        Course course = Course.NONE;
        Rule newCourse = applied.forSource(Source.CHAOXING);
        Rule oldCourse = previous.forSource(Source.CHAOXING);
        boolean courseChanged = !newCourse.kinds().equals(oldCourse.kinds()) || !newCourse.keywords().equals(oldCourse.keywords())
                || newCourse.requireAllKeywords() != oldCourse.requireAllKeywords()
                || !newCourse.excludedKeywords().equals(oldCourse.excludedKeywords());
        if (!namedOnly && newCourse.kinds().contains(Kind.HOMEWORK) && (courseNamed || courseChanged || allSourcesNamed)) {
            if (campusNamed && chaoxingNamed && CourseLinks.Provider.CHAOXING.active()) course = Course.CHOOSE;
            else if (campusNamed) course = Course.UCAS;
            else if (chaoxingNamed) course = Course.CHAOXING;
            else course = Course.CHOOSE;
        }

        boolean web = sources.contains(Source.IMPORT)
                && (webNamed || scopeChanged || allSourcesNamed || !previous.webScopes().equals(applied.webScopes()));
        boolean needsAddress = web && (webNamed || allSourcesNamed || !previous.sources().contains(Source.IMPORT));
        var addresses = new ArrayList<String>();
        var previews = new ArrayList<String>();
        if (web || namedOnly) {
            for (var target : requestedFeeds) {
                if (web) addresses.add(target.address());
                String name = target.label().isEmpty() ? target.address() : target.label();
                String address = target.label().isEmpty() ? "" : "\n" + target.address();
                var scope = applied.webScopes().get(target.address());
                previews.add(name + " · " + (web || scope == null ? applied.webSummary(target.address()) : scope.summary() + " · 汇入已暂停") + address);
            }
        }
        return new IntakeConnections(notifications, course, web, needsAddress && addresses.isEmpty(),
                Collections.unmodifiableList(addresses), String.join("\n\n", previews));
    }

    public Rule preserveOtherWebScopes(Rule previous, Rule applied, List<String> existing) {
        return preserveOtherWebScopes(previous, applied, existing, false);
    }

    private Rule preserveOtherWebScopes(Rule previous, Rule applied, List<String> existing, boolean suggestsSites) {
        Rule common = previous.forSource(Source.IMPORT);
        if (feedAddresses.isEmpty() && !suggestsSites || common.kinds().isEmpty()) return applied;
        var scopes = new LinkedHashMap<>(applied.webScopes());
        var fallback = new Intake.Scope(common.kinds(), common.keywords(), List.of(), common.topicKeywords(), false, common.requireAllKeywords());
        for (String address : existing) {
            if (!feedAddresses.contains(address)) scopes.putIfAbsent(address, previous.webScopes().getOrDefault(address, fallback));
        }
        return applied.withWebScopes(scopes);
    }
}
