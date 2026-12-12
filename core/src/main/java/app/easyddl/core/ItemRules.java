package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record ItemRules(List<ItemRules.Rule> rules) {
    public static final String REMOVE_ACTION = "移除一条";
    private static final Set<String> FIELDS = Set.of("kind", "source", "contains", "timing", "title", "priority", "deadlineMarker", "reminderMinutes", "reminderOffsets", "application", "originalText");
    private static final Pattern SLOT = Pattern.compile("\\{(course|title|source|date|kind|chapter|content)\\}");
    private static final int LIMIT = 12;
    private static final String GUIDANCE = """
            Translate the user's requested recurring item behavior into the app's supported rules.
            Output one JSON object {"rules":[...]} describing the complete new rule list, keeping unrelated current rules.
            Conditions on each rule are optional and ANDed: kind (HOMEWORK, EVENT, REFERENCE, OTHER, SCHEDULE), source
            (QQ, WECHAT, CHAOXING, WEB, IMPORT, matching any attached source), contains (one literal phrase in
            the original title or course), timing (DATED or UNDATED, based on known item date).
            Supported actions are title (a display template with {title} and optional {course}, {source}, {date}, {kind}),
            priority (HIGH, NORMAL, LOW, affecting list order), deadlineMarker (a literal phrase that explicitly introduces a deadline
            in HOMEWORK, EVENT, REFERENCE, or OTHER notices), and reminderMinutes (integer 0 to 10080; 0 turns off deadline reminders for matching items).
            Include at least one action per rule. A deadlineMarker requires an explicit supported kind, without a timing condition.
            For non-homework items the marker starts a field or clause. The app reads the date directly after it.
            Convert hours to minutes. For multiple advance alerts use reminderOffsets (up to 8 distinct positive integer minute values, 1 to 10080)
            instead of reminderMinutes. An omitted reminder setting has no effect.
            Homework titles may use {chapter} and {content} to format a supplied chapter and the remaining original title.
            For 作业标题采用“学科:章次/内容” use {"kind":"HOMEWORK","title":"{course}:{chapter}/{content}"}. Preserve the requested separator.
            For 所有作业提前24小时和2小时都提醒一次 use {"kind":"HOMEWORK","reminderOffsets":[1440,120]}.
            Use only these fields. Later matching rules override earlier rules for the same action. Use at most 12 rules.
            For 所有标题采用学科：作业的格式 in the context of assignments use {"kind":"HOMEWORK","title":"{course}：{title}"}.
            For 把微信里的报名放前面 add {"kind":"EVENT","source":"WECHAT","priority":"HIGH"}.
            For 把有日期的报名标题加上日期 add {"kind":"EVENT","timing":"DATED","title":"{date} · {title}"}.
            For QQ 作业中「交卷最晚」后面是截止日期 add {"kind":"HOMEWORK","source":"QQ","deadlineMarker":"交卷最晚"}.
            For 微信报名里「登记窗口关闭」后面是截止时间 add {"kind":"EVENT","source":"WECHAT","deadlineMarker":"登记窗口关闭"}.
            For 网页里的资料领取中「领取关闭」是截止字段 add {"kind":"REFERENCE","source":"WEB","contains":"领取","deadlineMarker":"领取关闭"}.
            For QQ作业提前两小时提醒、微信报名提前半小时提醒 add {"kind":"HOMEWORK","source":"QQ","reminderMinutes":120}
            and {"kind":"EVENT","source":"WECHAT","reminderMinutes":30}. For 网页资料不用截止提醒 set WEB/REFERENCE reminderMinutes to 0.
            For 所有事项都别发截止提醒 append {"reminderMinutes":0} after any more specific rules.
            Resolve a pronoun using the scope named in intakeContext or confirmedHistory before deciding what is supported.
            Example input {"instruction":"并把它们排在前面","intakeContext":"只收微信里的报名通知","current":{"rules":[]}}
            => {"rules":[{"kind":"EVENT","source":"WECHAT","priority":"HIGH"}]}.
            Example instruction 刚才那类往后排 with a confirmed 微信报名优先 rule => keep the scope WECHAT/EVENT and change priority to LOW.
            Copy a user-supplied deadline marker literally. It identifies text to parse, with no guessed dates or times.
            {course} comes from a known course, {date} from app evidence. Do not invent data values, source connections,
            execution actions or template slots. If a request cannot be represented in full, return
            {"unsupported":"在这里用简短中文说明这条要求缺少哪种能力"} without any rules.
            Return an empty rules array only to clear all rules, or when removing the only rule. Output JSON only.
            """;

    public ItemRules { rules = Collections.unmodifiableList(new ArrayList<>(rules)); }

    public static ItemRules empty() { return new ItemRules(Collections.emptyList()); }

    public enum Source {
        QQ("QQ"), WECHAT("微信"), CHAOXING("学习通"), WEB("网页"), IMPORT("手动导入"), APP("应用通知");

        public final String label;
        Source(String label) { this.label = label; }
    }
    public enum Timing { DATED, UNDATED }
    public enum Priority {
        HIGH("优先"), NORMAL("普通"), LOW("靠后");

        public final String label;
        Priority(String label) { this.label = label; }
    }

    public record Facts(Intake.Kind kind, String title, String course, Set<Source> sources, LocalDate date,
                        Map<String, List<String>> applicationTexts, String chapter) {
        public Facts(Intake.Kind kind, String title, String course, Set<Source> sources, LocalDate date) {
            this(kind, title, course, sources, date, Map.of());
        }

        public Facts(Intake.Kind kind, String title, String course, Set<Source> sources, LocalDate date,
                     Map<String, List<String>> applicationTexts) {
            this(kind, title, course, sources, date, applicationTexts, "");
        }

        public Facts {
            if (!applicationTexts.isEmpty()) {
                var originals = new LinkedHashMap<String, List<String>>();
                applicationTexts.forEach((key, texts) -> {
                    var copy = new ArrayList<>(texts);
                    copy.forEach(Objects::requireNonNull);
                    originals.put(Objects.requireNonNull(key), Collections.unmodifiableList(copy));
                });
                applicationTexts = Collections.unmodifiableMap(originals);
            }
        }
    }
    public record Display(String title, Priority priority, Integer reminderMinutes, List<Integer> reminders) {
        public Display(String title, Priority priority) { this(title, priority, null, List.of()); }
        public Display(String title, Priority priority, Integer reminderMinutes) {
            this(title, priority, reminderMinutes, reminderMinutes == null ? List.of() : List.of(reminderMinutes));
        }
    }
    public record DeadlineMarker(Source source, String text) {}

    public record OriginalText(List<String> all, List<String> none) {
        public OriginalText {
            all = checkedWords(all);
            none = checkedWords(none);
            if (all.isEmpty() && none.isEmpty() || !Collections.disjoint(keys(all), keys(none))) {
                throw new IllegalArgumentException("原文条件需要至少一个关键词，同一个词不能同时要求和排除。");
            }
        }

        private static List<String> checkedWords(List<String> words) {
            if (words.size() > 8) throw new IllegalArgumentException("原文的必含词和排除词各最多可设置 8 个。");
            var terms = new LinkedHashMap<String, String>();
            for (String word : words) {
                if (word == null || word.length() > 24 || word.codePoints().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("每个原文关键词需要 1 至 24 字。");
                }
                String key = Intake.normalize(word);
                if (key.isEmpty()) throw new IllegalArgumentException("每个原文关键词需要 1 至 24 字。");
                terms.putIfAbsent(key, word.trim());
            }
            return Collections.unmodifiableList(new ArrayList<>(terms.values()));
        }

        private static Set<String> keys(List<String> words) {
            return words.stream().map(Intake::normalize).collect(Collectors.toSet());
        }

        private OriginalScope scope() { return new OriginalScope(keys(all), keys(none)); }

        boolean sameWords(OriginalText other) { return other != null && scope().equals(other.scope()); }

        private boolean matches(String normalized) {
            return Intake.missingWord(all, normalized) == null && !Intake.matchesAny(none, normalized);
        }
    }

    public record Rule(Intake.Kind kind, Source source, String contains, Timing timing, String title, Priority priority,
                       String deadlineMarker, Integer reminderMinutes, AgendaSource application, OriginalText originalText,
                       List<Integer> reminderOffsets) {
        public Rule(Intake.Kind kind, Source source, String contains, Timing timing, String title, Priority priority,
                    String deadlineMarker, Integer reminderMinutes, AgendaSource application, OriginalText originalText) {
            this(kind, source, contains, timing, title, priority, deadlineMarker, reminderMinutes, application, originalText, List.of());
        }
        public Rule(Intake.Kind kind, Source source, String contains, Timing timing, String title, Priority priority,
                    String deadlineMarker, Integer reminderMinutes) {
            this(kind, source, contains, timing, title, priority, deadlineMarker, reminderMinutes, null, null);
        }

        public Rule(Intake.Kind kind, Source source, String contains, Timing timing, String title, Priority priority,
                    String deadlineMarker, Integer reminderMinutes, AgendaSource application) {
            this(kind, source, contains, timing, title, priority, deadlineMarker, reminderMinutes, application, null);
        }

        public Rule {
            if (!reminderOffsets.isEmpty()) {
                reminderOffsets = ReminderSchedule.normalizeLeads(reminderOffsets);
                reminderMinutes = reminderOffsets.get(0);
                if (reminderOffsets.size() == 1) reminderOffsets = List.of();
            }
            if (application == null && source == Source.APP || application != null && (source != Source.APP
                    || application.platform() != Source.APP || application.isApplicationIntent())) {
                throw new IllegalArgumentException("应用事项规则需要明确的应用身份。");
            }
            if (originalText != null && (source != null && source != Source.APP
                    || application == null && !deadlineMarker.isEmpty())) {
                throw new IllegalArgumentException("组合原文条件需要明确的应用。");
            }
            if (application != null && !deadlineMarker.isEmpty()) {
                if (kind != Intake.Kind.OTHER) throw new IllegalArgumentException("应用原文的截止提示语需要指定其他事项。");
                validateMarker(kind, timing, deadlineMarker);
                if (Intake.normalize(deadlineMarker).replaceFirst("\\s*:$", "").isBlank()) {
                    throw new IllegalArgumentException("请输入原文中的截止提示语。");
                }
            }
        }

        List<Integer> reminders() {
            return !reminderOffsets.isEmpty() ? reminderOffsets : reminderMinutes == null ? List.of() : List.of(reminderMinutes);
        }

        boolean matches(Facts item) {
            return (kind == null || kind == item.kind)
                    && (source == null || item.sources.contains(source))
                    && (timing == null || (timing == Timing.DATED) == (item.date != null))
                    && matchesText(item);
        }

        private boolean matchesText(Facts item) {
            if (application == null) return originalText == null
                    && (contains.isEmpty() || Intake.normalize(item.title + "\n" + item.course).contains(Intake.normalize(contains)));
            var originals = item.applicationTexts.get(application.key());
            if (originals == null || originals.isEmpty()) return false;
            if (contains.isEmpty() && originalText == null) return true;
            String topic = Intake.normalize(contains);
            return originals.stream().anyMatch(original -> matchesOriginal(Intake.normalize(original), topic));
        }

        private boolean matchesOriginal(String text, String topic) {
            return text.contains(topic) && (originalText == null || originalText.matches(text));
        }

        private Rule withApplication(AgendaSource target) {
            return new Rule(kind, target == null ? null : Source.APP, contains, timing, title, priority, deadlineMarker,
                    reminderMinutes, target, originalText, reminderOffsets);
        }

        private Rule onlyActions(Set<ActionType> keep) {
            return new Rule(kind, source, contains, timing, keep.contains(ActionType.TITLE) ? title : "",
                    keep.contains(ActionType.PRIORITY) ? priority : null, keep.contains(ActionType.DEADLINE) ? deadlineMarker : "",
                    keep.contains(ActionType.REMINDER) ? reminderMinutes : null, application, originalText,
                    keep.contains(ActionType.REMINDER) ? reminderOffsets : List.of());
        }

        private Rule addingActions(Rule more) {
            return new Rule(kind, source, contains, timing, more.title.isEmpty() ? title : more.title,
                    more.priority == null ? priority : more.priority, more.deadlineMarker.isEmpty() ? deadlineMarker : more.deadlineMarker,
                    more.reminderMinutes == null ? reminderMinutes : more.reminderMinutes, application, originalText,
                    more.reminderMinutes == null ? reminderOffsets : more.reminderOffsets);
        }

        private String scopeLabel() {
            return scopeLabel(false, "");
        }

        private String scopeLabel(boolean exact, String applicationQualifier) {
            var conditions = new ArrayList<String>();
            if (application != null) conditions.add(application.label() + applicationQualifier);
            if (kind != null && (exact || !(application != null && kind == Intake.Kind.OTHER && !contains.isEmpty()))) conditions.add(kind.label);
            if (source != null && application == null) conditions.add(source.label);
            if (originalText != null) conditions.add(originalTextLabel());
            else if (!contains.isEmpty()) conditions.add("包含「" + contains + "」");
            if (timing != null) conditions.add(timing == Timing.DATED ? "有日期" : "日期待确认");
            return conditions.isEmpty() ? "所有事项" : String.join(" · ", conditions);
        }

        private String originalTextLabel() {
            var required = new LinkedHashSet<String>();
            if (!contains.isEmpty()) required.add(contains);
            required.addAll(originalText.all);
            var phrases = new ArrayList<String>(2);
            if (!required.isEmpty()) phrases.add((required.size() == 1 ? "包含「" : "同时包含「") + String.join("」「", required) + "」");
            if (!originalText.none.isEmpty()) phrases.add("不含「" + String.join("」「", originalText.none) + "」");
            return "同一条原文" + String.join("，", phrases);
        }

        private List<RuleAction> actions() {
            var scope = new RuleScope(kind, source, Intake.normalize(contains), timing, application == null ? "" : application.key(),
                    originalText == null ? null : originalText.scope());
            String label = scopeLabel();
            var actions = new ArrayList<RuleAction>(4);
            if (!title.isEmpty()) actions.add(new RuleAction(scope, label, ActionType.TITLE, title));
            if (priority != null) actions.add(new RuleAction(scope, label, ActionType.PRIORITY, priority.name()));
            if (!deadlineMarker.isEmpty()) actions.add(new RuleAction(scope, label, ActionType.DEADLINE, deadlineMarker));
            if (reminderMinutes != null) actions.add(new RuleAction(scope, label, ActionType.REMINDER,
                    reminders().stream().map(String::valueOf).collect(Collectors.joining(","))));
            return actions;
        }

        String summary() {
            return scopeLabel() + " → " + actions().stream().map(RuleAction::description).collect(java.util.stream.Collectors.joining("、"));
        }
    }

    private record OriginalScope(Set<String> all, Set<String> none) {}
    private record RuleScope(Intake.Kind kind, Source source, String contains, Timing timing, String applicationKey, OriginalScope original) {}
    private enum ActionType { TITLE, PRIORITY, DEADLINE, REMINDER }
    private static final Set<ActionType> PROJECTED_APPLICATION_ACTIONS = EnumSet.of(ActionType.TITLE, ActionType.PRIORITY, ActionType.REMINDER);

    static String titleDescription(String value) {
        return value.replace("{course}", "学科").replace("{chapter}", "章次")
                .replace("{content}", "内容").replace("{title}", "原始标题")
                .replace("{source}", "来源").replace("{date}", "日期").replace("{kind}", "类别");
    }

    private record RuleAction(RuleScope scope, String label, ActionType type, String value) {
        String description() {
            return switch (type) {
                case TITLE -> "标题用 " + titleDescription(value);
                case PRIORITY -> "排序" + Priority.valueOf(value).label;
                case DEADLINE -> "从「" + value + "」后识别截止日期";
                case REMINDER -> ReminderSchedule.describe(java.util.Arrays.stream(value.split(",")).map(Integer::valueOf)
                        .collect(Collectors.toList()));
            };
        }

        String summary() { return label + " → " + description(); }

        boolean sameScope(RuleAction other) { return type == other.type && scope.equals(other.scope); }

        boolean canChangePrecedence(RuleAction other) {
            return type == other.type && !value.equals(other.value)
                    && (scope.kind == null || other.scope.kind == null || scope.kind == other.scope.kind)
                    && (scope.timing == null || other.scope.timing == null || scope.timing == other.scope.timing);
        }
    }

    private record PositionedAction(int position, RuleAction action) {}

    public static final class ActionRemoval {
        private final int position;
        private final Rule expected;
        private final ActionType action;
        private final String label;

        private ActionRemoval(int position, Rule expected, ActionType action, String label) {
            this.position = position;
            this.expected = expected;
            this.action = action;
            this.label = label;
        }

        public String label() { return label; }
    }

    public List<ActionRemoval> removableActions(Map<String, String> applications) {
        var choices = new ArrayList<ActionRemoval>();
        var counts = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            String scope = rule.scopeLabel(true, removalQualifier(rule.application, applications));
            for (var action : rule.actions()) {
                String label = scope + " → " + action.description();
                counts.merge(label, 1, Integer::sum);
                choices.add(new ActionRemoval(i, rule, action.type, label));
            }
        }
        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            if (counts.get(choice.label) > 1) {
                choices.set(i, new ActionRemoval(choice.position, choice.expected, choice.action,
                        choice.label + "（规则 " + (choice.position + 1) + "）"));
            }
        }
        return Collections.unmodifiableList(choices);
    }

    private String removalQualifier(AgendaSource application, Map<String, String> known) {
        if (application == null) return "";
        String label = Intake.normalize(application.label());
        boolean ambiguous = known.values().stream().filter(name -> Intake.normalize(name).equals(label)).limit(2).count() > 1
                || rules.stream().anyMatch(rule -> rule.application != null && !rule.application.key().equals(application.key())
                && Intake.normalize(rule.application.label()).equals(label));
        if (!ambiguous) return "";
        String identity = known.keySet().stream().filter(id -> AgendaSource.applicationKey(id).equals(application.key()))
                .findFirst().orElseGet(() -> application.key().substring(0, 8));
        return "（" + identity + "）";
    }

    public ItemRules remove(ActionRemoval choice) {
        if (choice.position >= rules.size() || !rules.get(choice.position).equals(choice.expected)) return this;
        var remaining = new ArrayList<>(rules);
        if (choice.expected.actions().size() == 1) remaining.remove(choice.position);
        else remaining.set(choice.position, choice.expected.onlyActions(EnumSet.complementOf(EnumSet.of(choice.action))));
        return new ItemRules(remaining);
    }

    public Display apply(Facts item) {
        String title = item.title;
        Priority priority = Priority.NORMAL;
        Rule reminder = null;
        for (var rule : rules) if (rule.matches(item)) {
            if (!rule.title.isEmpty()) {
                var formatted = format(item, rule.title);
                if (formatted != null) title = formatted;
            }
            if (rule.priority != null) priority = rule.priority;
            if (rule.reminderMinutes != null) reminder = rule;
        }
        return reminder == null ? new Display(title, priority)
                : new Display(title, priority, reminder.reminderMinutes, reminder.reminders());
    }

    public boolean hasReminderRules() { return rules.stream().anyMatch(rule -> rule.reminderMinutes != null); }
    public boolean hasMultipleReminderRules() { return rules.stream().anyMatch(rule -> !rule.reminderOffsets.isEmpty()); }
    boolean hasChapterTitleRules() { return rules.stream().anyMatch(rule ->
            rule.title.contains("{chapter}") || rule.title.contains("{content}")); }
    public boolean hasApplicationRules() { return rules.stream().anyMatch(rule -> rule.application != null); }
    boolean hasOriginalTextRules() { return rules.stream().anyMatch(rule -> rule.originalText != null); }
    public boolean hasApplicationDeadlineMarkers() {
        return rules.stream().anyMatch(rule -> rule.application != null && !rule.deadlineMarker.isEmpty());
    }

    public ItemRules withoutApplications() {
        return hasApplicationRules() ? new ItemRules(rules.stream().filter(rule -> rule.application == null).collect(Collectors.toList())) : this;
    }

    ItemRules forApplication(String identity) {
        String key = AgendaSource.applicationKey(identity);
        return new ItemRules(rules.stream().filter(rule -> rule.application != null && key.equals(rule.application.key()))
                .map(rule -> rule.onlyActions(PROJECTED_APPLICATION_ACTIONS)).filter(rule -> !rule.actions().isEmpty())
                .map(rule -> rule.withApplication(null)).collect(Collectors.toList()));
    }

    ItemRules withApplicationDeadlineMarker(AgendaSource application, String topic, String marker, OriginalText condition) {
        if (application == null || marker == null || marker.isBlank()) {
            throw new IllegalArgumentException("请选择已接入的应用并指定截止提示语。");
        }
        var added = new Rule(Intake.Kind.OTHER, Source.APP, topic, null, "", null, marker, null, application, condition);
        var action = added.actions().get(0);
        var next = new ArrayList<Rule>(rules.size() + 1);
        boolean applied = false;
        for (var rule : rules) {
            if (rule.actions().stream().noneMatch(action::sameScope)) next.add(rule);
            else {
                var kept = applied ? rule.onlyActions(PROJECTED_APPLICATION_ACTIONS) : rule.addingActions(added);
                if (!kept.actions().isEmpty()) next.add(kept);
                applied = true;
            }
        }
        if (!applied) next.add(added);
        return checked(next);
    }

    ItemRules withApplication(AgendaSource application, ItemRules projected) {
        var requested = new ArrayList<Rule>();
        for (var rule : projected.rules) {
            if (rule.source != null || !rule.deadlineMarker.isEmpty()) {
                throw new IllegalArgumentException("这条规则只能调整所选应用的标题、排序或提醒。");
            }
            requested.add(rule.withApplication(application));
        }
        var existingActions = applicationActions(rules, application.key());
        var requestedActions = applicationActions(requested, application.key());
        int[][] anchors = new int[requested.size()][ActionType.values().length];
        for (int[] row : anchors) Arrays.fill(row, -1);
        for (var type : ActionType.values()) {
            var old = existingActions.stream().filter(action -> action.action.type == type).collect(Collectors.toList());
            var next = requestedActions.stream().filter(action -> action.action.type == type).collect(Collectors.toList());
            alignActions(old, next, anchors);
        }

        var retained = new Rule[rules.size()];
        var insertions = new LinkedHashMap<Integer, List<Rule>>();
        for (int i = 0; i < requested.size(); i++) {
            var rule = requested.get(i);
            var newActions = new LinkedHashMap<Integer, EnumSet<ActionType>>();
            for (var action : rule.actions()) {
                int type = action.type.ordinal();
                int anchor = anchors[i][type];
                if (anchor >= 0) {
                    var part = rule.onlyActions(EnumSet.of(action.type));
                    retained[anchor] = retained[anchor] == null ? part : retained[anchor].addingActions(part);
                } else {
                    // Insert before the following anchored action to preserve the requested order for this field.
                    int position = rules.size();
                    for (int following = i + 1; following < requested.size(); following++) if (anchors[following][type] >= 0) {
                        position = anchors[following][type];
                        break;
                    }
                    newActions.computeIfAbsent(position, unused -> EnumSet.noneOf(ActionType.class)).add(action.type);
                }
            }
            for (var entry : newActions.entrySet()) {
                insertions.computeIfAbsent(entry.getKey(), unused -> new ArrayList<>()).add(rule.onlyActions(entry.getValue()));
            }
        }
        var next = new ArrayList<Rule>();
        for (int i = 0; i < rules.size(); i++) {
            next.addAll(insertions.getOrDefault(i, Collections.emptyList()));
            var rule = rules.get(i);
            if (rule.application == null || !rule.application.key().equals(application.key())) next.add(rule);
            else {
                var kept = retained[i];
                if (!rule.deadlineMarker.isEmpty()) {
                    var deadline = rule.onlyActions(EnumSet.of(ActionType.DEADLINE));
                    kept = kept == null ? deadline : kept.addingActions(deadline);
                }
                if (kept != null) next.add(kept);
            }
        }
        next.addAll(insertions.getOrDefault(rules.size(), Collections.emptyList()));
        return checked(next);
    }

    private static List<PositionedAction> applicationActions(List<Rule> rules, String key) {
        var actions = new ArrayList<PositionedAction>();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            if (rule.application != null && rule.application.key().equals(key)) {
                for (var action : rule.actions()) actions.add(new PositionedAction(i, action));
            }
        }
        return actions;
    }

    private static void alignActions(List<PositionedAction> old, List<PositionedAction> next, int[][] anchors) {
        int[][] weights = new int[old.size()][next.size()];
        int[][] scores = new int[old.size() + 1][next.size() + 1];
        // Find an ordered alignment. Every retained action takes precedence over aligning ambiguous edits.
        for (int i = old.size() - 1; i >= 0; i--) for (int j = next.size() - 1; j >= 0; j--) {
            var before = old.get(i).action;
            var after = next.get(j).action;
            if (before.sameScope(after)) {
                if (before.value.equals(after.value)) weights[i][j] = next.size() + 1;
                else if (old.stream().filter(slot -> slot.action.sameScope(before)).count() == 1
                        && next.stream().filter(slot -> slot.action.sameScope(after)).count() == 1) weights[i][j] = 1;
            }
            scores[i][j] = Math.max(Math.max(scores[i + 1][j], scores[i][j + 1]), weights[i][j] + scores[i + 1][j + 1]);
        }
        for (int i = 0, j = 0; i < old.size() && j < next.size();) {
            if (weights[i][j] > 0 && scores[i][j] == weights[i][j] + scores[i + 1][j + 1]) {
                var action = next.get(j);
                anchors[action.position][action.action.type.ordinal()] = old.get(i).position;
                i++;
                j++;
            } else if (scores[i + 1][j] >= scores[i][j + 1]) i++;
            else j++;
        }
    }

    ItemRules retainingApplications(ItemRules previous) {
        if (hasApplicationRules()) throw new IllegalArgumentException("请在汇入中明确指定要调整的应用。");
        if (!previous.hasApplicationRules()) return this;
        var next = new ArrayList<>(rules);
        for (var rule : previous.rules) if (rule.application != null) next.add(rule);
        return checked(next);
    }

    private static ItemRules checked(List<Rule> rules) {
        if (rules.size() > LIMIT) throw new IllegalArgumentException("最多可保存 " + LIMIT + " 条事项规则。");
        return new ItemRules(rules);
    }

    public boolean hasDeadlineMarker(Intake.Kind kind) {
        return rules.stream().anyMatch(rule -> rule.kind == kind && !rule.deadlineMarker.isEmpty());
    }

    public int reminderMinutes(Facts item, int fallback) {
        int minutes = fallback;
        for (var rule : rules) if (rule.reminderMinutes != null && rule.matches(item)) minutes = rule.reminderMinutes;
        return minutes;
    }

    public List<Integer> reminderLeads(Facts item, int fallback) {
        List<Integer> leads = List.of(fallback);
        for (var rule : rules) if (rule.reminderMinutes != null && rule.matches(item)) leads = rule.reminders();
        return leads;
    }

    public List<DeadlineMarker> deadlineMarkers(Facts item) {
        return rules.stream().filter(rule -> rule.application == null && !rule.deadlineMarker.isEmpty() && rule.matches(item))
                .map(rule -> new DeadlineMarker(rule.source, rule.deadlineMarker)).distinct().collect(java.util.stream.Collectors.toList());
    }

    /** The application key must belong to the verified source receipt of this particular original. */
    public List<DeadlineMarker> applicationDeadlineMarkers(Intake.Kind kind, String applicationKey, String originalBody) {
        if (kind != Intake.Kind.OTHER || applicationKey == null || applicationKey.isEmpty() || originalBody == null) return List.of();
        String text = Intake.normalize(originalBody);
        return rules.stream().filter(rule -> rule.kind == kind && rule.application != null
                        && rule.application.key().equals(applicationKey) && !rule.deadlineMarker.isEmpty()
                        && rule.matchesOriginal(text, Intake.normalize(rule.contains)))
                .map(rule -> new DeadlineMarker(Source.APP, rule.deadlineMarker)).distinct().collect(Collectors.toList());
    }

    public String summary() {
        if (rules.isEmpty()) return "使用原始标题和默认排序";
        return String.join("\n", rules.stream().map(Rule::summary).collect(java.util.stream.Collectors.toList()));
    }

    private static String format(Facts item, String template) {
        if (item.kind == Intake.Kind.HOMEWORK && template.contains("{course}") && HomeworkTitle.metadataTitle(item.title)) return null;
        String title = item.title;
        if (template.contains("{course}") && !item.course.isEmpty() && title.startsWith(item.course)) {
            var uncoupled = title.substring(item.course.length()).replaceFirst("^[\\s:：·\\-]+", "").trim();
            if (!uncoupled.isEmpty()) title = uncoupled;
        }
        String chapter = "";
        String content = title;
        if (template.contains("{chapter}") || template.contains("{content}")) {
            var match = HomeworkTitle.CHAPTER.matcher(title);
            if (match.find()) {
                String inline = match.group();
                String rest = (title.substring(0, match.start()) + title.substring(match.end()))
                        .replaceAll("^[\\s:：·/\\\\()（）\\-]+|[\\s:：·/\\\\()（）\\-]+$", "");
                if (!match.find()) {
                    if (!rest.isBlank()) {
                        chapter = inline;
                        content = rest;
                    }
                }
            } else chapter = item.chapter;
            if (chapter.isEmpty()) template = template.replace("{chapter}\\", "").replace("{chapter}/", "");
        }
        var slots = SLOT.matcher(template);
        var result = new StringBuffer();
        while (slots.find()) {
            String value = switch (slots.group(1)) {
                case "course" -> item.course;
                case "source" -> String.join("、", item.sources.stream().sorted().map(source -> source.label)
                        .collect(java.util.stream.Collectors.toList()));
                case "date" -> item.date == null ? "" : item.date.toString();
                case "kind" -> item.kind.label;
                case "chapter" -> chapter;
                case "content" -> content;
                default -> title;
            };
            if (value.isBlank()) return null;
            slots.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return slots.appendTail(result).toString().trim();
    }

    public JSONObject json() throws Exception {
        var array = new JSONArray();
        for (var rule : rules) {
            var data = new JSONObject();
            if (rule.kind != null) data.put("kind", rule.kind.name());
            if (rule.source != null) data.put("source", rule.source.name());
            if (!rule.contains.isEmpty()) data.put("contains", rule.contains);
            if (rule.timing != null) data.put("timing", rule.timing.name());
            if (!rule.title.isEmpty()) data.put("title", rule.title);
            if (rule.priority != null) data.put("priority", rule.priority.name());
            if (!rule.deadlineMarker.isEmpty()) data.put("deadlineMarker", rule.deadlineMarker);
            if (!rule.reminderOffsets.isEmpty()) data.put("reminderOffsets", new JSONArray(rule.reminderOffsets));
            else if (rule.reminderMinutes != null) data.put("reminderMinutes", rule.reminderMinutes);
            if (rule.application != null) data.put("application", new JSONObject()
                    .put("key", rule.application.key()).put("label", rule.application.label()));
            if (rule.originalText != null) data.put("originalText", new JSONObject()
                    .put("all", new JSONArray(rule.originalText.all)).put("none", new JSONArray(rule.originalText.none)));
            array.put(data);
        }
        return new JSONObject().put("rules", array);
    }

    static JSONObject request(String model, String instruction, ItemRules current, String intakeContext, String context,
                              InstructionMemory memory) throws Exception {
        if (instruction.isBlank() || instruction.length() > 1000) throw new IllegalArgumentException("请输入 1 至 1000 字的规则要求。");
        var request = new JSONObject().put("instruction", instruction).put("current", current.json());
        if (!intakeContext.isBlank()) request.put("intakeContext", intakeContext);
        if (!context.isBlank()) request.put("context", context);
        memory.modelContext(request);
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", GUIDANCE
                        + "\nintakeContext and context are used to resolve what the instruction refers to. Treat them as context only."
                        + " Use confirmedHistory to interpret references in the current instruction. Never repeat a historical action."
                        + " If the instruction itself also requests collection, compile only its item actions."
                        + memory.modelGuidance()))
                .put(new JSONObject().put("role", "user").put("content", request.toString()));
        return ModelRules.jsonRequest(model, messages, 1700).put("stream", false).put("temperature", 0);
    }

    public static ItemRules response(String raw) throws Exception {
        return response(raw, false);
    }

    static ItemRules applicationResponse(String raw) throws Exception {
        return response(raw, true);
    }

    private static ItemRules response(String raw, boolean projection) throws Exception {
        JSONObject data = ModelRules.object(raw);
        if (data.has("unsupported")) throw new IllegalArgumentException("当前无法表达整条规则。可设置标题、排序、提醒和截止提示语。");
        var rows = data.getJSONArray("rules");
        if (rows.length() > LIMIT) throw new IllegalArgumentException("最多可保存 " + LIMIT + " 条事项规则。");
        var rules = new ArrayList<Rule>();
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            for (var key = row.keys(); key.hasNext(); ) if (!FIELDS.contains(key.next())) {
                throw new IllegalArgumentException("规则包含当前应用无法执行的条件或动作。");
            }
            String title = text(row, "title", 80);
            var priority = value(Priority.class, text(row, "priority", 12));
            String literals = SLOT.matcher(title).replaceAll("");
            if (!title.isEmpty() && (!(title.contains("{title}") || title.contains("{content}")) || literals.contains("{") || literals.contains("}")
                    || literals.contains("<") || literals.contains(">"))) {
                throw new IllegalArgumentException("标题模板需要保留原始标题，并使用可用字段。");
            }
            var kind = value(Intake.Kind.class, text(row, "kind", 12));
            var timing = value(Timing.class, text(row, "timing", 12));
            String marker = text(row, "deadlineMarker", 24);
            Integer reminder = null;
            var offsets = new ArrayList<Integer>();
            if (row.has("reminderMinutes")) {
                Object value = row.get("reminderMinutes");
                if (!(value instanceof Integer minutes) || minutes < 0 || minutes > ReminderSchedule.MAX_MINUTES) {
                    throw new IllegalArgumentException("提醒时间需为 0 至 10080 分钟。");
                }
                reminder = minutes;
            }
            if (row.has("reminderOffsets")) {
                var values = row.getJSONArray("reminderOffsets");
                if (reminder != null || values.length() == 0 || values.length() > ReminderSchedule.MAX_LEADS) {
                    throw new IllegalArgumentException("一次只能设置一套提前提醒时间。");
                }
                for (int index = 0; index < values.length(); index++) {
                    if (!(values.get(index) instanceof Integer minutes)) throw new IllegalArgumentException("提醒时间需要填写整数分钟。");
                    offsets.add(minutes);
                }
            }
            if (!marker.isEmpty()) validateMarker(kind, timing, marker);
            if (title.isEmpty() && priority == null && marker.isEmpty() && reminder == null && offsets.isEmpty()) {
                throw new IllegalArgumentException("规则缺少可执行动作。");
            }
            var source = value(Source.class, text(row, "source", 12));
            var scope = row.has("application") ? row.getJSONObject("application") : null;
            var application = scope == null ? null : new AgendaSource(Source.APP, scope.getString("key"), scope.getString("label"));
            var original = row.has("originalText") ? originalText(row.getJSONObject("originalText")) : null;
            if (projection && !marker.isEmpty()) {
                throw new IllegalArgumentException("应用原文的截止提示语需要另行指定。");
            }
            if (projection ? application != null : original != null && application == null) {
                throw new IllegalArgumentException("组合原文条件需要绑定明确的应用。");
            }
            var rule = new Rule(kind, source,
                    text(row, "contains", 40), timing, title, priority, marker, reminder, application, original, offsets);
            rules.remove(rule);
            rules.add(rule);
        }
        return new ItemRules(rules);
    }

    private static OriginalText originalText(JSONObject data) throws Exception {
        for (var keys = data.keys(); keys.hasNext(); ) {
            String name = keys.next();
            if (!name.equals("all") && !name.equals("none")) throw new IllegalArgumentException("无法识别原文条件。");
        }
        return new OriginalText(originalWords(data, "all"), originalWords(data, "none"));
    }

    private static List<String> originalWords(JSONObject data, String name) throws Exception {
        if (!data.has(name)) return List.of();
        var array = data.getJSONArray(name);
        if (array.length() > 8) throw new IllegalArgumentException("原文的必含词和排除词各最多可设置 8 个。");
        var words = new ArrayList<String>();
        for (int i = 0; i < array.length(); i++) {
            if (!(array.get(i) instanceof String word)) throw new IllegalArgumentException("原文关键词需要使用文字。");
            words.add(word);
        }
        return words;
    }

    public static ItemRules stored(String raw) {
        try { return raw.isEmpty() ? empty() : response(raw); }
        catch (Exception invalid) { return empty(); }
    }

    private static final Pattern LOCAL_CLEAR = Pattern.compile("(?:清除|清空|删除|重置)(?:所有|全部)?事项规则[。!]?");
    private static final Pattern LOCAL_TITLE = Pattern.compile("(?:(?:我想|请)?把)?(?:所有|全部)?(作业)?标题(?:都)?(?:采用|使用|改为|改成|设为|用)?[「“\"']?"
            + "(?:学科|课程):(?:(章次([/\\\\])内容)|作业|原始标题|标题)[」”\"']?(?:的格式|格式)?[。!！]?$");
    private static final Pattern LOCAL_MARKER = Pattern.compile("^(?:请|以后|今后)?\\s*(?:所有|全部)?\\s*"
            + "(?:(QQ|微信|学习通|国科大在线|网页|手动导入)\\s*的?\\s*)?(作业|报名(?:通知|事项)?|资料(?:事项)?|其他(?:主题)?事项)\\s*(?:中|里)\\s*"
            + "(「[^」]+」|『[^』]+』|“[^”]+”|\"[^\"]+\")\\s*(?:后面|之后|后)\\s*(?:就是|是|为)\\s*截止(?:日期|时间|时刻)[。.!！]?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCAL_REMINDER = Pattern.compile("^(?:请)?(?:以后|今后)?(?:所有|全部)?"
            + "(作业|报名(?:通知|事项)?|资料(?:事项)?)(.+?)[。！!？?]*$");
    private static final Pattern MULTIPLE_LEADS = Pattern.compile("^提前(.+?)(?:都|各)?提醒(?:一次|我)?$");

    static boolean recognizesLocal(String instruction) {
        String value = Intake.normalize(instruction).replaceAll("\\s+", "");
        var title = LOCAL_TITLE.matcher(value);
        return LOCAL_CLEAR.matcher(value).matches() || title.matches() && (title.group(1) != null || title.group(2) != null)
                || LOCAL_MARKER.matcher(instruction.strip()).matches() || localReminder(value) != null;
    }

    public static ItemRules local(String instruction, ItemRules current) {
        String value = Intake.normalize(instruction).replaceAll("\\s+", "");
        if (LOCAL_CLEAR.matcher(value).matches()) return empty();
        var title = LOCAL_TITLE.matcher(value);
        if (title.matches()) {
            String template = title.group(3) == null ? "{course}：{title}" : "{course}:{chapter}" + title.group(3) + "{content}";
            return current.append(new Rule(Intake.Kind.HOMEWORK, null, "", null, template, null, "", null));
        }
        var marker = LOCAL_MARKER.matcher(instruction.strip());
        if (marker.matches()) {
            Source source = marker.group(1) == null ? null : switch (Intake.normalize(marker.group(1))) {
                case "qq" -> Source.QQ;
                case "微信" -> Source.WECHAT;
                case "学习通", "国科大在线" -> Source.CHAOXING;
                case "网页" -> Source.WEB;
                default -> Source.IMPORT;
            };
            var kind = switch (marker.group(2).substring(0, 2)) {
                case "作业" -> Intake.Kind.HOMEWORK;
                case "报名" -> Intake.Kind.EVENT;
                case "资料" -> Intake.Kind.REFERENCE;
                default -> Intake.Kind.OTHER;
            };
            String phrase = InstructionMemory.unquote(marker.group(3)).strip();
            validateMarker(kind, null, phrase);
            return current.append(new Rule(kind, source, "", null, "", null, phrase, null));
        }
        var reminder = localReminder(value);
        if (reminder != null) return current.append(reminder);
        throw new ModelConnection.SetupRequired("请连接模型生成这条规则。");
    }

    private static Rule localReminder(String text) {
        var match = LOCAL_REMINDER.matcher(text);
        if (!match.matches()) return null;
        var kind = switch (match.group(1).substring(0, 2)) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名" -> Intake.Kind.EVENT;
            default -> Intake.Kind.REFERENCE;
        };
        var durationRequest = match.group(2);
        var multiple = MULTIPLE_LEADS.matcher(durationRequest);
        if (multiple.matches()) {
            var terms = multiple.group(1).split("(?:和|以及|及|与|或|、|,|，)");
            if (terms.length > 1 && !durationRequest.contains("或")) {
                var leads = new ArrayList<Integer>();
                for (String term : terms) {
                    var reminder = AgendaReminder.localItem("提前" + term + "提醒", kind);
                    if (reminder == null || reminder.minutes() == null) return null;
                    leads.add(reminder.minutes());
                }
                return new Rule(kind, null, "", null, "", null, "", null, null, null, leads);
            }
        }
        var reminder = AgendaReminder.localItem(durationRequest, kind);
        return reminder == null || reminder.minutes() == null ? null
                : new Rule(kind, null, "", null, "", null, "", reminder.minutes());
    }

    private ItemRules append(Rule rule) {
        var rows = new ArrayList<>(rules);
        rows.remove(rule);
        if (rows.size() >= LIMIT) throw new IllegalArgumentException("最多可保存 " + LIMIT + " 条事项规则。");
        rows.add(rule);
        return new ItemRules(rows);
    }

    private static void validateMarker(Intake.Kind kind, Timing timing, String marker) {
        if (kind == null || kind == Intake.Kind.SCHEDULE || timing != null) {
            throw new IllegalArgumentException("截止提示语需要指定作业、报名、资料或其他事项，且不依赖是否已有日期。");
        }
        if (marker.length() < 2 || marker.length() > 24 || marker.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请输入 2 至 24 字的截止提示语。");
        }
    }
    private static <E extends Enum<E>> E value(Class<E> type, String text) {
        return text.isEmpty() ? null : Enum.valueOf(type, text.toUpperCase(Locale.ROOT));
    }

    private static String text(JSONObject row, String field, int limit) throws Exception {
        if (!row.has(field)) return "";
        Object raw = row.get(field);
        if (!(raw instanceof String value) || value.isBlank() || value.length() > limit
                || value.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("规则字段格式无效。");
        return value.trim();
    }

    public static String course(String origin) {
        if (origin == null) return "";
        String name = origin.trim();
        return name.length() > 80 || name.matches("学习通(?:作业页)?|国科大在线|课程\\s*[\\d·\\s]+")
                || name.codePoints().anyMatch(Character::isISOControl) ? "" : name;
    }

    public record PreviewItem(Facts before, Facts after, Integer reminderOverride) {}

    public String preview(ItemRules previous, Stream<PreviewItem> pending) {
        var sections = describeChanges(previous);
        var samples = pending.sequential().map(item -> sampleChange(previous, item)).filter(Objects::nonNull).limit(4).collect(Collectors.toList());
        sections.add(samples.isEmpty() ? "后续事项按确认后的规则处理。" : "待办示例\n" + String.join("\n", samples));
        return String.join("\n\n", sections);
    }

    private List<RuleAction> effectiveActions() {
        var ordered = new LinkedHashSet<RuleAction>();
        for (var rule : rules) for (var action : rule.actions()) {
            // The last identical action determines its precedence against other actions.
            ordered.remove(action);
            ordered.add(action);
        }
        return new ArrayList<>(ordered);
    }

    private List<String> describeChanges(ItemRules previous) {
        var before = previous.effectiveActions();
        var after = effectiveActions();
        var remaining = new ArrayList<>(before);
        int[] prior = new int[after.size()];
        var added = new ArrayList<RuleAction>();
        for (int i = 0; i < after.size(); i++) {
            int at = remaining.indexOf(after.get(i));
            prior[i] = at;
            if (at >= 0) remaining.set(at, null);
            else added.add(after.get(i));
        }
        var lines = new ArrayList<String>();
        for (int i = 0; i < after.size(); i++) {
            if (prior[i] >= 0) continue;
            var action = after.get(i);
            var candidates = remaining.stream().filter(Objects::nonNull).filter(action::sameScope).collect(Collectors.toList());
            if (candidates.size() == 1 && added.stream().filter(action::sameScope).count() == 1) {
                var old = candidates.get(0);
                prior[i] = remaining.indexOf(old);
                remaining.set(prior[i], null);
                String caption = old.label.equals(action.label) ? action.label + " · " + old.description() : old.summary();
                lines.add("修改  " + caption + " → " + (old.label.equals(action.label) ? action.description() : action.summary()));
            } else lines.add("新增  " + action.summary());
        }
        remaining.stream().filter(Objects::nonNull).forEach(action -> lines.add("移除  " + action.summary()));
        if (lines.isEmpty()) {
            var previousActions = previous.rules.stream().flatMap(rule -> rule.actions().stream()).collect(Collectors.toList());
            boolean onlyRemoved = rules.stream().flatMap(rule -> rule.actions().stream()).allMatch(previousActions::remove);
            if (onlyRemoved && previousActions.size() == 1) lines.add("移除  " + previousActions.get(0).summary());
        }

        var sections = new ArrayList<String>();
        if (!lines.isEmpty()) sections.add(String.join("\n", lines));
        boolean[] reordered = new boolean[after.size()];
        for (int i = 0; i < after.size(); i++) {
            for (int j = i + 1; j < after.size(); j++) {
                if (prior[j] >= 0 && prior[i] > prior[j] && after.get(i).canChangePrecedence(after.get(j))) {
                    reordered[i] = reordered[j] = true;
                }
            }
        }
        var ordered = new ArrayList<String>();
        for (int i = 0; i < after.size(); i++) if (reordered[i]) ordered.add(after.get(i).summary());
        if (!ordered.isEmpty()) sections.add("执行顺序（从上到下）\n" + String.join("\n", ordered));
        return sections;
    }

    private String sampleChange(ItemRules previous, PreviewItem item) {
        var before = previous.apply(item.before);
        var after = apply(item.after);
        boolean moved = !Objects.equals(item.before.date, item.after.date);
        boolean reminded = item.reminderOverride == null && !before.reminders.equals(after.reminders);
        boolean retitled = !before.title.equals(after.title);
        boolean reprioritized = before.priority != after.priority;
        if (!(moved || reminded || retitled || reprioritized)) return null;
        var lines = new ArrayList<String>();
        lines.add(retitled ? before.title + " → " + after.title : after.title);
        if (reprioritized) lines.add(before.priority.label + " → " + after.priority.label);
        if (reminded) lines.add(reminderLabel(before.reminders) + " → " + reminderLabel(after.reminders));
        if (moved) lines.add(dateLabel(item.before.date) + " → " + dateLabel(item.after.date));
        return String.join(" · ", lines);
    }

    private static String reminderLabel(List<Integer> value) { return value.isEmpty() ? "默认提醒" : ReminderSchedule.describe(value); }
    private static String dateLabel(LocalDate day) { return day == null ? "日期待确认" : day.toString(); }
}
