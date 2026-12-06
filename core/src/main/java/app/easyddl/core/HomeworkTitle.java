package app.easyddl.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Title facts read from the originals already attached to one homework item. */
public final class HomeworkTitle {
    private static final String NUMBER = "[0-9０-９〇零一二两三四五六七八九十百]+";
    static final Pattern CHAPTER = Pattern.compile("第\\h*" + NUMBER + "\\h*(?:章(?:\\h*第\\h*" + NUMBER + "\\h*节)?|节|单元)");
    private static final String LABEL = "课程(?:名称)?|学科|科目|章次|章节|所在章节|作业(?:标题|名称)";
    private static final Pattern FIELD = Pattern.compile("(?m)^\\h*(?<name>" + LABEL + ")\\h*[:：]\\h*(?<value>[^\\r\\n]{1,160})$");
    private static final Pattern FIELD_TITLE = Pattern.compile("^(?:" + LABEL + ")\\h*[:：]");

    public record Original(Intake.Source source, String context, String text) {}
    public record Facts(String course, String title, String chapter) {}

    private record Field(String name, String value) {}

    private HomeworkTitle() {}

    static String explicitTitle(String body) {
        var titles = new LinkedHashMap<String, String>();
        for (var field : fields(body)) if (field.name.startsWith("作业")) add(titles, field.value);
        return single(titles);
    }

    static boolean metadataTitle(String title) { return FIELD_TITLE.matcher(title).find(); }

    public static Facts resolve(String title, CourseRoster roster, List<Original> originals) {
        var platform = new LinkedHashMap<String, String>();
        var declared = new LinkedHashMap<String, String>();
        var groups = new LinkedHashMap<String, String>();
        var titles = new LinkedHashMap<String, String>();
        var chapters = new LinkedHashMap<String, String>();
        for (var original : originals) {
            if (original.source == Intake.Source.CHAOXING) add(platform, ItemRules.course(original.context));
            else if (!ChatGroups.supports(original.source)) continue;
            else if (roster != null && original.context != null) add(groups, roster.courseForGroup(original.context));

            for (var field : fields(original.text)) {
                if (field.name.startsWith("作业")) add(titles, field.value);
                else if (field.name.contains("章")) {
                    if (CHAPTER.matcher(field.value).matches()) add(chapters, field.value);
                } else add(declared, ItemRules.course(field.value));
            }
        }
        String course = single(!platform.isEmpty() ? platform : !declared.isEmpty() ? declared : groups);
        String suppliedTitle = single(titles);
        String topic = metadataTitle(title) && !suppliedTitle.isEmpty() ? suppliedTitle : title;
        return new Facts(course, topic, single(chapters));
    }

    private static List<Field> fields(String text) {
        if (text == null || text.length() > IntakeProbe.MAX_BODY) return List.of();
        var matcher = FIELD.matcher(text);
        if (!matcher.find() || HomeworkNoticeParts.hasDistinctHeadings(text) || Intake.assignmentLinks(text).size() > 1) return List.of();
        var fields = new ArrayList<Field>();
        do {
            String name = matcher.group("name");
            String value = Intake.withoutLinks(matcher.group("value")).strip();
            if (!value.isEmpty() && value.codePoints().noneMatch(Character::isISOControl)) {
                if (name.startsWith("作业") && value.length() > 72) value = value.substring(0, 71) + "…";
                fields.add(new Field(name, value));
            }
        } while (matcher.find());
        return fields;
    }

    private static void add(Map<String, String> choices, String value) {
        if (value != null && !value.isBlank()) choices.putIfAbsent(Intake.normalize(value), value);
    }

    private static String single(Map<String, String> choices) {
        return choices.size() == 1 ? choices.values().iterator().next() : "";
    }
}
