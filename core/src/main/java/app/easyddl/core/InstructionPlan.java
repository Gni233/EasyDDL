package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public record InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items, String requirement,
                              RememberedWebsite.Change website, RememberedGroup.Change group, AgendaQuery query, AgendaAction action,
                              ScopeAdjustment adjustment, InstructionMemory.Proposal memoryProposal,
                              List<ChatGroups.Filter> chatFilters, PendingWebsites.Correction websiteCorrection,
                              boolean initialNamedChatIntake) {
    public InstructionPlan {
        chatFilters = List.copyOf(chatFilters);
    }

    public static final String ITEMS_PREFIX = "事项规则：";
    public static final String TRY_EXAMPLE = "用示例汇入";
    public static final String INTAKE_EXAMPLE = "汇入国科大在线、微信和QQ本学期所有作业通知，标题采用“学科:章次/内容”；所有作业提前 24 小时和2小时都提醒一次。";
    public static final String APPROVAL_EXAMPLE = "已安装钉钉时，也可说「汇入钉钉的审批通知」。";
    public static final String CALENDAR_ADDRESS = "填写日历地址";
    public static final String CALENDAR_WAITING = "日历待填写 HTTPS 地址";
    public static final String CANCEL_CALENDAR_ADDRESS = "取消待接入的日历";
    private static final Pattern PREFIX = Pattern.compile("^\\s*(?:汇入\\s*[·/–—-]\\s*)?事项规则\\s*[:：]\\s*");
    private static final String GUIDANCE = """
            Classify every numbered clause of an instruction to a personal information organizer. Output one JSON object
            with a "routes" array with exactly one string per clause, in order:
            INTAKE for collecting information, changing source/group/site scope, changing the global default reminder, or stopping collection.
            ITEMS for rules about already collected or future items, such as title formatting, order, or phrases
            that mark a deadline in homework, registrations, references or other notices. Reminder settings for a named category, source, course, or previously mentioned subset
            belong to ITEMS. Merely mentioning a source when ordering items or changing its reminder does not request collection.
            BOTH only if a clause explicitly requests both intake and item rules.
            QUERY for asking which existing items match, opening a list of items, or counting them. It is read-only.
            Include time, source, and status qualifiers for a query in QUERY.
            Use QUERY for another set of records requested as part of a preceding query, even when its clause omits the query verb.
            CAMPUS_LECTURES for reading UCAS lecture listings from the official course selection system. Use it for an inquiry about 科沿三, 科学前沿 or 人文讲座, unless the user specifically asks about existing items or a chat notice.
            For CAMPUS_LECTURES include a "campusLectures" object using the tool parameters in the system message. Include date bounds only when requested. Enable timetable comparison only for a conflict question. Set importItems only when asked to intake lectures that are free of timetable conflicts.
            MEMORY for an explicit request to save, see, correct or forget a long-term memory about a fact, alias or preference.
            Use MEMORY also for the user's declaration of what their own terminology should mean in future conversations.
            When a clause provides the fact to be remembered in another clause, tag that fact CONTEXT.
            A direct request to change an app rule is still INTAKE or ITEMS, even if it applies in the future.
            CONTEXT only for supporting words unrelated to any additional requested action. Preserve the reach of
            pronouns such as 它们: clauses that order a prior target still belong to ITEMS.
            UNSUPPORTED for unsupported actions such as submitting homework or sending messages automatically.
            Use prior clauses as context for later ones. An intake clause may be a continuation of earlier intake
            scopes, for example “微信摄影社群的报名” after “汇入QQ课程群的作业”.
            The actual instruction is always in clauses when a JSON object is given.
            Use confirmed history only to resolve references or ellipsis in this instruction. Never repeat past actions just because they appear in history.
            If hasPreviousQuery is true, a follow-up asking about the last results is QUERY. For example, 刚才查到的里已经提交的呢 is QUERY.
            A sectionHint is an optional navigation hint. Route by what the current clause asks.
            Example ["汇入微信的报名通知","并把它们排在前面"] => {"routes":["INTAKE","ITEMS"]}.
            Example ["汇入QQ作业","并把微信报名排在前面"] => {"routes":["INTAKE","ITEMS"]}.
            Example ["所有作业标题用学科：作业"] => {"routes":["ITEMS"]}.
            Example ["把微信的作业排前面"] => {"routes":["ITEMS"]}.
            Example ["汇入国科大在线作业","提前一小时提醒"] => {"routes":["INTAKE","INTAKE"]}.
            Example ["汇入课程平台的作业","排除正文包含「广告」的作业","所有作业标题用学科：作业"] => {"routes":["INTAKE","INTAKE","ITEMS"]}.
            Example ["QQ作业提前两小时提醒","微信报名提前半小时提醒"] => {"routes":["ITEMS","ITEMS"]}.
            Example ["汇入QQ作业","只给这类作业提前一小时提醒"] => {"routes":["INTAKE","ITEMS"]}.
            Example ["把默认提醒改为提前两小时"] => {"routes":["INTAKE"]}.
            Example ["所有事项都别发截止提醒"] => {"routes":["ITEMS"]}.
            Example ["刚才那个网页只收报名","关键词是讲座"] => {"routes":["INTAKE","INTAKE"]}.
            Example ["刚才那个群只收报名","并把网页报名排在前面"] => {"routes":["INTAKE","ITEMS"]}.
            Example ["刚才那个群只收报名","关键词是讲座"] => {"routes":["INTAKE","INTAKE"]}.
            Example ["再收 QQ 群「课程讨论」的作业","同时汇入网页资料"] => {"routes":["INTAKE","INTAKE"]}.
            Example ["这周还有哪些作业"] => {"routes":["QUERY"]}.
            Example ["以后我说程设就是指 C 语言程序设计课","帮我记下来"] => {"routes":["CONTEXT","MEMORY"]}.
            Example ["把记忆里的程设这个简称改成程编"] => {"routes":["MEMORY"]}.
            Example ["看看明天的报名","同时把微信报名排在最前面"] => {"routes":["QUERY","ITEMS"]}.
            """;
    private static final Pattern ITEM_WORDS = Pattern.compile("标题(?:都|采用|使用|改|加|用|按|格式)|置顶|排在|往前排|排前面|排后面|排到|排序|靠前|靠后|事项规则|截止提示语"
            + "|(?:^|[，,。；;])\\s*(?:再|并|同时)?自动(?:提交|发送|删除)");
    private static final Pattern SCOPED_REMINDER = Pattern.compile("(?i)(?:qq|微信|学习通|网页|作业|报名|资料|事项|课程|这类|那类)"
            + "[^，,。；;]{0,42}(?:提前[^，,。；;]{0,18}(?:提醒|分钟|小时|天)|不(?:用|再|需要)?提醒|关闭[^，,。；;]{0,8}提醒)");
    private static final Pattern JOIN = Pattern.compile("(?:并且|并|同时|另外|然后|再|也|以及|顺便|还)\\s*(?:把|将|让|给|查查|看看|查看|关闭|开启|修改"
            + "|汇入|接入|同步|跟进|添加|收录|追加|新增|收(?=\\s*(?:qq|微信|网页|网站|" + PendingWebAddress.NEW_SITE + ")))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INTAKE_VERB = Pattern.compile("^(?:请\\s*)?(?:(?:帮我|我想)\\s*)?(?:(?<additional>再|也|还)|只|仅|顺便|同时)?\\s*"
            + "(?:汇入|接入|同步|跟进|添加|收录|追加|新增|加上|收(?=\\s*(?:qq|微信|网页|网站|"
            + PendingWebAddress.NEW_SITE + ")))", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_JOIN = Pattern.compile("(?:以及|还有|和|与|、)\\s*(?="
            + "(?<chat>(?:qq|微信)\\s*(?:群聊|群)\\s*[「『“\"])"
            + "|" + PendingWebAddress.NEW_SITE
            + "|(?:网页|网站|rss|atom)\\s*(?:上的?|的)?\\s*(?:活动报名|会议日程|作业|资料|报名|公告|会议|日程)?\\s*[:：]?\\s*⟦"
            + "|(?:" + CalendarFeed.SOURCE_NAME + "|日程)\\s*[:：]?\\s*⟦"
            + "|" + CalendarFeed.SOURCE_NAME + "\\s*(?:[，,；;。！？!?\\r\\n]|$))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HTTP = Pattern.compile("http://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_FILTER = Pattern.compile("^\\s*(?:并(?:且)?\\s*)?(?:关键词|包含|不限关键词|清除关键词|排除|屏蔽)");
    private static final Pattern RULE_REQUEST = Pattern.compile(
            "标题(?:都|采用|使用|改|加|用|按|格式)|置顶|排序|排在|排到|排前面|排后面|靠前|靠后|格式|事项规则|默认提醒"
            + "|(?:提前|截止(?:时间)?前|到期前)[^。！？!?，,]{0,18}(?:提醒|分钟|小时|天)"
            + "|(?:不要|不用|别|关闭|取消)[^。！？!?，,]{0,10}提醒"
            + "|(?:只收|不收|排除|屏蔽|关键词)"
            + "|(?:汇入|接入|同步|收录)[^。！？!?，,]{0,24}(?:所有|本学期|以后|持续|每天|每周|自动)"
            + "|(?:以后|持续|每天|每周|自动)[^。！？!?，,]{0,24}(?:汇入|收录|提醒)");
    private static final Pattern QUOTED_EXCLUSION = Pattern.compile(
            "^(?:(?:并且?|同时)\\s*)?(?:排除|屏蔽)\\s*(?:(?:正文|内容|标题)(?:里|中)?\\s*)?(?:(?:包含|含有|含)\\s*)?"
                    + "(?<word>「[^」]+」|『[^』]+』|“[^”]+”|\"[^\"]+\")(?:的(?:作业|报名(?:通知)?|事项|内容|消息|通知))?$");
    private static final Pattern CHAT_FILTER = Pattern.compile("^\\s*(?:并(?:且)?\\s*)?(?:不收|别收|不要收)");
    private static final String ADDRESS_TARGET = "(?:" + PendingWebAddress.ADDRESS_PREFIX + "|" + CalendarFeed.ADDRESS_PREFIX + ")";
    private static final String ADDRESS_JOIN = "(?:同时|然后|以及|还有|另外|并且|并|和)\\s*";
    private static final Pattern ADDRESS_START = Pattern.compile("^" + ADDRESS_TARGET);
    private static final Pattern ADDRESS_BOUNDARY = Pattern.compile("(?:(?:[，,；;、。\\r\\n]+\\s*|\\s+)(?:" + ADDRESS_JOIN
            + ")?|" + ADDRESS_JOIN + ")(?=" + ADDRESS_TARGET + ")");

    public record Snapshot(Intake.Rule intake, List<String> feeds, List<PendingWebsites.Pending> pending, ItemRules items,
                           InstructionMemory memory, boolean calendarAddressPending, List<PendingWebAddress.Entry> pendingWebAddresses,
                           Map<String, String> applications, boolean implicitIntakeDefaults) {
        public Snapshot {
            feeds = java.util.Collections.unmodifiableList(new ArrayList<>(feeds));
            pending = java.util.Collections.unmodifiableList(new ArrayList<>(pending));
            pendingWebAddresses = List.copyOf(pendingWebAddresses);
            applications = Map.copyOf(applications);
        }

        public Snapshot(Intake.Rule intake, List<String> feeds, List<PendingWebsites.Pending> pending, ItemRules items, InstructionMemory memory) {
            this(intake, feeds, pending, items, memory, false);
        }

        public Snapshot(Intake.Rule intake, List<String> feeds, List<PendingWebsites.Pending> pending, ItemRules items,
                        InstructionMemory memory, boolean calendarAddressPending) {
            this(intake, feeds, pending, items, memory, calendarAddressPending, List.of());
        }

        public Snapshot(Intake.Rule intake, List<String> feeds, List<PendingWebsites.Pending> pending, ItemRules items,
                        InstructionMemory memory, boolean calendarAddressPending, List<PendingWebAddress.Entry> pendingWebAddresses) {
            this(intake, feeds, pending, items, memory, calendarAddressPending, pendingWebAddresses, Map.of(), false);
        }

        public Snapshot(Intake.Rule intake, List<String> feeds, List<PendingWebsites.Pending> pending, ItemRules items,
                        InstructionMemory memory, boolean calendarAddressPending, List<PendingWebAddress.Entry> pendingWebAddresses,
                        Map<String, String> applications) {
            this(intake, feeds, pending, items, memory, calendarAddressPending, pendingWebAddresses, applications, false);
        }

        public Snapshot withApplications(Map<String, String> names) {
            return new Snapshot(intake, feeds, pending, items, memory, calendarAddressPending, pendingWebAddresses, names, implicitIntakeDefaults);
        }

        Snapshot withUnconfiguredIntake() {
            // Nothing in the built-in source list has been confirmed on this profile.
            var unset = intake.editCommon(java.util.EnumSet.noneOf(Intake.Source.class), intake.kinds(), intake.reminderHours(),
                    intake.notifyChanges(), intake.keywords());
            return new Snapshot(unset, feeds, pending, items, memory, calendarAddressPending, pendingWebAddresses, applications, false);
        }

        private Snapshot forNamedIntake(String text) {
            return implicitIntakeDefaults && ChatGroups.NAMED_GROUP.matcher(FeedReader.withoutLinks(text)).find()
                    ? withUnconfiguredIntake() : this;
        }
    }

    public InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items) {
        this(before, intake, intakeText, items, "", null, null, null, null);
    }

    public InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items, String requirement,
                           RememberedWebsite.Change website, RememberedGroup.Change group, AgendaQuery query, AgendaAction action) {
        this(before, intake, intakeText, items, requirement, website, group, query, action, null, null);
    }

    public InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items, String requirement,
                           RememberedWebsite.Change website, RememberedGroup.Change group, AgendaQuery query, AgendaAction action,
                           ScopeAdjustment adjustment, InstructionMemory.Proposal memoryProposal) {
        this(before, intake, intakeText, items, requirement, website, group, query, action, adjustment, memoryProposal, List.of());
    }

    public InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items, String requirement,
                           RememberedWebsite.Change website, RememberedGroup.Change group, AgendaQuery query, AgendaAction action,
                           ScopeAdjustment adjustment, InstructionMemory.Proposal memoryProposal, List<ChatGroups.Filter> chatFilters) {
        this(before, intake, intakeText, items, requirement, website, group, query, action, adjustment, memoryProposal, chatFilters, null);
    }

    public InstructionPlan(Snapshot before, ModelRules.Draft intake, String intakeText, ItemRules items, String requirement,
                           RememberedWebsite.Change website, RememberedGroup.Change group, AgendaQuery query, AgendaAction action,
                           ScopeAdjustment adjustment, InstructionMemory.Proposal memoryProposal, List<ChatGroups.Filter> chatFilters,
                           PendingWebsites.Correction websiteCorrection) {
        this(before, intake, intakeText, items, requirement, website, group, query, action, adjustment, memoryProposal,
                chatFilters, websiteCorrection, false);
    }

    InstructionPlan withInitialNamedChatIntake(Snapshot actual) {
        return new InstructionPlan(actual, intake, intakeText, items, requirement, website, group, query, action,
                adjustment, memoryProposal, chatFilters, websiteCorrection, true);
    }

    InstructionPlan withChatFilters(List<ChatGroups.Filter> filters, String instruction) {
        return new InstructionPlan(before, intake, intakeText, items, instruction, website, group, query, action,
                adjustment, memoryProposal, filters, websiteCorrection, initialNamedChatIntake);
    }

    InstructionPlan retainOtherSources() {
        if (initialNamedChatIntake || intake == null || intake.stop() != null) return this;
        return new InstructionPlan(before, retainedIntake(), intakeText, items, requirement, website, group, query, action,
                adjustment, memoryProposal, chatFilters);
    }

    private ModelRules.Draft retainedIntake() {
        var rule = intake.rule().preserveUnmentionedSources(before.intake, intakeText, !intake.suggestions().isEmpty());
        return new ModelRules.Draft(rule, intake.suggestions(), null, intake.calendar(), intake.webAddress());
    }

    static InstructionPlan adjustScope(Snapshot before, ScopeAdjustment adjustment, String instruction) {
        return new InstructionPlan(before, null, "", null, instruction, null, null, null, null, adjustment, null);
    }

    public interface Complete { String run(JSONObject request) throws Exception; }

    public boolean changesItems() { return items != null && !items.equals(before.items); }
    public boolean calendarAddressPendingAfter() {
        return intake == null || intake.calendar() == null ? before.calendarAddressPending : intake.calendar().needsAddress();
    }

    public List<PendingWebAddress.Entry> pendingWebAddressesAfter() {
        return intake == null || intake.webAddress() == null ? before.pendingWebAddresses : intake.webAddress().apply(before.pendingWebAddresses);
    }

    public boolean awaitsWebAddress() { return intake != null && intake.webAddress() != null && !intake.webAddress().waiting().isEmpty(); }

    public String addressPreview(IntakeConnections.Setup setup) {
        if (websiteCorrection != null) return setup.connections().feedPreview();
        if (intake != null && intake.webAddress() != null && intakeText.isEmpty() && website == null && group == null) {
            return setup.connections().feedPreview();
        }
        return calendarPreview(setup);
    }

    public static InstructionPlan resumeWebAddress(String address, Snapshot before) {
        return resumeWebAddress(address, before, PendingWebAddress.target(before.pendingWebAddresses, null));
    }

    public static InstructionPlan resumeWebAddress(String address, Snapshot before, PendingWebAddress.Entry target) {
        requirePendingWebAddress(before, target);
        var resolution = new PendingWebAddress.Resolution(target, webReplyAddresses(address, before));
        return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                .withWebAddress(PendingWebAddress.FILL, new PendingWebAddress.Change(List.of(), List.of(resolution)));
    }

    public static InstructionPlan correctWebsiteAddress(String address, Snapshot before, String id) {
        var correction = PendingWebsites.correctAddress(before.pending(), before.feeds(), id, address);
        return new InstructionPlan(before, null, "", null, PendingWebsites.CORRECT_ADDRESS, null, null, null, null, null, null, List.of(), correction);
    }

    private static List<String> webReplyAddresses(String address, Snapshot before) {
        var addresses = FeedReader.addresses(address);
        if (addresses.isEmpty()) throw new IllegalArgumentException("请填写网页或 RSS 源的 HTTPS 地址。");
        if (addresses.stream().anyMatch(source -> before.feeds.contains(source)
                || before.pending.stream().anyMatch(item -> item.candidate().address().equals(source)))) {
            throw new IllegalArgumentException("此地址已有汇入范围，请填写新网页的地址。");
        }
        return addresses;
    }

    public static InstructionPlan cancelWebAddress(Snapshot before, PendingWebAddress.Entry target) {
        requirePendingWebAddress(before, target);
        return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                .withWebAddress(PendingWebAddress.CANCEL,
                        new PendingWebAddress.Change(List.of(), List.of(new PendingWebAddress.Resolution(target, List.of()))));
    }

    private static void requirePendingWebAddress(Snapshot before, PendingWebAddress.Entry target) {
        if (!before.pendingWebAddresses.contains(target)) throw new IllegalArgumentException("这条网页接入请求已改变，请从汇入状态重新打开。");
    }

    public String calendarPreview(IntakeConnections.Setup setup) {
        if (intake == null || intake.calendar() == null || !intakeText.isEmpty() || website != null || group != null) return "";
        if (!intake.calendar().addresses().isEmpty()) return setup.connections().feedPreview();
        return intake.calendar().needsAddress() ? CALENDAR_WAITING : CANCEL_CALENDAR_ADDRESS;
    }

    public static InstructionPlan resumeCalendar(String address, Snapshot before) {
        requireCalendarPending(before);
        return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                .withCalendar(CALENDAR_ADDRESS, new CalendarFeed.IntakeRequest(calendarReplyAddresses(address, before), false));
    }

    private static List<String> calendarReplyAddresses(String address, Snapshot before) {
        var addresses = FeedReader.addresses(address);
        if (addresses.isEmpty()) throw new IllegalArgumentException(CalendarFeed.ADDRESS_REQUIRED);
        if (addresses.stream().anyMatch(source -> before.feeds.contains(source) && !before.intake.calendarFeed(source))) {
            throw new IllegalArgumentException("此地址已用于网页汇入，请填写日历提供的 HTTPS 地址。");
        }
        return addresses;
    }

    private static void requireCalendarPending(Snapshot before) {
        if (!before.calendarAddressPending) throw new IllegalArgumentException("当前没有等待填写地址的日历。");
    }
    public boolean hasRuleChanges() {
        return intake != null || website != null || group != null || adjustment != null || websiteCorrection != null || !chatFilters.isEmpty() || changesItems();
    }
    public boolean stoppingOnly() {
        return website == null && group == null && chatFilters.isEmpty() && intake != null && intake.stop() != null && intake.calendar() == null && intake.webAddress() == null
                && before.intake.chatAdditions().containsAll(intake.rule().chatAdditions());
    }

    public IntakeConnections.Setup prepare() {
        return prepare(false);
    }

    public IntakeConnections.Setup prepare(boolean retainOtherSources) {
        if (websiteCorrection != null) return websiteCorrection.prepare(before);
        if (adjustment != null) return adjustment.prepare(before);
        var verb = INTAKE_VERB.matcher(Intake.normalize(intakeText));
        boolean additional = verb.find() && verb.group("additional") != null;
        var previous = initialNamedChatIntake ? before.withUnconfiguredIntake().intake : before.intake;
        var draft = !initialNamedChatIntake && (retainOtherSources || additional) && intake != null && intake.stop() == null
                ? retainedIntake() : intake;
        var base = draft == null ? null : IntakeConnections.prepare(previous, draft, before.feeds, before.pending, intakeText);
        if (intake != null && intake.webAddress() != null) base = PendingWebAddress.prepare(intake.webAddress(), before.pendingWebAddresses, base);
        if (!chatFilters.isEmpty()) {
            if (base == null) base = new IntakeConnections.Setup(previous, before.feeds, before.pending,
                    new IntakeConnections(false, IntakeConnections.Course.NONE, false, false, List.of(), ""));
            var updated = base.rule();
            for (var filter : chatFilters) updated = filter.apply(updated);
            var connections = updated.equals(base.rule()) ? base.connections() : base.connections().withNotifications();
            base = new IntakeConnections.Setup(updated, base.feeds(), base.pending(), connections);
        }
        if (website == null && group == null) return base;
        var rule = base == null ? before.intake : base.rule();
        if (group != null) rule = group.group().apply(rule, group.scope());
        var existing = base == null ? new IntakeConnections(false, IntakeConnections.Course.NONE, false, false, List.of(), "") : base.connections();
        if (website == null) return new IntakeConnections.Setup(rule, base == null ? before.feeds : base.feeds(),
                base == null ? before.pending : base.pending(), existing);
        var configured = new LinkedHashMap<>(rule.webScopes());
        configured.put(website.website().address(), website.scope());
        rule = rule.withWebScopes(configured);
        boolean active = rule.sources().contains(Intake.Source.IMPORT);
        String preview = website.website().label() + " · " + website.scope().summary()
                + (active ? "" : " · 汇入已暂停") + "\n" + website.website().address();
        var connections = new IntakeConnections(existing.notifications(), existing.course(), existing.web() || active, existing.needsFeedAddress(),
                existing.feedAddresses(), existing.feedPreview().isEmpty() ? preview : existing.feedPreview() + "\n\n" + preview,
                existing.needsCalendarAddress());
        return new IntakeConnections.Setup(rule, base == null ? before.feeds : base.feeds(), base == null ? before.pending : base.pending(), connections);
    }

    public InstructionMemory remember(IntakeConnections.Setup setup) {
        if (memoryProposal != null && !memoryProposal.readsNotes()) return memoryProposal.updated();
        if (websiteCorrection != null) {
            var candidate = websiteCorrection.replacement().candidate();
            var name = new PublicWebSuggestions.WebsiteName(candidate.publisher(), candidate.section());
            return before.memory.remember(requirement, "汇入范围 · " + name.label() + " · " + candidate.scope().summary(),
                    List.of(RememberedWebsite.id(candidate.address())), List.of());
        }
        if (adjustment != null) {
            return before.memory.remember(requirement, "汇入范围 · " + adjustment.target().label() + " · " + adjustment.after().summary(),
                    adjustment.websiteMemory(), adjustment.groupMemory(setup.rule()));
        }
        var notes = new ArrayList<String>();
        var filteredGroups = new LinkedHashSet<String>();
        if (setup != null) {
            if (website != null) notes.add(website.website().label() + " · " + website.scope().summary());
            if (group != null) notes.add(group.preview());
            if (intake != null && intake.calendar() != null && !intake.calendar().addresses().isEmpty()) {
                notes.add("日历汇入 · " + intake.calendar().addresses().size() + " 个");
            }
            if (intake != null && intake.calendar() != null && intake.calendar().needsAddress()) notes.add(CALENDAR_WAITING);
            if (CANCEL_CALENDAR_ADDRESS.equals(requirement)) notes.add("已取消待接入的日历");
            if (intake != null && intake.webAddress() != null) {
                var change = intake.webAddress();
                notes.add(!change.waiting().isEmpty() ? String.join(" · ", PendingWebAddress.summaries(change.waiting())) : change.addresses().isEmpty()
                        ? PendingWebAddress.CANCEL : "网页汇入 · " + change.resolutions().stream().map(item -> item.target().scope().summary())
                        .collect(java.util.stream.Collectors.joining(" / ")));
            }
            if (intake != null && intake.stop() != null) notes.add(intake.stop().summary());
            else if (intake != null && (intake.calendar() == null && intake.webAddress() == null || !intakeText.isEmpty())) {
                var rule = setup.rule();
                var sources = new ArrayList<String>();
                for (var source : rule.sources()) {
                    var kinds = rule.forSource(source).kinds().stream().map(kind -> kind.label)
                            .collect(java.util.stream.Collectors.toList());
                    if (kinds.isEmpty()) continue;
                    var groups = rule.groups(source);
                    sources.add((source == Intake.Source.IMPORT ? "网页与导入" : source.label) + " " + String.join("、", kinds)
                            + (groups.isEmpty() ? "" : "（" + String.join("、", groups) + "）"));
                }
                notes.add("汇入范围 · " + String.join(" / ", sources));
            }
            for (var filter : chatFilters) {
                notes.add("汇入范围 · " + filter.mention() + " · " + filter.summary());
                filteredGroups.addAll(RememberedGroup.identities(setup.rule(), filter));
            }
        }
        if (changesItems()) {
            var added = items.rules().stream().filter(rule -> !before.items.rules().contains(rule)).collect(java.util.stream.Collectors.toList());
            notes.add(added.isEmpty() ? "事项规则 · " + items.summary() : new ItemRules(added).summary());
        }
        var ids = setup == null ? List.<String>of() : RememberedWebsite.confirmed(before, intake, intakeText, setup, website);
        if (setup != null && intake != null && intake.webAddress() != null) intake.webAddress().addresses().stream().map(RememberedWebsite::id).forEach(ids::add);
        if (setup != null) filteredGroups.addAll(RememberedGroup.confirmed(intake, intakeText, before.intake, setup.rule(), group));
        return notes.isEmpty() ? before.memory : before.memory.remember(requirement, String.join(" / ", notes), ids, List.copyOf(filteredGroups));
    }

    public String chatFilterPreview(IntakeConnections.Setup setup) {
        var lines = new ArrayList<String>();
        for (var filter : chatFilters) {
            var scopes = new LinkedHashSet<String>();
            var routes = setup.rule().chatRoutes(filter.source(), filter.group());
            for (var route : routes) {
                var selected = filter.selected(route.kinds());
                if (!selected.isEmpty()) scopes.add(new Intake.Scope(selected, route.keywords(), route.excludedKeywords(), route.topicKeywords(),
                        false, route.requireAllKeywords()).summary());
            }
            if (filter.clearsKeywords()) scopes.add("不限关键词");
            if (routes.stream().anyMatch(Intake.Rule::currentQqCourses)) scopes.add("作业按本学期课程核对");
            lines.add(filter.mention() + "\n" + String.join("\n", scopes));
        }
        return String.join("\n\n", lines);
    }

    public static String withItemsPrefix(String input) {
        return PREFIX.matcher(input).find() ? input : ITEMS_PREFIX + input;
    }

    public static boolean readyForSuggestions(String input) {
        return input.isBlank() || input.equals(INTAKE_EXAMPLE);
    }

    /** Whether the user's own words ask for a persistent intake, title, order or reminder rule. */
    public static boolean requestsRulePlan(String text) {
        String plain = Intake.normalize(text);
        return !plain.isEmpty() && RULE_REQUEST.matcher(plain).find();
    }

    public static InstructionPlan intakeOnly(Snapshot before, ModelRules.Draft draft, String instruction) {
        return new InstructionPlan(before, draft, instruction, null, instruction, null, null, null, null);
    }

    public static InstructionPlan queryOnly(Snapshot before, AgendaQuery query, String instruction) {
        return new InstructionPlan(before, null, "", null, instruction, null, null, query, null);
    }

    public static boolean applicationItemRule(String instruction, Snapshot before) {
        return !applicationRules(PREFIX.matcher(instruction).replaceFirst(""), before).isEmpty();
    }

    private static List<AppItemRules.Request> applicationRules(String text, Snapshot before) {
        if (!AppItemRules.asksForRule(text)) return List.of();
        var parts = split(AppItemRules.mentionsOriginal(text) || AppItemRules.deadlineRule(text)
                ? AppItemRules.withoutPreserveTail(text) : text);
        var requested = new ArrayList<AppItemRules.Request>();
        int clauses = 0;
        for (int i = 0; i < parts.clauses.size(); i++) {
            String clause = parts.restore(parts.clauses.get(i));
            if (AppItemRules.mentionsOriginal(clause) && i + 1 < parts.clauses.size()
                    && AppItemRules.continuesOriginal(parts.clauses.get(i + 1))) {
                clause += "，" + parts.restore(parts.clauses.get(++i));
            }
            if (!AppItemRules.asksForRule(clause) && i + 1 < parts.clauses.size()) {
                String action = parts.restore(parts.clauses.get(i + 1));
                String combined = clause + "，" + action;
                if (AppItemRules.mentionsOriginal(clause) && AppItemRules.isOriginalAction(action)
                        || AppItemRules.continuesDeadline(action) && AppItemRules.read(combined, before.applications) != null) {
                    clause = combined;
                    i++;
                }
            }
            clauses++;
            var request = AppItemRules.read(clause, before.applications);
            if (request != null) requested.add(request);
        }
        if (!requested.isEmpty() && requested.size() != clauses) {
            throw new IllegalArgumentException("请把应用事项规则与其他要求分开，逐条写明应用名称。");
        }
        return List.copyOf(requested);
    }

    public static InstructionPlan local(String instruction, Snapshot before) {
        return local(instruction, before, null);
    }

    public static InstructionPlan local(String instruction, Snapshot before, AgendaQuery previous) {
        String original = validate(instruction);
        String text = validate(ChatGroups.intakeTargets(PREFIX.matcher(original).replaceFirst("")));
        var resumed = addressFollowUp(text, before);
        if (resumed != null) return resumed;
        var learned = before.memory.learnAlias(text);
        if (learned != null) return memoryOnly(before, original, learned);
        var saved = SavedAgendaQuery.requested(text, before.memory);
        if (saved != null) return queryOnly(before, saved.query(), original);
        var applicationRules = applicationRules(text, before);
        if (!applicationRules.isEmpty()) {
            var draft = before.items;
            for (var request : applicationRules) {
                draft = AppItemRules.local(request, draft);
                if (draft == null) throw new ModelConnection.SetupRequired("请连接模型理解这条应用事项规则。");
            }
            return new InstructionPlan(before, null, "", draft, original, null, null, null, null);
        }
        if (IntakeConnections.courseAddition(text) != IntakeConnections.Course.NONE) {
            return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), text);
        }
        var calendar = calendarParts(text);
        if (calendar != null) {
            var rest = calendar.other().isEmpty() ? intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                    : local(calendar.other(), before, previous);
            return rest.withCalendar(original, calendar.request());
        }
        var webAddress = deferredWebPart(text);
        if (webAddress != null) {
            var entries = new ArrayList<PendingWebAddress.Entry>();
            for (String filters : webAddress.filters()) {
                var scope = PendingWebAddress.scope(before.intake, filters);
                if (scope == null) throw new IllegalArgumentException("请用模型理解新网页要收录的信息范围。");
                entries.add(PendingWebAddress.Entry.create(scope));
            }
            var rest = webAddress.other().isEmpty() ? intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                    : local(webAddress.other(), before, previous);
            return rest.withWebAddress(original, new PendingWebAddress.Change(entries, List.of()));
        }
        if (AgendaStatus.refers(text)) {
            if (previous == null) throw new IllegalArgumentException(AgendaSelection.MISSING);
            var status = AgendaStatus.local(text);
            if (status == null) throw new IllegalArgumentException(AgendaStatus.UNKNOWN);
            return new InstructionPlan(before, null, "", null, original, null, null, null, status);
        }
        if (AgendaReminder.refers(text)) {
            if (previous == null) throw new IllegalArgumentException(AgendaSelection.MISSING);
            var reminder = AgendaReminder.local(text);
            if (reminder == null) throw new IllegalArgumentException("请说「给这些事项提前两小时提醒」，或用模型理解更具体的要求。");
            return new InstructionPlan(before, null, "", null, original, null, null, null, reminder);
        }
        var followUp = AgendaQuery.followUp(text, previous);
        if (followUp == null) followUp = SourceAlias.followUp(text, before, previous);
        if (followUp != null) return new InstructionPlan(before, null, "", null, original, null, null, followUp, null);
        if (!before.memory.notes().isEmpty()) {
            var parts = split(text);
            var aliases = SourceAlias.edits(parts.clauses, before.memory);
            if (!aliases.isEmpty()) {
                if (!onlyAliases(parts, aliases)) throw new IllegalArgumentException("请用模型一起处理简称和其他要求，或单独调整这个来源。");
                var changes = aliasChanges(before, aliases, (edit, current) -> {
                    var scope = ScopeAdjustment.localScope(before.intake, current, edit.localText());
                    if (scope == null) throw new IllegalArgumentException(ScopeAdjustment.LOCAL_HELP);
                    return scope;
                });
                return new InstructionPlan(before, null, "", null, original, changes.website, changes.group, null, null);
            }
        }
        if (AgendaQuery.reads(text)) {
            var groups = SourceAlias.combinedSearch(text, before);
            if (!groups.isEmpty()) return queryOnly(before, AgendaQuery.namedLocal(groups), original);
            var source = SourceAlias.search(text, before);
            if (source != null) {
                var query = AgendaQuery.local(source.filters()).scoped(source.target());
                return new InstructionPlan(before, null, "", null, original, null, null, query, null);
            }
            var courseQuery = MemoryAliases.courseQuery(text, before.memory);
            if (courseQuery != null) return queryOnly(before, courseQuery, original);
            return new InstructionPlan(before, null, "", null, original, null, null, AgendaQuery.local(text), null);
        }
        if (RememberedWebsite.referred(text)) throw new IllegalArgumentException("请用模型修改记忆中的网页范围。");
        if (RememberedGroup.referred(text)) throw new IllegalArgumentException("请用模型修改记忆中的群聊范围。");
        var combined = knownIntakeAndItemRules(text, original, before);
        if (combined != null) return combined;
        try { return new InstructionPlan(before, null, "", ItemRules.local(text, before.items), original, null, null, null, null); }
        catch (IllegalArgumentException item) {
            if (ITEM_WORDS.matcher(text).find()
                    || SCOPED_REMINDER.matcher(text).find() && !text.contains("默认") && !text.contains("统一")) throw item;
            var planning = before.forNamedIntake(text);
            if (planning != before) {
                var routes = ApplicationIntake.initialConnectorRequests(text);
                if (routes.stream().anyMatch(AppNotice.Request::namedChat)) {
                    return AppNotice.localCombined(routes, before, List.of()).plan();
                }
            }
            var parts = mixedChatParts(text);
            var draft = parts == null ? ModelRules.localDraft(text, planning.intake) : localMixedChat(planning.intake, parts);
            var plan = new InstructionPlan(planning, draft, text, null, original, null, null, null, null);
            return planning == before ? plan : plan.withInitialNamedChatIntake(before);
        }
    }

    private static InstructionPlan knownIntakeAndItemRules(String text, String original, Snapshot before) {
        var parts = split(text).clauses;
        if (parts.size() < 2 || !INTAKE_VERB.matcher(Intake.normalize(parts.get(0))).find()
                || !parts.subList(1, parts.size()).stream().allMatch(ItemRules::recognizesLocal)) return null;
        var items = before.items;
        for (var clause : parts.subList(1, parts.size())) items = ItemRules.local(clause, items);
        var base = local(parts.get(0), before);
        if (base.intake == null || base.intake.stop() != null) return null;
        return new InstructionPlan(base.before, base.intake, base.intakeText, items, original, base.website, base.group,
                base.query, base.action, base.adjustment, base.memoryProposal, base.chatFilters, base.websiteCorrection, base.initialNamedChatIntake);
    }

    public static InstructionPlan model(String name, String instruction, Snapshot before, Complete complete) throws Exception {
        return model(name, instruction, before, null, complete);
    }

    public static InstructionPlan model(String name, String instruction, Snapshot before, AgendaQuery previous,
                                        Complete complete) throws Exception {
        return model(name, instruction, before, previous, null, null, complete);
    }

    public static InstructionPlan model(String name, String instruction, Snapshot before, AgendaQuery previous,
                                        InterfaceStyle style, PaperColors.Palette base, Complete complete) throws Exception {
        String original = validate(instruction);
        var prefix = PREFIX.matcher(original);
        boolean itemHint = prefix.find();
        String requestText = itemHint ? original.substring(prefix.end()) : original;
        String text = validate(ChatGroups.intakeTargets(requestText));
        if (!itemHint && !text.equals(requestText)
                && ApplicationIntake.initialConnectorRequests(text).stream().anyMatch(AppNotice.Request::namedChat)) {
            return local(original, before, previous);
        }
        if (!itemHint) {
            try {
                var combined = knownIntakeAndItemRules(text, original, before);
                if (combined != null) return combined;
            } catch (ModelConnection.SetupRequired needsModel) {
                // The model can resolve source scopes that the local organizer cannot parse.
            }
        }
        var resumed = addressFollowUp(text, before);
        if (resumed != null) return resumed;
        var learned = before.memory.learnAlias(text);
        if (learned != null) return memoryOnly(before, original, learned);
        var saved = SavedAgendaQuery.requested(text, before.memory);
        if (saved != null) return queryOnly(before, saved.query(), original);
        var applicationRules = applicationRules(text, before);
        if (!applicationRules.isEmpty()) {
            applicationRules.forEach(AppItemRules::requireSupported);
            var draft = before.items;
            for (var request : applicationRules) draft = AppItemRules.model(name, request, draft, complete);
            return new InstructionPlan(before, null, "", draft, original, null, null, null, null);
        }
        if (IntakeConnections.courseAddition(text) != IntakeConnections.Course.NONE) {
            return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), text);
        }
        var calendar = calendarParts(text);
        if (calendar != null) {
            String restText = itemHint && !calendar.other().isEmpty() ? ITEMS_PREFIX + calendar.other() : calendar.other();
            var rest = restText.isEmpty() ? intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                    : model(name, restText, before, previous, complete);
            return rest.withCalendar(original, calendar.request());
        }
        var webAddress = deferredWebPart(text);
        if (webAddress != null) {
            var entries = new ArrayList<PendingWebAddress.Entry>();
            for (String filters : webAddress.filters()) entries.add(PendingWebAddress.Entry.create(PendingWebAddress.scope(name, before, filters, complete)));
            String restText = itemHint && !webAddress.other().isEmpty() ? ITEMS_PREFIX + webAddress.other() : webAddress.other();
            var rest = restText.isEmpty() ? intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                    : model(name, restText, before, previous, complete);
            return rest.withWebAddress(original, new PendingWebAddress.Change(entries, List.of()));
        }
        if (AgendaStatus.refers(text)) {
            if (previous == null) throw new IllegalArgumentException(AgendaSelection.MISSING);
            return new InstructionPlan(before, null, "", null, original, null, null, null, AgendaStatus.model(name, text, complete));
        }
        if (AgendaReminder.refers(text)) {
            if (previous == null) throw new IllegalArgumentException(AgendaSelection.MISSING);
            return new InstructionPlan(before, null, "", null, original, null, null, null, AgendaReminder.model(name, text, complete));
        }
        var followUp = AgendaQuery.followUp(text, previous);
        if (followUp == null) followUp = SourceAlias.followUp(text, before, previous);
        if (followUp != null) return new InstructionPlan(before, null, "", null, original, null, null, followUp, null);
        var parts = split(text);
        var groups = SourceAlias.combinedSearch(text, before);
        if (!groups.isEmpty()) {
            if (parts.clauses.size() == 1) return queryOnly(before, AgendaQuery.namedModel(name, groups, complete), original);
            try { return queryOnly(before, AgendaQuery.namedLocal(groups), original); }
            catch (IllegalArgumentException specific) { /* Route multiple clauses before compiling complex query filters. */ }
        }
        if (parts.clauses.size() == 1) {
            var source = SourceAlias.search(parts.clauses.get(0), before);
            if (source != null) {
                var query = scopedQuery(name, source, before.memory, complete);
                return new InstructionPlan(before, null, "", null, original, null, null, query, null);
            }
            var courseQuery = MemoryAliases.courseQuery(text, before.memory);
            if (courseQuery != null) return queryOnly(before, courseQuery, original);
            var query = IntakeExamples.campusLectureRequest(text) ? null : AgendaQuery.completeLocal(text);
            if (query != null) return new InstructionPlan(before, null, "", null, original, null, null, query, null);
            if (ItemRules.recognizesLocal(text)) {
                return new InstructionPlan(before, null, "", ItemRules.local(text, before.items), original, null, null, null, null);
            }
        } else if (parts.clauses.size() == 2 && groups.isEmpty()) {
            var query = AgendaQuery.pausedLocal(text, parts.clauses.get(0), parts.clauses.get(1));
            if (query != null) return queryOnly(before, query, original);
        }
        var common = CommonIntake.draft(text, before.intake);
        if (common != null) return new InstructionPlan(before, common, text, null, original, null, null, null, null);
        var memory = before.memory;
        var aliases = SourceAlias.edits(parts.clauses, memory);
        var routing = onlyAliases(parts, aliases) ? null : route(name, parts, itemHint, previous != null, memory, style, base, complete);
        var routes = routing == null ? null : routing.getJSONArray("routes");
        AgendaAction external = null;
        if (routes != null) {
            boolean readsOrEditsMemory = false;
            boolean otherAction = !aliases.isEmpty();
            for (int i = 0; i < routes.length(); i++) {
                var kind = routes.getString(i);
                if (kind.equals("MEMORY")) readsOrEditsMemory = true;
                else if (!kind.equals("CONTEXT") || AgendaQuery.reads(parts.clauses.get(i))) otherAction = true;
            }
            if (readsOrEditsMemory) {
                if (otherAction) throw new IllegalArgumentException("请把记忆和其他要求分开说。");
                return memoryOnly(before, original, memory.propose(name, text, complete));
            }
        }
        var intakeParts = new ArrayList<String>();
        var scopeContext = new ArrayList<String>();
        var itemParts = new ArrayList<String>();
        var queryParts = new ArrayList<String>();
        var context = new ArrayList<String>();
        for (int i = 0; i < parts.clauses.size(); i++) {
            String clause = parts.clauses.get(i);
            int index = i;
            if (aliases.stream().anyMatch(alias -> alias.covers(index))) {
                scopeContext.add(clause);
                continue;
            }
            String route = routes.getString(i);
            if (!route.equals("CAMPUS_LECTURES") && !route.equals("APPEARANCE") && AgendaQuery.reads(clause)) route = "QUERY";
            switch (route) {
                case "INTAKE" -> { intakeParts.add(clause); scopeContext.add(clause); }
                case "ITEMS" -> itemParts.add(clause);
                case "BOTH" -> { intakeParts.add(clause); scopeContext.add(clause); itemParts.add(clause); }
                case "QUERY" -> queryParts.add(clause);
                case "CONTEXT" -> context.add(clause);
                case "CAMPUS_LECTURES" -> external = UcasLecturePortal.request(routing.getJSONObject("campusLectures"), original);
                case "APPEARANCE" -> {
                    if (style == null) throw new IllegalArgumentException("请在汇入中开启 Agent 来调整外观。");
                    external = InterfaceStyle.propose(routing.getJSONObject("appearance"), style, base, false, original);
                }
                case "UNSUPPORTED" -> throw new IllegalArgumentException("当前事项规则还无法执行「" + clause + "」。");
                default -> throw new IllegalArgumentException("模型返回了无法识别的规则类型。");
            }
        }
        if (external instanceof InterfaceStyle.Change) {
            if (!intakeParts.isEmpty() || !itemParts.isEmpty() || !queryParts.isEmpty() || !aliases.isEmpty())
                throw new IllegalArgumentException("请把外观调整和事项要求分开发送，便于分别预览。");
            return new InstructionPlan(before, null, "", null, original, null, null, null, external);
        }
        if (intakeParts.isEmpty() && itemParts.isEmpty() && queryParts.isEmpty() && aliases.isEmpty() && external == null) {
            throw new IllegalArgumentException("请说明想查看、汇入或处理的事项。");
        }
        String websiteText = extractSource(intakeParts, RememberedWebsite::referred, "网页");
        String groupText = extractSource(intakeParts, RememberedGroup::referred, "群聊");
        if (itemParts.stream().anyMatch(RememberedWebsite::referred)
                || websiteText.isEmpty() && context.stream().anyMatch(RememberedWebsite::referred)) {
            throw new IllegalArgumentException("请说明记忆中这个网页的汇入范围要怎样修改。");
        }
        if (itemParts.stream().anyMatch(RememberedGroup::referred)
                || groupText.isEmpty() && context.stream().anyMatch(RememberedGroup::referred)) {
            throw new IllegalArgumentException("请说明记忆中这个群的汇入范围要怎样修改。");
        }
        var bound = aliasChanges(before, aliases, (edit, current) -> {
            var local = ScopeAdjustment.localScope(before.intake, current, edit.localText());
            return local == null ? compileScope(name, edit.modelText(), current, edit.binding().source(), memory, complete) : local;
        });
        RememberedWebsite.Change website = bound.website;
        if (!websiteText.isEmpty()) {
            if (website != null) throw new IllegalArgumentException("请一次调整一个网页的汇入范围。");
            var target = RememberedWebsite.resolve(before);
            var current = target.currentScope(before.intake);
            var scope = compileScope(name, websiteText, current, Intake.Source.IMPORT, memory, complete);
            website = new RememberedWebsite.Change(target, scope);
        }
        RememberedGroup.Change group = bound.group;
        if (!groupText.isEmpty()) {
            if (group != null) throw new IllegalArgumentException("请一次调整一个群聊的汇入范围。");
            var target = RememberedGroup.resolve(before, groupText);
            group = new RememberedGroup.Change(target, compileScope(name, groupText, target.scope(), target.source(), memory, complete));
        }
        String intakeText = parts.restore(String.join("，", intakeParts));
        ItemRules itemDraft = null;
        if (!itemParts.isEmpty()) {
            String requestedRules = String.join("，", itemParts);
            itemDraft = itemParts.size() == 1 && ItemRules.recognizesLocal(requestedRules) ? ItemRules.local(requestedRules, before.items)
                    : ItemRules.response(complete.run(ItemRules.request(name, requestedRules, before.items.withoutApplications(),
                            String.join("，", aliases.isEmpty() ? intakeParts : scopeContext), String.join("，", context), memory)))
                            .retainingApplications(before.items);
        }
        var planning = before.forNamedIntake(intakeText);
        ModelRules.Draft intakeDraft = intakeParts.isEmpty() ? null : modelIntake(name, intakeText, planning, complete);
        AgendaQuery query = null;
        if (!queryParts.isEmpty()) {
            var queryText = String.join("，", queryParts);
            if (intakeParts.isEmpty() && itemParts.isEmpty() && website == null && group == null && !context.isEmpty()) {
                queryText += "，" + String.join("，", context);
            }
            var named = SourceAlias.combinedSearch(queryText, before);
            var source = named.isEmpty() ? SourceAlias.search(queryText, before) : null;
            if (!named.isEmpty()) query = AgendaQuery.namedModel(name, named, complete);
            else if (source != null) query = scopedQuery(name, source, memory, complete);
            else {
                query = AgendaQuery.response(complete.run(AgendaQuery.request(name, queryText, java.time.LocalDate.now(), memory, previous)));
                if (previous != null && AgendaQuery.referencesPrevious(queryText)) query = query.scopedToPrevious(previous);
            }
        }
        var plan = new InstructionPlan(planning, intakeDraft, intakeText, itemDraft, original, website, group, query, external);
        return planning == before ? plan : plan.withInitialNamedChatIntake(before);
    }

    private record ChatParts(List<String> additions, String other) {}

    private static ChatParts mixedChatParts(String text) {
        String plain = Intake.normalize(FeedReader.withoutLinks(text));
        if (!plain.contains("群") || !(Intake.QQ_SOURCE.matcher(plain).find() || plain.contains("微信"))) return null;
        var parts = split(text);
        if (parts.clauses.size() < 2) return null;
        var additions = new ArrayList<String>();
        var other = new ArrayList<String>();
        boolean appending = false;
        for (String raw : parts.clauses) {
            String clause = parts.restore(raw);
            if (ChatGroups.adding(clause)) {
                additions.add(clause);
                appending = true;
            } else if (appending && ChatGroups.startsWithGroup(clause)) {
                additions.add("再收 " + clause);
            } else if (appending && (SOURCE_FILTER.matcher(clause).find() || CHAT_FILTER.matcher(clause).find())) {
                int index = additions.size() - 1;
                additions.set(index, additions.get(index) + "，" + clause);
            } else {
                other.add(clause);
                appending = false;
            }
        }
        return additions.isEmpty() || additions.size() == 1 && other.isEmpty() ? null : new ChatParts(additions, String.join("，", other));
    }

    private static ModelRules.Draft localMixedChat(Intake.Rule current, ChatParts parts) {
        var base = parts.other.isEmpty() ? new ModelRules.Draft(current, List.of()) : ModelRules.localDraft(parts.other, current);
        var additions = parts.additions.stream().map(Intake::localChatAddition).collect(java.util.stream.Collectors.toList());
        return mergeChatDraft(current, base, additions, parts.other);
    }

    private static ModelRules.Draft modelIntake(String name, String instruction, Snapshot before, Complete complete) throws Exception {
        var parts = mixedChatParts(instruction);
        if (parts == null) return modelDraft(name, instruction, before, complete);
        var base = parts.other.isEmpty() ? new ModelRules.Draft(before.intake, List.of()) : modelDraft(name, parts.other, before, complete);
        String chatText = String.join("，", parts.additions);
        var additions = ModelRules.chatAdditions(intakeReply(name, chatText, before, complete), chatText);
        return mergeChatDraft(before.intake, base, additions, parts.other);
    }

    private static ModelRules.Draft mergeChatDraft(Intake.Rule current, ModelRules.Draft base, List<ChatGroups.Addition> additions,
                                                   String instruction) {
        var rule = base.rule().preserveUnmentionedSources(current, instruction, !base.suggestions().isEmpty()).appendChat(additions);
        return new ModelRules.Draft(rule, base.suggestions(), base.stop(), base.calendar());
    }

    private static ModelRules.Draft modelDraft(String name, String instruction, Snapshot before, Complete complete) throws Exception {
        return ModelRules.content(intakeReply(name, instruction, before, complete), before.intake, instruction);
    }

    record SourceExclusion(Intake.Source source, String word, java.util.EnumSet<Intake.Kind> kinds) {}

    static List<SourceExclusion> literalSourceExclusions(String instruction, Intake.Rule current) {
        var parts = split(instruction);
        var candidates = new ArrayList<SourceExclusion>();
        var unbound = new StringBuilder();
        String preceding = "";
        for (String raw : parts.clauses) {
            String clause = parts.restore(raw);
            var exclusion = QUOTED_EXCLUSION.matcher(clause);
            if (!preceding.isEmpty() && exclusion.matches()) {
                String named = Intake.normalize(ChatGroups.withoutGroupNames(preceding));
                var owners = Intake.mentionedSources(named, current.websiteNames());
                var kinds = Intake.literalKinds(FeedReader.withoutLinks(named));
                String word = InstructionMemory.unquote(exclusion.group("word")).strip();
                if (owners.size() == 1 && !owners.contains(Intake.Source.IMPORT) && !kinds.isEmpty()
                        && !word.isEmpty() && word.length() <= 40 && !word.matches("(?s).*[、,，\\r\\n].*")) {
                    candidates.add(new SourceExclusion(owners.iterator().next(), word, kinds));
                    continue;
                }
            }
            unbound.append(clause).append('\n');
            preceding = INTAKE_VERB.matcher(Intake.normalize(clause)).find() ? clause : "";
        }
        String otherText = Intake.normalize(unbound.toString());
        return candidates.stream().filter(hint -> !otherText.contains(Intake.normalize(hint.word))).collect(java.util.stream.Collectors.toList());
    }

    private static String intakeReply(String name, String instruction, Snapshot before, Complete complete) throws Exception {
        var request = ModelRules.request(name, instruction, before.intake).put("stream", false);
        var memory = before.memory;
        if (!memory.isEmpty()) {
            var messages = request.getJSONArray("messages");
            var system = messages.getJSONObject(0);
            system.put("content", system.getString("content")
                    + "\nUse confirmedHistory only to resolve references in the current instruction. Generate only the current requested changes."
                    + memory.modelGuidance());
            var user = messages.getJSONObject(1);
            user.put("content", memory.modelContext(new JSONObject().put("instruction", user.getString("content"))).toString());
        }
        return complete.run(request);
    }

    private static AgendaQuery scopedQuery(String model, SourceAlias.Search source, InstructionMemory memory, Complete complete) throws Exception {
        AgendaQuery query;
        try { query = AgendaQuery.local(source.filters()); }
        catch (IllegalArgumentException moreSpecific) {
            query = AgendaQuery.response(complete.run(AgendaQuery.request(model, source.filters(), java.time.LocalDate.now(), memory, null)));
        }
        return query.scoped(source.target());
    }

    private static InstructionPlan memoryOnly(Snapshot before, String original, InstructionMemory.Proposal proposal) {
        return new InstructionPlan(before, null, "", null, original, null, null, null, null, null, proposal);
    }

    private static JSONObject route(String model, Parts parts, boolean itemHint, boolean previous, InstructionMemory memory,
                                   InterfaceStyle style, PaperColors.Palette base, Complete complete) throws Exception {
        var clauses = new JSONArray(parts.clauses);
        String input = memory.isEmpty() && !itemHint && !previous ? clauses.toString()
                : memory.modelContext(new JSONObject().put("clauses", clauses).put("sectionHint", itemHint ? "ITEMS" : "")
                        .put("hasPreviousQuery", previous)).toString();
        String styling = style == null ? "" : """
                APPEARANCE for requests to restyle or rearrange this app. Include one "appearance" object for the whole request.
                Design values that fit the user description and include only the fields to change. Proposals are previewed before saving.
                """ + InterfaceStyle.parameters(false) + "\nCurrent appearance: " + style.context(base, false);
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content",
                        GUIDANCE + "\nUCAS lecture tool parameters: " + UcasLecturePortal.parameters() + "\n" + styling + memory.modelGuidance()))
                .put(new JSONObject().put("role", "user").put("content", input));
        var request = ModelRules.jsonRequest(model, messages, 600).put("stream", false).put("temperature", 0);
        var routing = ModelRules.object(complete.run(request));
        var routes = routing.getJSONArray("routes");
        if (routes.length() != parts.clauses.size()) throw new IllegalArgumentException("无法核对要求中的每一部分，请重新生成。");
        boolean collecting = false;
        for (int i = 0; i < parts.clauses.size(); i++) {
            String clause = parts.clauses.get(i);
            if (collecting && QUOTED_EXCLUSION.matcher(clause).matches()) {
                routes.put(i, "INTAKE");
            } else {
                String kind = routes.getString(i);
                collecting = (kind.equals("INTAKE") || kind.equals("BOTH")) && INTAKE_VERB.matcher(Intake.normalize(clause)).find();
            }
        }
        return routing;
    }

    private static boolean onlyAliases(Parts parts, List<SourceAlias.Edit> aliases) {
        return aliases.stream().mapToInt(edit -> edit.end() - edit.start()).sum() == parts.clauses.size();
    }

    private record AliasChanges(RememberedWebsite.Change website, RememberedGroup.Change group) {}

    private interface AliasCompiler<E extends Exception> {
        Intake.Scope compile(SourceAlias.Edit edit, Intake.Scope current) throws E;
    }

    private static <E extends Exception> AliasChanges aliasChanges(Snapshot before, List<SourceAlias.Edit> aliases,
                                                                 AliasCompiler<E> compiler) throws E {
        RememberedWebsite.Change website = null;
        RememberedGroup.Change group = null;
        for (var edit : aliases) {
            var target = edit.binding();
            if (target.source() == Intake.Source.IMPORT) {
                var known = RememberedWebsite.named(before, target.name());
                if (before.intake.calendarFeed(known.address())) {
                    throw new IllegalArgumentException("这个来源按日历汇入，请从网页与日历管理对应来源。");
                }
                var scope = compiler.compile(edit, known.currentScope(before.intake));
                if (scope.kinds().equals(java.util.EnumSet.of(Intake.Kind.SCHEDULE))) {
                    throw new IllegalArgumentException("仅日程的地址用于日历接入。要连接日历，请在汇入中附上日历地址。");
                }
                website = new RememberedWebsite.Change(known, scope);
            } else {
                var known = RememberedGroup.named(before.intake, target.source(), target.name());
                group = new RememberedGroup.Change(known, compiler.compile(edit, known.scope()));
            }
        }
        return new AliasChanges(website, group);
    }

    private static Intake.Scope compileScope(String model, String instruction, Intake.Scope current, Intake.Source source,
                                             InstructionMemory memory, Complete complete) throws Exception {
        String reply = complete.run(ModelRules.sourceScopeRequest(model, instruction, current, memory));
        return ModelRules.sourceScopeEdit(reply, current, instruction, source);
    }

    private static String extractSource(List<String> clauses, java.util.function.Predicate<String> referred, String label) {
        int found = -1;
        for (int i = 0; i < clauses.size(); i++) if (referred.test(clauses.get(i))) {
            if (found >= 0) throw new IllegalArgumentException("请一次指明一个记忆中的" + label + "，或分别写明名称。");
            found = i;
        }
        if (found < 0) return "";
        var phrase = new StringBuilder(clauses.remove(found));
        while (found < clauses.size() && SOURCE_FILTER.matcher(clauses.get(found)).find()
                && !RememberedGroup.referred(clauses.get(found)) && !RememberedWebsite.referred(clauses.get(found))
                && PublicSources.requested(clauses.get(found)).isEmpty()) {
            phrase.append('，').append(clauses.remove(found));
        }
        return phrase.toString();
    }

    private static String validate(String raw) {
        String instruction = raw.trim();
        if (instruction.isEmpty() || instruction.length() > 1000) throw new IllegalArgumentException("请输入 1 至 1000 字的规则要求。");
        return instruction;
    }

    private InstructionPlan withCalendar(String original, CalendarFeed.IntakeRequest request) {
        if (action != null || memoryProposal != null) {
            throw new IllegalArgumentException("请单独确认事项操作或记忆，再添加日历汇入。");
        }
        var draft = intake == null ? new ModelRules.Draft(before.intake, List.of()) : intake;
        return new InstructionPlan(before, draft.withCalendar(request), intakeText, items, original, website, group, query, action,
                adjustment, memoryProposal, chatFilters, websiteCorrection, initialNamedChatIntake);
    }

    private record CalendarParts(String other, CalendarFeed.IntakeRequest request) {}

    private InstructionPlan withWebAddress(String original, PendingWebAddress.Change request) {
        if (action != null || memoryProposal != null || adjustment != null) {
            throw new IllegalArgumentException("请单独确认事项操作或记忆，再添加网页汇入。");
        }
        var draft = intake == null ? new ModelRules.Draft(before.intake, List.of()) : intake;
        return new InstructionPlan(before, draft.withWebAddress(request), intakeText, items, original, website, group, query, action,
                adjustment, memoryProposal, chatFilters, websiteCorrection, initialNamedChatIntake);
    }

    public static InstructionPlan addressFollowUp(String text, Snapshot before) {
        String input = text.strip();
        var correction = PendingWebsites.correctionReply(input, before);
        if (correction != null) return correction;
        if (ADDRESS_START.matcher(input).find()) {
            String[] clauses = ADDRESS_BOUNDARY.split(input);
            if (clauses.length > 1) return addressBatch(clauses, before);
        }
        var calendar = resumeCalendarReply(input, before);
        if (calendar != null) return calendar;
        var reply = PendingWebAddress.reply(text);
        if (reply == null || before.pendingWebAddresses.isEmpty() && !reply.cancel() && reply.position() == null) return null;
        var target = PendingWebAddress.target(before.pendingWebAddresses, reply.position());
        return reply.cancel() ? cancelWebAddress(before, target) : resumeWebAddress(reply.address(), before, target);
    }

    private static InstructionPlan addressBatch(String[] clauses, Snapshot before) {
        var resolved = new ArrayList<PendingWebAddress.Resolution>();
        var targets = new java.util.HashSet<PendingWebAddress.Entry>();
        var used = new java.util.LinkedHashSet<String>();
        List<String> calendar = List.of();
        for (String clause : clauses) {
            String part = clause.strip().replaceFirst("[。！]+$", "");
            var reply = PendingWebAddress.reply(part);
            List<String> addresses;
            if (reply != null && !reply.cancel()) {
                var target = PendingWebAddress.target(before.pendingWebAddresses, reply.position());
                if (!targets.add(target)) throw new IllegalArgumentException("同一个待接入网页出现了多次，请核对序号。");
                addresses = webReplyAddresses(reply.address(), before);
                resolved.add(new PendingWebAddress.Resolution(target, addresses));
            } else {
                String address = CalendarFeed.addressReply(part);
                if (address == null) throw new IllegalArgumentException("请为每个待接入来源填写 HTTPS 地址。");
                requireCalendarPending(before);
                if (!calendar.isEmpty()) throw new IllegalArgumentException("日历地址出现了多次，请核对要接入的地址。");
                addresses = calendarReplyAddresses(address, before);
                calendar = addresses;
            }
            for (String address : addresses) {
                if (!used.add(address)) throw new IllegalArgumentException("同一个地址对应了多个来源，请核对每条地址。");
            }
        }
        FeedReader.addAddresses(before.feeds, new ArrayList<>(used));
        String label = "填写多个来源地址";
        var plan = intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "");
        if (!resolved.isEmpty()) plan = plan.withWebAddress(label, new PendingWebAddress.Change(List.of(), resolved));
        return calendar.isEmpty() ? plan : plan.withCalendar(label, new CalendarFeed.IntakeRequest(calendar, false));
    }

    private record WebAddressPart(List<String> filters, String other) {}

    private static WebAddressPart deferredWebPart(String text) {
        if (!PendingWebAddress.MENTION.matcher(text).find()) return null;
        var parts = split(text);
        var others = new ArrayList<String>();
        var scopes = new ArrayList<String>();
        for (int i = 0; i < parts.clauses().size(); i++) {
            String clause = parts.restore(parts.clauses().get(i));
            String normalized = Intake.normalize(clause);
            if (!scopes.isEmpty() && PendingWebAddress.MENTION.matcher(normalized).lookingAt()) normalized = "汇入 " + normalized;
            var request = PendingWebAddress.REQUEST.matcher(normalized);
            String next = i + 1 < parts.clauses().size() ? parts.restore(parts.clauses().get(i + 1)) : "";
            if (!request.matches() || !FeedReader.literalAddresses(clause).isEmpty()
                    || !next.isEmpty() && FeedReader.withoutLinks(next).isBlank() || !PublicSources.requested(clause).isEmpty()) {
                others.add(clause);
                continue;
            }
            var wanted = new ArrayList<String>();
            String filters = request.group(1).strip();
            if (!filters.isEmpty()) wanted.add(PendingWebAddress.FILTER.matcher(filters).find() ? filters : "只收" + filters);
            while (i + 1 < parts.clauses().size()) {
                String filter = parts.restore(parts.clauses().get(i + 1));
                if (!PendingWebAddress.FILTER.matcher(filter).find()) break;
                wanted.add(filter);
                i++;
            }
            scopes.add(String.join("；", wanted));
        }
        return scopes.isEmpty() ? null : new WebAddressPart(scopes, String.join("，", others));
    }

    private static InstructionPlan resumeCalendarReply(String text, Snapshot before) {
        if (CANCEL_CALENDAR_ADDRESS.equals(Intake.normalize(text).replaceFirst("[。！!]+$", ""))) {
            requireCalendarPending(before);
            return intakeOnly(before, new ModelRules.Draft(before.intake, List.of()), "")
                    .withCalendar(CANCEL_CALENDAR_ADDRESS, new CalendarFeed.IntakeRequest(List.of(), false));
        }
        if (!before.calendarAddressPending) return null;
        String address = CalendarFeed.addressReply(text);
        return address == null ? null : resumeCalendar(address, before);
    }

    private static CalendarParts calendarParts(String text) {
        String plain = Intake.normalize(FeedReader.withoutLinks(text));
        if (!plain.contains("日历") && !plain.contains("日程") && !plain.contains("icalendar")) return null;
        if (CalendarFeed.requested(text)) {
            var addresses = FeedReader.mentionedAddresses(text);
            if (addresses.isEmpty() && !text.equals(FeedReader.withoutLinks(text))) throw new IllegalArgumentException(CalendarFeed.ADDRESS_REQUIRED);
            return new CalendarParts("", new CalendarFeed.IntakeRequest(addresses, addresses.isEmpty()));
        }
        boolean collecting = INTAKE_VERB.matcher(plain).find();
        var parts = split(text, true, collecting);
        var others = new ArrayList<String>();
        var calendars = new java.util.LinkedHashSet<String>();
        boolean found = false, missing = false;
        for (int i = 0; i < parts.clauses.size(); i++) {
            String clause = parts.restore(parts.clauses.get(i));
            if (!CalendarFeed.requested(clause) && !(collecting && CalendarFeed.namedSource(clause))) {
                others.add(clause);
                continue;
            }
            found = true;
            var addresses = new ArrayList<>(FeedReader.literalAddresses(clause));
            while (i + 1 < parts.clauses.size()) {
                String next = parts.restore(parts.clauses.get(i + 1));
                var links = FeedReader.literalAddresses(next);
                if (links.isEmpty() || !FeedReader.withoutLinks(next).isBlank()) break;
                addresses.addAll(links);
                i++;
            }
            calendars.addAll(addresses);
            missing |= addresses.isEmpty();
        }
        if (!found) return null;
        return new CalendarParts(String.join("，", others), new CalendarFeed.IntakeRequest(new ArrayList<>(calendars), missing));
    }

    private record Parts(List<String> clauses, Map<String, String> addresses) {
        String restore(String clause) {
            for (var site : addresses.entrySet()) clause = clause.replace(site.getKey(), site.getValue());
            return clause;
        }
    }

    private static Parts split(String raw) {
        return split(raw, false, INTAKE_VERB.matcher(Intake.normalize(FeedReader.withoutLinks(raw))).find());
    }

    private static Parts split(String raw, boolean literal, boolean sharedIntake) {
        var addresses = new LinkedHashMap<String, String>();
        String marker = "网址引用";
        while (raw.contains("⟦" + marker)) marker = "_" + marker;
        var sites = new ArrayList<>(literal ? FeedReader.literalAddresses(raw) : FeedReader.mentionedAddresses(raw));
        sites.sort(java.util.Comparator.comparingInt(String::length).reversed());
        for (var site : sites) {
            String key = "⟦" + marker + (addresses.size() + 1) + "⟧";
            addresses.put(key, site);
            raw = raw.replace(site, key);
        }
        raw = HTTP.matcher(FeedReader.withoutLinks(raw)).replaceAll(" ");
        var clauses = new ArrayList<String>();
        var nesting = new StringBuilder();
        var joined = JOIN.matcher(raw);
        var joinedSource = SOURCE_JOIN.matcher(raw);
        int start = 0;
        String prefix = "";
        String openings = "「『“‘【《（(";
        String closings = "」』”’】》）)";
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (nesting.length() > 0 && nesting.charAt(nesting.length() - 1) == ch) { nesting.setLength(nesting.length() - 1); continue; }
            int next = openings.indexOf(ch);
            if (next >= 0 || ch == '"') nesting.append(ch == '"' ? ch : closings.charAt(next));
            else if (nesting.length() == 0 && "，,；;。\n".indexOf(ch) >= 0) {
                add(clauses, prefix + raw.substring(start, i));
                start = i + 1;
                prefix = "";
            } else if (nesting.length() == 0 && i > start && joined.region(i, raw.length()).lookingAt()) {
                add(clauses, prefix + raw.substring(start, i));
                start = i;
                prefix = "";
            } else if (nesting.length() == 0 && i > start && sharedIntake && joinedSource.region(i, raw.length()).lookingAt()) {
                add(clauses, prefix + raw.substring(start, i));
                prefix = joinedSource.group("chat") == null ? "汇入" : "再收 ";
                start = joinedSource.end();
                i = start - 1;
            }
        }
        add(clauses, prefix + raw.substring(start));
        if (clauses.isEmpty() || clauses.size() > 24) throw new IllegalArgumentException("请把这次规则要求整理成 1 至 24 小句。");
        return new Parts(clauses, addresses);
    }

    private static void add(List<String> clauses, String clause) {
        if (!clause.trim().isEmpty()) clauses.add(clause.trim());
    }
}
