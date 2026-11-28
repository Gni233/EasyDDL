package app.luohui.core;

import app.luohui.core.Intake.Source;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class ChatGroups {
    private static final Pattern CLAUSES = Pattern.compile("[，,。；;\\r\\n]|以及|并且|[和及](?=\\s*(?:QQ|微信))", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTED_TITLE = Pattern.compile("[「『“\"]([^」』”\"\\r\\n]{2,60})[」』”\"]");
    private static final Pattern QQ_TERM = Pattern.compile(
            "(?:(?:本|这|当前)学期(?:的?qq)?的?(?:课程群|上课群|教学群)|(?:课程群|上课群|教学群).{0,16}(?:本|这|当前)学期)");
    private static final Pattern APPEND = Pattern.compile("^\\s*(?:(?:请|帮我)\\s*)?(?:再|也|另外|另|顺便|还)\\s*(?:帮我\\s*)?(?:收|汇入)|^\\s*(?:请\\s*)?(?:追加|新增|加上)");

    public record Addition(Source source, List<String> groups, Intake.Scope scope) {
        public Addition {
            groups = names(groups);
            if (!supports(source) || groups.isEmpty()) throw new IllegalArgumentException("请写明要追加的 QQ 或微信群名。");
        }
    }

    private ChatGroups() {}

    public static boolean supports(Source source) { return source == Source.QQ || source == Source.WECHAT; }

    static boolean adding(String instruction) {
        String text = FeedReader.withoutLinks(instruction);
        return APPEND.matcher(text).find() && text.contains("群")
                && (Intake.QQ_SOURCE.matcher(Intake.normalize(text)).find() || text.contains("微信"));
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
        String text = key(clause);
        boolean qq = text.contains("qq");
        boolean wechat = text.contains("微信");
        if (qq == wechat) return null;
        return qq ? Source.QQ : Source.WECHAT;
    }
}
