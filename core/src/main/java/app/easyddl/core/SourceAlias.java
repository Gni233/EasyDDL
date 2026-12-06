package app.easyddl.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

record SourceAlias(String alias, Intake.Source source, String name) {
    static final String TYPE = "qq\\s*群(?:聊)?|微信\\s*群(?:聊)?|网页源?|网站|栏目";
    private static final int IGNORE_CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern NOTE = Pattern.compile("^(?:我说的\\s*)?(.{1,42}?)\\s*(?:就是|是|指的是|指)\\s*(" + TYPE
            + ")\\s*(.{1,122}?)(?:的(?:简称|别名))?[。.!！]?$", IGNORE_CASE);
    private static final Pattern REVERSE = Pattern.compile("^(" + TYPE + ")\\s*(.{1,122}?)\\s*(?:的(?:简称|别名)(?:是|为)?|简称|别名叫|以后叫)"
            + "\\s*(.{1,42}?)[。.!！]?$", IGNORE_CASE);
    private static final Set<String> RESERVED = Set.of("qq", "微信", "学习通", "国科大在线", "网页", "网站", "所有来源", "作业", "报名", "资料", "日程");
    private static final String FILTER = "(?:(?:只|仅|也|再|同时|不再|别|不要)?(?:收(?!到|齐)|汇入)|(?:只|仅)要|"
            + "关键词|不限关键词|不限制关键词|清除关键词|去掉(?:关键词|排除词)|(?:新增|添加|增加|加上)(?:关键词|排除词)|排除|屏蔽)";
    private static final Pattern CONTINUATION = Pattern.compile("^\\s*(?:并且|并|同时|另外)?\\s*(?:关键词|不限关键词|不限制关键词|取消关键词限制|"
            + "清除关键词|(?:新增|添加|增加|加上)(?:关键词|排除词)|(?:去掉|移除|删除|清空|清除)排除词|排除|屏蔽|包含)");
    private static final String QUERY_PREFIX = "(?:(?:请|帮我|我想|查一下|查一查|查查|查看|看看|列出|给我看|"
            + "今天|昨天|明天|本周|这周|下周|最近(?:[七7]天)?|还有哪些|有哪些|还有什么|有什么)\\s*)*";
    private static final String QUERY_REST = "(?:有|还有|还剩|哪些|什么|发生了|今天|昨天|明天|这周|本周|下周|最近|"
            + "未来|过去|待办|待处理|已|还没|未|所有|全部|作业|报名|资料|日程|事项|新收录|刚收录|过期|逾期|截止|"
            + "标题|包含|[？?。！!]|$)";
    private static final String QUERY_SUFFIX = "(?:这边|那边|里面|里的|里|的)?\\s*(?=" + QUERY_REST + ")";
    private static final String PAIR_LEAD = "(?:(?:请(?:帮我)?|帮我|我想|查一下|查一查|查查|查看|看看|再看|列出|给我看|"
            + "还有哪些|有哪些|还有什么|有什么|有多少|" + AgendaQuery.PERIOD_WORDS + "|"
            + AgendaQuery.STATUS_WORDS + ")\\s*(?:的\\s*)?)*";
    private static final Pattern PAIR_JOIN = Pattern.compile("以及|、|和|与|[，,；;]");
    private static final Pattern QUOTED = Pattern.compile("「[^」]*」|『[^』]*』|“[^”]*”|\"[^\"]*\"|‘[^’]*’");
    private static final Pattern PLATFORM = pairHead("qq|微信|学习通|国科大在线|网页|手动导入");
    private static final Pattern FOLLOW_UP = Pattern.compile("^(?:(只看|再看|那就|那么|那)\\s*)?(.+?)(呢)?[？?。！!]*$");

    record Edit(SourceAlias binding, int start, int end, List<String> filters) {
        boolean covers(int index) { return start <= index && index < end; }
        String localText() { return String.join("；", filters); }
        String modelText() { return String.join("，", filters); }
    }

    record Search(AgendaSource target, String filters) {}
    record QueryPart(String filters, ItemRules.Source platform, AgendaSource target) {}
    private record QueryAlias(Pattern pattern, SourceAlias alias, AgendaSource application) {}
    private record QueryHead(String prefix, int end, String name, ItemRules.Source platform, QueryAlias binding, String ambiguity) {
        boolean application() { return binding != null && binding.application != null; }
    }
    private record QueryFragment(QueryHead head, String rest) {}

    static Search search(String text, InstructionPlan.Snapshot before) {
        if (!AgendaQuery.reads(text)) return null;
        String input = normalized(text);
        SourceAlias found = null;
        String query = "";
        for (var alias : bindings(before.memory())) {
            String filters = queryFilters(input, alias.alias);
            if (filters == null) continue;
            if (found != null && !found.sameTarget(alias)) throw ambiguous(alias.alias);
            found = alias;
            query = filters;
        }
        if (found == null) return null;
        return new Search(found.target(before), query);
    }

    static String queryFilters(String input, String alias) {
        var match = Pattern.compile("^(" + QUERY_PREFIX + ")(?:来自|从)?\\s*" + subject(alias)
                + "\\s*(?:这边|那边|里面|里的|里|的)?\\s*(?=" + QUERY_REST + ")", IGNORE_CASE).matcher(input);
        return match.find() ? match.group(1) + input.substring(match.end()) : null;
    }

    static List<QueryPart> combinedSearch(String text, InstructionPlan.Snapshot before) {
        return combinedSearch(text, before, Map.of());
    }

    static List<QueryPart> combinedSearch(String text, InstructionPlan.Snapshot before, Map<String, String> applications) {
        boolean withApplications = !applications.isEmpty();
        String input = normalized(text);
        if (!AgendaQuery.allowsQuery(input) || !withApplications && !AgendaQuery.reads(input)) return List.of();
        var aliases = new ArrayList<QueryAlias>();
        for (var alias : bindings(before.memory())) aliases.add(new QueryAlias(pairHead(alias.subject()), alias, null));
        applications.forEach((identity, label) -> {
            var target = AppAgenda.application(identity, label);
            for (String name : List.of(label, identity)) {
                var pattern = pairHead("(?:应用\\s*)?", subject(normalized(name)),
                        "(?:(?:里面的|里的|的)\\s*(?=\\S)|" + QUERY_SUFFIX + ")");
                aliases.add(new QueryAlias(pattern, null, target));
            }
        });
        if (aliases.isEmpty()) return List.of();
        var head = queryHead(input, 0, aliases);
        if (head == null) return List.of();
        var fragments = new ArrayList<QueryFragment>();
        var masked = new StringBuilder(input);
        var quotes = QUOTED.matcher(input);
        while (quotes.find()) for (int i = quotes.start(); i < quotes.end(); i++) masked.setCharAt(i, ' ');
        var join = PAIR_JOIN.matcher(masked);
        while (join.find()) {
            if (join.start() <= head.end) continue;
            var next = queryHead(input, join.end(), aliases);
            if (next == null) continue;
            fragments.add(new QueryFragment(head, input.substring(head.end, join.start())));
            head = next;
        }
        if (fragments.isEmpty()) return List.of();
        fragments.add(new QueryFragment(head, input.substring(head.end)));
        if (fragments.stream().noneMatch(fragment -> withApplications ? fragment.head.application() : fragment.head.binding != null)) return List.of();
        if (fragments.size() > AgendaQuery.MAX_ALTERNATIVES) {
            throw new IllegalArgumentException("一次可查询最多 " + AgendaQuery.MAX_ALTERNATIVES + " 组来源条件。");
        }

        String lead = fragments.get(0).head.prefix;
        String sharedPeriod = AgendaQuery.explicitPeriod(lead);
        String sharedStatus = AgendaQuery.explicitStatus(lead);
        var parts = new ArrayList<QueryPart>();
        for (var fragment : fragments) {
            var start = fragment.head;
            if (start.ambiguity != null) throw new IllegalArgumentException(start.ambiguity);
            String filters = (start.prefix + " " + fragment.rest).strip();
            if (AgendaQuery.explicitPeriod(filters).isEmpty()) filters = sharedPeriod + " " + filters;
            if (AgendaQuery.explicitStatus(filters).isEmpty()) filters = sharedStatus + " " + filters;
            var target = start.binding == null ? null
                    : start.application() ? start.binding.application : start.binding.alias.target(before);
            parts.add(new QueryPart(filters.strip(), target == null ? start.platform : target.platform(), target));
        }
        return parts;
    }

    static AgendaQuery followUp(String text, InstructionPlan.Snapshot before, AgendaQuery previous) {
        String name = followUpName(text);
        if (name == null) return null;
        SourceAlias found = null;
        for (var alias : bindings(before.memory())) {
            if (!Intake.normalize(alias.alias).equals(name)) continue;
            if (found != null && !found.sameTarget(alias)) throw ambiguous(alias.alias);
            found = alias;
        }
        if (found == null) return null;
        if (previous == null) throw new IllegalArgumentException("请先查一次事项，再按简称缩小范围。");
        return previous.only(found.target(before));
    }

    static String followUpName(String text) {
        var matched = FOLLOW_UP.matcher(normalized(text));
        return matched.matches() && (matched.group(1) != null || matched.group(3) != null)
                ? Intake.normalize(InstructionMemory.unquote(matched.group(2).strip())) : null;
    }

    private static Pattern pairHead(String source) {
        return pairHead("", source, QUERY_SUFFIX);
    }

    private static Pattern pairHead(String leadingType, String source, String suffix) {
        return Pattern.compile("\\s*(" + PAIR_LEAD + ")(?:来自|从)?\\s*" + leadingType + "(" + source
                + ")\\s*" + suffix, IGNORE_CASE);
    }

    private static QueryHead queryHead(String input, int from, List<QueryAlias> aliases) {
        var platform = PLATFORM.matcher(input).region(from, input.length());
        QueryHead best = platform.lookingAt() ? new QueryHead(platform.group(1), platform.end(), platform.group(2),
                platform(platform.group(2)), null, null) : null;
        for (var candidate : aliases) {
            var matched = candidate.pattern.matcher(input).region(from, input.length());
            if (!matched.lookingAt()) continue;
            String name = matched.group(2);
            if (best == null || name.length() > best.name.length()) {
                best = new QueryHead(matched.group(1), matched.end(), name, null, candidate, null);
            } else if (name.length() == best.name.length() && !sameBinding(best.binding, candidate)) {
                String conflict = candidate.application == null && best.binding != null && best.binding.application == null
                        ? ambiguous(candidate.alias.alias).getMessage() : "「" + name + "」指向多个来源，请用完整名称或应用标识指定。";
                best = candidate.application == null ? new QueryHead(best.prefix, best.end, best.name, best.platform, best.binding, conflict)
                        : new QueryHead(matched.group(1), matched.end(), name, null, candidate, conflict);
            }
        }
        return best;
    }

    private static boolean sameBinding(QueryAlias first, QueryAlias second) {
        if (first == null) return false;
        if (first.application != null || second.application != null) return Objects.equals(first.application, second.application);
        return first.alias.sameTarget(second.alias);
    }

    private static ItemRules.Source platform(String text) {
        return switch (Intake.normalize(text)) {
            case "qq" -> ItemRules.Source.QQ;
            case "微信" -> ItemRules.Source.WECHAT;
            case "学习通", "国科大在线" -> ItemRules.Source.CHAOXING;
            case "网页" -> ItemRules.Source.WEB;
            case "手动导入" -> ItemRules.Source.IMPORT;
            default -> throw new IllegalArgumentException("无法识别查询来源。");
        };
    }

    private AgendaSource target(InstructionPlan.Snapshot before) {
        if (source == Intake.Source.IMPORT) {
            var site = RememberedWebsite.named(before, name);
            return new AgendaSource(ItemRules.Source.WEB, AgendaSource.websiteKey(site.address()), site.label());
        }
        String group = RememberedGroup.configuredName(before.intake(), source, name);
        return new AgendaSource(ItemRules.Source.valueOf(source.name()), AgendaSource.groupKey(source, group), source.label + "群「" + group + "」");
    }

    static List<Edit> edits(List<String> clauses, InstructionMemory memory) {
        var aliases = bindings(memory);
        if (aliases.isEmpty()) return List.of();
        var commands = new ArrayList<Edit>();
        for (int index = 0; index < clauses.size(); index++) {
            String clause = normalized(clauses.get(index));
            SourceAlias found = null;
            String filter = null;
            for (var alias : aliases) {
                var match = alias.command().matcher(clause);
                if (!match.matches()) continue;
                if (found != null && !found.sameTarget(alias)) {
                    throw ambiguous(alias.alias);
                }
                found = alias;
                filter = match.group(1);
            }
            if (found == null || AgendaQuery.reads(clause)) continue;
            boolean web = found.source == Intake.Source.IMPORT;
            if (commands.stream().anyMatch(edit -> (edit.binding.source == Intake.Source.IMPORT) == web)) {
                throw new IllegalArgumentException("请一次调整一个" + (web ? "网页" : "群聊") + "的汇入范围。");
            }
            var filters = new ArrayList<String>();
            filters.add(filter);
            int end = index + 1;
            while (end < clauses.size() && continuation(clauses.get(end))) {
                String next = normalized(clauses.get(end));
                if (aliases.stream().anyMatch(alias -> alias.command().matcher(next).matches())) break;
                filters.add(next.replaceFirst("^\\s*(?:并且|并|同时|另外)\\s*", ""));
                end++;
            }
            commands.add(new Edit(found, index, end, List.copyOf(filters)));
            index = end - 1;
        }
        return List.copyOf(commands);
    }

    private static Set<SourceAlias> bindings(InstructionMemory memory) {
        var aliases = new LinkedHashSet<SourceAlias>();
        for (String note : memory.notes()) {
            var alias = fromNote(note);
            if (alias != null) aliases.add(alias);
        }
        return aliases;
    }

    static SourceAlias fromNote(String note) {
        var direct = NOTE.matcher(normalized(note));
        if (direct.matches()) return binding(direct.group(1), direct.group(2), direct.group(3));
        var reverse = REVERSE.matcher(normalized(note));
        return reverse.matches() ? binding(reverse.group(3), reverse.group(1), reverse.group(2)) : null;
    }

    static boolean reserved(String alias) { return RESERVED.contains(Intake.normalize(alias)); }

    private static IllegalArgumentException ambiguous(String alias) {
        return new IllegalArgumentException("简称「" + alias + "」在记忆里指向多个来源，请写明全名或更新记忆。");
    }

    private static boolean continuation(String clause) {
        return CONTINUATION.matcher(clause).find() && !RememberedGroup.referred(clause) && !RememberedWebsite.referred(clause)
                && PublicSources.requested(clause).isEmpty();
    }

    private static SourceAlias binding(String rawAlias, String type, String target) {
        // The original note editor could trim the outer quote of each of two separately quoted names.
        String opens = "「『“\"";
        String closes = "」』”\"";
        rawAlias = rawAlias.strip();
        target = target.strip();
        if (rawAlias.length() > 1 && target.length() > 1) {
            int opening = opens.indexOf(target.charAt(0));
            if (opening >= 0 && rawAlias.charAt(rawAlias.length() - 1) == closes.charAt(opening)
                    && opens.indexOf(rawAlias.charAt(0)) < 0 && closes.indexOf(target.charAt(target.length() - 1)) < 0) {
                rawAlias = rawAlias.substring(0, rawAlias.length() - 1);
                target = target.substring(1);
            }
        }
        String alias = InstructionMemory.unquote(rawAlias).strip();
        String name = InstructionMemory.unquote(target).strip();
        if (alias.isEmpty() || name.isEmpty() || reserved(alias) || name.contains("〈网址〉")) return null;
        String platform = Intake.normalize(type);
        var source = platform.startsWith("qq") ? Intake.Source.QQ : platform.startsWith("微信") ? Intake.Source.WECHAT : Intake.Source.IMPORT;
        return new SourceAlias(alias, source, name);
    }

    private boolean sameTarget(SourceAlias other) {
        return source == other.source && (source == Intake.Source.IMPORT ? Intake.normalize(name).equals(Intake.normalize(other.name))
                : ChatGroups.key(name).equals(ChatGroups.key(other.name)));
    }

    private String subject() { return subject(alias); }

    private static String subject(String alias) {
        String literal = Pattern.quote(alias);
        return "(?:「" + literal + "」|『" + literal + "』|“" + literal + "”|\"" + literal + "\"|" + literal + ")";
    }

    private Pattern command() {
        return Pattern.compile("^\\s*(?:(?:并且|并|同时|另外|然后|再)\\s*)?(?:(?:请(?:帮我)?|帮我)\\s*)?(?:(?:以后|今后)\\s*)?(?:(?:把|将|让)\\s*)?"
                + subject() + "\\s*(?:这边|那边)?\\s*(?:以后|今后)?\\s*(?:的)?\\s*:?\\s*(" + FILTER + ".*)$", IGNORE_CASE);
    }

    private static String normalized(String text) { return Normalizer.normalize(text, Normalizer.Form.NFKC).strip(); }
}
