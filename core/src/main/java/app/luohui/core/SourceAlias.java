package app.luohui.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

record SourceAlias(String alias, Intake.Source source, String name) {
    private static final String TYPE = "qq\\s*群(?:聊)?|微信\\s*群(?:聊)?|网页源?|网站|栏目";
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
            + "待办|待处理|已|还没|未|所有|全部|作业|报名|资料|日程|事项|新收录|刚收录|过期|逾期|截止|[？?。！!]|$)";

    record Edit(SourceAlias binding, int start, int end, List<String> filters) {
        boolean covers(int index) { return start <= index && index < end; }
        String localText() { return String.join("；", filters); }
        String modelText() { return String.join("，", filters); }
    }

    record Search(AgendaSource target, String filters) {}

    static Search search(String text, InstructionPlan.Snapshot before) {
        if (!AgendaQuery.reads(text)) return null;
        String input = normalized(text);
        SourceAlias found = null;
        String query = "";
        for (var alias : bindings(before.memory())) {
            var match = Pattern.compile("^(" + QUERY_PREFIX + ")(?:来自|从)?\\s*" + alias.subject()
                    + "\\s*(?:这边|那边|里面|里的|里|的)?\\s*(?=" + QUERY_REST + ")", IGNORE_CASE).matcher(input);
            if (!match.find()) continue;
            if (found != null && !found.sameTarget(alias)) throw ambiguous(alias.alias);
            found = alias;
            query = match.group(1) + input.substring(match.end());
        }
        if (found == null) return null;
        if (found.source == Intake.Source.IMPORT) {
            var site = RememberedWebsite.named(before, found.name);
            return new Search(new AgendaSource(ItemRules.Source.WEB, AgendaSource.websiteKey(site.address()), site.label()), query);
        }
        String name = RememberedGroup.configuredName(before.intake(), found.source, found.name);
        return new Search(new AgendaSource(ItemRules.Source.valueOf(found.source.name()), AgendaSource.groupKey(found.source, name),
                found.source.label + "群「" + name + "」"), query);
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
            var direct = NOTE.matcher(normalized(note));
            var reverse = REVERSE.matcher(normalized(note));
            if (direct.matches()) add(aliases, direct.group(1), direct.group(2), direct.group(3));
            else if (reverse.matches()) add(aliases, reverse.group(3), reverse.group(1), reverse.group(2));
        }
        return aliases;
    }

    private static IllegalArgumentException ambiguous(String alias) {
        return new IllegalArgumentException("简称「" + alias + "」在记忆里指向多个来源，请写明全名或更新记忆。");
    }

    private static boolean continuation(String clause) {
        return CONTINUATION.matcher(clause).find() && !RememberedGroup.referred(clause) && !RememberedWebsite.referred(clause)
                && PublicSources.requested(clause).isEmpty();
    }

    private static void add(Set<SourceAlias> aliases, String rawAlias, String type, String target) {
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
        if (alias.isEmpty() || name.isEmpty() || RESERVED.contains(Intake.normalize(alias)) || name.contains("〈网址〉")) return;
        String platform = Intake.normalize(type);
        var source = platform.startsWith("qq") ? Intake.Source.QQ : platform.startsWith("微信") ? Intake.Source.WECHAT : Intake.Source.IMPORT;
        aliases.add(new SourceAlias(alias, source, name));
    }

    private boolean sameTarget(SourceAlias other) {
        return source == other.source && (source == Intake.Source.IMPORT ? Intake.normalize(name).equals(Intake.normalize(other.name))
                : ChatGroups.key(name).equals(ChatGroups.key(other.name)));
    }

    private String subject() {
        String literal = Pattern.quote(alias);
        return "(?:「" + literal + "」|『" + literal + "』|“" + literal + "”|\"" + literal + "\"|" + literal + ")";
    }

    private Pattern command() {
        return Pattern.compile("^\\s*(?:(?:并且|并|同时|另外|然后|再)\\s*)?(?:(?:请(?:帮我)?|帮我)\\s*)?(?:(?:以后|今后)\\s*)?(?:(?:把|将|让)\\s*)?"
                + subject() + "\\s*(?:这边|那边)?\\s*(?:以后|今后)?\\s*(?:的)?\\s*:?\\s*(" + FILTER + ".*)$", IGNORE_CASE);
    }

    private static String normalized(String text) { return Normalizer.normalize(text, Normalizer.Form.NFKC).strip(); }
}
