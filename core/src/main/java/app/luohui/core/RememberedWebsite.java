package app.luohui.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

public record RememberedWebsite(String address, String label, String identity) {
    private static final Pattern REFERENCE = Pattern.compile("(?:刚才|方才|上次|之前|前面)(?:\\s*(?:说的|提到的|确认的|接入的|汇入的|设置的))?"
            + "\\s*(?:那个|这个|那条|这一条|该)?\\s*(?:网页源?|网站|栏目|博客)");

    public record Change(RememberedWebsite website, Intake.Scope scope) {}

    static boolean referred(String text) { return REFERENCE.matcher(text).find(); }

    static RememberedWebsite named(InstructionPlan.Snapshot before, String label) {
        String requested = Intake.normalize(label);
        var matches = new java.util.LinkedHashMap<String, String>();
        var builtIns = PublicSources.namedAlias(label);
        for (String address : before.feeds()) {
            var name = before.intake().websiteNames().get(address);
            if (name != null && requested.equals(Intake.normalize(name.label()))) matches.put(address, name.label());
            String host = FeedReader.address(address).getHost();
            if (requested.equals(Intake.normalize(host))) matches.putIfAbsent(address, host);
            for (var builtIn : builtIns) if (address.equals(builtIn.address())) matches.putIfAbsent(address, builtIn.label());
        }
        if (matches.size() != 1) throw new IllegalArgumentException("网页「" + label + "」"
                + (matches.isEmpty() ? "当前没有可核对的网页源。" : "对应多个网页源，请在记忆里写明具体栏目。"));
        var match = matches.entrySet().iterator().next();
        if (before.intake().calendarFeed(match.getKey())) throw new IllegalArgumentException("这个来源按日历汇入，请从网页与日历管理对应来源。");
        return new RememberedWebsite(match.getKey(), match.getValue(), id(match.getKey()));
    }

    Intake.Scope currentScope(Intake.Rule rule) {
        var scope = rule.webScopes().get(address);
        if (scope != null) return scope;
        var defaults = rule.forSource(Intake.Source.IMPORT);
        return new Intake.Scope(defaults.kinds().isEmpty() ? rule.kinds() : defaults.kinds(), defaults.keywords(), List.of(), defaults.topicKeywords());
    }

    static RememberedWebsite resolve(InstructionPlan.Snapshot before) {
        var turns = before.memory().turns();
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            var ids = turn.websiteIds();
            if (ids.isEmpty()) {
                // Earlier builds saved readable text only. A named target can still be matched locally.
                if (!turn.applied().contains("汇入范围")) continue;
                ids = PublicSources.requested(turn.requirement(), before.intake().websiteNames()).stream()
                        .filter(target -> !target.label().isEmpty() && before.feeds().contains(target.address()))
                        .map(target -> id(target.address())).collect(java.util.stream.Collectors.toList());
                if (ids.isEmpty() && turn.requirement().contains("〈网址〉")) throw identify();
            }
            if (ids.isEmpty()) continue;
            if (ids.size() > 1) throw new IllegalArgumentException("上次确认了多个网页。请写明要修改的发布方和栏目，或附上地址。");
            String identity = ids.get(0);
            var available = new ArrayList<RememberedWebsite>();
            for (String address : before.feeds()) {
                var name = before.intake().websiteNames().get(address);
                if (id(address).equals(identity) || name != null && !name.discoveryAddress().isEmpty()
                        && id(name.discoveryAddress()).equals(identity)) {
                    available.add(new RememberedWebsite(address, name == null ? FeedReader.address(address).getHost() : name.label(), identity));
                }
            }
            if (available.size() == 1) return available.get(0);
            if (before.pending().stream().anyMatch(pending -> id(pending.candidate().address()).equals(identity))) {
                throw new IllegalArgumentException("刚才的网页仍在核对。接入后就可以修改它的范围。");
            }
            throw identify();
        }
        throw identify();
    }

    static List<String> confirmed(InstructionPlan.Snapshot before, ModelRules.Draft draft, String instruction,
                                  IntakeConnections.Setup setup, Change changed) {
        var ids = new LinkedHashSet<String>();
        if (changed != null) ids.add(changed.website().identity());
        if (draft != null && draft.stop() == null) {
            for (var target : PublicSources.requested(instruction, before.intake().websiteNames())) {
                if (setup.feeds().contains(target.address())) ids.add(id(target.address()));
            }
            for (var candidate : draft.suggestions()) ids.add(id(candidate.address()));
        }
        return new ArrayList<>(ids);
    }

    static String id(String address) { return CourseProgress.hash("web-source\n" + address); }

    private static IllegalArgumentException identify() {
        return new IllegalArgumentException("记忆里没有能核对的这个网页。请写明发布方和栏目，或附上地址。");
    }
}
