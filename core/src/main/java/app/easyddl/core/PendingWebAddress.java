package app.easyddl.core;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONArray;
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
    private static final String ORDINAL = "第\\s*(" + AgendaReference.ORDER_NUMBER.replace("[0-9]", "[0-9０-９]") + ")\\s*[个条项]";
    static final String ADDRESS_PREFIX = "(?:(?:这个|新|(?:刚才|上次)(?:的|那个|这个)?|" + ORDINAL
            + ")\\s*)?(?:待填写地址的)?(?:网页源?|网站)(?:的)?(?:地址|链接)";
    private static final Pattern REPLY = Pattern.compile("^" + ADDRESS_PREFIX
            + "\\s*(?:(?:是|为)\\s*)?[:：]?\\s*((?i:https?://).*|)$", Pattern.DOTALL);
    private static final Pattern CANCEL_REPLY = Pattern.compile("^取消(?:" + ORDINAL + "\\s*)?(?:待填(?:写)?地址|待接入)的网页[。！!]*$");
    private static final Intake.Scope DEFAULT = new Intake.Scope(EnumSet.allOf(Intake.Kind.class), List.of());

    private PendingWebAddress() {}

    public record Entry(UUID id, Intake.Scope scope) {
        static Entry create(Intake.Scope scope) { return new Entry(UUID.randomUUID(), scope); }
        public String choice(int index) { return "第 " + (index + 1) + " 个 · " + scope.summary(); }
    }

    record Resolution(Entry target, List<String> addresses) {
        Resolution { addresses = List.copyOf(addresses); }
    }

    record Change(List<Entry> waiting, List<Resolution> resolutions) {
        Change {
            waiting = List.copyOf(waiting);
            resolutions = List.copyOf(resolutions);
        }

        List<String> addresses() {
            return resolutions.stream().flatMap(resolution -> resolution.addresses().stream()).collect(java.util.stream.Collectors.toList());
        }

        List<Entry> apply(List<Entry> previous) {
            var entries = new ArrayList<>(previous);
            resolutions.forEach(resolution -> entries.remove(resolution.target()));
            entries.addAll(waiting);
            return List.copyOf(entries);
        }
    }

    record Reply(String position, String address, boolean cancel) {}

    static Reply reply(String text) {
        var cancel = CANCEL_REPLY.matcher(Intake.normalize(text));
        if (cancel.matches()) return new Reply(cancel.group(1), "", true);
        var match = REPLY.matcher(text.strip());
        return match.matches() ? new Reply(match.group(1), match.group(2), false) : null;
    }

    static Entry target(List<Entry> entries, String position) {
        if (entries.isEmpty()) throw new IllegalArgumentException("当前没有等待填写地址的网页。");
        if (position == null) {
            if (entries.size() != 1) throw new IllegalArgumentException("有多个网页等待填写地址，请说「第几个网页」，或从网页同步状态选择。");
            return entries.get(0);
        }
        int index = Intake.number(Intake.normalize(position)) - 1;
        if (index < 0 || index >= entries.size()) throw new IllegalArgumentException("请核对网页同步状态中的序号。");
        return entries.get(index);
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

    public static List<String> summaries(List<Entry> entries) {
        if (entries.isEmpty()) return List.of();
        var lines = new ArrayList<String>();
        lines.add("网页待填写 HTTPS 地址");
        if (entries.size() == 1) lines.add(entries.get(0).scope().summary());
        else for (int i = 0; i < entries.size(); i++) lines.add(entries.get(i).choice(i));
        return List.copyOf(lines);
    }

    public static String encode(List<Entry> entries) {
        if (entries.isEmpty()) return "";
        try {
            var values = new JSONArray();
            for (var entry : entries) values.put(new JSONObject().put("id", entry.id().toString()).put("scope", ModelRules.scopeObject(entry.scope())));
            return values.toString();
        }
        catch (Exception invalid) { throw new IllegalArgumentException("无法保存待接入的网页范围。", invalid); }
    }

    public static List<Entry> decode(String stored) {
        if (stored.isBlank()) return List.of();
        try {
            if (stored.stripLeading().startsWith("{")) {
                var scope = ModelRules.readScope(new JSONObject(stored));
                return List.of(new Entry(new UUID(0L, 1L), scope));
            }
            var values = new JSONArray(stored);
            var entries = new ArrayList<Entry>();
            var unique = new LinkedHashSet<UUID>();
            for (int i = 0; i < values.length(); i++) {
                var value = values.getJSONObject(i);
                var id = UUID.fromString(value.getString("id"));
                if (unique.add(id)) entries.add(new Entry(id, ModelRules.readScope(value.getJSONObject("scope"))));
            }
            return List.copyOf(entries);
        } catch (Exception invalid) { return List.of(); }
    }

    static IntakeConnections.Setup prepare(Change change, List<Entry> waiting, IntakeConnections.Setup base) {
        var previous = base.connections();
        var rule = base.rule();
        var feeds = base.feeds();
        var addresses = change.addresses();
        if (!addresses.isEmpty()) {
            feeds = FeedReader.addAddresses(feeds, addresses);
            var scoped = new LinkedHashMap<>(rule.webScopes());
            for (var resolution : change.resolutions) {
                for (String address : resolution.addresses) scoped.put(address, resolution.target.scope());
            }
            if (!rule.usesSource(Intake.Source.IMPORT) && base.feeds().stream().allMatch(rule::calendarFeed)) rule = activateFirst(rule);
            rule = rule.withWebScopes(scoped);
        }
        String detail = preview(change, waiting, rule.usesSource(Intake.Source.IMPORT));
        String preview = previous.feedPreview().isEmpty() ? detail : previous.feedPreview() + "\n\n" + detail;
        var connections = new IntakeConnections(previous.notifications(), previous.course(),
                previous.web() || !addresses.isEmpty() && rule.usesSource(Intake.Source.IMPORT), previous.needsFeedAddress(),
                FeedReader.addAddresses(previous.feedAddresses(), addresses), preview, previous.needsCalendarAddress());
        return new IntakeConnections.Setup(rule, feeds, base.pending(), connections);
    }

    private static String preview(Change change, List<Entry> waiting, boolean active) {
        if (change.resolutions.isEmpty()) return "网页待填写 HTTPS 地址\n" + change.waiting.stream()
                .map(entry -> entry.scope().summary()).collect(java.util.stream.Collectors.joining("\n"));
        var lines = new ArrayList<String>();
        for (var resolution : change.resolutions) {
            if (resolution.addresses.isEmpty()) lines.add(CANCEL + " · " + resolution.target.scope().summary());
            else {
                String label = waiting.size() < 2 ? resolution.target.scope().summary() : resolution.target.choice(waiting.indexOf(resolution.target));
                String hosts = resolution.addresses.stream().map(address -> FeedReader.address(address).getHost())
                        .collect(java.util.stream.Collectors.joining("、"));
                lines.add(label + " · " + hosts + (active ? "" : " · 网页汇入已暂停"));
            }
        }
        return String.join("\n", lines);
    }

    private static Intake.Rule activateFirst(Intake.Rule rule) {
        var sources = rule.sources();
        sources.add(Intake.Source.IMPORT);
        return new Intake.Rule(sources, rule.kinds(), rule.reminderHours(), rule.notifyChanges(), rule.keywords(), rule.scopes(), rule.chatGroups(),
                rule.webScopes(), rule.verifiedWebsites(), rule.currentQqCourses(), rule.excludedKeywords(), rule.topicKeywords(),
                rule.chatAdditions(), rule.websiteNames(), rule.courseProviders(), rule.requireAllKeywords());
    }
}
