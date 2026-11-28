package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

public record AgendaItemQuery(AgendaReference reference, List<Field> fields) {
    private static final Pattern QUESTION = Pattern.compile("^(?:请\\s*)?(?:请问|问一下|我想知道|帮我(?:查|看)(?:一下)?|查一下|看一下|看看|查看|告诉我)?\\s*("
            + AgendaReference.SINGLE_POINTER + ")\\s*的?\\s*(.+)$");
    private static final Pattern PART = Pattern.compile("[，,、。！？!?；;\\n]+|(?:以及|和)(?=\\s*(?:从|来源|什么时候|哪里|几点|提交|报名|是否|处理|状态|附件|作业|题目|改了|变更))");
    private static final Pattern FOLLOW_UP = Pattern.compile("^(?:(?:那么|那(?!一?[条项])|另外|再问一下)\\s*)?"
            + "(?:(?:它|[这那](?:一)?[条项]|刚才那(?:一)?[条项])(?:的)?\\s*)?");
    private static final int MAX_ORIGINS = 5;
    public static final String HINT = "也可以问「刚才那条什么时候截止？」";
    public static final String HEADING = "事项问答";
    public static final String CHOOSE = "选择要查询的事项";
    public static final String UNAVAILABLE = "这条事项已变化或已移除，请重新打开事项或查询后再试。";
    public static final String CONTINUE_TITLE = "汇入 · 继续问";
    public static final String CONTINUE_HINT = "例如：那来源呢？或提前一天提醒我";
    public static final String CONTINUE_HELP = "可以继续问事项详情，或提出提醒、处理状态和截止时间的改动。";
    public static final String RESUME = "继续上次";

    public static String resumeLabel(String title) {
        String text = title.strip();
        if (text.codePointCount(0, text.length()) > 22) text = text.substring(0, text.offsetByCodePoints(0, 21)) + "…";
        return RESUME + " · " + text;
    }

    public enum Field {
        TIME("(?:最晚)?(?:什么(?:时候|时间)|何时|哪天|几[点号])(?:\\s*(?:截止|到期|开始|开场|前交|前提交|交))"
                + "|(?:作业|报名|活动)?(?:截止(?:时间|日期|时刻)?|开始时间|到期时间|ddl)(?:\\s*(?:呢|是几[点号]|是哪天|是什么时候|是什么))?"
                + "|(?:截止|到期|开始)(?:到|在)?(?:什么时候|哪天|几[点号])"),
        ORIGIN("来源(?:\\s*(?:呢|是哪里|是哪个群|在哪(?:儿|里)?|是什么))?"
                + "|(?:是)?(?:从哪(?:儿|里|个群|个平台|个应用)?(?:来|发)的?|来自哪(?:儿|里)?|哪(?:儿|里)来的|哪个群发的)"),
        STATUS("(?:当前)?(?:处理)?状态(?:呢|是什么|怎么样)?|(?:现在)?(?:是待办吗|处理了吗|完成了吗|(?:已经|已)处理了吗|是否(?:已|已经)?处理|是否待办|取消了吗)"),
        SUBMISSION("(?:作业)?提交状态(?:呢|是什么|怎么样)?|(?:已经|已)?(?:提交|交)(?:了吗|过了吗|没有|了没|没)"
                + "|是否(?:已经|已)?(?:提交|交了)"
                + "|(?:有)?提交记录(?:吗|呢)?"),
        ENTRY("(?:作业|活动)?(?:提交|报名|作答)(?:入口|链接)(?:呢|在哪(?:儿|里)?|在哪里)?"
                + "|(?:从哪(?:儿|里)?|在哪(?:儿|里)?|去哪(?:儿|里)?|怎么|如何)(?:提交|交作业|交|报名|作答)"
                + "|(?:有|有没有)(?:提交|报名|作答)(?:链接|入口)(?:吗)?"),
        REQUIREMENTS("(?:(?:具体|作业|任务)?要求(?:呢|是什么|有哪些|是啥)?|(?:需要|要|得)做(?:些什么|什么|哪些|啥)"
                + "|(?:要|需要)交(?:什么|哪些|啥)(?:材料)?|(?:作业说明|作业内容|提交格式|提交材料)(?:呢|是什么|有哪些)?)"),
        PROMPTS("(?:作业)?(?:题目|题干|题目内容)(?:呢|有哪些|是什么|是啥)?|(?:有|做)哪些题(?:目)?|(?:要做|做)哪几道题"),
        ATTACHMENTS("(?:作业)?(?:附件(?:名称|文件)?(?:呢|有哪些|是什么|是什么文件)?|(?:有|有没有)附件(?:吗|呢)?|还?有哪些附件|附了什么文件)"),
        CHANGE("(?:最近|刚才)?(?:改了(?:些什么|什么|哪儿|哪里|哪些)|怎么改的|(?:有)?(?:什么|哪些)(?:变化|变更)|(?:改期|变更|变化)(?:呢|记录|详情)?"
                + "|(?:改期|取消|恢复)(?:了吗|了没)|(?:原来|之前)是什么时候|(?:改到|延期到)什么时候|为什么(?:有变化|改期|取消|恢复))");

        private final Pattern text;
        Field(String pattern) { text = Pattern.compile("^(?:" + pattern + ")$"); }
    }

    public record Target(AgendaSelection.Ref ref, String title, Intake.Kind kind, Timeline.Point point) implements AgendaReference.Item {
        public String caption() { return point.deadline() ? " · " + point.day() + " · " + point.axisTime(kind) : " · " + kind.label; }
    }

    public record Origin(ItemRules.Source source, String context) {
        String label() { return source.label + (context.isBlank() ? "" : " · " + context.strip()); }
    }

    public record Facts(AgendaSelection.Ref ref, String title, Intake.Kind kind, HomeworkDates.Date time, LocalDate allDay, boolean corrected,
                        boolean recovered, boolean attention, boolean done, boolean submitted, GeneralItems.Status status,
                        String link, List<Origin> origins, WorkBrief work, AgendaActivity activity) implements AgendaReference.Item {
        public Facts(AgendaSelection.Ref ref, String title, Intake.Kind kind, HomeworkDates.Date time, LocalDate allDay, boolean corrected,
                     boolean recovered, boolean attention, boolean done, boolean submitted, GeneralItems.Status status,
                     String link, List<Origin> origins, WorkBrief work) {
            this(ref, title, kind, time, allDay, corrected, recovered, attention, done, submitted, status, link, origins, work, null);
        }
    }

    public record Answer(String text, WorkBrief.Section section) {
        Answer(String text) { this(text, null); }
    }

    public AgendaItemQuery { fields = List.copyOf(fields); }

    public static AgendaItemQuery read(String raw) {
        var match = QUESTION.matcher(Intake.normalize(raw));
        if (!match.matches()) return null;
        var fields = readFields(match.group(2));
        return fields.isEmpty() ? null : new AgendaItemQuery(AgendaReference.from(match.group(1)), fields);
    }

    public static AgendaItemQuery followUp(String raw) {
        String question = FOLLOW_UP.matcher(Intake.normalize(raw)).replaceFirst("");
        var fields = readFields(question);
        return fields.isEmpty() ? null : new AgendaItemQuery(null, fields);
    }

    private static List<Field> readFields(String question) {
        var fields = new LinkedHashSet<Field>();
        for (var part : PART.split(question)) {
            var text = part.strip();
            if (text.isEmpty()) continue;
            var field = field(text);
            if (field == null) {
                if (fields.isEmpty()) return List.of();
                throw new IllegalArgumentException("请把这条事项的查询和其他要求分开说。");
            }
            fields.add(field);
        }
        return List.copyOf(fields);
    }

    public static AgendaItemQuery modelFollowUp(String model, String raw, InstructionPlan.Complete complete) throws Exception {
        var local = followUp(raw);
        if (local != null) return local;
        var guide = """
                Classify a read-only question about a single record that the app has already selected.
                Return only {"fields":["TIME"]} or a list of these distinct fields in the requested order:
                TIME deadline or start, ORIGIN source, STATUS local review status or cancellation,
                SUBMISSION official homework submission status, ENTRY where to submit or register,
                REQUIREMENTS homework requirements or what to do, PROMPTS homework questions, ATTACHMENTS recorded attachment names,
                CHANGE what changed for the record, confirmed reschedule, cancellation or reopening and before/after times if available.
                Return {"fields":[]} for another record, a mutation, an ambiguous request, an unsupported field, or mixed requests.
                Never invent properties or values. You have only the user's question.
                """;
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", guide))
                .put(new JSONObject().put("role", "user").put("content", raw.strip()));
        var request = ModelRules.jsonRequest(model, messages, 160).put("stream", false).put("temperature", 0);
        var result = ModelRules.object(complete.run(request));
        var fields = result.optJSONArray("fields");
        if (result.length() != 1 || fields == null || fields.length() == 0 || fields.length() > Field.values().length) {
            throw new IllegalArgumentException(CONTINUE_HELP);
        }
        var selected = new LinkedHashSet<Field>();
        for (int index = 0; index < fields.length(); index++) {
            try {
                if (!(fields.opt(index) instanceof String name) || !selected.add(Field.valueOf(name))) throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(CONTINUE_HELP); }
        }
        return new AgendaItemQuery(null, List.copyOf(selected));
    }

    private static Field field(String text) {
        for (var field : Field.values()) if (field.text.matcher(text).matches()) return field;
        return null;
    }

    public boolean asks(Field field) { return fields.contains(field); }

    public boolean asksWork() { return asks(Field.REQUIREMENTS) || asks(Field.PROMPTS) || asks(Field.ATTACHMENTS); }

    public static Timeline.Point point(HomeworkDates.Date time, LocalDate allDay, long updated, ZoneId zone) {
        if (allDay != null) return Timeline.allDay(allDay);
        return time == null ? Timeline.point(null, updated, zone) : time.point(zone);
    }

    public AgendaReference.Choices<Target> resolve(AgendaSelection.Opened opened, AgendaSelection previous, long now,
                                                   Function<AgendaSelection.Ref, Target> find) {
        return reference.resolve(opened, previous, now, find, UNAVAILABLE);
    }

    public List<Answer> answer(Facts facts, ZoneId zone) {
        var answers = new LinkedHashSet<Answer>();
        for (var field : fields) {
            answers.addAll(switch (field) {
                case TIME -> List.of(new Answer(time(facts, zone)));
                case ORIGIN -> List.of(new Answer(origins(facts.origins)));
                case STATUS -> List.of(new Answer("状态 · " + status(facts)));
                case SUBMISSION -> List.of(new Answer(submission(facts)));
                case ENTRY -> List.of(new Answer(entry(facts)));
                case REQUIREMENTS -> work(facts, WorkBrief.Section.OVERVIEW, WorkBrief.Section.PROMPTS);
                case PROMPTS -> work(facts, WorkBrief.Section.PROMPTS);
                case ATTACHMENTS -> work(facts, WorkBrief.Section.ATTACHMENTS);
                case CHANGE -> List.of(new Answer(change(facts, zone)));
            });
        }
        return List.copyOf(answers);
    }

    private static String change(Facts facts, ZoneId zone) {
        var event = facts.activity;
        if (event == null) return facts.ref.activity() == null ? "暂无已确认的来源变化。" : "这次变化的记录已无法核对。";
        String description = event.description(zone);
        if (event.type() == AgendaActivity.Type.RESCHEDULED && event.after() == null) description += "\n当时未保存改期前后的时间。";
        if (event.after() != null && facts.corrected) {
            description += "\n当前使用本机校正时间 " + DeadlineEdit.display(facts.time, zone);
        }
        return description;
    }

    private static List<Answer> work(Facts facts, WorkBrief.Section... sections) {
        var heading = sections[0].label;
        if (facts.kind != Intake.Kind.HOMEWORK) return List.of(new Answer(heading + " · 这条事项属于" + facts.kind.label));
        var answers = new java.util.ArrayList<Answer>();
        for (var section : sections) {
            var excerpt = facts.work.excerpt(section, facts.title);
            var label = section == WorkBrief.Section.ATTACHMENTS ? "附件名称" : section.label + "摘录";
            if (!excerpt.isEmpty()) answers.add(new Answer(label + "\n" + excerpt, section));
        }
        if (!answers.isEmpty()) return answers;
        var missing = heading + (sections[0] == WorkBrief.Section.ATTACHMENTS ? "名称" : "");
        return List.of(new Answer("暂未收录" + missing + "，可从详情核对。"));
    }

    private static String time(Facts facts, ZoneId zone) {
        var heading = switch (facts.kind) {
            case SCHEDULE -> "开始时间";
            case EVENT -> "报名截止";
            case HOMEWORK -> "截止时间";
            default -> "事项时间";
        };
        if (facts.status.sourceClosed()) return heading + " · " + facts.status.label;
        if (facts.allDay != null) return heading + " · " + facts.allDay + " · 全天";
        if (facts.time == null) return heading + " · " + (facts.attention ? "来源待核对" : "暂无明确时间");
        var basis = facts.corrected ? "本机校正" : facts.attention ? "来源待核对"
                : facts.time.approximate() ? "根据倒计时估算" : facts.recovered ? "根据已收录原文提取" : "";
        return heading + " · " + DeadlineEdit.display(facts.time, zone) + (basis.isEmpty() ? "" : " · " + basis);
    }

    private static String origins(List<Origin> source) {
        var labels = source.stream().map(Origin::label).distinct().collect(java.util.stream.Collectors.toList());
        if (labels.isEmpty()) return "来源 · 暂无可核对的来源记录";
        var visible = labels.subList(0, Math.min(labels.size(), MAX_ORIGINS));
        return "来源 · " + String.join("\n           ", visible) + (labels.size() > MAX_ORIGINS ? "\n详情还有其他来源。" : "");
    }

    private static String status(Facts facts) {
        if (facts.status.sourceClosed()) return facts.status.label;
        if (facts.submitted) return "已提交";
        var state = facts.done ? "已处理" : "待办";
        var sourceState = ItemActions.state(facts.kind, facts.done, false, facts.status);
        return sourceState.isEmpty() || sourceState.equals(state) ? state : state + " · " + sourceState;
    }

    private static String submission(Facts facts) {
        if (facts.kind != Intake.Kind.HOMEWORK) return "事项类型 · " + facts.kind.label;
        if (facts.submitted) return "提交状态 · 已由课程平台确认";
        return "提交状态 · 暂未核对到已提交记录" + (facts.done ? " · 本机已处理" : "");
    }

    private static String entry(Facts facts) {
        if (facts.status.sourceClosed()) return "入口 · " + facts.status.label;
        if (facts.link == null || facts.link.isBlank()) return "入口 · 暂无可用链接";
        if (facts.kind == Intake.Kind.HOMEWORK && CourseLinks.assignmentKey(facts.link) == null) {
            return "入口 · 可在详情打开作业相关链接，提交入口待核对";
        }
        if (facts.kind == Intake.Kind.EVENT) return "入口 · 可在详情打开报名相关链接并核对入口";
        return "入口 · 详情中选择「" + ItemActions.label(facts.kind, facts.link) + "」";
    }
}
