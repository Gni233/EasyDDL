package app.easyddl.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

public record ScopeAdjustment(Target target, Intake.Scope after) {
    public static final String EDIT = "汇入 · 调整范围";
    public static final String EXAMPLE = "例如：不限关键词，或也收报名";
    public static final String LOCAL_HELP = "本地支持「不限关键词」「关键词改为电路」「去掉排除词‘推广’」或「也收报名」。";
    public static final String CHECK = "这条原文";
    private static final Pattern PREFIX = Pattern.compile("^(?:请\\s*)?(?:把|将)?\\s*(?:(?:这个群|本群|这个网页|这个来源|此来源)(?:的)?\\s*)?");
    private static final Pattern CATEGORY = Pattern.compile("^(只收|仅收|也收|再收|同时收)\\s*(.+)$");
    private static final Pattern KEYWORDS = Pattern.compile("^(?:(添加|加上|增加)\\s*关键词|关键词(?:改为|设为|设成|加上|添加|是|[:：]))\\s*(.+)$");
    private static final Pattern REMOVE_WORD = Pattern.compile("^(?:去掉|移除|删除|取消)\\s*排除词\\s*(.+)$");
    private static final Pattern ADD_EXCLUSION = Pattern.compile("^(?:新增|添加|加上|增加)\\s*排除词\\s*(.+)$");

    public record Target(Intake.Source source, String group, String address, List<Intake.Scope> routes, int index, String label,
                         boolean active) {
        public Target { routes = List.copyOf(routes); }
        public Intake.Scope current() { return routes.get(index); }
        public String choice() { return label + " · " + current().summary(); }

        public static List<Target> forSample(IntakeProbe.Sample sample, IntakeProbe.Match result, InstructionPlan.Snapshot before) {
            var rule = before.intake();
            var source = sample.source().intake;
            var current = rule.forSource(source);
            var fallbackKind = result != null && result.candidate() != null ? result.candidate().kind()
                    : source == Intake.Source.CHAOXING ? Intake.Kind.HOMEWORK : Intake.Kind.OTHER;
            Intake.Scope defaultScope = current.kinds().isEmpty() ? new Intake.Scope(EnumSet.of(fallbackKind), List.of())
                    : localScope(rule, current);
            if (sample.source().chat() && !sample.origin().isEmpty() && !(source == Intake.Source.QQ && rule.usesAutomaticQqCourses())) {
                String group = ChatGroups.names(List.of(sample.origin())).get(0);
                var scopes = rule.chatRoutes(source, group).stream().filter(route -> !route.kinds().isEmpty())
                        .map(route -> localScope(rule, route)).distinct().collect(java.util.stream.Collectors.toList());
                boolean active = !scopes.isEmpty();
                if (!active) scopes = List.of(defaultScope);
                var targets = new ArrayList<Target>();
                for (int index = 0; index < scopes.size(); index++) {
                    targets.add(new Target(source, group, "", scopes, index, source.label + "群「" + group + "」", active));
                }
                return List.copyOf(targets);
            }
            if (sample.source() == IntakeProbe.Source.WEB) {
                String address = sample.origin().startsWith("https://") ? FeedReader.address(sample.origin()).toString()
                        : before.feeds().size() == 1 ? before.feeds().get(0) : "";
                if (!address.isEmpty()) {
                    if (!before.feeds().contains(address)) throw new IllegalArgumentException("请先接入这个网页源，再调整它的范围。");
                    if (rule.calendarFeed(address)) throw new IllegalArgumentException("这个来源按日历汇入，请从网页与日历管理对应来源。");
                    var scope = rule.webScopes().getOrDefault(address, defaultScope);
                    return List.of(new Target(source, "", address, List.of(scope), 0, "网页 · " + FeedChecks.label(address), true));
                }
            }
            String name = source == Intake.Source.IMPORT ? "网页默认范围" : sample.source().label + "默认范围";
            if (source == Intake.Source.QQ && rule.usesAutomaticQqCourses()) name += "（作业沿用本学期课程群核对）";
            return List.of(new Target(source, "", "", List.of(defaultScope), 0, name, !current.kinds().isEmpty()));
        }

        private static Intake.Scope localScope(Intake.Rule full, Intake.Rule route) {
            var exclusions = route.excludedKeywords().stream().filter(word -> !full.excludedKeywords().contains(word))
                    .collect(java.util.stream.Collectors.toList());
            return new Intake.Scope(route.kinds(), route.keywords(), exclusions, route.topicKeywords(), false, route.requireAllKeywords());
        }
    }

    public String preview() {
        return target.label + "\n目前 · " + target.current().summary() + "\n拟用 · " + after.summary();
    }

    public String samplePreview(IntakeProbe.Report current, IntakeProbe.Report proposed) {
        return CHECK + "\n目前 · " + current.match().explanation() + "\n拟用 · " + proposed.match().explanation()
                + (proposed.notes().isEmpty() ? "" : "\n" + String.join("\n", proposed.notes()));
    }

    public static String suggestion(IntakeProbe.Match match, Target target) {
        if (match == null) return "";
        if (match.cause() == IntakeProbe.Cause.KIND && match.candidate() != null) return "也收" + match.candidate().kind().label;
        if (match.cause() == IntakeProbe.Cause.EXCLUDED_WORD && target.current().excludedKeywords().contains(match.word())) {
            return "去掉排除词「" + match.word() + "」";
        }
        return "";
    }

    public static InstructionPlan local(InstructionPlan.Snapshot before, Target target, String raw) {
        String requirement = instruction(raw);
        var after = localScope(before.intake(), target.current(), requirement);
        return after == null ? null : create(before, target, after, requirement);
    }

    static Intake.Scope localScope(Intake.Rule current, Intake.Scope scope, String requirement) {
        var kinds = scope.kinds();
        var keywords = scope.keywords();
        boolean all = scope.requireAllKeywords();
        var excluded = new ArrayList<>(scope.excludedKeywords());
        for (String clause : requirement.split("[；;\\n]+")) {
            String plain = PREFIX.matcher(Intake.normalize(clause)).replaceFirst("").replaceFirst("[。！!]+$", "").strip();
            if (plain.isEmpty()) continue;
            if (clearsKeywords(plain)) {
                keywords = List.of();
                all = false;
                continue;
            }
            var together = ApplicationIntake.allKeywords(plain);
            if (together != null) {
                keywords = together;
                all = true;
                continue;
            }
            var category = CATEGORY.matcher(plain);
            var word = KEYWORDS.matcher(plain);
            var remove = REMOVE_WORD.matcher(plain);
            var exclusion = ADD_EXCLUSION.matcher(plain);
            if (category.matches()) {
                var picked = categories(category.group(2));
                if (picked == null) return null;
                if (category.group(1).equals("只收") || category.group(1).equals("仅收")) kinds = picked;
                else kinds.addAll(picked);
            } else if (word.matches()) {
                String terms = word.group(2);
                var next = terms.contains("或") ? ApplicationIntake.anyKeywords(terms) : words(terms);
                if (word.group(1) != null || plain.startsWith("关键词加上") || plain.startsWith("关键词添加")) {
                    var joined = new ArrayList<>(keywords);
                    joined.addAll(next);
                    keywords = validatedWords(joined);
                } else {
                    keywords = next;
                    all = false;
                }
            } else if (remove.matches()) {
                var selected = words(remove.group(1)).stream().map(Intake::normalize).collect(java.util.stream.Collectors.toSet());
                if (current.excludedKeywords().stream().map(Intake::normalize).anyMatch(selected::contains)) {
                    throw new IllegalArgumentException("这个排除词适用于所有来源，可从通用汇入规则调整。");
                }
                excluded.removeIf(value -> selected.contains(Intake.normalize(value)));
            } else if (exclusion.matches()) {
                excluded.addAll(words(exclusion.group(1)));
                excluded = new ArrayList<>(validatedWords(excluded));
            } else if (plain.matches("清空排除词|清除排除词")) excluded.clear();
            else return null;
        }
        return new Intake.Scope(kinds, keywords, excluded, scope.topicKeywords(), scope.calendar(), all);
    }

    static boolean clearsKeywords(String clause) {
        return clause.matches("不限关键词|不限制关键词|取消关键词限制|清除关键词|关键词不限");
    }

    public static InstructionPlan model(String name, InstructionPlan.Snapshot before, Target target, String raw,
                                        InstructionPlan.Complete complete) throws Exception {
        String requirement = instruction(raw);
        String response = complete.run(ModelRules.sourceScopeRequest(name, requirement, target.current(), before.memory()));
        return create(before, target, ModelRules.sourceScopeEdit(response, target.current(), requirement, target.source), requirement);
    }

    private static InstructionPlan create(InstructionPlan.Snapshot before, Target target, Intake.Scope after, String requirement) {
        var change = new ScopeAdjustment(target, after);
        var setup = change.prepare(before);
        if (target.active && target.current().equals(after) || setup.rule().equals(before.intake())) {
            throw new IllegalArgumentException("这个范围已使用这些规则。");
        }
        return InstructionPlan.adjustScope(before, change, requirement);
    }

    IntakeConnections.Setup prepare(InstructionPlan.Snapshot before) {
        var current = before.intake();
        Intake.Rule updated;
        if (!target.group.isEmpty()) updated = group(current);
        else if (!target.address.isEmpty()) {
            if (after.kinds().equals(EnumSet.of(Intake.Kind.SCHEDULE))) {
                throw new IllegalArgumentException("仅日程的地址用于日历接入。要连接日历，请在汇入中附上日历地址。");
            }
            var scopes = new LinkedHashMap<>(current.webScopes());
            scopes.put(target.address, after);
            updated = current.withWebScopes(scopes);
        } else updated = source(current);
        boolean enableNotifications = target.source != Intake.Source.IMPORT && !current.usesSource(target.source) && updated.usesSource(target.source);
        var course = target.source == Intake.Source.CHAOXING && !current.forSource(target.source).kinds().contains(Intake.Kind.HOMEWORK)
                && updated.forSource(target.source).kinds().contains(Intake.Kind.HOMEWORK) ? IntakeConnections.Course.CHOOSE : IntakeConnections.Course.NONE;
        boolean web = target.source == Intake.Source.IMPORT && updated.sources().contains(Intake.Source.IMPORT);
        var connections = new IntakeConnections(enableNotifications, course, web, web && before.feeds().isEmpty(), List.of(), "");
        return new IntakeConnections.Setup(updated, before.feeds(), before.pending(), connections);
    }

    private Intake.Rule group(Intake.Rule current) {
        var additions = new ArrayList<>(current.chatAdditions());
        String group = ChatGroups.key(target.group);
        additions.removeIf(old -> old.source() == target.source && old.groups().size() == 1
                && ChatGroups.key(old.groups().get(0)).equals(group));
        var scopes = new ArrayList<>(target.routes);
        scopes.set(target.index, after);
        int index = 0;
        for (var scope : new java.util.LinkedHashSet<>(scopes)) {
            additions.add(new ChatGroups.Addition(target.source, List.of(target.group), scope, index++ == 0 && target.active));
        }
        return current.withChatAdditions(additions);
    }

    private Intake.Rule source(Intake.Rule current) {
        var sources = current.sources();
        var kinds = current.kinds();
        var scopes = new EnumMap<Intake.Source, Intake.Scope>(Intake.Source.class);
        scopes.putAll(current.scopes());
        if (!kinds.containsAll(after.kinds()) && !kinds.isEmpty()) for (var source : sources) {
            if (source != target.source) scopes.putIfAbsent(source, new Intake.Scope(kinds, current.keywords(), List.of(), current.topicKeywords(),
                    false, current.requireAllKeywords()));
        }
        sources.add(target.source);
        kinds.addAll(after.kinds());
        scopes.put(target.source, after);
        return new Intake.Rule(sources, kinds, current.reminderHours(), current.notifyChanges(), current.keywords(),
                scopes, current.chatGroups(), current.webScopes(), current.verifiedWebsites(), current.currentQqCourses(),
                current.excludedKeywords(), current.topicKeywords(), current.chatAdditions(), current.websiteNames(), current.courseProviders(),
                current.requireAllKeywords());
    }

    List<String> websiteMemory() { return target.address.isEmpty() ? List.of() : List.of(RememberedWebsite.id(target.address)); }

    List<String> groupMemory(Intake.Rule applied) {
        return target.group.isEmpty() ? List.of() : RememberedGroup.identities(applied, target.source, target.group, after);
    }

    private static String instruction(String raw) {
        var text = raw.strip();
        if (text.isEmpty() || text.length() > 500) throw new IllegalArgumentException("请输入 1 至 500 字的范围调整要求。");
        return text;
    }

    private static EnumSet<Intake.Kind> categories(String value) {
        var kinds = EnumSet.noneOf(Intake.Kind.class);
        for (String name : value.split("[、，,及和\\s]+")) {
            var kind = switch (name) {
                case "作业" -> Intake.Kind.HOMEWORK;
                case "报名", "活动" -> Intake.Kind.EVENT;
                case "资料" -> Intake.Kind.REFERENCE;
                case "日程" -> Intake.Kind.SCHEDULE;
                case "其他", "其他主题" -> Intake.Kind.OTHER;
                default -> null;
            };
            if (kind == null) return null;
            kinds.add(kind);
        }
        return kinds;
    }

    private static List<String> words(String value) {
        var parsed = new ArrayList<String>();
        for (String word : value.split("[、，,]+")) {
            String clean = word.strip().replaceFirst("^[「『“”'‘’\"]", "").replaceFirst("[」』“”'‘’\"]$", "").strip();
            if (!clean.isEmpty()) parsed.add(clean);
        }
        if (parsed.isEmpty()) throw new IllegalArgumentException("请写明关键词。");
        return validatedWords(parsed);
    }

    private static List<String> validatedWords(List<String> values) {
        var unique = new LinkedHashMap<String, String>();
        for (var word : values) {
            if (word.length() > 30 || word.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("关键词格式无效。");
            unique.putIfAbsent(Intake.normalize(word), word);
        }
        if (unique.size() > 8) throw new IllegalArgumentException("每个范围最多可保存 8 个关键词。");
        return List.copyOf(unique.values());
    }
}
