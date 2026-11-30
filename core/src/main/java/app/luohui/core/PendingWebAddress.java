package app.luohui.core;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONObject;

public final class PendingWebAddress {
    public static final String FILL = "填写网页源地址";
    public static final String CANCEL = "取消待填写地址的网页";
    static final String NEW_SITE = "(?:(?:一个|另一个)\\s*(?:新(?:的)?\\s*)?|新(?:的)?\\s*)(?:网页|网站)";
    static final Pattern MENTION = Pattern.compile(NEW_SITE);
    static final Pattern REQUEST = Pattern.compile("^(?:请\\s*)?(?:(?:我想|帮我)\\s*)?"
            + "(?:(?:再|也|另外|然后|同时|以及|并且|并)\\s*)?(?:汇入|接入|跟进|添加|追加|收录|新增|收)\\s*"
            + NEW_SITE + "\\s*(?:的\\s*)?(.*)$");
    static final Pattern FILTER = Pattern.compile("^(?:关键词|包含|不限关键词|清除关键词|新增排除词|添加排除词|加上排除词|排除|只收|仅收|也收)");
    private static final Pattern REPLY = Pattern.compile("^(?:(?:这个|新|(?:刚才|上次)(?:的|那个|这个)?)\\s*)?(?:网页源?|网站)(?:的)?(?:地址|链接)"
            + "\\s*(?:(?:是|为)\\s*)?[:：]?\\s*((?i:https?://).*|)$", Pattern.DOTALL);
    private static final Intake.Scope DEFAULT = new Intake.Scope(EnumSet.allOf(Intake.Kind.class), List.of());

    private PendingWebAddress() {}

    record Change(Intake.Scope waiting, List<String> addresses) {
        Change { addresses = List.copyOf(addresses); }
    }

    static String reply(String text) {
        var match = REPLY.matcher(text.strip());
        return match.matches() ? match.group(1) : null;
    }

    static Intake.Scope scope(Intake.Rule current, String filters) {
        return ScopeAdjustment.localScope(current, DEFAULT, filters);
    }

    static Intake.Scope scope(String model, InstructionPlan.Snapshot before, String filters, InstructionPlan.Complete complete) throws Exception {
        var local = scope(before.intake(), filters);
        if (local != null) return local;
        var request = ModelRules.sourceScopeRequest(model, filters.replace('；', '，'), DEFAULT, before.memory());
        return ModelRules.sourceScopeEdit(complete.run(request), DEFAULT, filters.replace('；', '，'), Intake.Source.IMPORT);
    }

    public static String summary(Intake.Scope scope) { return "网页待填写 HTTPS 地址 · " + scope.summary(); }

    public static String encode(Intake.Scope scope) {
        if (scope == null) return "";
        try { return ModelRules.scopeObject(scope).toString(); }
        catch (Exception invalid) { throw new IllegalArgumentException("无法保存待接入的网页范围。", invalid); }
    }

    public static Intake.Scope decode(String stored) {
        if (stored.isEmpty()) return null;
        try { return ModelRules.readScope(new JSONObject(stored)); }
        catch (Exception invalid) { return null; }
    }

    static IntakeConnections.Setup prepare(Change change, InstructionPlan.Snapshot before, IntakeConnections.Setup base) {
        var previous = base.connections();
        var rule = base.rule();
        var feeds = base.feeds();
        var scope = change.waiting;
        String detail = scope == null ? CANCEL : summary(scope);
        if (scope != null && before.pendingWebAddress() != null && !scope.equals(before.pendingWebAddress())) {
            detail += "\n将更新原待填写范围 · " + before.pendingWebAddress().summary();
        }
        if (!change.addresses.isEmpty()) {
            scope = before.pendingWebAddress();
            feeds = FeedReader.addAddresses(feeds, change.addresses);
            var scoped = new LinkedHashMap<>(rule.webScopes());
            for (String address : change.addresses) scoped.put(address, scope);
            if (!rule.usesSource(Intake.Source.IMPORT) && base.feeds().stream().allMatch(rule::calendarFeed)) rule = activateFirst(rule);
            rule = rule.withWebScopes(scoped);
            detail = change.addresses.stream().map(address -> FeedReader.address(address).getHost()).collect(java.util.stream.Collectors.joining("、"))
                    + " · " + scope.summary() + (rule.usesSource(Intake.Source.IMPORT) ? "" : " · 网页汇入已暂停");
        }
        String preview = previous.feedPreview().isEmpty() ? detail : previous.feedPreview() + "\n\n" + detail;
        var connections = new IntakeConnections(previous.notifications(), previous.course(),
                previous.web() || !change.addresses.isEmpty() && rule.usesSource(Intake.Source.IMPORT), previous.needsFeedAddress(),
                FeedReader.addAddresses(previous.feedAddresses(), change.addresses), preview, previous.needsCalendarAddress());
        return new IntakeConnections.Setup(rule, feeds, base.pending(), connections);
    }

    private static Intake.Rule activateFirst(Intake.Rule rule) {
        var sources = rule.sources();
        sources.add(Intake.Source.IMPORT);
        return new Intake.Rule(sources, rule.kinds(), rule.reminderHours(), rule.notifyChanges(), rule.keywords(), rule.scopes(), rule.chatGroups(),
                rule.webScopes(), rule.verifiedWebsites(), rule.currentQqCourses(), rule.excludedKeywords(), rule.topicKeywords(),
                rule.chatAdditions(), rule.websiteNames(), rule.courseProviders());
    }
}
