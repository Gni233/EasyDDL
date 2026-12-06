package app.easyddl.core;

import app.easyddl.core.Intake.Rule;
import app.easyddl.core.Intake.Scope;
import app.easyddl.core.Intake.Source;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class WebIntake {
    private static final Pattern ALL_WEBSITES = Pattern.compile("(?:所有|全部|各个|每个)网页");
    private static final Pattern LITERAL_EXCLUSION = Pattern.compile(
            "[，,；;]\\s*(?:排除|屏蔽)\\s*[:：]?\\s*([\\p{L}\\p{N}]{1,16}(?:[、/]\\s*[\\p{L}\\p{N}]{1,16}){0,7})[。！!]?$");

    private WebIntake() {}

    static Rule localExclusion(String instruction, Rule current) {
        var filter = LITERAL_EXCLUSION.matcher(instruction.strip());
        if (!filter.find()) return null;
        String prompt = instruction.strip().substring(0, filter.start());
        if (PublicSources.mentionsChatOrCourse(Intake.normalize(FeedReader.withoutLinks(prompt))) || ALL_WEBSITES.matcher(prompt).find()) return null;
        var links = FeedReader.mentionedAddresses(prompt);
        var targets = PublicSources.requested(prompt, current.websiteNames());
        if (links.size() != 1 || targets.size() != 1 || !links.get(0).equals(targets.get(0).address())) return null;
        var rule = Intake.interpret(prompt, current);
        var address = targets.get(0).address();
        var scope = rule.webScopes().get(address);
        if (scope == null) return null;
        var excluded = new LinkedHashSet<>(scope.excludedKeywords());
        excluded.addAll(Intake.keywords(filter.group(1).replace('/', '、')));
        var scoped = new LinkedHashMap<>(rule.webScopes());
        scoped.put(address, new Scope(scope.kinds(), scope.keywords(), List.copyOf(excluded), scope.topicKeywords(), scope.calendar(), scope.requireAllKeywords()));
        return rule.withWebScopes(scoped);
    }

    static Rule bind(Rule current, Rule proposed, String instruction, Map<Integer, Scope> supplied) {
        proposed = proposed.withWebsiteVerification(current.verifiedWebsites(), current.websiteNames());
        var web = new LinkedHashMap<>(current.webScopes());
        var targets = PublicSources.requested(instruction, current.websiteNames());
        boolean namedOnly = PublicSources.onlyRemembered(instruction, targets, current.websiteNames());
        if (!proposed.sources().contains(Source.IMPORT) && !namedOnly) return proposed.withWebScopes(web);
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        var priorDefault = current.forSource(Source.IMPORT);
        boolean allWebsites = ALL_WEBSITES.matcher(text).find();
        if (targets.isEmpty() && allWebsites) {
            var commonWords = Intake.explicitKeywords(text);
            if (!Intake.literalKinds(text).isEmpty() || commonWords != null) {
                var all = withDefaultFilters(proposed, commonWords == null ? priorDefault.keywords() : commonWords,
                        websiteExclusions(proposed), proposed.forSource(Source.IMPORT).topicKeywords(),
                        commonWords == null && priorDefault.requireAllKeywords());
                var defaults = all.forSource(Source.IMPORT);
                web.entrySet().removeIf(entry -> !current.calendarFeed(entry.getKey()) && entry.getValue().excludedKeywords().isEmpty()
                        && entry.getValue().topicKeywords().isEmpty() && !(commonWords == null && entry.getValue().requireAllKeywords()));
                web.replaceAll((address, scope) -> {
                    if (current.calendarFeed(address)) return scope;
                    boolean keep = commonWords == null && scope.requireAllKeywords();
                    return new Scope(defaults.kinds(), keep ? scope.keywords() : defaults.keywords(), scope.excludedKeywords(),
                            scope.topicKeywords(), false, keep || defaults.requireAllKeywords());
                });
                return all.withWebScopes(web);
            }
        }
        Rule defaults = proposed.forSource(Source.IMPORT);
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            Scope selected = supplied.get(i + 1);
            if (selected == null) {
                var previous = web.get(target.address());
                var kinds = Intake.literalKinds(target.clause());
                if (kinds.isEmpty()) {
                    kinds = previous != null ? previous.kinds() : target.label().isEmpty() ? defaults.kinds() : target.defaultKinds();
                }
                var words = Intake.explicitKeywords(target.clause());
                boolean all = false;
                if (words == null && previous != null) {
                    words = previous.keywords();
                    all = previous.requireAllKeywords();
                }
                if (words == null) {
                    boolean inherits = targets.size() == 1 && target.label().isEmpty() && !PublicSources.mentionsChatOrCourse(text);
                    words = inherits ? defaults.keywords() : Collections.emptyList();
                    all = inherits && defaults.requireAllKeywords();
                }
                selected = new Scope(kinds, words, previous == null ? List.of() : previous.excludedKeywords(),
                        previous == null ? defaults.topicKeywords() : previous.topicKeywords(), false, all);
            }
            web.put(target.address(), selected);
        }
        if (namedOnly) return current.withWebScopes(web);
        var bound = proposed.withWebScopes(web);
        return targets.isEmpty() ? bound : withDefaultFilters(bound, priorDefault.keywords(), websiteExclusions(allWebsites ? proposed : current),
                (allWebsites ? proposed.forSource(Source.IMPORT) : priorDefault).topicKeywords(), priorDefault.requireAllKeywords());
    }

    static List<String> websiteExclusions(Rule rule) {
        var scope = rule.scopes().get(Source.IMPORT);
        return scope == null ? Collections.emptyList() : scope.excludedKeywords();
    }

    static Rule withDefaultFilters(Rule rule, List<String> words, List<String> excluded, List<String> topics, boolean all) {
        var defaults = rule.forSource(Source.IMPORT);
        if (defaults.keywords().equals(words) && websiteExclusions(rule).equals(excluded) && defaults.topicKeywords().equals(topics)
                && defaults.requireAllKeywords() == all) return rule;
        var scopes = new EnumMap<Source, Scope>(Source.class);
        scopes.putAll(rule.scopes());
        scopes.put(Source.IMPORT, new Scope(defaults.kinds(), words, excluded, topics, false, all));
        return new Rule(rule.sources(), rule.kinds(), rule.reminderHours(), rule.notifyChanges(), rule.keywords(),
                scopes, rule.chatGroups(), rule.webScopes(), rule.verifiedWebsites(), rule.currentQqCourses(), rule.excludedKeywords(),
                rule.topicKeywords(), rule.chatAdditions(), rule.websiteNames(), rule.courseProviders(), rule.requireAllKeywords());
    }
}
