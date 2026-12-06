package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Grounds a model-assisted notification request in the source names actually typed on this device. */
public final class ApplicationIntake {
    private static final Pattern INTENT = Pattern.compile("汇入|接入|收集|收录|跟进|留意|留心|关注|盯着|收进|收下|收起来|收一下|都\\s*收|以后.*通知|有新.*就");
    private static final Pattern EXISTING_ACTION = Pattern.compile("有哪些|还有哪些|还有什么|有多少|有没有|是否|之前.{0,8}收了|^事项规则"
            + "|^(?:(?:请|帮我)\\s*)?(?:查看|看看|列出|打开|(?:停止|暂停|取消|不再)\\s*(?:自动)?(?:汇入|收录|收集|跟进|关注))");
    private static final Pattern CONNECTOR = Pattern.compile("(?<![a-z0-9_./-])(?:qq|tim|wechat|weixin)(?![a-z0-9_./-])|微信(?!读书|支付)|国科大在线|超星学习通|学习通|超星|课程平台|日历|网页|网站",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADDRESS = Pattern.compile("https?://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern BETWEEN_ROUTES = Pattern.compile("(?:[\\s，,、。；;！!？?]|也|再|和|与|以及|还有|另外|同时|并且?|又|请|帮我|我想|我希望|我需要|希望|想要|需要)*");
    private static final Pattern LOCAL_SEPARATOR = Pattern.compile("[，,、；;\\r\\n]|(?:和|与|及|以及|还有|同时|并且)\\s*$");
    private static final Pattern INITIAL_ONLY = Pattern.compile("^\\s*(?:只|仅)\\s*(?=汇入)");
    private static final Pattern LOCAL_LEAD = Pattern.compile("(?:\\s|请|帮我|我想|我希望|以后|今后|后续|持续|一直|再|也|一起|汇入|接入|留意|留心|跟进|关注|收录|收集|收一下|盯着|从|把|另外|同时)*");
    private static final Pattern LOCAL_HEAD = Pattern.compile("^\\s*(?:都\\s*(?=有新))?(?:(?:里面|里|上|中)?\\s*(?:的|有(?=新)|发了|发的|发布了|发布的|发来|收到))?\\s*"
            + "(?:新的|新(?=作业|报名|资料|会议|日程))?\\s*");
    private static final Pattern LOCAL_TAIL = Pattern.compile("\\s*(?:(?:(?:也(?:都)?|就|都)\\s*(?:一起|帮我)?\\s*(?:汇入|收进来|收下来|收起来|收下|收一下|跟进|收录|收))|我也想跟进)?[。！!\\s]*$");
    private static final Pattern SHARED_JOIN = Pattern.compile("\\s*(?:和|与|及|以及|、)\\s*");
    private static final Pattern SHARED_SCOPE = Pattern.compile("^\\s*(?:(?:里面|里|上|中)?的|都(?:只收|有|要|收集|收录|汇入|收进来))"
            + "|都\\s*(?:一起|帮我)?\\s*(?:汇入|收进来|收下来|收起来|收下|收一下|跟进|收录|收)[。！!\\s]*$");
    private static final String LIST_JOIN = "(?:以及|和|与|及|、)";
    private static final Pattern EXCLUSION = Pattern.compile("^(?:排除|不收|不要)\\s*(.+)$");
    private static final String KEYWORD_PREFIX = "关键词\\s*(?:改为|设为|设成|是|为|包含|[:：])";
    private static final String ALL_KEYWORD_PREFIX = "(?:关键词\\s*)?(?:(?:需要|要求|须|必须)\\s*)?同时包含";
    private static final Pattern KEYWORDS = Pattern.compile("^" + KEYWORD_PREFIX + "\\s*(.*)$");
    private static final Pattern ALL_KEYWORDS = Pattern.compile("^" + ALL_KEYWORD_PREFIX + "\\s*(.*)$");
    private static final Pattern KEYWORD_CLAUSE = Pattern.compile("[，,；;]\\s*(?:" + ALL_KEYWORD_PREFIX + "|" + KEYWORD_PREFIX + ")[^，,；;\\r\\n]*");
    private static final String WORD = "\\s*(?:[「『“\"]([^」』”\"、，,\\r\\n]{1,24})[」』”\"]"
            + "|([\\p{L}\\p{N}_ -]{1,24}?))\\s*";
    private static final Pattern EXCLUSION_WORD = Pattern.compile(WORD + "(?:(" + LIST_JOIN + ")|$)");
    private static final Pattern KEYWORD_WORD = Pattern.compile(WORD + "(?:(或者|或|、)|$)");
    private static final Pattern ALL_KEYWORD_WORD = Pattern.compile(WORD + "(?:(以及|并且|且|和|与|、)|$)");
    private static final Pattern KEYWORD_JOIN = Pattern.compile("和|与|及|且|同时");
    private static final Pattern TOPIC_JOIN = Pattern.compile("\\s*" + LIST_JOIN + "\\s*");
    private static final Pattern TOPIC_NOUN = Pattern.compile("[\\p{L}\\p{N}_ -]{0,24}?(?:审批|公告|提醒|作业|会议|例会|组会|周会|日程|报名|资料|排班|工单|故障|通知)(?:通知|提醒)?");
    private static final Pattern OTHER_ACTION = Pattern.compile("不要|不收|不汇入|不含|别收|停止|取消|暂停|排除|忽略|过滤|除了|没有|都要|所有|不同|回复|提交|删除|转发给|推送给|提醒我|只看|仅看|全部"
            + "|收进|收集|收录|收下|收一下|汇入|跟进|关注|留意|留心|帮我|希望|如果|需要|通过后|来自|并且|以及|或者|只收|仅收|关键词|(?:会议|审批|作业|资料|报名)[和及与]");
    private static final String INVALID = "请重新说明要跟进的来源和各自的范围。";
    public static final String LOCAL_HELP = "请写明来源和主题，例如「QQ 和微信的资料都收」或「汇入钉钉和飞书的审批通知」。";

    private ApplicationIntake() {}

    private record Hint(String name, int start, int end, boolean dedicated) {}
    private record Link(String marker, String address) {}
    // Null keywords leave the condition unspecified. An empty list explicitly clears it.
    private record LocalScope(String topic, EnumSet<Intake.Kind> kinds, List<String> exclusions, List<String> keywords,
                              boolean requireAllKeywords) {}

    public static boolean mayRoute(String text) {
        String plain = Intake.normalize(ADDRESS.matcher(text).replaceAll(" "));
        return !plain.isEmpty() && plain.length() <= 1000 && INTENT.matcher(plain).find() && !EXISTING_ACTION.matcher(plain).find();
    }

    public static Input input(String instruction, Iterable<String> localNames) {
        return input(instruction, localNames, false);
    }

    static List<AppNotice.Request> initialConnectorRequests(String instruction) {
        var input = input(INITIAL_ONLY.matcher(instruction).replaceFirst(""), List.of(), true);
        return input == null ? List.of() : input.local();
    }

    private static Input input(String instruction, Iterable<String> localNames, boolean includeIndependentConnectors) {
        if (!mayRoute(instruction)) return null;
        instruction = ChatGroups.intakeTargets(instruction);
        StringBuilder masked = new StringBuilder();
        var links = new ArrayList<Link>();
        var addresses = ADDRESS.matcher(instruction);
        int cursor = 0;
        while (addresses.find()) {
            String marker = "【链接" + (links.size() + 1) + "】";
            while (instruction.contains(marker)) marker = "【" + marker + "】";
            links.add(new Link(marker, addresses.group()));
            masked.append(instruction, cursor, addresses.start()).append(marker);
            cursor = addresses.end();
        }
        String text = masked.append(instruction, cursor, instruction.length()).toString();
        var groups = new ArrayList<java.util.regex.MatchResult>();
        var namedGroups = ChatGroups.NAMED_GROUP.matcher(text);
        while (namedGroups.find()) groups.add(namedGroups.toMatchResult());
        var keywordClauses = new ArrayList<java.util.regex.MatchResult>();
        var keywords = KEYWORD_CLAUSE.matcher(text);
        while (keywords.find()) keywordClauses.add(keywords.toMatchResult());
        var apps = new ArrayList<Hint>();
        var uniqueNames = new LinkedHashSet<String>();
        for (String name : localNames) uniqueNames.add(name);
        for (String name : uniqueNames) {
            if (name.isBlank() || name.length() > 512 || AppNotice.builtIn(name)) continue;
            var matches = Pattern.compile(Pattern.quote(name), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
            while (matches.find()) if (wholeName(text, matches.start(), matches.end()) && !insideGroup(groups, matches.start())
                    && !insideKeywordClause(keywordClauses, matches.start())) {
                apps.add(new Hint(matches.group(), matches.start(), matches.end(), false));
            }
        }
        apps.sort(Comparator.comparingInt(Hint::start).thenComparing(Comparator.comparingInt(Hint::end).reversed()));
        var hints = new ArrayList<Hint>();
        for (var app : apps) if (hints.isEmpty() || hints.get(hints.size() - 1).end() <= app.start()) hints.add(app);
        var connectors = CONNECTOR.matcher(text);
        while (connectors.find()) {
            var hint = new Hint(connectors.group(), connectors.start(), connectors.end(), true);
            if (!insideGroup(groups, hint.start()) && !insideKeywordClause(keywordClauses, hint.start())
                    && hints.stream().noneMatch(app -> app.start() < hint.end() && hint.start() < app.end())) hints.add(hint);
        }
        hints.sort(Comparator.comparingInt(Hint::start));
        var input = new Input(text, List.copyOf(hints), List.copyOf(links));
        if (includeIndependentConnectors || !apps.isEmpty()) return input;
        var local = input.local();
        String shared = input.sharedConnectorTail();
        if (!shared.isEmpty()) {
            var scope = scopedTopic(shared, true);
            if (!local.isEmpty() || scope != null && !scope.kinds().isEmpty()) return input;
        }
        return local.stream().anyMatch(request -> request.chatFilter() != null) ? input : null;
    }

    private static boolean insideGroup(List<java.util.regex.MatchResult> groups, int at) {
        return groups.stream().anyMatch(group -> group.start(1) <= at && at < group.end(1));
    }

    private static boolean insideKeywordClause(List<java.util.regex.MatchResult> clauses, int at) {
        return clauses.stream().anyMatch(clause -> clause.start() <= at && at < clause.end());
    }

    private static boolean wholeName(String text, int start, int end) {
        return (start == 0 || !identifier(text.charAt(start)) || !identifier(text.charAt(start - 1)))
                && (end == text.length() || !identifier(text.charAt(end - 1)) || !identifier(text.charAt(end)));
    }

    private static boolean identifier(char character) {
        return character < 128 && (Character.isLetterOrDigit(character) || "_./!-".indexOf(character) >= 0);
    }

    private static String trimTopic(String tail) {
        String topic = LOCAL_HEAD.matcher(tail.strip()).replaceFirst("");
        return LOCAL_TAIL.matcher(topic).replaceFirst("").strip();
    }

    static String localFilter(String remainder) {
        return localFilter(remainder, false);
    }

    private static boolean validTopic(String topic) {
        return TOPIC_NOUN.matcher(topic).matches() && !OTHER_ACTION.matcher(topic).find();
    }

    private static String localFilter(String remainder, boolean stripSourcePhrasing) {
        var scope = scopedTopic(remainder, stripSourcePhrasing);
        if (scope == null) return null;
        String plain = scope.topic();
        var keywords = scope.keywords();
        String filter;
        if (scope.kinds().size() > 1) filter = "只收" + scope.kinds().stream().map(kind -> kind.label)
                .collect(java.util.stream.Collectors.joining("、"));
        else if (!scope.kinds().isEmpty()) filter = plain;
        else if (ScheduleMatch.requested(plain)) {
            if (keywords != null && !scope.requireAllKeywords()) throw new IllegalArgumentException("具体会议名称已作为关键词，可用「同时包含」添加其他条件。");
            if (keywords == null) return "只收日程；关键词：" + plain + exclusionText(scope.exclusions());
            var combined = new LinkedHashSet<>(List.of(plain));
            combined.addAll(keywords);
            keywords = List.copyOf(combined);
            filter = "只收日程";
        }
        else filter = plain + "通知";
        if (keywords != null) {
            String prefix = scope.requireAllKeywords() ? "；同时包含" : "；关键词是";
            filter += keywords.isEmpty() ? "；不限关键词" : prefix + "「" + String.join("」、「", keywords) + "」";
        }
        return filter + exclusionText(scope.exclusions());
    }

    private static String exclusionText(List<String> exclusions) {
        return exclusions.isEmpty() ? "" : "；添加排除词「" + String.join("」、「", exclusions) + "」";
    }

    private static LocalScope scopedTopic(String remainder, boolean stripSourcePhrasing) {
        String[] parts = remainder.split("[，,；;]", -1);
        String topic = stripSourcePhrasing ? trimTopic(parts[0]) : parts[0].strip();
        var kinds = categories(topic);
        if (kinds.isEmpty() && !validTopic(topic)) return null;
        String plain = topic.replaceFirst("(?:通知|提醒)$", "");
        if (plain.isEmpty()) return null;
        List<String> keywords = null;
        boolean all = false;
        List<String> exclusions = List.of();
        for (int index = 1; index < parts.length; index++) {
            String clause = parts[index].strip().replaceFirst("[。！!]+$", "").strip();
            var required = KEYWORDS.matcher(clause);
            var together = allKeywords(clause);
            boolean any = required.matches();
            if (together != null || any || ScopeAdjustment.clearsKeywords(clause)) {
                if (keywords != null) throw new IllegalArgumentException("每个范围只设置一次关键词。");
                all = together != null;
                keywords = all ? together : any ? anyKeywords(required.group(1)) : List.of();
                continue;
            }
            var excluded = EXCLUSION.matcher(clause);
            if (!excluded.matches() || !exclusions.isEmpty()) return null;
            exclusions = filterWords(excluded.group(1), EXCLUSION_WORD);
            if (exclusions == null) return null;
        }
        return new LocalScope(plain, kinds, exclusions, keywords, all);
    }

    static List<String> allKeywords(String clause) {
        var together = ALL_KEYWORDS.matcher(clause);
        if (!together.matches()) return null;
        var words = filterWords(together.group(1), ALL_KEYWORD_WORD);
        if (words == null || words.isEmpty()) throw new IllegalArgumentException("请写明要同时包含的关键词，多项用「和」或顿号分隔。");
        return words;
    }

    static List<String> anyKeywords(String list) {
        var words = filterWords(list, KEYWORD_WORD);
        if (words == null || words.isEmpty()) throw new IllegalArgumentException("请写明关键词，多项用「或」或顿号分隔。");
        return words;
    }

    private static List<String> filterWords(String list, Pattern pattern) {
        var matcher = pattern.matcher(list);
        boolean keywords = pattern != EXCLUSION_WORD;
        var words = new LinkedHashMap<String, String>();
        int offset = 0;
        while (offset < list.length()) {
            if (!matcher.region(offset, list.length()).lookingAt()) return null;
            boolean quoted = matcher.group(1) != null;
            String word = (quoted ? matcher.group(1) : matcher.group(2)).strip();
            if (word.isBlank() || word.codePoints().anyMatch(Character::isISOControl)) return null;
            if (pattern == KEYWORD_WORD && !quoted && KEYWORD_JOIN.matcher(word).find()) {
                throw new IllegalArgumentException("多个关键词可用「或」分隔。若是一个完整词组，请用引号标出。");
            }
            if (pattern == ALL_KEYWORD_WORD && !quoted && word.contains("或")) {
                throw new IllegalArgumentException("「同时包含」的词都要命中。请用「和」连接，或给完整词组加引号。");
            }
            if ((!keywords || !quoted) && OTHER_ACTION.matcher(word).find()) return null;
            words.putIfAbsent(Intake.normalize(word), word);
            offset = matcher.end();
            if (offset == list.length() && matcher.group(3) != null) return null;
        }
        if (words.size() > 8) throw new IllegalArgumentException("每个范围最多可保存 8 个" + (keywords ? "关键词。" : "排除词。"));
        return List.copyOf(words.values());
    }

    private static Intake.Kind category(String topic) {
        return switch (topic.replaceFirst("(?:通知|提醒)$", "")) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "会议", "日程" -> Intake.Kind.SCHEDULE;
            case "报名", "活动报名" -> Intake.Kind.EVENT;
            case "资料" -> Intake.Kind.REFERENCE;
            default -> null;
        };
    }

    private static boolean supportsCategories(Hint hint, EnumSet<Intake.Kind> categories) {
        return switch (Intake.normalize(hint.name())) {
            case "日历" -> categories.equals(EnumSet.of(Intake.Kind.SCHEDULE));
            case "国科大在线", "超星学习通", "学习通", "超星", "课程平台" -> categories.equals(EnumSet.of(Intake.Kind.HOMEWORK));
            default -> true;
        };
    }

    private static EnumSet<Intake.Kind> categories(String topic) {
        var kinds = EnumSet.noneOf(Intake.Kind.class);
        for (var part : TOPIC_JOIN.split(topic, -1)) {
            var kind = category(part);
            if (kind == null) return EnumSet.noneOf(Intake.Kind.class);
            kinds.add(kind);
        }
        return kinds;
    }

    public static final class Input {
        private final String text;
        private final List<Hint> hints;
        private final List<Link> links;

        private Input(String text, List<Hint> hints, List<Link> links) {
            this.text = text;
            this.hints = hints;
            this.links = links;
        }

        public boolean needsRouting(List<AppNotice.Request> parsed) {
            for (int index = 1; index < hints.size(); index++) {
                if (joined(hints.get(index - 1), hints.get(index))) return true;
            }
            var apps = new LinkedHashSet<String>();
            for (var part : parsed) if (!part.dedicated()) apps.add(Intake.normalize(part.name()));
            String dedicated = Intake.normalize(AppNotice.dedicatedInstruction(parsed));
            return hints.stream().anyMatch(hint -> hint.dedicated() ? !dedicated.contains(Intake.normalize(hint.name()))
                    : !apps.contains(Intake.normalize(hint.name()))) || local().stream().anyMatch(request -> request.chatFilter() != null);
        }

        private String sharedConnectorTail() {
            for (int index = 1; index < hints.size(); index++) {
                var last = hints.get(index);
                if (!joined(hints.get(index - 1), last) || index + 1 < hints.size() && joined(last, hints.get(index + 1))) continue;
                String tail = text.substring(sourceEnd(last));
                if (sharedScope(tail)) return tail;
            }
            return "";
        }

        public List<AppNotice.Request> local() {
            if (!links.isEmpty()) return List.of();
            var requests = new ArrayList<AppNotice.Request>();
            var names = new LinkedHashSet<String>();
            int start = 0;
            for (int index = 0; index < hints.size(); ) {
                if (!LOCAL_LEAD.matcher(text.substring(start, sourceStart(hints.get(index)))).matches()) return List.of();
                int last = index;
                while (last + 1 < hints.size() && joined(hints.get(last), hints.get(last + 1))) last++;
                int scope = sourceEnd(hints.get(last));
                int end = text.length();
                int next = end;
                if (last + 1 < hints.size()) {
                    int following = sourceStart(hints.get(last + 1));
                    if (scope > following) return List.of();
                    var separators = LOCAL_SEPARATOR.matcher(text.substring(scope, following));
                    while (separators.find()) {
                        end = scope + separators.start();
                        next = scope + separators.end();
                    }
                    if (end == text.length()) return List.of();
                }
                String tail = text.substring(scope, end);
                if (last > index && !sharedScope(tail)) return List.of();
                for (; index <= last; index++) {
                    var hint = hints.get(index);
                    if (!names.add(sourceKey(hint))) return List.of();
                    var request = localRequest(hint, tail);
                    if (request == null) return List.of();
                    requests.add(request);
                }
                start = next;
            }
            return List.copyOf(requests);
        }

        private int sourceStart(Hint hint) { return quoted(hint) ? hint.start() - 1 : hint.start(); }

        private int sourceEnd(Hint hint) {
            if (quoted(hint)) return hint.end() + 1;
            if (!hint.dedicated()) return hint.end();
            var group = ChatGroups.NAMED_GROUP.matcher(text).region(hint.start(), text.length());
            return group.lookingAt() ? group.end() : hint.end();
        }

        private boolean quoted(Hint hint) {
            if (hint.start() == 0 || hint.end() == text.length()) return false;
            int quote = "「『“\"".indexOf(text.charAt(hint.start() - 1));
            return quote >= 0 && text.charAt(hint.end()) == "」』”\"".charAt(quote);
        }

        private String sourceText(Hint hint) { return text.substring(sourceStart(hint), sourceEnd(hint)); }

        private String sourceKey(Hint hint) {
            var group = ChatGroups.NAMED_GROUP.matcher(sourceText(hint));
            if (hint.dedicated() && group.matches()) {
                return Intake.normalize(hint.name()) + "\n" + ChatGroups.key(groupName(group));
            }
            return Intake.normalize(hint.name());
        }

        private static String groupName(java.util.regex.Matcher group) {
            String name = group.group(1);
            return name.substring(1, name.length() - 1);
        }

        private boolean joined(Hint left, Hint right) {
            int from = sourceEnd(left);
            int to = sourceStart(right);
            return from <= to && SHARED_JOIN.matcher(text.substring(from, to)).matches();
        }

        private boolean sharedScope(String tail) { return SHARED_SCOPE.matcher(tail.split("[，,；;]", 2)[0]).find(); }

        private AppNotice.Request localRequest(Hint hint, String tail) {
            String source = sourceText(hint);
            if (!hint.dedicated()) {
                var filter = localFilter(tail, true);
                return filter == null ? null : new AppNotice.Request(hint.name(), filter, true, (source + tail).strip());
            }
            var scope = scopedTopic(tail, true);
            if (scope == null || scope.kinds().isEmpty() || !supportsCategories(hint, scope.kinds())) return null;
            if (scope.exclusions().isEmpty() && scope.keywords() == null) {
                String topic = Intake.normalize(hint.name()).equals("日历") ? "日程" : scope.topic();
                return AppNotice.request("汇入 " + source + "的" + topic);
            }
            var group = ChatGroups.NAMED_GROUP.matcher(source);
            if (!group.matches()) {
                if (scope.requireAllKeywords()) throw new IllegalArgumentException("请写明应用或 QQ、微信的具体群名，再设置同时包含的关键词。");
                return null;
            }
            var platform = hint.name().equalsIgnoreCase("qq") ? Intake.Source.QQ : Intake.Source.WECHAT;
            var filter = new ChatGroups.Filter(platform, groupName(group), scope.kinds(), scope.exclusions(), scope.keywords(), scope.requireAllKeywords());
            return new AppNotice.Request(hint.name(), "", false, (source + tail).strip(), filter);
        }

        public List<AppNotice.Request> model(String name, InstructionPlan.Complete complete) throws Exception {
            var candidates = new JSONArray();
            for (int index = 0; index < hints.size(); index++) {
                var hint = hints.get(index);
                candidates.put(new JSONObject().put("source", index + 1).put("mention", hint.name())
                        .put("start", hint.start()).put("kind", hint.dedicated() ? "connector" : "application"));
            }
            var instructions = """
                    Identify a request to continuously collect new notifications or source items. Return only
                    {"routes":[{"source":1,"text":"a verbatim contiguous part of instruction containing that source mention and its complete scope"}]}.
                    The numbered candidates are user-typed source mentions at zero-based offsets. Use routes in the original order, with no overlap.
                    Include every intended source and its qualifiers, including all or any keyword matching and exclusions. Keep link markers in the relevant entry.
                    When the user joins sources with 和, 与, 及, 以及 or 、 and writes one explicitly shared scope after the list,
                    use {"sources":[1,2],"text":"verbatim source list and shared scope"} in one entry. Keep separately specified scopes in separate entries.
                    Where possible start an entry for a connector at the source name or named group. Do not invent, rewrite, or translate any text.
                    Return {"routes":[]} for lookups, single-item reminders, actions on an external service, or if this is not a request to start ongoing intake.
                    The response only describes a preview. It cannot connect or edit a source.
                    """;
            var user = new JSONObject().put("instruction", text).put("candidates", candidates);
            var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", instructions))
                    .put(new JSONObject().put("role", "user").put("content", user.toString()));
            return validate(ModelRules.object(complete.run(ModelRules.jsonRequest(name, messages, 1400).put("stream", false).put("temperature", 0))));
        }

        private List<AppNotice.Request> validate(JSONObject value) throws Exception {
            var routes = value.optJSONArray("routes");
            if (value.length() != 1 || routes == null || routes.length() > hints.size()) throw invalid();
            if (routes.length() == 0) {
                if (hints.stream().allMatch(Hint::dedicated)) throw invalid();
                return List.of();
            }
            var requests = new ArrayList<AppNotice.Request>();
            var covered = new LinkedHashSet<Hint>();
            int offset = 0;
            for (int index = 0; index < routes.length(); index++) {
                var route = routes.optJSONObject(index);
                if (route == null || route.length() != 2 || !(route.opt("text") instanceof String fragment) || fragment.isBlank()) throw invalid();
                var selected = routeSources(route);
                var hint = selected.get(0);
                int position = hints.indexOf(hint);
                if (position > 0 && joined(hints.get(position - 1), hint)) throw invalid();
                boolean shared = selected.size() > 1;
                int start = text.indexOf(fragment, offset);
                int end = start + fragment.length();
                if (start < 0 || start > hint.start() || hint.end() > end || !BETWEEN_ROUTES.matcher(text.substring(offset, start)).matches()) throw invalid();
                for (var part : hints) if (start < part.end() && part.start() < end) {
                    if (shared ? !selected.contains(part) : part.dedicated() != hint.dedicated() || !part.name().equalsIgnoreCase(hint.name())) throw invalid();
                    covered.add(part);
                }
                offset = end;
                if (shared) requests.addAll(sharedRequests(selected, start, end));
                else if (hint.dedicated()) requests.add(dedicated(fragment, hint, start));
                else {
                    String requirement = fragment;
                    for (var link : links) requirement = requirement.replace(link.marker(), " ");
                    var parsed = AppNotice.request("汇入 " + requirement);
                    if (parsed != null && Intake.normalize(parsed.name()).equals(Intake.normalize(hint.name()))) requirement = parsed.filters();
                    if (Intake.normalize(requirement).equals(Intake.normalize(hint.name()))) throw invalid();
                    requests.add(new AppNotice.Request(hint.name(), requirement.strip(), true, fragment));
                }
            }
            if (covered.size() != hints.size() || !BETWEEN_ROUTES.matcher(text.substring(offset)).matches()) throw invalid();
            return List.copyOf(requests);
        }

        private List<Hint> routeSources(JSONObject route) {
            if (route.has("source")) return List.of(routeSource(route.opt("source")));
            var sources = route.optJSONArray("sources");
            if (sources == null || sources.length() < 2 || sources.length() > hints.size()) throw invalid();
            var selected = new ArrayList<Hint>();
            var names = new LinkedHashSet<String>();
            for (int index = 0; index < sources.length(); index++) {
                var next = routeSource(sources.opt(index));
                if (!names.add(sourceKey(next)) || !selected.isEmpty() && !joined(selected.get(selected.size() - 1), next)) throw invalid();
                selected.add(next);
            }
            return selected;
        }

        private Hint routeSource(Object value) {
            if (!(value instanceof Number number) || number.doubleValue() != number.intValue()
                    || number.intValue() < 1 || number.intValue() > hints.size()) throw invalid();
            return hints.get(number.intValue() - 1);
        }

        private List<AppNotice.Request> sharedRequests(List<Hint> selected, int start, int end) {
            int first = sourceStart(selected.get(0));
            int scope = sourceEnd(selected.get(selected.size() - 1));
            if (start > first || scope >= end || !LOCAL_LEAD.matcher(text.substring(start, first)).matches()) throw invalid();
            String tail = text.substring(scope, end);
            if (!sharedScope(tail) || links.stream().anyMatch(link -> tail.contains(link.marker()))) throw invalid();
            var requests = new ArrayList<AppNotice.Request>();
            for (var hint : selected) {
                var local = localRequest(hint, tail);
                if (local != null) requests.add(local);
                else if (hint.dedicated()) throw invalid();
                else requests.add(new AppNotice.Request(hint.name(), tail.strip(), true, (sourceText(hint) + tail).strip()));
            }
            return requests;
        }

        private AppNotice.Request dedicated(String fragment, Hint hint, int start) {
            String restored = fragment.substring(hint.start() - start).strip();
            for (var link : links) restored = restored.replace(link.marker(), link.address());
            var request = AppNotice.request("汇入 " + restored);
            if (request == null || !request.dedicated()) throw invalid();
            return request;
        }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException(INVALID); }
}
