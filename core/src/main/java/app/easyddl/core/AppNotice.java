package app.easyddl.core;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Confirmed notification filters for one installed application. */
public final class AppNotice {
    private static final String VERB = "(?:汇入|接入|收集|收录|收)";
    private static final Pattern COMMAND = Pattern.compile("^(?:请\\s*)?(?:(?:帮我|我想|我希望)\\s*)?(?:(?:再|也|同时)\\s*)?" + VERB + "\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern REQUEST = Pattern.compile("^(应用\\s*)?(?:[「『“\"]([^」』”\"]{1,120})[」』”\"]|([^，,；;、。\\r\\n]{1,120}?))\\s*(?:里面的|里的|的)\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern STANDARD_CLAUSE = Pattern.compile("^(?:(?:本|这|当前)学期\\s*(?:的\\s*)?)?(?:qq|微信|学习通|超星|国科大在线|课程平台|网页|网站)\\s*(?:(?:在?里面|里|中|上)?(?:的|有|发来|发布了?)?\\s*)?(?:新(?:的)?\\s*)?(?:作业|课程群|报名|资料|日程|会议|通知).*$|^(?:我的)?日历(?:\\s+.*|[。！!]?)$", Pattern.DOTALL);
    private static final Pattern SEPARATOR = Pattern.compile("「[^」]*」|『[^』]*』|“[^”]*”|\"[^\"]*\"|https://[^\\s,，。;；、！？]+"
            + "|\\s*(?:[，,；;、。\\r\\n]+\\s*(?:(?:以及|还有|另外|并且|然后)\\s*)?|以及|还有|和|并且|并(?=\\s*" + VERB + "))\\s*");
    private static final Pattern NEW_REQUEST = Pattern.compile("^(?:也|再|同时)?" + VERB);
    private static final Pattern FILTER_CLAUSE = Pattern.compile("^(?:只|仅|都|要|去掉|过滤|排除|不要|不收|忽略|去重|筛选|其中|包含|关键词|标题|备注|来自|带有|有|把|给|按|除了|比如|例如|但)");
    private static final Pattern TOPIC = Pattern.compile("^([\\p{IsHan}A-Za-z0-9_-]{2,24}?)(?:通知|提醒)$");
    public static final String NEEDED_SCOPE = "请说明要收录的类别或主题，例如「报名通知」或「审批通知」。";

    private AppNotice() {}

    public record Request(String name, String filters, boolean explicit, String clause, ChatGroups.Filter chatFilter) {
        public Request(String name, String filters, boolean explicit, String clause) {
            this(name, filters, explicit, clause, null);
        }

        public boolean dedicated() {
            if (chatFilter != null) return true;
            if (explicit) return false;
            return (builtIn(name) && !ownApp(name)) || name.matches("网页|网站|日历|我的日历|课程平台")
                    || ChatGroups.startsWithGroup(clause) || STANDARD_CLAUSE.matcher(Intake.normalize(clause)).matches();
        }

        boolean namedChat() {
            return chatFilter != null || dedicated() && ChatGroups.NAMED_GROUP.matcher(clause).lookingAt();
        }
    }

    public record Settings(Map<String, Binding> bindings, Map<String, String> names) {
        public Settings {
            bindings = Map.copyOf(bindings);
            names = Map.copyOf(names);
        }

        public static Settings read(String saved, String names) throws Exception {
            var active = decode(saved);
            return new Settings(active, AppNotice.names(names, active));
        }

        public Settings change(List<Change> changes) {
            var active = apply(bindings, changes);
            if (active == null) return null;
            var history = new LinkedHashMap<>(names);
            for (var change : changes) if (change.after() != null) history.put(change.identity(), change.after().label());
            return new Settings(active, history);
        }
    }

    public record Change(Binding before, Binding after) {
        public Change {
            if (before == null && after == null || before != null && after != null && !before.identity().equals(after.identity())) {
                throw new IllegalArgumentException("应用来源已变化，请重新核对。");
            }
        }

        public String identity() { return after == null ? before.identity() : after.identity(); }

        public String summary() {
            if (after == null) return before.scope().summary();
            return before == null ? after.scope().summary()
                    : "目前 · " + before.scope().summary() + "\n拟用 · " + after.scope().summary();
        }
    }

    public record Draft(String identity, String label, String requirement, Binding before) {
        public Intake.Scope currentScope() {
            return before == null ? new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of()) : before.scope();
        }

        public Intake.Scope local() { return localScope(requirement, currentScope()); }

        public Change confirm(Intake.Scope scope) { return new Change(before, new Binding(identity, label, scope)); }
    }

    public record Combined(InstructionPlan plan, List<Change> apps) {}

    public static Combined combined(List<Request> requests, List<Draft> drafts, InstructionPlan.Snapshot before,
                                    DedicatedModel dedicatedModel, ScopeModel scopeModel) throws Exception {
        String instruction = dedicatedInstruction(requests);
        var groups = requests.stream().map(Request::chatFilter).filter(Objects::nonNull).collect(Collectors.toList());
        var planning = before.implicitIntakeDefaults() && requests.stream().anyMatch(Request::namedChat)
                ? before.withUnconfiguredIntake() : before;
        var plan = instruction.isEmpty() ? null : dedicatedPlan(instruction, planning, dedicatedModel);
        if (!groups.isEmpty()) {
            if (plan == null) plan = new InstructionPlan(planning, null, "", null);
            plan = plan.withChatFilters(groups, requests.stream().map(Request::clause).collect(Collectors.joining("，")));
        }
        if (plan != null && drafts.isEmpty()) plan = plan.retainOtherSources();
        if (plan != null && planning != before) plan = plan.withInitialNamedChatIntake(before);
        return new Combined(plan, preview(drafts, scopeModel));
    }

    public static Combined localCombined(List<Request> requests, InstructionPlan.Snapshot before, List<Draft> drafts) {
        try { return combined(requests, drafts, before, null, null); }
        catch (RuntimeException invalid) { throw invalid; }
        catch (Exception invalid) { throw new IllegalArgumentException("无法生成汇入预览。", invalid); }
    }

    @FunctionalInterface public interface ScopeModel {
        Intake.Scope scope(Draft draft) throws Exception;
    }

    @FunctionalInterface public interface DedicatedModel {
        InstructionPlan plan(String instruction, InstructionPlan.Snapshot before) throws Exception;
    }

    public static InstructionPlan dedicatedPlan(String instruction, InstructionPlan.Snapshot before, DedicatedModel model) throws Exception {
        InstructionPlan plan;
        try { plan = InstructionPlan.local(instruction, before); }
        catch (IllegalArgumentException unresolved) {
            if (model == null) throw unresolved;
            plan = model.plan(instruction, before);
        }
        if (plan.prepare(true) == null || plan.stoppingOnly()) throw new IllegalArgumentException("请明确这次要接入的来源和范围。");
        return plan;
    }

    public static List<Change> preview(List<Draft> drafts, ScopeModel model) throws Exception {
        var changes = new ArrayList<Change>();
        for (var draft : drafts) {
            var local = draft.local();
            if (local == null && model == null) throw new IllegalArgumentException("「" + draft.label() + "」 · " + NEEDED_SCOPE);
            changes.add(draft.confirm(local == null ? model.scope(draft) : local));
        }
        return List.copyOf(changes);
    }

    public static String previewSummary(List<Change> changes) {
        return previewSummary(changes, false);
    }

    public static String previewSummary(List<Change> changes, boolean includeApplicationName) {
        if (changes.size() == 1 && !includeApplicationName) return changes.get(0).summary();
        return changes.stream().map(change -> change.after().label() + "\n" + change.summary())
                .collect(java.util.stream.Collectors.joining("\n\n"));
    }

    public record Binding(String identity, String label, Intake.Scope scope) {
        public Binding {
            if (!validIdentity(identity)
                    || label.isBlank() || label.length() > 120 || label.codePoints().anyMatch(Character::isISOControl) || scope.calendar()) {
                throw new IllegalArgumentException("应用通知范围无效。");
            }
        }

        public String context(String title) { return title.isBlank() ? label : label + " · " + title; }

        public Intake.Rule route(List<String> exclusions) {
            var source = Intake.Source.APP;
            return new Intake.Rule(EnumSet.of(source), scope.kinds(), 24, true, List.of(), Map.of(source, scope), Map.of(),
                    Map.of(), java.util.Set.of(), false, exclusions);
        }

        public Intake.Candidate candidate(String context, String text, long timestamp, ZoneId zone, List<String> exclusions) {
            var result = probe(context, text, timestamp, zone, exclusions);
            return result.included() ? result.candidate() : null;
        }

        public IntakeProbe.Match probe(String context, String text, long timestamp, ZoneId zone, List<String> exclusions) {
            var source = Intake.Source.APP;
            var route = route(exclusions);
            var candidate = Intake.applyTopic(route, source, context, text, timestamp, zone,
                    Intake.parse(source, context, text, timestamp, zone, null));
            if (candidate == null && scope.kinds().contains(Intake.Kind.OTHER) && scope.topicKeywords().isEmpty()) {
                candidate = Intake.parse(source, context, text, timestamp, zone, Intake.Kind.OTHER);
            }
            var checked = IntakeProbe.check(route, source, context, text, candidate);
            if (checked.included() && candidate.kind() == Intake.Kind.HOMEWORK
                    && Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().isBefore(LocalDate.now(zone).minusMonths(4))) {
                return new IntakeProbe.Match(candidate, IntakeProbe.Cause.HOMEWORK_DATE);
            }
            return checked;
        }
    }

    public static String itemRuleExample(Map<String, Binding> bindings) {
        return bindings.values().stream().filter(binding -> hasExampleLabel(binding, bindings))
                .min(java.util.Comparator.comparing(Binding::label).thenComparing(Binding::identity))
                .map(binding -> {
                    String topic = binding.scope().topicKeywords().stream().map(String::strip)
                            .filter(word -> shortExampleTerm(word, 8)).findFirst().map(word -> "「" + word + "」")
                            .orElseGet(() -> binding.scope().kinds().stream().filter(kind -> kind != Intake.Kind.OTHER)
                                    .map(kind -> kind.label).findFirst().orElse("通知"));
                    return "例如：把「" + binding.label().strip() + "」的" + topic + "放前面";
                }).orElse("例如：作业提前两小时提醒");
    }

    private static boolean hasExampleLabel(Binding binding, Map<String, Binding> bindings) {
        String label = binding.label().strip();
        String name = Intake.normalize(label);
        return shortExampleTerm(label, 18) && !builtIn(name) && bindings.values().stream()
                .noneMatch(other -> !other.identity().equals(binding.identity())
                        && (Intake.normalize(other.label()).equals(name) || Intake.normalize(other.identity()).equals(name)));
    }

    private static boolean shortExampleTerm(String value, int limit) {
        return !value.isBlank() && value.codePointCount(0, value.length()) <= limit
                && !value.contains("「") && !value.contains("」") && value.codePoints().noneMatch(Character::isISOControl);
    }

    public static boolean validIdentity(String identity) {
        return !identity.isBlank() && identity.length() <= 512 && identity.codePoints().noneMatch(Character::isISOControl);
    }

    public static String original(String title, String body) {
        return title.isBlank() || title.equals(body) ? body : title + "\n" + body;
    }

    public static Request request(String spoken) {
        var command = COMMAND.matcher(ChatGroups.intakeTargets(spoken.strip()));
        return command.matches() ? sourceClause(command.group(1).strip()) : null;
    }

    private static Request sourceClause(String text) {
        var match = REQUEST.matcher(text);
        if (!match.matches()) {
            if (ChatGroups.startsWithGroup(text) || STANDARD_CLAUSE.matcher(Intake.normalize(text)).matches()) return new Request("", "", false, text);
            return null;
        }
        String name = (match.group(2) == null ? match.group(3) : match.group(2)).strip();
        return new Request(name, match.group(4).strip(), match.group(1) != null, text);
    }

    public static List<Request> requests(String spoken) {
        String text = ChatGroups.intakeTargets(spoken.strip());
        Request whole = request(text);
        if (!COMMAND.matcher(text).matches()) return List.of();
        var result = new ArrayList<Request>();
        var separators = SEPARATOR.matcher(text);
        int start = 0;
        while (separators.find()) {
            if ("「『“\"".indexOf(separators.group().charAt(0)) >= 0 || separators.group().startsWith("https://")) continue;
            int next = separators.end();
            var previous = clause(text.substring(start, separators.start()), start == 0);
            var following = clause(text.substring(next), false);
            if (previous == null || following == null) continue;
            result.add(previous);
            start = next;
        }
        if (start == 0) return whole == null ? List.of() : List.of(whole);
        result.add(clause(text.substring(start), false));
        return List.copyOf(result);
    }

    private static Request clause(String phrase, boolean first) {
        String text = phrase.strip();
        if (first) return request(text);
        if (NEW_REQUEST.matcher(text).find()) return request(text);
        if (FILTER_CLAUSE.matcher(text).find()) return null;
        return sourceClause(text);
    }

    public static String dedicatedInstruction(List<Request> requests) {
        var parts = new ArrayList<String>();
        for (var request : requests) {
            if (!request.dedicated() || request.chatFilter() != null) continue;
            var clause = request.clause();
            var alias = switch (Intake.normalize(request.name())) {
                case "tim" -> "QQ";
                case "wechat", "weixin" -> "微信";
                default -> "";
            };
            if (!alias.isEmpty()) clause = alias + "的" + request.filters();
            parts.add((ChatGroups.startsWithGroup(clause) ? "再收 " : "汇入 ") + clause);
        }
        return String.join("，", parts);
    }

    public static boolean builtIn(String name) {
        return ownApp(name) || Intake.normalize(name).matches("qq|tim|微信|wechat|weixin|超星学习通|学习通|国科大在线|超星");
    }

    private static boolean ownApp(String name) {
        return Intake.normalize(name).matches("easyddl|轻松汇");
    }

    public static Map<String, Binding> apply(Map<String, Binding> current, List<Change> changes) {
        var updated = new LinkedHashMap<>(current);
        var confirmed = new java.util.HashSet<String>();
        for (var change : changes) {
            if (!confirmed.add(change.identity()) || !Objects.equals(current.get(change.identity()), change.before())) return null;
            if (change.after() == null) updated.remove(change.identity());
            else updated.put(change.identity(), change.after());
        }
        return updated;
    }

    public static Intake.Scope localScope(String requirement, Intake.Scope existing) {
        String text = Intake.normalize(requirement).replaceFirst("[。！!]+$", "").strip();
        int rest = text.indexOf(';');
        if (rest > 0) {
            var first = localScope(text.substring(0, rest), existing);
            return first == null ? null : ScopeAdjustment.localScope(Intake.Rule.defaults(), first, text.substring(rest + 1));
        }
        if (text.matches("全部通知|所有通知")) {
            return new Intake.Scope(EnumSet.allOf(Intake.Kind.class), List.of(), existing.excludedKeywords());
        }
        String subject = text.replaceFirst("^(?:所有|全部)", "").replaceFirst("(?:通知|提醒)$", "");
        var selection = switch (subject) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名", "活动报名" -> Intake.Kind.EVENT;
            case "资料" -> Intake.Kind.REFERENCE;
            case "会议", "日程" -> Intake.Kind.SCHEDULE;
            default -> null;
        };
        if (selection != null) return new Intake.Scope(EnumSet.of(selection), List.of(), existing.excludedKeywords());
        var edited = ScopeAdjustment.localScope(Intake.Rule.defaults(), existing, text);
        if (edited != null) return edited;
        var topic = TOPIC.matcher(text);
        if (topic.matches() && !text.matches(".*(?:的|来自|只收|仅收|不要|以及|或者|转发|发给|发送|回复|删除|替我|提交|授权|登录|屏蔽|排除).*")) {
            return new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of(), existing.excludedKeywords(), List.of(topic.group(1)));
        }
        String local = ApplicationIntake.localFilter(text);
        return local == null || Intake.normalize(local).equals(text) ? null : localScope(local, existing);
    }

    public static Intake.Scope modelScope(String model, String requirement, Intake.Scope existing, InstructionMemory memory,
                                          InstructionPlan.Complete complete) throws Exception {
        var request = ModelRules.sourceScopeRequest(model, requirement, existing, memory);
        var scope = ModelRules.sourceScopeEdit(complete.run(request), existing, requirement, Intake.Source.APP);
        if (scope.kinds().contains(Intake.Kind.OTHER) && scope.keywords().isEmpty() && scope.topicKeywords().isEmpty()
                && !Intake.normalize(requirement).matches(".*(?:全部通知|所有通知|不限关键词).*")) {
            throw new IllegalArgumentException("请给出要收录的主题或关键词。");
        }
        return scope;
    }

    public static Map<String, Binding> decode(String saved) throws Exception {
        if (saved.isEmpty()) return Map.of();
        var json = new JSONObject(saved);
        var bindings = new LinkedHashMap<String, Binding>();
        for (var names = json.keys(); names.hasNext(); ) {
            String name = names.next();
            var source = json.getJSONObject(name);
            bindings.put(name, new Binding(name, source.getString("label"), ModelRules.readScope(source.getJSONObject("scope"))));
        }
        return Map.copyOf(bindings);
    }

    public static String encode(Map<String, Binding> saved) throws Exception {
        var json = new JSONObject();
        for (var binding : saved.values()) json.put(binding.identity(), new JSONObject().put("label", binding.label())
                .put("scope", ModelRules.scopeObject(binding.scope())));
        return json.toString();
    }

    public static Map<String, String> names(String stored, Map<String, Binding> active) {
        var known = new LinkedHashMap<String, String>();
        if (!stored.isEmpty()) try {
            var json = new JSONObject(stored);
            for (var keys = json.keys(); keys.hasNext(); ) {
                var key = keys.next();
                var label = json.optString(key, "");
                if (validIdentity(key) && !label.isBlank() && label.length() <= 120 && label.codePoints().noneMatch(Character::isISOControl)) {
                    known.put(key, label);
                }
            }
        } catch (org.json.JSONException unreadable) { /* Active bindings remain sufficient for current sources. */ }
        active.forEach((identity, binding) -> known.put(identity, binding.label()));
        return Map.copyOf(known);
    }
}
