package app.easyddl.core;

import java.util.ArrayList;
import java.util.regex.Pattern;

public record WorkBrief(String overview, String prompts, String attachments) {
    public enum Section {
        OVERVIEW("作业要求"), PROMPTS("作业题目"), ATTACHMENTS("作业附件");

        public final String label;
        Section(String label) { this.label = label; }
    }

    public static final WorkBrief EMPTY = new WorkBrief("", "", "");
    private static final String DATE_ROW = "(?:" + HomeworkDates.DATE_EXPRESSION + ")(?:\\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?";
    private static final String DATE_WINDOW = DATE_ROW + "(?:\\s*(?:至|到|[~～–—])\\s*" + DATE_ROW + ")?";
    private static final String COUNT_OR_MARKS = "(?:题量|题数|总题数|满分|总分|得分)\\s*[:：]\\s*\\d+(?:[.．]\\d+)?\\s*(?:题|分)?";
    private static final Pattern METADATA = Pattern.compile("^(?:"
            + "(?:作业名称|作业标题|课程名称|发布者|发布人)\\s*[:：]\\s*.+|"
            + "(?:发布时间|截止时间|开放时间|作答时间|提交时间)\\s*[:：]?\\s*" + DATE_WINDOW + "|"
            + "作答时长\\s*[:：]\\s*\\d+\\s*(?:分钟|小时|秒)|"
            + "(?:提交状态|作业状态)\\s*[:：]\\s*(?:未交|未提交|已提交|待批阅|已批阅)|"
            + COUNT_OR_MARKS + "(?:[\\s,，、]+" + COUNT_OR_MARKS + ")*|"
            + "作业要求[:：]?|作业说明[:：]?|作业题目[:：]?|未交|未提交|已提交|待批阅|已批阅|" + DATE_WINDOW + ")$");
    private static final Pattern QUESTION_LABEL = Pattern.compile(
            "^(?:([0-9]{1,3}[.．、])\\h*)?[（(]\\h*(?:简答|问答|单选|多选|选择|判断|填空|计算|综合|论述|证明|作文|主观|客观)题"
            + "(?:\\h*[,，]\\h*[0-9]+(?:[.．][0-9]+)?\\h*分)?\\h*[）)]\\h*");
    private static final Pattern QUESTION_HEADING = Pattern.compile("^作业题目[:：]?$");
    private static final Pattern LINE = Pattern.compile("\\R");
    private static final Pattern PARAGRAPH = Pattern.compile("\\R\\h*\\R+");
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");

    public java.util.List<WorkAttachments.File> files() { return WorkAttachments.read(attachments); }

    public java.util.List<WorkAttachments.Image> images() { return WorkAttachments.images(attachments); }

    public boolean hasAssignmentContent(String title) {
        return !displayPrompts().isEmpty() || !images().isEmpty() || !displayOverview(title).isEmpty();
    }

    public String displayOverview(String title) {
        String taskTitle = SPACE.matcher(java.util.Objects.toString(title, "")).replaceAll(" ").strip();
        var questionLines = LINE.splitAsStream(displayPrompts()).map(line -> SPACE.matcher(line).replaceAll(" ").strip())
                .filter(line -> !line.isEmpty()).collect(java.util.stream.Collectors.toSet());
        return LINE.splitAsStream(overview).map(WorkBrief::withoutQuestionLabel).filter(line -> {
            String normalized = SPACE.matcher(line).replaceAll(" ").strip();
            return !normalized.equals(taskTitle) && !METADATA.matcher(normalized).matches() && !questionLines.contains(normalized);
        }).collect(java.util.stream.Collectors.joining("\n")).replaceAll("\n{3,}", "\n\n").strip();
    }

    public String displayPrompts() {
        return LINE.splitAsStream(prompts).map(WorkBrief::withoutQuestionLabel)
                .collect(java.util.stream.Collectors.joining("\n")).replaceAll("\n{3,}", "\n\n").strip();
    }

    private static String withoutQuestionLabel(String line) {
        String readable = line.stripLeading();
        if (QUESTION_HEADING.matcher(readable.stripTrailing()).matches()) return "";
        var label = QUESTION_LABEL.matcher(readable);
        if (!label.find()) return line;
        String body = readable.substring(label.end());
        return body.isBlank() || label.group(1) == null ? body : label.group(1) + " " + body;
    }

    public String excerpt(Section section, String title) {
        var entries = switch (section) {
            case OVERVIEW -> LINE.splitAsStream(displayOverview(title));
            case PROMPTS -> PARAGRAPH.splitAsStream(displayPrompts()).map(String::strip);
            case ATTACHMENTS -> files().stream().map(WorkAttachments.File::name);
        };
        int shown = section == Section.ATTACHMENTS ? 4 : 2;
        int width = section == Section.ATTACHMENTS ? 90 : 110;
        var parts = entries.filter(line -> !line.isBlank()).distinct().limit(shown + 1L)
                .collect(java.util.stream.Collectors.toList());
        var excerpt = new ArrayList<String>();
        for (int index = 0; index < Math.min(parts.size(), shown); index++) {
            String line = SPACE.matcher(parts.get(index)).replaceAll(" ").strip();
            if (line.codePointCount(0, line.length()) > width) {
                line = line.substring(0, line.offsetByCodePoints(0, width)).stripTrailing() + "…";
            }
            excerpt.add(line);
        }
        if (parts.size() > shown) excerpt.add("其余内容可在详情查看。");
        return String.join("\n", excerpt);
    }
}
