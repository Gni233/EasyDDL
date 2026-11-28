package app.luohui.core;

import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Scope;
import app.luohui.core.Intake.Source;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class WebIntake {
    private static final Pattern ALL_WEBSITES = Pattern.compile("(?:所有|全部|各个|每个)网页");

    private WebIntake() {}

    static Rule bind(Rule current, Rule proposed, String instruction, Map<Integer, Scope> supplied) {
        proposed = proposed.withVerifiedWebsites(current.verifiedWebsites());
        var web = new LinkedHashMap<>(current.webScopes());
        if (!proposed.sources().contains(Source.IMPORT)) return proposed.withWebScopes(web);
        var targets = PublicSources.requested(instruction);
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        var priorDefaultWords = current.forSource(Source.IMPORT).keywords();
        boolean allWebsites = ALL_WEBSITES.matcher(text).find();
        if (targets.isEmpty() && allWebsites) {
            var commonWords = Intake.explicitKeywords(text);
            if (!Intake.literalKinds(text).isEmpty() || commonWords != null) {
                var all = withDefaultFilters(proposed, commonWords == null ? priorDefaultWords : commonWords, websiteExclusions(proposed));
                var defaults = all.forSource(Source.IMPORT);
                web.entrySet().removeIf(entry -> entry.getValue().excludedKeywords().isEmpty());
                web.replaceAll((address, scope) -> new Scope(defaults.kinds(), defaults.keywords(), scope.excludedKeywords()));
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
                if (words == null && previous != null) words = previous.keywords();
                if (words == null) words = targets.size() == 1 && target.label().isEmpty() && !PublicSources.mentionsChatOrCourse(text)
                        ? defaults.keywords() : Collections.emptyList();
                selected = new Scope(kinds, words, previous == null ? Collections.emptyList() : previous.excludedKeywords());
            }
            web.put(target.address(), selected);
        }
        var bound = proposed.withWebScopes(web);
        return targets.isEmpty() ? bound : withDefaultFilters(bound, priorDefaultWords, websiteExclusions(allWebsites ? proposed : current));
    }

    static List<String> websiteExclusions(Rule rule) {
        var scope = rule.scopes().get(Source.IMPORT);
        return scope == null ? Collections.emptyList() : scope.excludedKeywords();
    }

    static Rule withDefaultFilters(Rule rule, List<String> words, List<String> excluded) {
        var defaults = rule.forSource(Source.IMPORT);
        if (defaults.keywords().equals(words) && websiteExclusions(rule).equals(excluded)) return rule;
        var scopes = new EnumMap<Source, Scope>(Source.class);
        scopes.putAll(rule.scopes());
        scopes.put(Source.IMPORT, new Scope(defaults.kinds(), words, excluded));
        return new Rule(rule.sources(), rule.kinds(), rule.reminderHours(), rule.notifyChanges(), rule.keywords(),
                scopes, rule.chatGroups(), rule.webScopes(), rule.verifiedWebsites(), rule.currentQqCourses(), rule.excludedKeywords());
    }
}
