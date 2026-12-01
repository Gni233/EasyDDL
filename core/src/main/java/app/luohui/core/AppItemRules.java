package app.luohui.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Binds an explicit application name before compiling its item behavior. */
final class AppItemRules {
    private static final String HIGH = "(?:(?:排|放)(?:在|到)?(?:最)?前(?:面|边)?|往前排|靠前|优先(?:显示|排序)?|置顶)";
    private static final String LOW = "(?:(?:排|放)(?:在|到)?(?:最)?后(?:面|边)?|往后排|靠后|降低优先级)";
    private static final String NORMAL = "(?:(?:设为|改为)(?:普通|正常)排序)";
    private static final Pattern ORDER = Pattern.compile("^(?<topic>.*?)(?:都)?\\s*(?<order>" + HIGH + "|" + LOW + "|" + NORMAL + ")$");
    private static final Pattern REMINDER = Pattern.compile("^(?<topic>.*?)(?:都)?\\s*(?<change>(?:提前|截止(?:时间)?前|到期前|"
            + "关闭|取消|不用|不再|不需要|不要|不|别|恢复)[^。！？!?]{0,38}提醒(?:我)?)$");
    private static final Pattern CUE = Pattern.compile(HIGH + "|" + LOW + "|排序|标题(?:格式|改|用|换|加|前|后|开头|结尾|显示|都|包含|写|统一|设|调整)"
            + "|截止提示语|(?:提前|到期前|截止(?:时间)?前|关闭|取消|不|别|恢复)[^，,；;。！？!?]{0,42}提醒|提醒(?:时间|改|设)");
    private static final String LEAD = "(?:(?:请|帮我|我想|我希望|以后|今后|将来|同时|另外|并且|并|把|将|让|只给|给|再)\\s*){0,8}";
    private static final Pattern HEADER = Pattern.compile("^(?:事项规则\\s*[:：]?\\s*)?" + LEAD);
    private static final Pattern OTHER_ACTION = Pattern.compile("^(?:汇入|接入|收集|收录|跟进|同步|查查|查一下|看看|查看|列出|核对|为什么|记住|记下|清除|删除|停用)");
    private static final Pattern APP = Pattern.compile("^应用(?:程序)?(?=\\s|[「『“\"])\\s*");
    private static final Pattern FRONT = Pattern.compile("^(关闭|取消|恢复)\\s*");
    private static final Pattern FRONT_REMINDER = Pattern.compile("^(.*?)(?:的)?((?:默认|原来(?:的)?|截止)?提醒)$");
    private static final Pattern QUOTED_NAME = Pattern.compile("^(?:「[^」]+」|『[^』]+』|“[^”]+”|\"[^\"]+\")");
    private static final Pattern POSSESSIVE = Pattern.compile("\\s*(?:里面的|里边的|中的|上的|里的|的)\\s*");
    private static final Pattern STANDARD_TARGET = Pattern.compile(
            "(?:网页|网站|日历|课程平台|手动导入|系统通知|刚才|前面|之前|上次|刚才那类|(?:上|下|本|这)周|今天|明天|昨天|"
            + "(?:未来|近期|近|最近|接下来)(?:[0-9一二两三四五六七八九十]+[天日周])?"
            + "|(?:有|没有|无)(?:明确)?(?:截止)?日期|有截止时间|没截止时间|已(?:完成|处理|提交)|未(?:完成|处理|提交)"
            + "|.*(?:课程|课堂|学科|班级|课|群|群聊|学期|官网|公告栏)|(?:qq|tim|微信)(?:\\s*群.*)|https://.*)");
    private static final Pattern DESCRIPTIVE_TARGET = Pattern.compile(
            "(?:(?:原始)?(?:标题|正文|内容|原文|名称|通知(?:内容|标题))\\s*(?:中|里)?\\s*"
            + "(?:不包含|不含|包含|包括|含有|含|带有|带|写有|提到|有|是|为|以)\\s*\\S.*"
            + "|(?:有|没有|无|带有|带|不带)(?:明确)?(?:截止日期|截止时间|到期时间|链接|附件|提交入口)"
            + "|待(?:处理|确认|提交)|刚(?:发布|收到)|(?:我|自己)发(?:布)?|.+(?:相关|有关))");
    private static final Pattern ATTACHED = Pattern.compile("^(?:(?:审批|报销|作业|(?:活动)?报名|资料|会议|日程|通知|事项)(?:通知|事项)?"
            + "(?:都|的)?\\s*)?(?=(?:" + CUE.pattern() + "))");
    private static final Pattern TOPIC = Pattern.compile("[\\p{L}\\p{N}_· -]{1,40}");
    private static final Pattern MULTIPLE_TOPICS = Pattern.compile(".*(?:以及|或者|同时|除了|或|和|与|的|都|只|通常|暂时).*");

    private AppItemRules() {}

    record Request(String identity, String label, String phrase, String front) {}
    private record Name(String text, String phrase, List<Map.Entry<String, String>> matches) {}
    private record Scope(Intake.Kind kind, String contains) {}
    private record Reminder(Scope scope, AgendaReminder change) {}

    static boolean asksForRule(String text) { return CUE.matcher(text).find(); }

    static Request read(String text, Map<String, String> applications) {
        String body = HEADER.matcher(text.strip()).replaceFirst("");
        if (OTHER_ACTION.matcher(body).find()) return null;
        var front = FRONT.matcher(body);
        String first = front.find() ? front.group(1) : "";
        if (!first.isEmpty()) body = body.substring(front.end());
        var flag = APP.matcher(body);
        boolean explicit = flag.find();
        if (explicit) body = body.substring(flag.end());

        var name = name(body, applications);
        if (name == null) {
            String input = Intake.normalize(body);
            if (asksForRule(first + body) && (explicit || applications.entrySet().stream()
                    .flatMap(entry -> java.util.stream.Stream.of(entry.getKey(), entry.getValue()))
                    .filter(value -> !AppNotice.builtIn(value)).map(Intake::normalize)
                    .anyMatch(value -> !value.isEmpty() && input.startsWith(value)))) {
                throw new IllegalArgumentException("请用已接入的应用全名或系统标识，写明要调整哪一类事项。");
            }
            return null;
        }
        if (!asksForRule(first + name.phrase)) return null;
        String normalized = Intake.normalize(name.text);
        if (!explicit && AppNotice.builtIn(normalized)) return null;
        if (name.matches.size() > 1) {
            throw new IllegalArgumentException("找到同名应用，请用包名或 Windows 应用标识指定。");
        }
        if (name.matches.isEmpty()) {
            if (!explicit && (STANDARD_TARGET.matcher(normalized).matches() || DESCRIPTIVE_TARGET.matcher(normalized).matches())) return null;
            if (name.text.length() > 120) throw new IllegalArgumentException("请填写已接入的应用名称或系统标识。");
            throw new IllegalArgumentException("本机还没有确认「" + name.text + "」这一应用来源。请先汇入它的通知，或核对应用名和系统标识。");
        }
        var application = name.matches.get(0);
        return new Request(application.getKey(), application.getValue(), name.phrase, first);
    }

    private static Name name(String body, Map<String, String> applications) {
        var quoted = QUOTED_NAME.matcher(body);
        if (quoted.find()) {
            String text = InstructionMemory.unquote(quoted.group());
            String following = body.substring(quoted.end()).stripLeading();
            var separator = POSSESSIVE.matcher(following);
            if (separator.lookingAt()) following = following.substring(separator.end());
            return new Name(text, following, matches(text, applications));
        }
        Name first = null;
        Name exact = null;
        var boundaries = POSSESSIVE.matcher(body);
        while (boundaries.find()) {
            String text = body.substring(0, boundaries.start()).strip();
            if (text.isEmpty()) continue;
            String phrase = body.substring(boundaries.end());
            var found = new Name(text, phrase, matches(text, applications));
            if (first == null) first = found;
            if (!found.matches.isEmpty()) exact = found;
        }
        if (exact != null) return exact;
        for (int i = 0; i < body.length(); i++) {
            if (!Character.isWhitespace(body.charAt(i))) continue;
            String text = body.substring(0, i).strip();
            var matches = matches(text, applications);
            if (!matches.isEmpty()) exact = new Name(text, body.substring(i).strip(), matches);
        }
        if (exact != null) return exact;
        int longest = 0;
        for (var application : applications.entrySet()) {
            for (String value : List.of(application.getKey(), application.getValue())) {
                int limit = value.length();
                if (limit <= longest || limit >= body.length()) continue;
                String text = body.substring(0, limit);
                if (!Intake.normalize(value).equals(Intake.normalize(text))) continue;
                String phrase = body.substring(limit);
                if (!ATTACHED.matcher(phrase).find()) continue;
                exact = new Name(text, phrase, matches(text, applications));
                longest = limit;
            }
        }
        return exact == null ? first : exact;
    }

    private static List<Map.Entry<String, String>> matches(String text, Map<String, String> applications) {
        if (applications.containsKey(text)) return List.of(Map.entry(text, applications.get(text)));
        String normalized = Intake.normalize(text);
        var ids = applications.entrySet().stream().filter(entry -> Intake.normalize(entry.getKey()).equals(normalized)).collect(Collectors.toList());
        return ids.isEmpty() ? applications.entrySet().stream()
                .filter(entry -> Intake.normalize(entry.getValue()).equals(normalized)).collect(Collectors.toList()) : ids;
    }

    static ItemRules local(Request request, ItemRules current) {
        var scoped = current.forApplication(request.identity);
        String phrase = request.phrase.strip().replaceFirst("[。.!！?？]+$", "").replaceFirst("(?:吧|一下)$", "").strip();
        var order = ORDER.matcher(phrase);
        if (request.front.isEmpty() && order.matches()) {
            var scope = scope(order.group("topic"));
            if (scope != null) {
                String action = order.group("order");
                var priority = action.matches(HIGH) ? ItemRules.Priority.HIGH
                        : action.matches(LOW) ? ItemRules.Priority.LOW : ItemRules.Priority.NORMAL;
                return bind(request, current, edit(scoped, scope, priority, null));
            }
        }
        var reminder = reminder(request.front, phrase);
        if (reminder == null) return null;
        return bind(request, current, edit(scoped, reminder.scope, null, reminder.change));
    }

    private static Reminder reminder(String front, String phrase) {
        String topic;
        String change;
        if (!front.isEmpty()) {
            var ending = FRONT_REMINDER.matcher(phrase);
            if (!ending.matches()) return null;
            topic = ending.group(1);
            change = front + ending.group(2);
        } else {
            var expression = REMINDER.matcher(phrase);
            if (!expression.matches()) return null;
            topic = expression.group("topic");
            change = expression.group("change");
        }
        var scope = scope(topic);
        if (scope == null) return null;
        if (change.matches("不(?:再|需要)?提醒(?:我)?")) change = "不用提醒";
        var local = AgendaReminder.localItem(change, scope.kind);
        return local == null ? null : new Reminder(scope, local);
    }

    private static Scope scope(String raw) {
        String text = raw.strip().replaceFirst("^(?:所有|全部)\\s*", "").replaceFirst("的$", "").strip();
        String literal = InstructionMemory.unquote(text);
        if (literal.equals(text)) {
            if (text.matches("|事项|消息|通知")) return new Scope(null, "");
            for (var kind : Intake.Kind.values()) {
                if (text.matches(Pattern.quote(kind.label) + "(?:事项|通知)?")) return new Scope(kind, "");
            }
            if (text.matches("(?:活动)?报名(?:事项|通知)?")) return new Scope(Intake.Kind.EVENT, "");
            if (text.matches("(?:会议|日程)(?:事项|通知)?")) return new Scope(Intake.Kind.SCHEDULE, "");
            text = text.replaceFirst("(?:通知|事项)$", "");
            if (!TOPIC.matcher(text).matches() || MULTIPLE_TOPICS.matcher(text).matches()) return null;
            literal = text;
        }
        return literal.isBlank() || literal.length() > 40 || literal.codePoints().anyMatch(Character::isISOControl)
                ? null : new Scope(null, literal);
    }

    private static ItemRules edit(ItemRules scoped, Scope scope, ItemRules.Priority priority, AgendaReminder reminder) {
        var rows = new ArrayList<ItemRules.Rule>();
        int position = -1;
        for (var rule : scoped.rules()) {
            if (rule.originalText() == null && rule.kind() == scope.kind && Intake.normalize(rule.contains()).equals(Intake.normalize(scope.contains))
                    && rule.timing() == null) {
                if (priority != null && rule.priority() != null || reminder != null && rule.reminderMinutes() != null) position = rows.size();
                var priorPriority = priority == null ? rule.priority() : null;
                var priorReminder = reminder == null ? rule.reminderMinutes() : null;
                if (!rule.title().isEmpty() || priorPriority != null || priorReminder != null) {
                    rows.add(new ItemRules.Rule(rule.kind(), null, rule.contains(), null, rule.title(), priorPriority, "", priorReminder));
                }
            } else rows.add(rule);
        }
        Integer minutes = reminder == null ? null : reminder.minutes();
        if (priority != null || minutes != null) {
            rows.add(position < 0 ? rows.size() : position,
                    new ItemRules.Rule(scope.kind, null, scope.contains, null, "", priority, "", minutes));
        }
        return new ItemRules(rows);
    }

    static ItemRules model(String model, Request request, ItemRules current, InstructionPlan.Complete complete) throws Exception {
        var local = local(request, current);
        if (local != null) return local;
        var projected = current.forApplication(request.identity);
        String instruction = request.front + request.phrase;
        var prompt = ItemRules.request(model, instruction, projected, "", "", InstructionMemory.empty());
        var system = prompt.getJSONArray("messages").getJSONObject(0);
        system.put("content", system.getString("content") + """

                The device already selected exactly one application. All requested rules are scoped to that application.
                Do not output source, application identity, or deadlineMarker. Preserve unrelated current rules for this
                application. When the user specifies a topic such as 审批 or 报销, retain the literal topic as contains unless
                a supported kind expresses exactly the same condition. Never expand a named topic to all notifications.
                Keep any existing rows with originalText unchanged.
                """);
        var next = ItemRules.applicationResponse(complete.run(prompt));
        var priorOriginalRules = projected.rules().stream().filter(rule -> rule.originalText() != null).collect(Collectors.toList());
        var nextOriginalRules = next.rules().stream().filter(rule -> rule.originalText() != null).collect(Collectors.toList());
        if (!priorOriginalRules.equals(nextOriginalRules)) throw new IllegalArgumentException("未能保留已确认的原文条件，请重新说明要调整的规则。");
        var action = CUE.matcher(request.phrase);
        if (request.front.isEmpty() && action.find()) {
            var topic = scope(request.phrase.substring(0, action.start()).replaceFirst("都$", ""));
            if (topic != null && (topic.kind != null || !topic.contains.isEmpty())) {
                boolean broadened = next.rules().stream().filter(rule -> !projected.rules().contains(rule))
                        .anyMatch(rule -> topic.kind != null && rule.kind() != topic.kind
                                || !topic.contains.isEmpty() && !Intake.normalize(topic.contains).equals(Intake.normalize(rule.contains())));
                if (broadened) throw new IllegalArgumentException("未能核对这条规则的事项范围。请写明应用名称和要处理的主题。");
            }
        }
        return bind(request, current, next);
    }

    private static ItemRules bind(Request request, ItemRules current, ItemRules projected) {
        return current.withApplication(AppAgenda.application(request.identity, request.label), projected);
    }
}
