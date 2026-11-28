package app.luohui.core;

import app.luohui.core.Intake.Kind;
import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Source;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;

public record IntakeConnections(boolean notifications, Course course, boolean web, boolean needsFeedAddress,
                                List<String> feedAddresses, String feedPreview) {
    public enum Course { NONE, CHOOSE, CHAOXING, UCAS }
    public record Setup(Rule rule, List<String> feeds, List<PendingWebsites.Pending> pending, IntakeConnections connections) {}

    public static Setup prepare(Rule previous, ModelRules.Draft draft, List<String> existing, List<PendingWebsites.Pending> pending,
                                String instruction) {
        if (CalendarFeed.requested(instruction)) {
            var addresses = calendarAddresses(instruction);
            var scopes = new LinkedHashMap<>(previous.webScopes());
            for (String address : addresses) {
                var prior = scopes.get(address);
                if (prior == null) scopes.put(address, new Intake.Scope(EnumSet.of(Kind.SCHEDULE), List.of()));
                else if (!prior.kinds().equals(EnumSet.of(Kind.SCHEDULE))) scopes.put(address, new Intake.Scope(EnumSet.of(Kind.SCHEDULE),
                        prior.keywords(), prior.excludedKeywords()));
            }
            var rule = previous.withWebScopes(scopes);
            var feeds = FeedReader.addAddresses(existing, addresses);
            var preview = addresses.stream().map(address -> "日历 · " + FeedReader.address(address).getHost())
                    .collect(java.util.stream.Collectors.joining("\n"));
            return new Setup(rule, feeds, pending, new IntakeConnections(false, Course.NONE, true, false, addresses, preview));
        }
        if (draft.stop() == null) return prepare(previous, draft.rule(), existing, pending, instruction, draft.suggestions());
        var unchanged = new IntakeConnections(false, Course.NONE, false, false, List.of(), "");
        return new Setup(draft.stop().applyTo(previous), existing, pending, unchanged);
    }

    static List<String> calendarAddresses(String instruction) {
        var addresses = FeedReader.mentionedAddresses(instruction);
        if (addresses.isEmpty()) throw new IllegalArgumentException("请附上日历提供的 HTTPS 地址，例如「汇入日历 https://…/calendar.ics」。");
        return addresses;
    }

    public static Setup prepare(Rule previous, Rule draft, List<String> existing, List<PendingWebsites.Pending> pending,
                                String instruction, List<PublicWebSuggestions.Candidate> suggestions) {
        draft = draft.withWebsiteVerification(previous.verifiedWebsites(), previous.websiteNames());
        var plan = afterConfirmation(previous, draft, instruction);
        if (!suggestions.isEmpty()) {
            var defaults = previous.forSource(Source.IMPORT);
            draft = WebIntake.withDefaultFilters(draft, defaults.keywords(), WebIntake.websiteExclusions(previous), defaults.topicKeywords());
            plan = new IntakeConnections(plan.notifications(), plan.course(), true, false, plan.feedAddresses(), plan.feedPreview());
        }
        var feeds = FeedReader.addAddresses(existing, plan.feedAddresses());
        var waiting = PendingWebsites.approve(pending, suggestions, plan.feedAddresses(), feeds);
        return new Setup(plan.preserveOtherWebScopes(previous, draft, existing, !suggestions.isEmpty()), feeds, waiting, plan);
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
        boolean usesNotifications = applied.usesSource(Source.QQ) || applied.usesSource(Source.WECHAT) || applied.usesSource(Source.CHAOXING);
        boolean notifications = !namedOnly && usesNotifications && (scopeChanged || chatNamed || courseNamed || allSourcesNamed
                || !previous.chatAdditions().equals(applied.chatAdditions()));

        Course course = Course.NONE;
        Rule newCourse = applied.forSource(Source.CHAOXING);
        Rule oldCourse = previous.forSource(Source.CHAOXING);
        boolean courseChanged = !newCourse.kinds().equals(oldCourse.kinds()) || !newCourse.keywords().equals(oldCourse.keywords())
                || !newCourse.excludedKeywords().equals(oldCourse.excludedKeywords());
        if (!namedOnly && newCourse.kinds().contains(Kind.HOMEWORK) && (courseNamed || courseChanged || allSourcesNamed)) {
            if (campusNamed) course = Course.UCAS;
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
        var fallback = new Intake.Scope(common.kinds(), common.keywords(), List.of(), common.topicKeywords());
        for (String address : existing) {
            if (!feedAddresses.contains(address)) scopes.putIfAbsent(address, previous.webScopes().getOrDefault(address, fallback));
        }
        return applied.withWebScopes(scopes);
    }
}
