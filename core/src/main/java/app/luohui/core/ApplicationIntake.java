package app.luohui.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Grounds a model-assisted notification request in the source names actually typed on this device. */
public final class ApplicationIntake {
    private static final Pattern INTENT = Pattern.compile("汇入|接入|收集|收录|跟进|留意|留心|关注|盯着|收进|收下|收起来|以后.*通知|有新.*就");
    private static final Pattern EXISTING_ACTION = Pattern.compile("有哪些|还有哪些|还有什么|有多少|有没有|是否|之前.{0,8}收了|^事项规则"
            + "|^(?:(?:请|帮我)\\s*)?(?:查看|看看|列出|打开|(?:停止|暂停|取消|不再)\\s*(?:自动)?(?:汇入|收录|收集|跟进|关注))");
    private static final Pattern CONNECTOR = Pattern.compile("(?<![a-z0-9_./-])(?:qq|tim|wechat|weixin)(?![a-z0-9_./-])|微信(?!读书|支付)|国科大在线|超星学习通|学习通|超星|课程平台|日历|网页|网站",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NAMED_GROUP = Pattern.compile("(?:qq|微信)\\s*群(?:聊)?\\s*([「『“\"][^」』”\"]+[」』”\"])", Pattern.CASE_INSENSITIVE);
    private static final Pattern ADDRESS = Pattern.compile("https?://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern BETWEEN_ROUTES = Pattern.compile("(?:[\\s，,、。；;！!？?]|也|再|和|与|以及|还有|另外|同时|并且?|又|请|帮我|我想|我希望|我需要|希望|想要|需要)*");
    private static final String INVALID = "请重新说明要跟进的来源和各自的范围。";

    private ApplicationIntake() {}

    private record Hint(String name, int start, int end, boolean dedicated) {}
    private record Link(String marker, String address) {}

    public static boolean mayRoute(String text) {
        String plain = Intake.normalize(ADDRESS.matcher(text).replaceAll(" "));
        return !plain.isEmpty() && plain.length() <= 1000 && INTENT.matcher(plain).find() && !EXISTING_ACTION.matcher(plain).find();
    }

    public static Input input(String instruction, Iterable<String> localNames) {
        if (!mayRoute(instruction)) return null;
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
        var namedGroups = NAMED_GROUP.matcher(text);
        while (namedGroups.find()) groups.add(namedGroups.toMatchResult());
        var apps = new ArrayList<Hint>();
        var uniqueNames = new LinkedHashSet<String>();
        for (String name : localNames) uniqueNames.add(name);
        for (String name : uniqueNames) {
            if (name.isBlank() || name.length() > 512 || AppNotice.builtIn(name)) continue;
            var matches = Pattern.compile(Pattern.quote(name), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
            while (matches.find()) if (wholeName(text, matches.start(), matches.end()) && !insideGroup(groups, matches.start())) {
                apps.add(new Hint(matches.group(), matches.start(), matches.end(), false));
            }
        }
        if (apps.isEmpty()) return null;
        apps.sort(Comparator.comparingInt(Hint::start).thenComparing(Comparator.comparingInt(Hint::end).reversed()));
        var hints = new ArrayList<Hint>();
        for (var app : apps) if (hints.isEmpty() || hints.get(hints.size() - 1).end() <= app.start()) hints.add(app);
        var connectors = CONNECTOR.matcher(text);
        while (connectors.find()) {
            var hint = new Hint(connectors.group(), connectors.start(), connectors.end(), true);
            if (!insideGroup(groups, hint.start()) && hints.stream().noneMatch(app -> app.start() < hint.end() && hint.start() < app.end())) hints.add(hint);
        }
        hints.sort(Comparator.comparingInt(Hint::start));
        return new Input(text, List.copyOf(hints), List.copyOf(links));
    }

    private static boolean insideGroup(List<java.util.regex.MatchResult> groups, int at) {
        return groups.stream().anyMatch(group -> group.start(1) <= at && at < group.end(1));
    }

    private static boolean wholeName(String text, int start, int end) {
        return (start == 0 || !identifier(text.charAt(start)) || !identifier(text.charAt(start - 1)))
                && (end == text.length() || !identifier(text.charAt(end - 1)) || !identifier(text.charAt(end)));
    }

    private static boolean identifier(char character) {
        return character < 128 && (Character.isLetterOrDigit(character) || "_./!-".indexOf(character) >= 0);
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
            var apps = new LinkedHashSet<String>();
            for (var part : parsed) if (!part.dedicated()) apps.add(Intake.normalize(part.name()));
            String dedicated = Intake.normalize(AppNotice.dedicatedInstruction(parsed));
            return hints.stream().anyMatch(hint -> hint.dedicated() ? !dedicated.contains(Intake.normalize(hint.name()))
                    : !apps.contains(Intake.normalize(hint.name())));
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
                    Include every intended source and its qualifiers, including exclusions. Each entry is for one source. Keep link markers in the relevant entry.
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
            if (routes.length() == 0) return List.of();
            var requests = new ArrayList<AppNotice.Request>();
            var covered = new LinkedHashSet<Hint>();
            int offset = 0;
            for (int index = 0; index < routes.length(); index++) {
                var route = routes.optJSONObject(index);
                if (route == null || route.length() != 2 || !(route.opt("source") instanceof Number number)
                        || number.doubleValue() != number.intValue() || !(route.opt("text") instanceof String fragment) || fragment.isBlank()) throw invalid();
                int selected = number.intValue() - 1;
                if (selected < 0 || selected >= hints.size()) throw invalid();
                var hint = hints.get(selected);
                int start = text.indexOf(fragment, offset);
                int end = start + fragment.length();
                if (start < 0 || start > hint.start() || hint.end() > end || !BETWEEN_ROUTES.matcher(text.substring(offset, start)).matches()) throw invalid();
                for (var part : hints) if (start < part.end() && part.start() < end) {
                    if (part.dedicated() != hint.dedicated() || !part.name().equalsIgnoreCase(hint.name())) throw invalid();
                    covered.add(part);
                }
                offset = end;
                if (hint.dedicated()) requests.add(dedicated(fragment, hint, start));
                else {
                    String requirement = fragment;
                    for (var link : links) requirement = requirement.replace(link.marker(), " ");
                    var parsed = AppNotice.request("汇入 " + requirement);
                    if (parsed != null && Intake.normalize(parsed.name()).equals(Intake.normalize(hint.name()))) requirement = parsed.filters();
                    if (Intake.normalize(requirement).equals(Intake.normalize(hint.name()))) throw invalid();
                    requests.add(new AppNotice.Request(hint.name(), requirement.strip(), true, fragment));
                }
            }
            if (covered.size() != hints.size() || requests.stream().allMatch(AppNotice.Request::dedicated)
                    || !BETWEEN_ROUTES.matcher(text.substring(offset)).matches()) throw invalid();
            return List.copyOf(requests);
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
