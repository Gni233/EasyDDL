package app.easyddl.windows;

import app.easyddl.core.AgendaItemAction;
import app.easyddl.core.AgendaReminder;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.DeadlineFollowUp;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.Intake;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.UcasLecturePortal;
import app.easyddl.core.harness.Proposal;
import app.easyddl.core.harness.Tool;
import app.easyddl.core.harness.Workspace;
import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Exposes the Windows inbox to the harness as a small, typed tool set. */
final class HarnessWorkspace implements Workspace {
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final java.util.regex.Pattern MESSAGE_DAY = java.util.regex.Pattern.compile(
            "(?:\\d{4}[年./-])?\\d{1,2}\\s*[月./-]\\s*\\d{1,2}(?:[日号]|(?!\\d))");
    private static final java.util.regex.Pattern DECLINED_CHECK = java.util.regex.Pattern.compile(
            "(?:不要|别|不必|无需|先不|暂停)[^。！？]{0,8}(?:补查|补收|重查|重新检查|检查聊天历史)");

    private final String instruction;
    private final DesktopInbox inbox;
    private final ZoneId zone;
    private final boolean mayRequestEffort;

    HarnessWorkspace(DesktopInbox inbox, ZoneId zone, String instruction) {
        this(inbox, zone, instruction, true);
    }

    HarnessWorkspace(DesktopInbox inbox, ZoneId zone, String instruction, boolean mayRequestEffort) {
        this.instruction = Intake.normalize(instruction);
        this.inbox = inbox;
        this.zone = zone;
        this.mayRequestEffort = mayRequestEffort && AgentEffort.depthRequested(this.instruction);
    }

    @Override public List<Tool> tools() {
        var available = new ArrayList<>(List.of(listItems(), readItem(), intakeCoverage(), proposeRulePlan(),
                proposeChatCheck(), proposeDeadline(), proposeStatus(), proposeReminder(), UcasLecturePortal.tool(instruction),
                InterfaceStyle.tool(inbox.directory(), DesktopAppearance.read(inbox.directory()).palette(), instruction)));
        if (mayRequestEffort) available.add(requestReasoningEffort());
        return List.copyOf(available);
    }

    private Tool proposeRulePlan() {
        return tool("propose_rule_plan", "为用户原话生成持续汇入、标题格式或多次提醒的规则预览。无需读取或逐条修改已有事项。",
                objectSchema(new JSONObject()), Tool.Mode.PROPOSE, arguments -> {
            if (arguments.length() != 0) throw new IllegalArgumentException("这项操作使用用户原来的要求，无需参数。");
            if (!InstructionPlan.requestsRulePlan(instruction)) {
                throw new IllegalArgumentException("请由用户明确要求长期生效的汇入、标题、排序或提醒规则。");
            }
            return Tool.Outcome.propose(new JSONObject(),
                    new Proposal("propose_rule_plan", "准备汇入和事项规则预览", arguments, null, null));
        });
    }

    private Tool requestReasoningEffort() {
        var levels = new JSONArray(List.of("high", "xhigh", "max"));
        var parameters = objectSchema(new JSONObject().put("effort",
                new JSONObject().put("type", "string").put("enum", levels))).put("required", new JSONArray(List.of("effort")));
        return tool("request_reasoning_effort", "只为用户明确要求深入开发或排查的当前问题，请用户批准更高的思考强度。",
                parameters, Tool.Mode.PROPOSE, arguments -> {
            var effort = AgentEffort.from(arguments.optString("effort"));
            return Tool.Outcome.propose(new JSONObject(), new Proposal("request_reasoning_effort",
                    "把这次的思考强度调到 " + effort.parameter() + " 再继续？", arguments, null, effort));
        });
    }

    @Override public JSONObject context() throws org.json.JSONException {
        return new JSONObject().put("today", LocalDate.now(zone).toString()).put("zone", zone.getId())
                .put("interface", InterfaceStyle.read(inbox.directory())
                        .context(DesktopAppearance.read(inbox.directory()).palette(), true))
                .put("homeworkMerge", "应用会按可靠证据自动合并同一份作业，保留各来源。");
    }

    private Tool listItems() {
        var parameters = objectSchema(new JSONObject()
                .put("status", string("todo、done 或 all（默认 todo）"))
                .put("from", string("起始日期 YYYY-MM-DD，按截止日筛选"))
                .put("to", string("结束日期 YYYY-MM-DD，按截止日筛选"))
                .put("kind", string("作业、报名、资料、日程或枚举名"))
                .put("keyword", string("事项标题中的关键词"))
                .put("limit", integer("最多返回条数，默认 20，上限 50")));
        return tool("list_items", "列出本机事项，按截止时间排序。", parameters, Tool.Mode.READ, arguments -> {
            String status = arguments.optString("status", "todo").toLowerCase(Locale.ROOT);
            String keyword = arguments.optString("keyword", "").strip();
            Intake.Kind kind = arguments.has("kind") && !arguments.isNull("kind") ? kind(arguments.optString("kind")) : null;
            LocalDate from = arguments.has("from") && !arguments.isNull("from") ? LocalDate.parse(arguments.optString("from")) : null;
            LocalDate to = arguments.has("to") && !arguments.isNull("to") ? LocalDate.parse(arguments.optString("to")) : null;
            int limit = Math.max(1, Math.min(MAX_LIMIT, arguments.optInt("limit", DEFAULT_LIMIT)));

            if (!List.of("todo", "done", "all").contains(status) || from != null && to != null && from.isAfter(to)) {
                throw new IllegalArgumentException("请核对处理状态或日期范围。");
            }
            var roster = roster();
            record Dated(DesktopInbox.Item item, HomeworkDates.Date date) {}
            var candidates = new ArrayList<Dated>();
            for (var item : inbox.items()) {
                if (status.equals("todo") && item.done()) continue;
                if (status.equals("done") && !item.done()) continue;
                if (kind != null && item.kind() != kind) continue;
                if (!keyword.isEmpty() && !Intake.normalize(item.title()).contains(Intake.normalize(keyword))) continue;
                var date = inbox.effectiveDeadline(item, roster);
                LocalDate day = date == null ? null : date.day();
                if (from != null && (day == null || day.isBefore(from))) continue;
                if (to != null && (day == null || day.isAfter(to))) continue;
                candidates.add(new Dated(item, date));
            }
            candidates.sort(java.util.Comparator.comparingLong(value -> value.date() == null ? Long.MAX_VALUE : value.date().order(zone)));
            var items = new JSONArray();
            candidates.stream().limit(limit).forEach(value -> items.put(summary(value.item(), value.date())));
            return Tool.Outcome.read(new JSONObject()
                    .put("count", candidates.size()).put("returned", items.length())
                    .put("truncated", candidates.size() > items.length()).put("items", items));
        });
    }

    private Tool readItem() {
        var parameters = objectSchema(new JSONObject().put("id", integer("事项 id，来自 list_items")));
        return tool("read_item", "读取一项事项的摘要和来源类型。", parameters, Tool.Mode.READ, arguments -> {
            long id = requiredId(arguments);
            var item = inbox.items().stream().filter(value -> value.id() == id).findFirst().orElse(null);
            if (item == null) throw new IllegalArgumentException("找不到这条事项。");
            return Tool.Outcome.read(summary(item, inbox.effectiveDeadline(item, roster())));
        });
    }

    private Tool intakeCoverage() {
        var parameters = objectSchema(new JSONObject()
                .put("source", string("国科大在线、微信、QQ 或 all（默认 all）"))
                .put("group", string("指定群名，可省略")));
        return tool("intake_coverage", "读取课程和群聊覆盖，查看已观察到且与本学期课名匹配的群聊。没有匹配只表示目前缺少线索。", parameters, Tool.Mode.READ, arguments -> {
            String requested = arguments.optString("source", "all").strip();
            var group = ChatGroups.key(arguments.optString("group", ""));
            boolean all = requested.equalsIgnoreCase("all");
            boolean campus = requested.equals("国科大在线") || requested.equalsIgnoreCase("ucas");
            var sources = all ? List.of(Intake.Source.WECHAT, Intake.Source.QQ)
                    : campus ? List.<Intake.Source>of() : List.of(chatSource(requested));
            var result = new JSONArray();
            var courseRoster = CourseRoster.read(inbox.directory(), System.currentTimeMillis());
            var start = ChatHistory.homeworkStart(LocalDate.now(zone), null);
            long cutoff = start.atStartOfDay(zone).toInstant().toEpochMilli();
            if ((all && group.isEmpty()) || campus) result.put(campusCoverage());
            for (var source : sources) {
                var routes = inbox.rule().chatRoutes(source);
                var coverage = new JSONArray();
                var observedGroups = new java.util.LinkedHashSet<String>();
                for (var route : routes) {
                    if (!group.isEmpty() && !containsGroup(route, source, group)) continue;
                    var base = inbox.rule().forSource(source);
                    var path = ChatHistory.coverageFile(ChatHistory.historyFile(inbox.directory(), source), route, base);
                    var saved = ChatHistory.read(path);
                    var roster = route.currentQqCourses() ? courseRoster : null;
                    boolean current = saved.plan() != null && saved.plan().matches(route, configuredCourse(route, source), roster);
                    observedGroups.addAll(route.groups(source));
                    if (current) observedGroups.addAll(saved.bindings().values());
                    coverage.put(new JSONObject().put("state", current ? saved.state() : "")
                            .put("checkedAt", current && saved.checkedAt() > 0 ? when(saved.checkedAt()) : JSONObject.NULL)
                            .put("coveredThrough", current && saved.coveredThrough() != null ? saved.coveredThrough().toString() : JSONObject.NULL)
                            .put("partial", !current || saved.lastPartial()).put("checkedGroups", current ? saved.checkedGroups() : 0)
                            .put("pendingGroups", current ? saved.ambiguous().size() + saved.missing().size() : 0));
                }
                var matches = new JSONArray();
                if (courseRoster != null) {
                    var channel = DesktopInbox.Channel.valueOf(source.name());
                    inbox.items().stream().flatMap(item -> item.evidence().stream())
                            .filter(evidence -> evidence.channel() == channel && evidence.time() >= cutoff && !evidence.approximate())
                            .map(DesktopInbox.Evidence::origin).filter(name -> !name.isBlank()).forEach(observedGroups::add);
                    for (String name : observedGroups) {
                        String matched = courseRoster.courseForGroup(name);
                        if (matched != null) matches.put(new JSONObject().put("group", name).put("course", matched));
                        if (matches.length() >= 15) break;
                    }
                }
                result.put(new JSONObject().put("source", source.name()).put("configured", !routes.isEmpty()).put("scopes", coverage)
                        .put("observedCourseGroupCandidates", matches)
                        .put("homeworkHistoryStart", start.toString()));
            }
            return Tool.Outcome.read(new JSONObject().put("sources", result));
        });
    }

    private JSONObject campusCoverage() {
        var platform = ChaoxingConnect.Provider.UCAS;
        var rule = inbox.rule();
        var snapshot = new CourseSync(inbox.directory()).snapshot(platform);
        String scope = CourseProgress.hash(CourseProgress.scope(rule, CourseLinks.Provider.UCAS));
        return new JSONObject().put("source", platform.label)
                .put("configured", rule.courseHomework(CourseLinks.Provider.UCAS))
                .put("coverage", snapshot == null ? "还未检查课程" : snapshot.coverage(scope))
                .put("needsLogin", snapshot == null || snapshot.problem() == ChaoxingConnect.State.LOGIN);
    }

    private String configuredCourse(Intake.Rule route, Intake.Source source) {
        if (source != Intake.Source.QQ || route.currentQqCourses() || !route.groups(source).isEmpty()
                || !route.kinds().contains(Intake.Kind.HOMEWORK)) return "";
        try { return java.nio.file.Files.readString(inbox.directory().resolve("qq-homework-course.txt")).strip(); }
        catch (java.io.IOException unavailable) { return ""; }
    }

    private Tool proposeChatCheck() {
        var parameters = objectSchema(new JSONObject()
                .put("source", string("QQ 或微信，必须由用户指定"))
                .put("group", string("用户指定的群名，可省略")));
        return tool("propose_chat_check", "用户明确要求补收，或指明群聊来源和具体日期来找漏收通知时，提出需要用户确认的历史补查。", parameters, Tool.Mode.PROPOSE, arguments -> {
            var source = chatSource(arguments.optString("source", ""));
            if (!requestsChatCheck(source, instruction)) throw new IllegalArgumentException("请根据用户指定的来源和漏收线索提出补查。");
            var group = ChatGroups.key(arguments.optString("group", ""));
            var options = inbox.rule().chatRoutes(source);
            if (!group.isEmpty()) {
                if (!ChatGroups.key(instruction).contains(group)) throw new IllegalArgumentException("请由用户指定群名。");
                options = options.stream().filter(route -> route.groups(source).size() == 1 && containsGroup(route, source, group)).toList();
            }
            if (options.size() != 1) throw new IllegalArgumentException("请从来源页选择一个已配置的补查范围。");
            var route = options.getFirst();
            String summary = source == Intake.Source.QQ ? "确认补收 QQ 聊天历史" : "确认补收微信聊天历史";
            return Tool.Outcome.propose(new JSONObject(), new Proposal("propose_chat_check", summary, arguments, source, route));
        });
    }

    static boolean requestsChatCheck(Intake.Source source, String text) {
        text = Intake.normalize(text);
        return !DECLINED_CHECK.matcher(text).find()
                && (source == missingDatedChatNotice(text) || mentions(source, text)
                && text.matches("(?s).*(?:补查|补收|重新检查|重查|检查聊天历史).*"));
    }

    static Intake.Source missingDatedChatNotice(String text) {
        text = Intake.normalize(text);
        if (DECLINED_CHECK.matcher(text).find() || !MESSAGE_DAY.matcher(text).find()
                || !text.matches("(?s).*(?:没汇入|漏收|漏了|找不到|没找到|帮我找|查找|汇入|补查|补收).*")) return null;
        boolean qq = mentions(Intake.Source.QQ, text);
        boolean wechat = mentions(Intake.Source.WECHAT, text);
        return qq == wechat ? null : qq ? Intake.Source.QQ : Intake.Source.WECHAT;
    }

    private static boolean mentions(Intake.Source source, String text) {
        return source == Intake.Source.QQ && text.contains("qq") || source == Intake.Source.WECHAT && text.contains("微信");
    }

    private static boolean containsGroup(Intake.Rule route, Intake.Source source, String key) {
        return route.groups(source).stream().map(ChatGroups::key).anyMatch(key::equals);
    }

    private static Intake.Source chatSource(String value) {
        String text = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (text.equals("qq")) return Intake.Source.QQ;
        if (text.equals("wechat") || text.equals("微信")) return Intake.Source.WECHAT;
        throw new IllegalArgumentException("请指定 QQ 或微信。");
    }

    private Tool proposeDeadline() {
        var parameters = objectSchema(new JSONObject()
                .put("id", integer("事项 id"))
                .put("date", string("新截止日期 YYYY-MM-DD；与 time 一起使用"))
                .put("time", string("新截止时刻 HH:mm，可省略表示仅日期"))
                .put("text", string("中文时间表达，例如「周五晚上八点」；优先使用 date/time"))
                .put("reset", booleanType("true 表示恢复来源时间")));
        return tool("propose_deadline", "提出校正一项事项的截止时间，需用户确认。", parameters,
                Tool.Mode.PROPOSE, arguments -> {
                    requireRequested(DeadlineFollowUp.requested(instruction), "截止时间校正");
                    long id = requiredId(arguments);
                    var target = inbox.deadlineTarget(id);
                    if (target == null) throw new IllegalArgumentException("这条事项当前不能校正截止时间。");
                    long now = System.currentTimeMillis();
                    DeadlineEdit edit;
                    if (Boolean.TRUE.equals(arguments.optBoolean("reset", false))) {
                        edit = new DeadlineEdit(null, null);
                    } else if (arguments.has("date") && !arguments.isNull("date")) {
                        edit = absolute(arguments, now);
                    } else if (arguments.has("text") && !arguments.isNull("text")) {
                        edit = DeadlineEdit.local(arguments.optString("text"), now, zone);
                    } else {
                        throw new IllegalArgumentException("请提供新的日期，或说明如何校正。");
                    }
                    String deadline = edit.day() == null ? "恢复来源时间" : DeadlineEdit.display(edit.date(), zone);
                    String summary = "将「" + target.title() + "」的截止时间改为 " + deadline;
                    return Tool.Outcome.propose(new JSONObject().put("ok", true).put("summary", summary),
                            new Proposal("propose_deadline", summary, arguments, target, edit));
                });
    }

    private Tool proposeStatus() {
        var parameters = objectSchema(new JSONObject()
                .put("id", integer("事项 id"))
                .put("done", booleanType("true 标为已处理，false 恢复为待办")));
        return tool("propose_status", "提出修改一项事项的处理状态，需用户确认。", parameters,
                Tool.Mode.PROPOSE, arguments -> {
                    requireRequested(requestedAction() == AgendaItemAction.Type.STATUS, "处理状态修改");
                    long id = requiredId(arguments);
                    if (!arguments.has("done") || arguments.isNull("done")) throw new IllegalArgumentException("请说明要标记已处理还是恢复待办。");
                    if (!(arguments.opt("done") instanceof Boolean done)) throw new IllegalArgumentException("请提供有效的处理状态。");
                    var ref = inbox.itemRef(id);
                    if (ref == null) throw new IllegalArgumentException("找不到这条事项。");
                    var target = inbox.statusTarget(ref);
                    if (target == null) throw new IllegalArgumentException("这条事项当前不能修改处理状态。");
                    var edit = new AgendaStatus(done, target.kind());
                    if (!edit.applies(target)) throw new IllegalArgumentException("状态没有变化，或这条事项不支持这项操作。");
                    String summary = "将「" + target.title() + "」" + (done ? "标记为已处理" : "恢复为待办");
                    return Tool.Outcome.propose(new JSONObject().put("ok", true).put("summary", summary),
                            new Proposal("propose_status", summary, arguments, target, edit));
                });
    }

    private Tool proposeReminder() {
        var parameters = objectSchema(new JSONObject()
                .put("id", integer("事项 id"))
                .put("minutes", integer("提前多少分钟提醒；0 关闭；null 恢复默认")));
        return tool("propose_reminder", "提出修改一项事项的截止提醒，需用户确认。", parameters,
                Tool.Mode.PROPOSE, arguments -> {
                    requireRequested(requestedAction() == AgendaItemAction.Type.REMINDER, "截止提醒修改");
                    long id = requiredId(arguments);
                    if (!arguments.has("minutes")) throw new IllegalArgumentException("请说明提前多久提醒、关闭提醒或恢复默认。");
                    Integer minutes = null;
                    if (!arguments.isNull("minutes")) {
                        if (!(arguments.opt("minutes") instanceof Number amount)
                                || amount.doubleValue() != amount.intValue() || amount.intValue() < 0) {
                            throw new IllegalArgumentException("请提供有效的提醒分钟数。");
                        }
                        minutes = amount.intValue();
                    }
                    var target = inbox.reminderTarget(id, System.currentTimeMillis());
                    if (target == null) throw new IllegalArgumentException("这条事项当前没有可设置的截止时间提醒。");
                    var edit = new AgendaReminder(minutes, target.kind());
                    if (!edit.applies(target)) throw new IllegalArgumentException("提醒没有变化，或这条事项不支持这项操作。");
                    String summary = "将「" + target.title() + "」的提醒设为 " + edit.description();
                    return Tool.Outcome.propose(new JSONObject().put("ok", true).put("summary", summary),
                            new Proposal("propose_reminder", summary, arguments, target, edit));
                });
    }

    private AgendaItemAction.Type requestedAction() {
        try {
            var action = AgendaItemAction.read(instruction, true);
            return action == null ? null : action.type();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void requireRequested(boolean requested, String action) {
        if (!requested) throw new IllegalArgumentException("请由用户明确要求" + action + "。");
    }

    private DeadlineEdit absolute(JSONObject arguments, long now) {
        LocalDate day = LocalDate.parse(arguments.optString("date"));
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        if (day.isBefore(today.minusYears(2)) || day.isAfter(today.plusYears(2))) {
            throw new IllegalArgumentException("截止日期超出可校正的范围。");
        }
        String clock = arguments.optString("time", "").strip();
        if (clock.isEmpty()) return new DeadlineEdit(day, null);
        long time = day.atTime(LocalTime.parse(clock)).atZone(zone).toInstant().toEpochMilli();
        return new DeadlineEdit(day, time);
    }

    private CourseRoster roster() {
        return inbox.itemRules().rules().isEmpty() ? null : CourseRoster.read(inbox.directory(), System.currentTimeMillis());
    }

    private JSONObject summary(DesktopInbox.Item item, HomeworkDates.Date date) {
        var sources = item.evidence().stream().map(record -> record.channel().label).distinct().toList();
        String title = item.title().replaceAll("(?i)https?://\\S+", "").strip();
        return new JSONObject().put("id", item.id()).put("title", title.length() <= 180 ? title : title.substring(0, 180))
                .put("kind", item.kind().name()).put("kindLabel", item.kind().label)
                .put("day", date == null ? JSONObject.NULL : date.day().toString())
                .put("due", date == null || date.exactTime() == null ? JSONObject.NULL : when(date.exactTime()))
                .put("done", item.done()).put("submitted", item.submitted()).put("sources", new JSONArray(sources));
    }

    private String when(long millis) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime().toString();
    }

    private static Tool tool(String name, String description, JSONObject parameters, Tool.Mode mode, Tool.Handler handler) {
        return new Tool(name, description, parameters, mode, args -> {
            if (javax.swing.SwingUtilities.isEventDispatchThread()) return handler.run(args);
            var read = new java.util.concurrent.FutureTask<>(() -> handler.run(args));
            javax.swing.SwingUtilities.invokeLater(read);
            try { return read.get(); }
            catch (java.util.concurrent.ExecutionException failed) {
                if (failed.getCause() instanceof Exception error) throw error;
                throw failed;
            }
        });
    }

    private static long requiredId(JSONObject arguments) {
        if (!(arguments.opt("id") instanceof Number number) || number.longValue() <= 0
                || number.doubleValue() != number.longValue()) throw new IllegalArgumentException("请提供有效的事项 id。");
        return number.longValue();
    }

    private static Intake.Kind kind(String value) {
        String text = value == null ? "" : value.strip();
        for (var kind : Intake.Kind.values()) {
            if (kind.name().equalsIgnoreCase(text) || kind.label.equals(text)) return kind;
        }
        throw new IllegalArgumentException("无法识别的事项类型：" + text);
    }

    private static JSONObject objectSchema(JSONObject properties) {
        return new JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("additionalProperties", false);
    }

    private static JSONObject string(String description) {
        return new JSONObject().put("type", "string").put("description", description);
    }

    private static JSONObject integer(String description) {
        return new JSONObject().put("type", "integer").put("description", description);
    }

    private static JSONObject booleanType(String description) {
        return new JSONObject().put("type", "boolean").put("description", description);
    }
}
