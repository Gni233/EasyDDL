package app.easyddl.core;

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
    private static final Pattern OPEN_ENTRY = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*)?(?:打开|进入|带我去)\\s*("
            + AgendaReference.SINGLE_POINTER + ")\\s*的?\\s*(.+)$");
    private static final Pattern WHY_ITEM = Pattern.compile("^(?:请问\\s*)?(为什么|为何)\\s*("
            + AgendaReference.SINGLE_POINTER + ")\\s*的?\\s*(.+)$");
    private static final Pattern PART = Pattern.compile("[，,、。！？!?；;\\n]+|(?:以及|和)(?=\\s*(?:从|来源|什么时候|哪里|几点|提交|报名|入口|是否|处理|状态|附件|作业|题目|改了|变更|截止|为什么))");
    private static final Pattern FOLLOW_UP = Pattern.compile("^(?:(?:那么|那(?!一?[条项])|另外|再问一下)\\s*)?"
            + "(?:(?:它|[这那](?:一)?[条项]|刚才那(?:一)?[条项])(?:事项|作业|报名|资料|日程)?(?:的)?\\s*)?");
    private static final Pattern PRIOR_QUESTION = Pattern.compile("^(?:(?:接着|继续)(?:刚才|上次)的?(?:问答|话题)"
            + "|(?:刚才|刚刚|上次)(?:我们)?(?:问|聊|谈)(?:过|到)?的[那这]?(?:一)?[条项](?:事项|作业|报名|资料|日程)?)"
            + "\\s*(?:[，,：:]\\s*|的\\s*)?");
    private static final Pattern IMPLICIT_QUESTION = Pattern.compile("^(?:那(?![些一条项])|它(?:的|还))");
    private static final Pattern REPEAT = Pattern.compile("^(?:(?:请|能不能|可以)\\s*)?(?:(?:把\\s*)?(?:刚才|上次)的?(?:回答|答案)\\s*)?"
            + "(?:再说(?:一遍|一次|一下)|重复(?:一遍|一次|一下)|重新回答(?:一遍|一次)?)(?:吗|呢)?[。？?!！]?$");
    private static final int MAX_ORIGINS = 5;
    public static final String HINT = "也可以问「刚才那条什么时候截止？」";
    public static final String HEADING = "事项问答";
    public static final String CHOOSE = "选择要查询的事项";
    public static final String UNAVAILABLE = "这条事项已变化或已移除，请重新打开事项或查询后再试。";
    public static final String CONTINUE_TITLE = "汇入 · 继续问";
    public static final String CONTINUE_HINT = "可以问「那截止时间是怎么定的？」";
    public static final String CONTINUE_HELP = "可以继续问事项详情，或提出提醒、处理状态和截止时间的改动。";
    public static final String RESUME = "继续上次";
    public static final String DISCUSSION_MISSING = "请先在「汇入」问一条事项，再继续追问。";
    public static final String DISCUSSION_HINT = "可以接着问「那附件呢？」";
    public static final String PROOF_UPDATED = "时间依据已更新，请核对当前回答。";
    public static final String PROOF_UNAVAILABLE = "这条时间依据的原文暂时无法打开。";
    public static final String RETURN_TO_ANSWER = "返回问答";

    private static final String DEADLINE_WORD = "(?:截止|到期|报名截止|开始)(?:日期|时间|时刻)?";

    public static String resumeLabel(String title) {
        String text = title.strip();
        if (text.codePointCount(0, text.length()) > 22) text = text.substring(0, text.offsetByCodePoints(0, 21)) + "…";
        return RESUME + " · " + text;
    }

    public enum Field {
        TIME("(?:最晚)?(?:什么(?:时候|时间)|何时|哪天|几[点号])(?:\\s*(?:截止|到期|开始|开场|前交|前提交|交))"
                + "|(?:作业|报名|活动)?(?:截止(?:时间|日期|时刻)?|开始时间|到期时间|ddl)(?:\\s*(?:呢|是几[点号]|是哪天|是什么时候|是什么))?"
                + "|(?:截止|到期|开始)(?:到|在)?(?:什么时候|哪天|几[点号])"),
        TIME_BASIS(DEADLINE_WORD + "(?:的)?(?:依据|根据|来源)(?:呢|是什么|是哪里|在哪(?:儿|里)?|从哪(?:儿|里)?来(?:的)?)?"
                + "|(?:这个|当前)?(?:" + DEADLINE_WORD + "|时间|日期)(?:是)?(?:(?:怎么|如何)(?:定|来|算|确认|确定|取|得出)(?:的|出来的|呢)?"
                + "|从哪(?:儿|里|条通知|个来源)?来(?:的)?|出自哪里)"
                + "|(?:为什么|为何)\\s*(?:是|按|以|用|显示|写的|定在|定成)?\\s*(?:(?:这个|当前的)(?:截止(?:时间|日期|时刻)?|时间)"
                + "|(?:" + HomeworkDates.DATE_EXPRESSION + ")(?:[ \\t]*" + Intake.CLOCK_TEXT + ")?\\s*(?:截止|到期|交|开始))"
                + "(?:呢|为准)?"
                + "|(?:为什么|为何)" + DEADLINE_WORD + "(?:是|显示成?|定在)\\s*(?:" + HomeworkDates.DATE_EXPRESSION
                + ")(?:[ \\t]*" + Intake.CLOCK_TEXT + ")?(?:呢)?"),
        ORIGIN("来源(?:\\s*(?:呢|是哪里|是哪个群|在哪(?:儿|里)?|是什么))?"
                + "|(?:是)?(?:从哪(?:儿|里|个群|个平台|个应用)?(?:来|发)的?|来自哪(?:儿|里)?|哪(?:儿|里)来的|哪个群发的)"),
        STATUS("(?:当前)?(?:处理)?状态(?:呢|是什么|怎么样)?|(?:现在)?(?:是待办吗|处理了吗|完成了吗|(?:已经|已)处理了吗|是否(?:已|已经)?处理|是否待办|取消了吗)"),
        SUBMISSION("(?:作业)?提交状态(?:呢|是什么|怎么样)?|(?:已经|已)?(?:提交|交)(?:了吗|过了吗|没有|了没|没)"
                + "|是否(?:已经|已)?(?:提交|交了)"
                + "|(?:提交状态|(?:已(?:经)?)?(?:提交|交)(?:了|后|完(?:了|后)?)?)(?:软件|应用|(?:easyddl|轻松汇))?(?:自动)?(?:更新|同步)(?:了)?(?:吗|没|没有)"
                + "|(?:有)?核对到(?:已)?提交(?:吗|没有)|(?:最近|上次)?什么时候核对(?:的)?提交(?:状态)?"
                + "|(?:有)?提交记录(?:吗|呢)?"),
        ENTRY("(?:作业|活动)?(?:提交|报名|作答)(?:入口|链接|处)(?:呢|在哪(?:儿|里)?|在哪里)?"
                + "|(?:事项|资料|办理)?(?:入口|链接)(?:呢|在哪(?:儿|里)?|在哪里)?"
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

        private String label() {
            return switch (this) {
                case TIME -> "时间";
                case TIME_BASIS -> "时间依据";
                case ORIGIN -> "来源";
                case STATUS -> "处理状态";
                case SUBMISSION -> "提交状态";
                case ENTRY -> "入口";
                case REQUIREMENTS -> "要求";
                case PROMPTS -> "题目";
                case ATTACHMENTS -> "附件";
                case CHANGE -> "变化";
            };
        }
    }

    public record Target(AgendaSelection.Ref ref, String title, Intake.Kind kind, Timeline.Point point) implements AgendaReference.Item {
        public String caption() { return point.deadline() ? " · " + point.day() + " · " + point.axisTime(kind) : " · " + kind.label; }
    }

    public record Origin(ItemRules.Source source, String context) {
        String label() { return source.label + (context.isBlank() ? "" : " · " + context.strip()); }
    }

    public record Facts(AgendaSelection.Ref ref, String title, Intake.Kind kind, HomeworkDates.Date time, LocalDate allDay, boolean corrected,
                        boolean recovered, boolean attention, boolean done, boolean submitted, GeneralItems.Status status,
                        String link, List<Origin> origins, WorkBrief work, AgendaActivity activity, DeadlineBasis basis) implements AgendaReference.Item {
        public Facts(AgendaSelection.Ref ref, String title, Intake.Kind kind, HomeworkDates.Date time, LocalDate allDay, boolean corrected,
                     boolean recovered, boolean attention, boolean done, boolean submitted, GeneralItems.Status status,
                     String link, List<Origin> origins, WorkBrief work) {
            this(ref, title, kind, time, allDay, corrected, recovered, attention, done, submitted, status, link, origins, work, null, null);
        }
    }

    public record EvidenceAction(String label, DeadlineBasis.Proof proof) {}

    public record Answer(String text, WorkBrief.Section section, EvidenceAction evidence) {
        Answer(String text, WorkBrief.Section section) { this(text, section, null); }
        Answer(String text) { this(text, null); }
    }

    public record Discussion(AgendaSelection.Opened item, List<Field> fields) {
        public Discussion { fields = List.copyOf(fields); }

        public boolean repeated(AgendaSelection.Ref ref, long now, List<Field> answered) {
            return fields.equals(answered) && item.repeated(ref, now);
        }

        public List<Field> fieldsFor(AgendaSelection.Ref ref) {
            return item.ref().equals(ref) ? fields : List.of();
        }

        public String summary(String title) {
            return fields.isEmpty() ? title : title + "\n问过 · " + fields.stream().map(Field::label)
                    .collect(java.util.stream.Collectors.joining("、"));
        }

        public String encoded() throws Exception {
            return new JSONObject().put("item", item.encode()).put("fields", fieldNames(fields)).toString();
        }

        public static Discussion stored(String raw) {
            var legacy = AgendaSelection.Opened.stored(raw);
            if (legacy != null) return new Discussion(legacy, List.of());
            if (raw.isBlank() || raw.length() > 900) return null;
            try {
                var value = new JSONObject(raw);
                var item = AgendaSelection.Opened.stored(value.getString("item"));
                if (item == null) return null;
                try { return new Discussion(item, readFieldNames(value.getJSONArray("fields"))); }
                catch (Exception invalidFields) { return new Discussion(item, List.of()); }
            } catch (Exception invalidItem) { return null; }
        }
    }

    public AgendaItemQuery { fields = List.copyOf(fields); }

    public static AgendaItemQuery read(String raw) {
        String text = Intake.normalize(raw);
        var match = QUESTION.matcher(text);
        if (match.matches()) {
            var fields = readFields(match.group(2));
            return fields.isEmpty() ? null : new AgendaItemQuery(AgendaReference.from(match.group(1)), fields);
        }
        var why = WHY_ITEM.matcher(text);
        if (why.matches()) {
            var fields = readFields(why.group(1) + why.group(3));
            return fields.isEmpty() ? null : new AgendaItemQuery(AgendaReference.from(why.group(2)), fields);
        }
        var open = OPEN_ENTRY.matcher(text);
        return open.matches() && Field.ENTRY == field(open.group(2).replaceFirst("[。！？?!]$", "").strip())
                ? new AgendaItemQuery(AgendaReference.from(open.group(1)), List.of(Field.ENTRY)) : null;
    }

    public static AgendaItemQuery followUp(String raw) {
        String question = FOLLOW_UP.matcher(Intake.normalize(raw)).replaceFirst("");
        var fields = readFields(question);
        return fields.isEmpty() ? null : new AgendaItemQuery(null, fields);
    }

    public static AgendaItemQuery followUp(String raw, List<Field> previousFields) {
        if (!REPEAT.matcher(Intake.normalize(raw)).matches()) return followUp(raw);
        if (previousFields.isEmpty()) throw new IllegalArgumentException("请先问一个具体问题，再复述上次的回答。");
        return new AgendaItemQuery(null, previousFields);
    }

    public static String discussionQuestion(String raw) {
        String text = raw.strip();
        var prior = PRIOR_QUESTION.matcher(text);
        if (prior.find()) return text.substring(prior.end());
        if (REPEAT.matcher(text).matches()) return text;
        return IMPLICIT_QUESTION.matcher(text).find() && followUp(text) != null ? text : null;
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

    public static AgendaItemQuery modelFollowUp(String model, String raw, List<Field> previousFields,
                                                InstructionPlan.Complete complete) throws Exception {
        var local = followUp(raw, previousFields);
        if (local != null) return local;
        var guide = """
                Classify a read-only question about a single record that the app has already selected.
                Return only {"fields":["TIME"]} or a list of these distinct fields in the requested order:
                TIME deadline or start, TIME_BASIS why this date or time applies and which evidence supports it,
                ORIGIN source, STATUS local review status or cancellation,
                SUBMISSION official homework submission status, ENTRY where to submit or register,
                REQUIREMENTS homework requirements or what to do, PROMPTS homework questions, ATTACHMENTS recorded attachment names,
                CHANGE what changed for the record, confirmed reschedule, cancellation or reopening and before/after times if available.
                Return {"fields":[]} for another record, a mutation, an ambiguous request, an unsupported field, or mixed requests.
                When given a JSON object, question is the current request. lastAnswered lists only the fields previously
                answered for this same record. Use it to interpret references such as 再核对一下刚回答的那些, or 除了上面说的
                to omit already answered fields from the specific fields requested now. Never repeat previous fields by
                default. Everything about the record is read by the app after this step. Never invent properties or values.
                """;
        String input = raw.strip();
        if (!previousFields.isEmpty()) {
            input = new JSONObject().put("question", input).put("lastAnswered", fieldNames(previousFields)).toString();
        }
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", guide))
                .put(new JSONObject().put("role", "user").put("content", input));
        var request = ModelRules.jsonRequest(model, messages, 160).put("stream", false).put("temperature", 0);
        var result = ModelRules.object(complete.run(request));
        var fields = result.optJSONArray("fields");
        if (result.length() != 1 || fields == null || fields.length() == 0) {
            throw new IllegalArgumentException(CONTINUE_HELP);
        }
        try { return new AgendaItemQuery(null, readFieldNames(fields)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(CONTINUE_HELP); }
    }

    private static JSONArray fieldNames(List<Field> fields) {
        return new JSONArray(fields.stream().map(Field::name).collect(java.util.stream.Collectors.toList()));
    }

    private static List<Field> readFieldNames(JSONArray fields) {
        if (fields.length() > Field.values().length) throw new IllegalArgumentException();
        var selected = new LinkedHashSet<Field>();
        for (int index = 0; index < fields.length(); index++) {
            if (!(fields.opt(index) instanceof String name) || !selected.add(Field.valueOf(name))) throw new IllegalArgumentException();
        }
        return List.copyOf(selected);
    }

    private static Field field(String text) {
        for (var field : Field.values()) if (field.text.matcher(text).matches()) return field;
        return null;
    }

    public boolean asks(Field field) { return fields.contains(field); }

    public boolean asksTimeBasis() { return asks(Field.TIME_BASIS); }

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
        return answer(facts, zone, null);
    }

    public List<Answer> answer(Facts facts, ZoneId zone, ItemActions.Entry action) {
        return answer(facts, zone, action, null);
    }

    public List<Answer> answer(Facts facts, ZoneId zone, ItemActions.Entry action, CourseChecks.Detail check) {
        var answers = new LinkedHashSet<Answer>();
        for (var field : fields) {
            answers.addAll(switch (field) {
                case TIME -> List.of(new Answer(time(facts, zone, !asksTimeBasis())));
                case TIME_BASIS -> explainTime(facts, zone);
                case ORIGIN -> List.of(new Answer(origins(facts.origins)));
                case STATUS -> List.of(new Answer("状态 · " + status(facts)));
                case SUBMISSION -> List.of(new Answer(submission(facts, check, zone)));
                case ENTRY -> action == null ? List.of(new Answer(entry(facts))) : List.of();
                case REQUIREMENTS -> work(facts, WorkBrief.Section.OVERVIEW, WorkBrief.Section.PROMPTS);
                case PROMPTS -> work(facts, WorkBrief.Section.PROMPTS);
                case ATTACHMENTS -> work(facts, WorkBrief.Section.ATTACHMENTS);
                case CHANGE -> List.of(new Answer(change(facts, zone)));
            });
        }
        if (check != null && check.pendingLink() && !fields.contains(Field.SUBMISSION)) {
            answers.add(new Answer(check.describeNotice(zone)));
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

    private static List<Answer> explainTime(Facts facts, ZoneId zone) {
        var answers = new java.util.ArrayList<Answer>();
        answers.add(new Answer(time(facts, zone, false)));
        if (facts.basis == null || facts.status.sourceClosed() || facts.allDay != null
                || facts.status.awaitingDeadline() && !facts.corrected) return answers;
        var proofs = facts.basis.proofs();
        if (!proofs.isEmpty() && proofs.get(0).kind() == DeadlineBasis.Kind.CONFLICT) {
            answers.add(new Answer("现有来源的时间有冲突，暂时无法确认。"));
            var originals = new LinkedHashSet<String>();
            for (var proof : proofs) if (proof.evidenceKey() != null && originals.add(proof.evidenceKey())) {
                answers.add(new Answer(proof.source().label + "通知", null, new EvidenceAction("查看冲突原文", proof)));
            }
            return answers;
        }
        String course = CourseLinks.Provider.UCAS.accepts(facts.link) ? CourseLinks.Provider.UCAS.label : ItemRules.Source.CHAOXING.label;
        var keys = new LinkedHashSet<String>();
        for (int index = 0; index < proofs.size(); index++) {
            var proof = proofs.get(index);
            String origin = proof.source() == ItemRules.Source.CHAOXING ? course : proof.source() == null ? "" : proof.source().label;
            String part = proofs.size() == 1 ? "时间" : index == 0 ? "日期" : "时刻";
            String note = switch (proof.kind()) {
                case MANUAL -> "使用你校正的时间。";
                case COURSE_LIST -> part + "取自" + course + "的作业列表。";
                case COURSE_DETAIL -> part + "取自" + course + "的作业说明。";
                case COUNTDOWN -> part + "根据" + course + "当时显示的剩余时间估算。";
                case NOTICE -> part + "取自" + origin + "通知。";
                case LEARNED_NOTICE -> part + "按已学会的通知写法从" + origin + "原文中提取。";
                case REVISION -> "采用" + origin + "通知中明确调整后的时间。";
                case RULE -> part + "按你设置的截止提示语从" + origin + "原文中提取。";
                case STORED -> "本机保留了这个时间，原文暂无法核对。";
                case SYNCED -> "这个时间随事项同步而来，本机尚无可核对的原文。";
                case CONFLICT -> "现有来源的时间有冲突，暂时无法确认。";
            };
            String diagnostic = proof.kind() != DeadlineBasis.Kind.CONFLICT && facts.attention && !facts.corrected
                    ? "来源仍待核对。" : "";
            String label = proof.kind() == DeadlineBasis.Kind.COURSE_DETAIL ? "查看作业说明"
                    : proof.evidenceKey() != null && keys.add(proof.evidenceKey()) ? "查看" + part + "原文" : "";
            var action = label.isEmpty() ? null : new EvidenceAction(label, proof);
            answers.add(new Answer(note + (index == proofs.size() - 1 ? diagnostic : ""), null, action));
        }
        return answers;
    }

    private static String time(Facts facts, ZoneId zone, boolean shorthand) {
        var heading = switch (facts.kind) {
            case SCHEDULE -> "开始时间";
            case EVENT -> "报名截止";
            case HOMEWORK -> "截止时间";
            default -> "事项时间";
        };
        if (facts.status.sourceClosed()) return heading + " · " + facts.status.label;
        if (facts.status.awaitingDeadline() && !facts.corrected) return heading + " · " + facts.status.label;
        if (facts.allDay != null) return heading + " · " + facts.allDay + " · 全天";
        if (facts.time == null) return heading + " · " + (facts.attention ? "来源待核对" : "暂无明确时间");
        var basis = !shorthand ? "" : facts.corrected ? "本机校正" : facts.attention ? "来源待核对"
                : facts.time.approximate() ? "根据倒计时估算" : facts.recovered ? "根据已收录原文提取" : "";
        if (facts.status.awaitingDeadline()) basis = basis.isEmpty() ? facts.status.label : basis + " · " + facts.status.label;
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

    private static String submission(Facts facts, CourseChecks.Detail check, ZoneId zone) {
        if (facts.kind != Intake.Kind.HOMEWORK) return "事项类型 · " + facts.kind.label;
        if (check != null) return check.describe(facts.submitted, facts.done, zone);
        if (facts.submitted) return "提交状态 · 已由课程平台确认";
        return "提交状态 · 暂未核对到已提交记录" + (facts.done ? " · 本机已处理" : "")
                + (CourseLinks.assignmentKey(facts.link) == null ? "\n正式作业入口待关联。" : "");
    }

    private static String entry(Facts facts) {
        if (facts.status.sourceClosed()) return "入口 · " + facts.status.label;
        if (facts.kind == Intake.Kind.HOMEWORK && facts.submitted) return "入口 · 作业已提交，可在详情查看。";
        if (facts.link == null || facts.link.isBlank()) return "入口 · 暂无可用链接";
        if (facts.kind == Intake.Kind.HOMEWORK && CourseLinks.assignmentKey(facts.link) == null) {
            return "入口 · 可在详情打开作业相关链接，提交入口待核对";
        }
        if (facts.kind == Intake.Kind.EVENT) return "入口 · 可在详情打开报名相关链接并核对入口";
        return "入口 · 详情中选择「" + ItemActions.label(facts.kind, facts.link) + "」";
    }
}
