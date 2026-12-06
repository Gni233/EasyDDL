package app.easyddl.core;

import app.easyddl.core.Intake.Source;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class ChatGroups {
    private static final Pattern CLAUSES = Pattern.compile("[，,。；;\\r\\n]|以及|并且|[和及](?=\\s*(?:QQ|微信))", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTED_TITLE = Pattern.compile("[「『“\"]([^」』”\"\\r\\n]{2,60})[」』”\"]");
    private static final Pattern QQ_TERM = Pattern.compile(
            "(?:(?:本|这|当前)学期(?:的?qq)?的?(?:课程群|上课群|教学群)|(?:课程群|上课群|教学群).{0,16}(?:本|这|当前)学期"
            + "|(?:qq(?:本|这|当前)学期|(?:本|这|当前)学期qq)(?:的)?(?:所有|全部)?作业(?:通知)?)");
    private static final Pattern APPEND = Pattern.compile("^\\s*(?:(?:请|帮我)\\s*)?(?:再|也|另外|另|顺便|还)\\s*(?:帮我\\s*)?(?:收|汇入)|"
            + "^\\s*(?:请\\s*)?(?:(?:并且|并|同时)\\s*)?(?:追加|新增|加上)");
    private static final Pattern STOP = Pattern.compile("(?:(?:请|帮我)\\s*)*(?:停止|暂停|取消|不再)\\s*(?:自动\\s*)?(?:汇入|收录|收集|收)");
    private static final Pattern GROUP = Pattern.compile("^(qq|微信)\\s*(?:群聊|群)\\s*");
    static final Pattern NAMED_GROUP = Pattern.compile("(?:qq|微信)\\s*群(?:聊)?\\s*([「『“\"][^」』”\"]+[」』”\"])", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTAKE_COMMAND = Pattern.compile("^\\s*(?:(?:请|帮我|我想|我希望|以后|今后|后续|顺便|另外|同时)\\s*)*"
            + "(?:(?:只|仅|再|也|还)\\s*)?(?:汇入|接入|同步|收录|收集|跟进|留意|关注|盯着|追加|新增|收(?=\\s*(?:指定|qq|微信)))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUP_TOKEN = Pattern.compile("https?://[^\\s<>「」『』“”\"，。；、！？]+|[「『“\"][^」』”\"\\r\\n]*[」』”\"]"
            + "|(?<platform>(?<![a-z0-9_./-])(?:qq|微信)\\s*群(?:聊(?!天))?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPECIFIC_TARGET = Pattern.compile("(?:指定|具体|特定|这个|那个|某个|该)\\s*$");
    private static final Pattern GENERAL_TARGET = Pattern.compile("(?:所有|全部|每个|各个|任意|不限)\\s*$");
    private static final String INTAKE_TOPIC = "(?:课程作业|作业|课后练习|习题|实验报告|活动报名|报名|资料|会议|例会|日程|公告|排班|工单|审批|通知|消息)";
    private static final String BARE_GROUP_NAME = "(?<name>[\\p{L}\\p{N} +#_.()（）-]{2,60}?)";
    private static final Pattern GROUP_CLAUSE_END = Pattern.compile("[，,、。；;！？!?\\r\\n]|(?:和|与|及|以及|还有|同时)\\s*"
            + "(?=(?:指定\\s*)?(?:qq|微信|国科大在线|学习通|超星|网页|网站|日历))", Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUP_WITH_TOPIC = Pattern.compile(BARE_GROUP_NAME + "\\s*的\\s*(?=" + INTAKE_TOPIC + ")");
    private static final Pattern SPECIFIED_HOMEWORK = Pattern.compile(BARE_GROUP_NAME + "\\s*作业(?:通知)?");
    private static final Pattern GENERAL_GROUP_TOPIC = Pattern.compile("^(?:的|里|中|内|聊天|最近|刚刚|今天|昨天|历史|全体|全部|所有|不限)"
            + "|^(?:(?:新发布|发布|发(?:布|来)?|新的?)\\s*的?\\s*)?" + INTAKE_TOPIC
            + "(?:通知|提醒|消息)?(?=$|\\s|等|(?:和|与|及)\\s*" + INTAKE_TOPIC + ")");
    private static final Pattern GENERAL_GROUP_LABEL = Pattern.compile("(?:(?:里|中|内|里面)?(?:最近|刚刚|今天|昨天|刚|新|最新)?"
            + "(?:发(?:布|来)?|新|最新|所有|全部)?)");
    private static final Pattern UNCLEAR_BARE_NAME = Pattern.compile("(?:以及|还有|或者|另一个|同时|都收|只收|(?<=\\p{L})[和与及或](?=\\p{L}))");
    private static final Pattern UNCLEAR_HOMEWORK_BOUNDARY = Pattern.compile("作业|已提交|新发布|的");

    public record Addition(Source source, List<String> groups, Intake.Scope scope, boolean exclusive, boolean requiresCourseMatch) {
        public Addition(Source source, List<String> groups, Intake.Scope scope) { this(source, groups, scope, false, false); }
        public Addition(Source source, List<String> groups, Intake.Scope scope, boolean exclusive) {
            this(source, groups, scope, exclusive, false);
        }

        public Addition {
            groups = names(groups);
            if (!supports(source) || groups.isEmpty()) throw new IllegalArgumentException("请写明要追加的 QQ 或微信群名。");
            if (exclusive && groups.size() != 1) throw new IllegalArgumentException("专属群聊范围需要一个明确的群名。");
            if (requiresCourseMatch && (source != Source.QQ || !scope.kinds().contains(Intake.Kind.HOMEWORK))) {
                throw new IllegalArgumentException("本学期课程核对只适用于 QQ 作业。");
            }
        }

        String summary() { return scope.summary() + (requiresCourseMatch ? " · 作业按本学期课程核对" : ""); }
    }

    private record FilteredScope(Intake.Scope scope, boolean requiresCourseMatch) {}

    record Filter(Source source, String group, EnumSet<Intake.Kind> kinds, List<String> exclusions, List<String> keywords,
                  boolean requireAllKeywords) {
        Filter {
            group = names(List.of(group)).get(0);
            kinds = kinds.clone();
            exclusions = List.copyOf(exclusions);
            if (keywords != null) keywords = List.copyOf(keywords);
            if (!supports(source) || kinds.isEmpty() || exclusions.isEmpty() && keywords == null) {
                throw new IllegalArgumentException("请写明群聊、类别及关键词或排除词条件。");
            }
        }

        @Override public EnumSet<Intake.Kind> kinds() { return kinds.clone(); }

        EnumSet<Intake.Kind> selected(EnumSet<Intake.Kind> available) {
            var selected = available.clone();
            selected.retainAll(kinds);
            return selected;
        }

        Intake.Rule apply(Intake.Rule current) {
            var routes = current.chatRoutes(source, group);
            var used = routes.stream().filter(route -> !selected(route.kinds()).isEmpty()).collect(Collectors.toList());
            var missing = kinds();
            for (var route : used) missing.removeAll(route.kinds());
            var addedKeywords = keywords == null ? List.<String>of() : keywords;
            if (used.stream().allMatch(this::alreadyMatches)) {
                if (missing.isEmpty()) return current;
                var scope = new Intake.Scope(missing, addedKeywords, exclusions, List.of(), false, requireAllKeywords);
                return current.appendChat(List.of(new Addition(source, List.of(group), scope)));
            }
            var replacements = new LinkedHashSet<FilteredScope>();
            for (var route : used) {
                var excluded = localExclusions(current, route);
                for (var word : exclusions) if (!containsWord(route.excludedKeywords(), word)) excluded.add(word);
                if (excluded.size() > 8) throw new IllegalArgumentException("每个范围最多可保存 8 个排除词。");
                addScope(replacements, route, selected(route.kinds()), keywords == null ? route.keywords() : keywords,
                        List.copyOf(excluded), keywords == null ? route.requireAllKeywords() : requireAllKeywords);
            }
            if (!missing.isEmpty()) replacements.add(new FilteredScope(
                    new Intake.Scope(missing, addedKeywords, exclusions, List.of(), false, requireAllKeywords), false));
            for (var route : routes) {
                var remaining = route.kinds();
                remaining.removeAll(kinds);
                addScope(replacements, route, remaining, route.keywords(), List.copyOf(localExclusions(current, route)), route.requireAllKeywords());
            }

            var additions = new ArrayList<Addition>();
            String target = key(group);
            for (var old : current.chatAdditions()) {
                if (old.source() != source || old.groups().stream().noneMatch(name -> key(name).equals(target))) {
                    additions.add(old);
                    continue;
                }
                var others = old.groups().stream().filter(name -> !key(name).equals(target)).collect(Collectors.toList());
                if (!others.isEmpty()) additions.add(new Addition(source, others, old.scope(), false, old.requiresCourseMatch()));
            }
            boolean first = true;
            for (var scope : replacements) {
                additions.add(new Addition(source, List.of(group), scope.scope(), first, scope.requiresCourseMatch()));
                first = false;
            }
            return current.withChatAdditions(additions);
        }

        private static void addScope(LinkedHashSet<FilteredScope> scopes, Intake.Rule route,
                                     EnumSet<Intake.Kind> kinds, List<String> keywords, List<String> excluded, boolean all) {
            if (route.currentQqCourses() && kinds.remove(Intake.Kind.HOMEWORK)) {
                scopes.add(new FilteredScope(new Intake.Scope(EnumSet.of(Intake.Kind.HOMEWORK), keywords, excluded, List.of(), false, all), true));
            }
            if (!kinds.isEmpty()) scopes.add(new FilteredScope(new Intake.Scope(kinds, keywords, excluded, route.topicKeywords(), false, all), false));
        }

        private static LinkedHashSet<String> localExclusions(Intake.Rule current, Intake.Rule route) {
            var local = new LinkedHashSet<>(route.excludedKeywords());
            local.removeAll(current.excludedKeywords());
            return local;
        }

        private boolean alreadyMatches(Intake.Rule route) {
            return (keywords == null || keywords.equals(route.keywords()) && requireAllKeywords == route.requireAllKeywords())
                    && exclusions.stream().allMatch(word -> containsWord(route.excludedKeywords(), word));
        }

        private static boolean containsWord(List<String> words, String word) {
            String normalized = Intake.normalize(word);
            return words.stream().anyMatch(existing -> Intake.normalize(existing).equals(normalized));
        }

        String mention() { return source.label + "群「" + group + "」"; }

        boolean clearsKeywords() { return keywords != null && keywords.isEmpty(); }

        String summary() {
            return new Intake.Scope(kinds, keywords == null ? List.of() : keywords, exclusions, List.of(), false, requireAllKeywords).summary()
                    + (clearsKeywords() ? " · 不限关键词" : "");
        }
    }

    public record StopTarget(Addition addition, String group) {
        public StopTarget {
            if (!addition.groups().contains(group)) throw new IllegalArgumentException("群名不在这条追加范围内。");
        }

        public String summary() {
            return addition.source().label + "群「" + group + "」 · " + addition.summary();
        }

        @Override public String toString() { return summary(); }

        public Intake.Rule applyTo(Intake.Rule current) {
            var additions = new ArrayList<>(current.chatAdditions());
            int index = additions.indexOf(addition);
            if (index < 0) throw new IllegalArgumentException("这条追加范围已变更，请重新核对。");
            var remaining = new ArrayList<>(addition.groups());
            remaining.remove(group);
            if (remaining.isEmpty()) additions.remove(index);
            else additions.set(index, new Addition(addition.source(), remaining, addition.scope(), false, addition.requiresCourseMatch()));
            return current.withChatAdditions(additions);
        }
    }

    record StopRequest(List<StopTarget> candidates, String details) {
        StopTarget localTarget() {
            var matching = details.isEmpty() ? candidates : candidates.stream().filter(target -> {
                var scope = target.addition().scope();
                var labels = new ArrayList<>(scope.topicKeywords());
                labels.addAll(scope.keywords());
                scope.kinds().forEach(kind -> labels.add(kind.label));
                return labels.stream().anyMatch(word -> details.contains(key(word)));
            }).collect(Collectors.toList());
            if (matching.size() != 1) {
                throw new IllegalArgumentException("无法确定要停止的范围。请写明主题，或从设置选择一条追加范围。");
            }
            return matching.get(0);
        }
    }

    private ChatGroups() {}

    static String intakeTargets(String instruction) {
        if (!INTAKE_COMMAND.matcher(instruction).find()) return instruction;
        var scan = GROUP_TOKEN.matcher(instruction);
        var normalized = new StringBuilder();
        int copied = 0;
        while (scan.find()) {
            if (scan.group("platform") == null || GENERAL_TARGET.matcher(instruction).region(0, scan.start()).find()) continue;
            int nameStart = scan.end();
            while (nameStart < instruction.length() && (instruction.charAt(nameStart) == ' '
                    || instruction.charAt(nameStart) == '\t' || Character.isSpaceChar(instruction.charAt(nameStart)))) nameStart++;
            if (nameStart < instruction.length() && "「『“\"".indexOf(instruction.charAt(nameStart)) >= 0) {
                if (NAMED_GROUP.matcher(instruction).region(scan.start(), instruction.length()).lookingAt()) continue;
                throw groupNameNeeded();
            }
            var selector = SPECIFIC_TARGET.matcher(instruction).region(0, scan.start());
            boolean specific = selector.find();
            var boundary = GROUP_CLAUSE_END.matcher(instruction).region(nameStart, instruction.length());
            int end = boundary.find() ? boundary.start() : instruction.length();
            var clause = instruction.substring(nameStart, end).trim();
            var linked = GROUP_WITH_TOPIC.matcher(clause);
            var homework = SPECIFIED_HOMEWORK.matcher(clause);
            boolean hasLinker = linked.lookingAt();
            String name = hasLinker ? linked.group("name").trim()
                    : specific && nameStart > scan.end() && homework.matches() ? homework.group("name").trim() : "";
            if (GENERAL_GROUP_LABEL.matcher(key(name)).matches()) name = "";
            if (!specific && name.isEmpty() && (clause.isEmpty() || GENERAL_GROUP_TOPIC.matcher(clause).find())) continue;
            if (key(name).length() < 2 || UNCLEAR_BARE_NAME.matcher(name).find()
                    || !hasLinker && UNCLEAR_HOMEWORK_BOUNDARY.matcher(name).find()) throw groupNameNeeded();
            if (specific) normalized.append(instruction, copied, selector.start());
            normalized.append(instruction, specific ? scan.start() : copied, nameStart).append('「').append(name).append('」');
            if (!hasLinker) normalized.append('的');
            copied = nameStart + name.length();
        }
        return copied == 0 ? instruction : normalized.append(instruction, copied, instruction.length()).toString();
    }

    private static IllegalArgumentException groupNameNeeded() {
        return new IllegalArgumentException("请用「」标出完整群名，例如“只汇入 QQ 群「C 语言」的作业”。");
    }

    public static boolean supports(Source source) { return source == Source.QQ || source == Source.WECHAT; }

    static boolean adding(String instruction) {
        String text = FeedReader.withoutLinks(instruction);
        return APPEND.matcher(text).find() && text.contains("群")
                && (Intake.QQ_SOURCE.matcher(Intake.normalize(text)).find() || text.contains("微信"));
    }

    static boolean startsWithGroup(String instruction) {
        return GROUP.matcher(Intake.normalize(instruction)).lookingAt();
    }

    static String withoutGroupNames(String instruction) {
        var groups = NAMED_GROUP.matcher(instruction);
        var text = new StringBuilder(instruction.length());
        int start = 0;
        while (groups.find()) {
            text.append(instruction, start, groups.start(1)).append(' ');
            start = groups.end(1);
        }
        return text.append(instruction, start, instruction.length()).toString();
    }

    static boolean stopping(String instruction) {
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        return STOP.matcher(text).find() && text.contains("群");
    }

    public static List<StopTarget> stopTargets(Intake.Rule rule) {
        return rule.chatAdditions().stream().filter(addition -> !addition.exclusive()).flatMap(addition -> addition.groups().stream()
                .map(group -> new StopTarget(addition, group))).collect(Collectors.toList());
    }

    static StopRequest stopRequest(Intake.Rule rule, String instruction) {
        String text = Intake.normalize(FeedReader.withoutLinks(instruction));
        var command = STOP.matcher(text);
        if (!command.lookingAt()) throw new IllegalArgumentException("请单独说‘停止汇入’，然后写明 QQ 或微信群名。");
        var prefix = GROUP.matcher(text.substring(command.end()).trim());
        if (!prefix.find()) throw new IllegalArgumentException("请在‘停止汇入’后写明 QQ 或微信群名。");
        var source = prefix.group(1).equals("qq") ? Source.QQ : Source.WECHAT;
        String rest = prefix.replaceFirst("").trim().replaceFirst("[。.!！?？]+$", "");
        var available = stopTargets(rule).stream().filter(target -> target.addition().source() == source).collect(Collectors.toList());
        var quoted = QUOTED_TITLE.matcher(rest);
        String name;
        String details;
        if (quoted.lookingAt()) {
            name = key(quoted.group(1));
            details = key(rest.substring(quoted.end()));
        } else {
            String compact = key(rest);
            var names = available.stream().map(target -> key(target.group())).distinct().filter(group ->
                    compact.equals(group) || compact.startsWith(group + "的") || compact.startsWith(group + "里的")
                            || compact.startsWith(group + "中的")).collect(Collectors.toList());
            if (names.size() > 1) throw new IllegalArgumentException("请用引号标出完整群名。");
            name = names.isEmpty() ? "" : names.get(0);
            details = compact.substring(name.length());
        }
        var candidates = available.stream().filter(target -> key(target.group()).equals(name)).collect(Collectors.toList());
        if (candidates.isEmpty()) throw new IllegalArgumentException("这个群没有可停止的追加范围。可以在设置查看已有规则。");
        return new StopRequest(candidates, details.replaceFirst("^(?:里|中)?的", ""));
    }

    public static boolean allowsGroup(Intake.Rule rule, Source source, String group) {
        var names = rule.groups(source);
        return names.isEmpty() || group != null && !group.isBlank()
                && names.stream().anyMatch(name -> key(name).equals(key(group)));
    }

    public static String key(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var compact = new StringBuilder(normalized.length());
        normalized.codePoints().filter(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point) && point != 0x85)
                .forEach(compact::appendCodePoint);
        return compact.toString();
    }

    public static List<String> names(List<String> values) {
        if (values.size() > 8) throw new IllegalArgumentException("每个来源最多指定八个群。");
        var keys = new LinkedHashSet<String>();
        var names = new ArrayList<String>();
        for (String name : values) {
            String value = name.trim();
            if (key(value).length() < 2 || value.length() > 60 || value.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("群聊名称需要 2 至 60 字。");
            }
            if (keys.add(key(value))) names.add(value);
        }
        return Collections.unmodifiableList(names);
    }

    static Map<Source, List<String>> localChanges(String instruction) {
        var changes = new EnumMap<Source, List<String>>(Source.class);
        for (String clause : CLAUSES.split(FeedReader.withoutLinks(instruction))) {
            Source source = sourceOf(clause);
            if (source == null || !clause.contains("群")) continue;
            if (allGroups(source, clause)) {
                changes.put(source, Collections.emptyList());
                continue;
            }
            if (clause.contains("关键词") || clause.contains("专题")) continue;
            var matcher = QUOTED_TITLE.matcher(clause);
            var titles = new ArrayList<>(changes.getOrDefault(source, Collections.emptyList()));
            while (matcher.find()) {
                String before = clause.substring(0, matcher.start()).trim();
                String after = clause.substring(matcher.end()).trim();
                if (before.endsWith("群") || before.endsWith("群聊") || after.startsWith("群") || after.startsWith("课程群")) {
                    titles.add(matcher.group(1));
                }
            }
            if (!titles.isEmpty()) changes.put(source, names(titles));
        }
        return changes;
    }

    static boolean mentioned(Source source, String name, String instruction) {
        for (String clause : CLAUSES.split(FeedReader.withoutLinks(instruction))) {
            Source namedSource = sourceOf(clause);
            if ((namedSource == source || namedSource == null && clause.contains("群")) && key(clause).contains(key(name))) return true;
        }
        return false;
    }

    public static boolean allGroups(Source source, String instruction) {
        for (String clause : CLAUSES.split(FeedReader.withoutLinks(instruction))) {
            String text = key(clause).replace(key(source.label), "");
            if (sourceOf(clause) == source && !text.matches(".*(?:不要|不收|排除).*(?:所有群|全部群).*")
                    && (text.contains("所有群") || text.contains("全部群") || text.contains("不限群"))) return true;
        }
        return false;
    }

    public static boolean currentQqCourses(String instruction) {
        for (String clause : CLAUSES.split(FeedReader.withoutLinks(instruction))) {
            if (sourceOf(clause) != Source.QQ) continue;
            String text = key(clause);
            if (!text.matches(".*(?:不收|不汇入|取消|不要|排除).*") && QQ_TERM.matcher(text).find()) return true;
        }
        return false;
    }

    private static Source sourceOf(String clause) {
        String text = key(QUOTED_TITLE.matcher(clause).replaceAll(" "));
        boolean qq = text.contains("qq");
        boolean wechat = text.contains("微信");
        if (qq == wechat) return null;
        return qq ? Source.QQ : Source.WECHAT;
    }
}
