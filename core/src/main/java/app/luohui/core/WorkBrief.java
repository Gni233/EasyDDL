package app.luohui.core;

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
    private static final Pattern METADATA = Pattern.compile("^(?:(?:作业名称|作业标题|课程名称|发布者|发布人|发布时间|"
            + "截止时间|开放时间|作答时间|作答时长|提交时间|提交状态|作业状态|得分|总分)(?:\\s*[:：].*)?|"
            + "(?:题量|题数|满分|总题数)\\s*[:：]\\s*[0-9].*|"
            + "作业要求[:：]?|作业说明[:：]?|(?:未交|未提交|已提交|待批阅|已批阅)|"
            + DATE_ROW + "(?:\\s*(?:至|到|~|～)\\s*" + DATE_ROW + ")?)$");
    private static final Pattern LINE = Pattern.compile("\\R");
    private static final Pattern PARAGRAPH = Pattern.compile("\\R\\h*\\R+");
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");

    public java.util.List<WorkAttachments.File> files() { return WorkAttachments.read(attachments); }

    public java.util.List<WorkAttachments.Image> images() { return WorkAttachments.images(attachments); }

    public boolean hasAssignmentContent(String title) {
        return !prompts.isBlank() || !images().isEmpty() || !excerpt(Section.OVERVIEW, title).isEmpty();
    }

    public String excerpt(Section section, String title) {
        var entries = switch (section) {
            case OVERVIEW -> LINE.splitAsStream(overview).map(String::strip)
                    .filter(line -> !line.equals(title) && !METADATA.matcher(line).matches());
            case PROMPTS -> PARAGRAPH.splitAsStream(prompts).map(String::strip);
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
