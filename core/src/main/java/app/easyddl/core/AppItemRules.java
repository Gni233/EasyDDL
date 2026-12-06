package app.easyddl.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.json.JSONObject;

/** Binds an explicit application name before compiling its item behavior. */
final class AppItemRules {
    private static final String HIGH = "(?:(?:排|放)(?:在|到)?(?:最)?前(?:面|边)?|往前排|靠前|优先(?:显示|排序)?|置顶)";
    private static final String LOW = "(?:(?:排|放)(?:在|到)?(?:最)?后(?:面|边)?|往后排|靠后|降低优先级)";
    private static final String NORMAL = "(?:(?:设为|改为)(?:普通|正常)排序)";
    private static final Pattern ORDER = Pattern.compile("^(?<topic>.*?)(?:都)?\\s*(?<order>" + HIGH + "|" + LOW + "|" + NORMAL + ")$");
    private static final Pattern REMINDER = Pattern.compile("^(?<topic>.*?)(?:都)?\\s*(?<change>(?:提前|截止(?:时间)?前|到期前|"
            + "关闭|取消|不用|不再|不需要|不要|不|别|恢复)[^。！？!?]{0,38}提醒(?:我)?)$");
    private static final Pattern CUE = Pattern.compile(HIGH + "|" + LOW + "|排序|标题(?:格式|改|用|换|加|前|后|开头|结尾|显示|都|包含|写|统一|设|调整)"
            + "|(?:提前|到期前|截止(?:时间)?前|关闭|取消|不|别|恢复)[^，,；;。！？!?]{0,42}提醒|提醒(?:时间|改|设)");
    private static final String LEAD = "(?:(?:请|帮我|我想|我希望|以后|今后|将来|同时|另外|并且|并|把|将|让|只给|给|再)\\s*){0,8}";
    private static final Pattern HEADER = Pattern.compile("^(?:事项规则\\s*[:：]?\\s*)?" + LEAD);
    private static final Pattern OTHER_ACTION = Pattern.compile("^(?:汇入|接入|收集|收录|跟进|同步|查查|查一下|看看|查看|列出|核对|为什么|记住|记下|清除|删除|停用)");
    private static final Pattern APP = Pattern.compile("^应用(?:程序)?(?=\\s|[「『“‘\"])\\s*");
    private static final Pattern FRONT = Pattern.compile("^(关闭|取消|恢复)\\s*");
    private static final Pattern FRONT_REMINDER = Pattern.compile("^(.*?)(?:的)?((?:默认|原来(?:的)?|截止)?提醒)$");
    private static final Pattern QUOTED_NAME = Pattern.compile("^(?:「[^」]+」|『[^』]+』|“[^”]+”|‘[^’]+’|\"[^\"]+\")");
    private static final Pattern POSSESSIVE = Pattern.compile("\\s*(?:里面的|里边的|中的|上的|里的|的)\\s*");
    private static final Pattern STANDARD_TARGET = Pattern.compile(
            "(?:网页|网站|日历|课程平台|手动导入|系统通知|作业|报名(?:通知|事项)?|资料(?:事项)?|其他(?:主题)?事项|日程|"
            + "刚才|前面|之前|上次|刚才那类|(?:上|下|本|这)周|今天|明天|昨天|"
            + "(?:未来|近期|近|最近|接下来)(?:[0-9一二两三四五六七八九十]+[天日周])?"
            + "|(?:有|没有|无)(?:明确)?(?:截止)?日期|有截止时间|没截止时间|已(?:完成|处理|提交)|未(?:完成|处理|提交)"
            + "|.*(?:课程|课堂|学科|班级|课|群|群聊|学期|官网|公告栏)|(?:qq|tim|微信)(?:\\s*群.*)|https://.*)");
    private static final Pattern DESCRIPTIVE_TARGET = Pattern.compile(
            "(?:(?:原始)?(?:标题|正文|内容|原文|名称|通知(?:内容|标题))\\s*(?:中|里)?\\s*"
            + "(?:不包含|不含|包含|包括|含有|含|带有|带|写有|提到|有|是|为|以)\\s*\\S.*"
            + "|(?:有|没有|无|带有|带|不带)(?:明确)?(?:截止日期|截止时间|到期时间|链接|附件|提交入口)"
            + "|待(?:处理|确认|提交)|刚(?:发布|收到)|(?:我|自己)发(?:布)?|.+(?:相关|有关))");
    private static final String ATTACHED_TOPIC = "(?:审批|报销|作业|(?:活动)?报名|资料|会议|日程|通知|事项)(?:通知|事项)?";
    private static final Pattern ATTACHED = Pattern.compile("^(?:" + ATTACHED_TOPIC
            + "(?:都|的)?\\s*)?(?=(?:" + CUE.pattern() + "))");
    private static final String ORIGINAL_WORDS = "(?:(?:同时\\s*)?(?:包含|含有|含|有))";
    private static final String EXCLUSION = "(?:不包含|不含|不包括|排除)";
    private static final Pattern ORIGINAL_CUE = Pattern.compile("原文(?:中|里)?\\s*(?:" + ORIGINAL_WORDS
            + "|同时|必须|需要|没有|不包含|不含|不包括|排除|涉及|提到|出现)");
    private static final Pattern ATTACHED_ORIGINAL = Pattern.compile("^(?:" + ATTACHED_TOPIC + ")?\\s*原文(?:中|里)?\\s*" + ORIGINAL_WORDS);
    private static final String TERM = "(?:「[^」\\r\\n]{1,24}」|『[^』\\r\\n]{1,24}』|“[^”\\r\\n]{1,24}”|‘[^’\\r\\n]{1,24}’|\"[^\"\\r\\n]{1,24}\")";
    private static final Pattern WORDS = Pattern.compile(TERM + "(?:\\s*(?:以及|和|与|及|、|并且|且)\\s*(?:含有|包含|含|有)?\\s*" + TERM + ")*");
    private static final Pattern WORD = Pattern.compile(TERM);
    private static final Pattern ORIGINAL_HEAD = Pattern.compile("^(.*?)\\s*原文(?:中|里)?\\s*" + ORIGINAL_WORDS + "\\s*");
    private static final Pattern ORIGINAL_EXCLUSION = Pattern.compile("^[，,、]?\\s*(?:并且|而且|且|并)?\\s*" + EXCLUSION + "\\s*");
    private static final Pattern PRESERVE_TAIL = Pattern.compile("[，,；;、]\\s*(?:其它|其他|其余)(?:事项|规则)?\\s*(?:仍|继续|都)?\\s*"
            + "(?:按照|按)(?:原有|原来(?:的)?|之前的|原)规则[。！!\\s]*$");
    private static final Pattern ACTION_LEAD = Pattern.compile("^[，,、]?\\s*(?:时|的事项|的通知|的消息)?\\s*(?:就|则)?\\s*");
    private static final Pattern TITLE_ACTION = Pattern.compile("^(?:(?:把|将|给)\\s*(?:(?:这些|该|它的)\\s*(?:事项)?\\s*)?(?:的)?\\s*)?"
            + "标题(?:格式|改|用|换|加|前|后|开头|结尾|显示|都|写|统一|设|调整).*");
    private static final Pattern REMINDER_ACTION = Pattern.compile("^(?:(?:提前|到期前|截止(?:时间)?前|关闭|取消|恢复).{0,60}提醒(?:我)?"
            + "|提醒时间(?:改|设|调整).{1,60})$");
    private static final Pattern PRIORITY_ACTION = Pattern.compile("^排序(?:改为|设为|使用|用).*优先级$");
    private static final Pattern EXTRA_RULE_ACTION = Pattern.compile("[，,；;。]|(?:同时|并且|并|以及|或者|还要|再)\\s*(?:把|将|给|设置|排|放|提前|标题|提醒|排序|置顶)");
    private static final Pattern QUOTED_TEXT = Pattern.compile("「[^」]*」|『[^』]*』|“[^”]*”|‘[^’]*’|\"[^\"]*\"");
    private static final String QUOTED_FIELD = "⟦引用字段⟧";
    private static final String DEADLINE = "截止(?:时间|日期|时刻)?";
    private static final String READ_FIELD = "(?:提取|读取|查找|找|识别|解析)";
    private static final String USE_FIELD = "(?:就是|是|为|作为|当作|设为|取作|" + READ_FIELD + ")";
    private static final String AFTER_FIELD = "(?:后面|之后|后)\\s*(?:的?\\s*(?:日期|时间|时刻|值)\\s*)?";
    private static final Pattern DEADLINE_RULE = Pattern.compile("截止提示语|(?:" + AFTER_FIELD + "|" + QUOTED_FIELD + "\\s*)"
            + USE_FIELD + "\\s*" + DEADLINE
            + "|" + READ_FIELD + "\\s*" + DEADLINE + "(?=\\s*(?:[，,；;。.!！?？]|(?:吧|一下)?$))"
            + "|" + DEADLINE + "\\s*(?:取自|读取自|提取自|从|按|根据)\\s*(?:原文(?:中|里)?的?\\s*)?" + QUOTED_FIELD);
    private static final Pattern DEADLINE_CONTINUATION = Pattern.compile("^(?:并|再|请|把|将|从|在|按|根据)?\\s*(?:原文(?:中|里)?\\s*)?"
            + "(?:" + TERM + "|(?:设置|修改|使用)?截止提示语|" + READ_FIELD + "\\s*" + DEADLINE + ")");
    private static final Pattern ATTACHED_DEADLINE = Pattern.compile("^(?:" + ATTACHED_TOPIC + "|签到(?:提醒|通知|事项)?)\\s*"
            + "(?=中|里|原文|的?截止提示语|(?:在|从|按|根据)?\\s*" + TERM + ")");
    private static final String DEADLINE_TOPIC = "(?<topic>.*?)\\s*";
    private static final String FIELD_TEXT = "(?<marker>" + TERM + ")";
    private static final String ORIGINAL_LOCATION = "(?:原文(?:中|里)?的?\\s*)?";
    private static final Pattern POSITIONED_FIELD = Pattern.compile("^" + DEADLINE_TOPIC
            + "(?:中|里|原文(?:中|里)?)?\\s*(?:[，,]\\s*)?(?:在|从)?\\s*" + ORIGINAL_LOCATION
            + FIELD_TEXT + "\\s*" + AFTER_FIELD + USE_FIELD + "\\s*" + DEADLINE + "$");
    private static final Pattern FIELD_WITH_ACTION = Pattern.compile("^" + DEADLINE_TOPIC
            + "(?:[，,]\\s*)?从\\s*" + ORIGINAL_LOCATION + FIELD_TEXT + "\\s*" + READ_FIELD + "\\s*" + DEADLINE + "$");
    private static final Pattern NAMED_FIELD = Pattern.compile("^" + DEADLINE_TOPIC
            + "(?:的)?(?:设置|修改|使用)?截止提示语\\s*(?:就是|是|为|设为|改为|用|使用|[:：])?\\s*" + FIELD_TEXT + "$");
    private static final Pattern FIELD_SOURCE = Pattern.compile("^" + DEADLINE_TOPIC + "(?:的)?" + DEADLINE
            + "\\s*(?:取自|读取自|提取自|从|按|根据)\\s*" + ORIGINAL_LOCATION + FIELD_TEXT + "$");
    private static final Pattern NON_DEADLINE_TOPIC = Pattern.compile("标题|不要|不再|不用|不必|别再|无需|停止|取消|停用|例如|比如|如果|假如");
    private static final Pattern TOPIC = Pattern.compile("[\\p{L}\\p{N}_· -]{1,40}");
    private static final Pattern MULTIPLE_TOPICS = Pattern.compile(".*(?:以及|或者|同时|除了|或|和|与|的|都|只|通常|暂时).*");

    private AppItemRules() {}

    record Request(String identity, String label, String phrase, String front) {}
    private record Name(String text, String phrase, List<Map.Entry<String, String>> matches) {}
    private record Scope(Intake.Kind kind, String contains, ItemRules.OriginalText originalText) {
        Scope(Intake.Kind kind, String contains) { this(kind, contains, null); }

        boolean matches(ItemRules.Rule rule) {
            return rule.kind() == kind && rule.timing() == null && Intake.normalize(rule.contains()).equals(Intake.normalize(contains))
                    && (originalText == null ? rule.originalText() == null : originalText.sameWords(rule.originalText()));
        }
    }
    private record Reminder(Scope scope, AgendaReminder change) {}
    private record Compound(Scope scope, String action) {}
    private record DeadlineSetting(String topic, String marker, ItemRules.OriginalText condition) {}
    private enum Action { TITLE, PRIORITY, REMINDER }

    static boolean asksForRule(String text) { return CUE.matcher(text).find() || deadlineRule(text); }
    static boolean deadlineRule(String text) { return DEADLINE_RULE.matcher(QUOTED_TEXT.matcher(text).replaceAll(QUOTED_FIELD)).find(); }
    static boolean continuesDeadline(String text) { return DEADLINE_CONTINUATION.matcher(text).find() && deadlineRule(text); }
    static boolean mentionsOriginal(String text) { return ORIGINAL_CUE.matcher(QUOTED_TEXT.matcher(text).replaceAll(" ")).find(); }
    static boolean continuesOriginal(String text) { return ORIGINAL_EXCLUSION.matcher(text).find(); }
    static String withoutPreserveTail(String text) { return PRESERVE_TAIL.matcher(text).replaceFirst(""); }
    static boolean isOriginalAction(String text) {
        return deadlineRule(text) || priority(text) != null || TITLE_ACTION.matcher(text).matches() || PRIORITY_ACTION.matcher(text).matches()
                || REMINDER_ACTION.matcher(text).matches() || localReminder(text, null) != null;
    }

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
            if (mentionsOriginal(body)) throw new IllegalArgumentException("请写明已接入的应用全名或系统标识，再设置原文条件。");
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
        if (!explicit && AppNotice.builtIn(normalized)) {
            if (mentionsOriginal(name.phrase)) throw new IllegalArgumentException("请为原文条件指定已接入的应用。");
            return null;
        }
        if (name.matches.size() > 1) {
            throw new IllegalArgumentException("找到同名应用，请用包名或 Windows 应用标识指定。");
        }
        if (name.matches.isEmpty()) {
            if (!explicit && (STANDARD_TARGET.matcher(normalized).matches() || DESCRIPTIVE_TARGET.matcher(normalized).matches()
                    || deadlineRule(body) && QUOTED_TEXT.matcher(name.text).find())) return null;
            if (name.text.length() > 120) throw new IllegalArgumentException("请填写已接入的应用名称或系统标识。");
            throw new IllegalArgumentException("本机还没有确认「" + name.text + "」这一应用来源。请先汇入它的通知，或核对应用名和系统标识。");
        }
        var application = name.matches.get(0);
        return new Request(application.getKey(), application.getValue(), name.phrase, first);
    }

    private static Name name(String body, Map<String, String> applications) {
        var quoted = QUOTED_NAME.matcher(body);
        if (quoted.find()) {
            String text = body.substring(1, quoted.end() - 1);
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
                if (!ATTACHED.matcher(phrase).find() && !ATTACHED_ORIGINAL.matcher(phrase).find()
                        && !(deadlineRule(phrase) && ATTACHED_DEADLINE.matcher(phrase).find()) && !continuesDeadline(phrase)) continue;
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

    static AppDeadlineRequest deadlineLearningTarget(String target, Map<String, String> applications) {
        String suffix = "截止提示语";
        var request = read(target.strip() + " " + suffix, applications);
        if (request == null || !request.front.isEmpty()) throw new IllegalArgumentException(AppDeadlineRequest.scopeHelp());
        String targetPhrase = request.phrase.substring(0, request.phrase.length() - suffix.length());
        var scope = scope(targetPhrase);
        if (scope == null || scope.kind != null && scope.kind != Intake.Kind.OTHER || scope.contains.isBlank()
                || NON_DEADLINE_TOPIC.matcher(scope.contains).find()) throw new IllegalArgumentException(AppDeadlineRequest.scopeHelp());
        return new AppDeadlineRequest(request.identity, AppAgenda.application(request.identity, request.label), scope.contains);
    }

    static void requireSupported(Request request) {
        deadlineSetting(request);
    }

    static ItemRules local(Request request, ItemRules current) {
        var deadline = deadlineSetting(request);
        if (deadline != null) {
            var app = AppAgenda.application(request.identity, request.label);
            return current.withApplicationDeadlineMarker(app, deadline.topic, deadline.marker, deadline.condition);
        }
        var scoped = current.forApplication(request.identity);
        String phrase = phrase(request);
        var compound = compound(phrase);
        if (compound != null) {
            if (!request.front.isEmpty()) throw originalConditionError();
            String action = compound.action;
            var priority = priority(action);
            if (priority != null) return bind(request, current, edit(scoped, compound.scope, null, priority, null));
            var reminder = localReminder(action, compound.scope.kind);
            if (reminder != null) return bind(request, current, edit(scoped, compound.scope, null, null, reminder));
            actionType(action);
            return null;
        }
        var order = ORDER.matcher(phrase);
        if (request.front.isEmpty() && order.matches()) {
            var scope = scope(order.group("topic"));
            if (scope != null) {
                return bind(request, current, edit(scoped, scope, null, priority(order.group("order")), null));
            }
        }
        var reminder = reminder(request.front, phrase);
        if (reminder == null) return null;
        return bind(request, current, edit(scoped, reminder.scope, null, null, reminder.change));
    }

    private static String phrase(Request request) {
        return request.phrase.strip().replaceFirst("[。.!！?？]+$", "").replaceFirst("(?:吧|一下)$", "").strip();
    }

    private static DeadlineSetting deadlineSetting(Request request) {
        String text = phrase(request);
        if (!deadlineRule(text)) return null;
        var conditional = compound(text);
        String action = conditional == null ? text : conditional.action;
        for (var pattern : List.of(POSITIONED_FIELD, FIELD_WITH_ACTION, NAMED_FIELD, FIELD_SOURCE)) {
            var found = pattern.matcher(action);
            if (!found.matches() || !request.front.isEmpty()) continue;
            String topic = found.group("topic").strip();
            if (conditional != null && !topic.isEmpty()) break;
            var scope = conditional == null ? scope(topic) : conditional.scope;
            if (scope == null || NON_DEADLINE_TOPIC.matcher(scope.contains).find()) break;
            if (scope.kind != null && scope.kind != Intake.Kind.OTHER) {
                throw new IllegalArgumentException("应用原文的截止提示语目前适用于其他事项，例如该应用的审批或签到通知。");
            }
            String literal = found.group("marker");
            String marker = literal.substring(1, literal.length() - 1).strip();
            if (marker.length() < 2 || marker.codePoints().anyMatch(Character::isISOControl)
                    || Intake.normalize(marker).replaceFirst("\\s*:$", "").isBlank()) break;
            return new DeadlineSetting(scope.contains, marker, scope.originalText);
        }
        throw new IllegalArgumentException("请写明应用通知范围，并用引号标出原文中紧接截止时间的提示语。");
    }

    private static ItemRules.Priority priority(String text) {
        if (text.matches(HIGH)) return ItemRules.Priority.HIGH;
        if (text.matches(LOW)) return ItemRules.Priority.LOW;
        return text.matches(NORMAL) ? ItemRules.Priority.NORMAL : null;
    }

    private static Compound compound(String text) {
        if (!mentionsOriginal(text)) return null;
        var start = ORIGINAL_HEAD.matcher(text);
        if (!start.find()) throw originalConditionError();
        var topic = scope(start.group(1));
        if (topic == null) throw originalConditionError();
        var required = WORDS.matcher(text).region(start.end(), text.length());
        if (!required.lookingAt()) throw originalConditionError();
        int end = required.end();
        List<String> excluded = List.of();
        var exclusion = ORIGINAL_EXCLUSION.matcher(text).region(end, text.length());
        if (exclusion.lookingAt()) {
            var negative = WORDS.matcher(text).region(exclusion.end(), text.length());
            if (!negative.lookingAt()) throw originalConditionError();
            excluded = quotedWords(negative.group());
            end = negative.end();
        }
        String action = ACTION_LEAD.matcher(text.substring(end)).replaceFirst("").strip();
        var filter = new ItemRules.OriginalText(quotedWords(required.group()), excluded);
        return new Compound(new Scope(topic.kind, topic.contains, filter), action);
    }

    private static List<String> quotedWords(String text) {
        var words = new ArrayList<String>();
        var matcher = WORD.matcher(text);
        while (matcher.find()) words.add(text.substring(matcher.start() + 1, matcher.end() - 1));
        return words;
    }

    private static IllegalArgumentException originalConditionError() {
        return new IllegalArgumentException("请用引号标出原文必含和排除的词，并写明一种要执行的动作。");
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
        var local = localReminder(change, scope.kind);
        return local == null ? null : new Reminder(scope, local);
    }

    private static AgendaReminder localReminder(String change, Intake.Kind kind) {
        if (change.matches("不(?:再|需要)?提醒(?:我)?")) change = "不用提醒";
        return AgendaReminder.localItem(change, kind);
    }

    private static Scope scope(String raw) {
        String text = raw.strip().replaceFirst("^(?:所有|全部)\\s*", "").replaceFirst("的$", "").strip();
        String literal = QUOTED_NAME.matcher(text).matches() ? text.substring(1, text.length() - 1) : text;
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

    private static ItemRules edit(ItemRules scoped, Scope scope, String title, ItemRules.Priority priority, AgendaReminder reminder) {
        var rows = new ArrayList<ItemRules.Rule>();
        int position = -1;
        var originalText = scope.originalText;
        for (var rule : scoped.rules()) {
            if (scope.matches(rule)) {
                originalText = rule.originalText();
                if (title != null && !rule.title().isEmpty() || priority != null && rule.priority() != null
                        || reminder != null && rule.reminderMinutes() != null) position = rows.size();
                var priorTitle = title == null ? rule.title() : "";
                var priorPriority = priority == null ? rule.priority() : null;
                var priorReminder = reminder == null ? rule.reminderMinutes() : null;
                if (!priorTitle.isEmpty() || priorPriority != null || priorReminder != null) {
                    rows.add(new ItemRules.Rule(rule.kind(), null, rule.contains(), null, priorTitle, priorPriority, "", priorReminder,
                            null, rule.originalText(), priorReminder == null ? List.of() : rule.reminderOffsets()));
                }
            } else rows.add(rule);
        }
        Integer minutes = reminder == null ? null : reminder.minutes();
        if (title != null || priority != null || minutes != null) {
            rows.add(position < 0 ? rows.size() : position,
                    new ItemRules.Rule(scope.kind, null, scope.contains, null, title == null ? "" : title, priority, "", minutes,
                            null, originalText));
        }
        return new ItemRules(rows);
    }

    static ItemRules model(String model, Request request, ItemRules current, InstructionPlan.Complete complete) throws Exception {
        var local = local(request, current);
        if (local != null) return local;
        var compound = compound(phrase(request));
        if (compound != null) return modelCompound(model, request, current, compound, complete);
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

    private static ItemRules modelCompound(String model, Request request, ItemRules current, Compound compound,
                                          InstructionPlan.Complete complete) throws Exception {
        Action action = actionType(compound.action);
        var scope = compound.scope;
        var condition = new ItemRules.Rule(scope.kind, null, scope.contains, null, "", null, "", null, null, scope.originalText);
        var prompt = ItemRules.request(model, compound.action, ItemRules.empty(), "", "", InstructionMemory.empty());
        var messages = prompt.getJSONArray("messages");
        var system = messages.getJSONObject(0);
        system.put("content", """
                Propose exactly one item rule in {"rules":[{...}]} for the requested action. Copy every field in confirmedScope
                unchanged, including originalText.all and originalText.none. Add exactly one field for the requested action.
                The allowed action is given as actionField. For title retain {title}, optionally using {date}, {course}, {source},
                or {kind}; priority is HIGH, NORMAL or LOW; reminderMinutes is an integer from 0 to 10080. Never add an app,
                source, deadlineMarker, timing field or any other rule. If the action cannot be expressed, return {"unsupported":true}.
                """);
        String field = switch (action) { case TITLE -> "title"; case PRIORITY -> "priority"; case REMINDER -> "reminderMinutes"; };
        var user = new JSONObject().put("instruction", compound.action).put("actionField", field)
                .put("confirmedScope", new ItemRules(List.of(condition)).json().getJSONArray("rules").getJSONObject(0));
        messages.getJSONObject(1).put("content", user.toString());
        var response = ModelRules.object(complete.run(prompt));
        if (!response.has("unsupported") && (response.length() != 1 || response.getJSONArray("rules").length() != 1)) throw originalScopeError();
        var proposed = ItemRules.applicationResponse(response.toString());
        var rule = proposed.rules().get(0);
        boolean hasTitle = !rule.title().isEmpty();
        boolean hasPriority = rule.priority() != null;
        boolean hasReminder = rule.reminderMinutes() != null;
        if (!scope.matches(rule) || rule.source() != null || !rule.deadlineMarker().isEmpty()
                || hasTitle != (action == Action.TITLE) || hasPriority != (action == Action.PRIORITY) || hasReminder != (action == Action.REMINDER)) {
            throw originalScopeError();
        }
        if (!rule.reminderOffsets().isEmpty()) throw new IllegalArgumentException("请将多次提醒设为按事项类型生效的规则。");
        var scoped = current.forApplication(request.identity);
        var reminder = hasReminder ? new AgendaReminder(rule.reminderMinutes(), scope.kind) : null;
        return bind(request, current, edit(scoped, scope, hasTitle ? rule.title() : null, rule.priority(), reminder));
    }

    private static Action actionType(String text) {
        if (!EXTRA_RULE_ACTION.matcher(QUOTED_TEXT.matcher(text).replaceAll(" ")).find()) {
            if (TITLE_ACTION.matcher(text).matches()) return Action.TITLE;
            if (PRIORITY_ACTION.matcher(text).matches()) return Action.PRIORITY;
            if (REMINDER_ACTION.matcher(text).matches()) return Action.REMINDER;
        }
        throw originalConditionError();
    }

    private static IllegalArgumentException originalScopeError() {
        return new IllegalArgumentException("模型提案没有保留完整的原文条件和动作，请重新生成。");
    }

    private static ItemRules bind(Request request, ItemRules current, ItemRules projected) {
        return current.withApplication(AppAgenda.application(request.identity, request.label), projected);
    }
}
