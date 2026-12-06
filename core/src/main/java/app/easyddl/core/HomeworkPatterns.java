package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class HomeworkPatterns {
    private static final Pattern ANNOUNCEMENT = Pattern.compile("群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交|补交)|可(?:以)?补交|开放补交|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题");
    private static final Pattern QUESTION = Pattern.compile("请问|我想问|问一下|怎么(?:办|交|提交|补交)|什么情况|有人知道|还有什么办法|(?:能否|是否|还能|可以).{0,8}补交[吗么？?]");
    private static final Pattern EXPLICIT_ASSIGNMENT = Pattern.compile("^\\s*(?:【群公告】|群公告[：:])|作业(?:已经|现已|已)(?:发布|布置)|作业(?:要求|题目|如下|范围)[：:]|请查收.{0,20}作业");
    private static final Pattern SECTION = Pattern.compile("(?:第)?(?<![a-z0-9])([a-z]{1,2}|[0-9]{1,4}|[一二两三四五六七八九十零〇]{1,4})\\s*(?:教学)?班(?=$|[\\s群课程作教实的\\p{Punct}】）])");

    public static boolean question(String body) { return QUESTION.matcher(body).find(); }

    public static boolean announcement(String body) {
        boolean revision = (body.contains("作业") || body.contains("实验报告"))
                && HomeworkDates.revisionCue(Intake.normalize(Intake.withoutLinks(body)));
        return (ANNOUNCEMENT.matcher(body).find() || Intake.courseDeliverable(body) || revision)
                && (!question(body) || EXPLICIT_ASSIGNMENT.matcher(body).find());
    }

    public static Set<String> sections(String value) {
        var sections = new LinkedHashSet<String>();
        var matcher = SECTION.matcher(Intake.normalize(value));
        while (matcher.find()) {
            String label = matcher.group(1);
            sections.add(label.matches("[a-z]+") ? label : Integer.toString(ordinal(label)));
        }
        return sections;
    }

    public static boolean differentSections(Set<String> left, Set<String> right) {
        return !left.isEmpty() && !right.isEmpty() && Collections.disjoint(left, right);
    }

    private static final String COUNT = "{n}";
    private static final int LIMIT = 18;
    private static final Pattern TOKEN = Pattern.compile("\\{n\\}|[0-9一二两三四五六七八九十零〇]{1,5}|课后练习|提交入口|提交时间|已经发布|现已发布|已发布|正式发布|已经布置|已布置|已经提交|已提交|已批改|交齐|交全|任务书|阶段作业|课程设计|课程报告|课程任务|课程练习|随堂测验|小测验|期中|中期|期末|结课|作业|论文|报告|实验|习题|练习|测验|任务|发布|布置|通知|公告|提交|截止|完成|要求|内容|附录|说明|延期|补交|请查收|请完成|第|次|章|周|节|题|份|全|[()]");
    private static final Pattern SUBJECT = Pattern.compile("作业|练习|习题|实验|测验|论文|报告|任务|课程设计");
    private static final Pattern SPECIFIC = Pattern.compile("期中|中期|期末|结课|课程设计|阶段作业");
    private static final List<String> SEARCH_CUES = List.of("课后练习", "课程练习", "实验报告", "随堂测验",
            "小测验", "课程任务", "任务书", "课程设计", "课程报告", "论文", "习题");

    private HomeworkPatterns() {}

    public record Example(String notice, String assignment) {}

    public record Corpus(List<String> notices, List<String> assignments, List<Example> confirmed, List<HomeworkTiming.Rule> timing,
                         Set<HomeworkTiming.Rule> conflicts) {
        public Corpus(List<String> notices, List<String> assignments, List<Example> confirmed) {
            this(notices, assignments, confirmed, List.of());
        }
        public Corpus(List<String> notices, List<String> assignments, List<Example> confirmed, List<HomeworkTiming.Rule> timing) {
            this(notices, assignments, confirmed, timing, Set.of());
        }
        boolean hasNames() { return !notices.isEmpty() && !assignments.isEmpty(); }
        public boolean usable() { return !timing.isEmpty() || hasNames(); }
        public String fingerprint() {
            String existing = "1\n" + String.join("\n", notices) + "\n\n" + String.join("\n", assignments);
            if (!conflicts.isEmpty()) return "3\n" + CourseProgress.hash(existing + "\n" + timing + "\n"
                    + conflicts.stream().map(HomeworkTiming.Rule::fingerprint).sorted().collect(Collectors.toList()));
            return timing.isEmpty() ? existing : "2\n" + CourseProgress.hash(existing + "\n"
                    + timing.stream().map(HomeworkTiming.Rule::fingerprint).collect(Collectors.toList()));
        }

        private String namesFingerprint() { return CourseProgress.hash(String.join("\n", notices) + "\n\n" + String.join("\n", assignments)); }
    }

    public record Training(Corpus observed, Rules local, Corpus request) {
        public Rules finish(Rules fetched) {
            var requested = Set.copyOf(request.timing());
            var accepted = fetched.timing().stream().filter(requested::contains).collect(Collectors.toList());
            var remembered = new LinkedHashSet<>(local.cutoffLabels());
            accepted.forEach(rule -> remembered.add(rule.label()));
            return new Rules(observed.fingerprint(), request.hasNames() ? fetched.mappings() : local.mappings(),
                    bind(local.timing(), accepted), request.hasNames() ? observed.namesFingerprint() : local.namesFingerprint(), remembered);
        }
    }

    private static Set<HomeworkTiming.Rule> bind(Set<HomeworkTiming.Rule> saved, Collection<HomeworkTiming.Rule> additions) {
        var next = new LinkedHashSet<>(saved);
        for (var rule : additions) {
            if (next.size() >= HomeworkTiming.LIMIT) break;
            next.add(rule);
        }
        return next;
    }

    public record Rules(String fingerprint, List<Example> mappings, Set<HomeworkTiming.Rule> timing, String namesFingerprint,
                        Set<HomeworkTiming.Label> cutoffLabels) {
        public Rules {
            timing = Collections.unmodifiableSet(new LinkedHashSet<>(timing));
            var remembered = new LinkedHashSet<>(cutoffLabels);
            timing.forEach(rule -> remembered.add(rule.label()));
            cutoffLabels = Set.copyOf(remembered);
        }
        public Rules(String fingerprint, List<Example> mappings, Set<HomeworkTiming.Rule> timing, String namesFingerprint) {
            this(fingerprint, mappings, timing, namesFingerprint, Set.of());
        }
        public Rules(String fingerprint, List<Example> mappings, Set<HomeworkTiming.Rule> timing) { this(fingerprint, mappings, timing, ""); }
        public Rules(String fingerprint, List<Example> mappings) { this(fingerprint, mappings, Set.of()); }
        public static Rules empty() { return new Rules("", Collections.emptyList()); }

        public int count() { return mappings.size() + timing.size(); }

        public boolean knowsSignupDeadline() { return timing.stream().anyMatch(field -> field.kind() == Intake.Kind.EVENT); }

        public Rules reviewDeadlines(Corpus observed, Set<HomeworkTiming.Label> synchronizedLabels) {
            var bound = corroboratedBindings(observed, knownCutoffs(synchronizedLabels));
            return new Rules(fingerprint, mappings, bound, namesFingerprint, cutoffLabels);
        }

        private Set<HomeworkTiming.Label> knownCutoffs(Set<HomeworkTiming.Label> synchronizedLabels) {
            var known = new LinkedHashSet<>(cutoffLabels);
            known.addAll(synchronizedLabels);
            return known;
        }

        private Set<HomeworkTiming.Rule> corroboratedBindings(Corpus observed, Set<HomeworkTiming.Label> known) {
            var retained = new LinkedHashSet<>(timing);
            retained.removeAll(observed.conflicts());
            return bind(retained, observed.timing().stream().filter(rule -> !observed.conflicts().contains(rule) && known.contains(rule.label()))
                    .collect(Collectors.toList()));
        }

        public Training training(Corpus observed, Set<HomeworkTiming.Label> synchronizedLabels) {
            var known = knownCutoffs(synchronizedLabels);
            var bound = corroboratedBindings(observed, known);
            boolean studied = fingerprint.equals(observed.fingerprint());
            var unknown = studied ? List.<HomeworkTiming.Rule>of() : observed.timing().stream()
                    .filter(rule -> !observed.conflicts().contains(rule) && !known.contains(rule.label()))
                    .collect(Collectors.toList());
            boolean newNames = !studied && observed.hasNames() && !namesFingerprint.equals(observed.namesFingerprint());
            var request = new Corpus(newNames ? observed.notices() : List.of(), newNames ? observed.assignments() : List.of(),
                    newNames ? observed.confirmed() : List.of(), unknown);
            String next = !request.usable() && observed.usable() ? observed.fingerprint() : fingerprint;
            return new Training(observed, new Rules(next, mappings, bound, namesFingerprint, cutoffLabels), request);
        }

        public Set<String> recognitionShapes() {
            var shapes = new LinkedHashSet<String>();
            for (var mapping : mappings) {
                shapes.add(mapping.notice());
                shapes.add(mapping.assignment());
            }
            return Collections.unmodifiableSet(shapes);
        }

        public boolean recognizes(String text) { return !keys(text).isEmpty(); }

        public Set<String> keys(String text) {
            var result = new LinkedHashSet<String>();
            if (mappings.isEmpty()) return result;
            for (Template template : templates(text)) for (Example mapping : mappings) {
                if (template.values().size() != slots(template.shape())) continue;
                if (mapping.notice().equals(template.shape()) || mapping.assignment().equals(template.shape()))
                    result.add(mapping.assignment() + "\t" + String.join("/", template.values()));
            }
            return result;
        }

        public JSONObject json() throws Exception {
            var data = new JSONObject().put("fingerprint", fingerprint).put("rules", examples(mappings));
            if (!namesFingerprint.isEmpty()) data.put("namesFingerprint", namesFingerprint);
            if (!cutoffLabels.isEmpty()) data.put("cutoffMemory", HomeworkTiming.encodeLabels(cutoffLabels));
            if (!timing.isEmpty()) {
                var array = new JSONArray();
                for (var field : timing) {
                    var row = new JSONObject().put("group", field.group()).put("marker", field.marker());
                    if (field.kind() != Intake.Kind.HOMEWORK) row.put("kind", field.kind().name());
                    array.put(row);
                }
                data.put("timing", array);
            }
            return data;
        }

        public static Rules read(String raw) {
            try {
                var data = new JSONObject(raw);
                String fingerprint = data.getString("fingerprint");
                if (fingerprint.length() > 4096) return empty();
                String names = data.optString("namesFingerprint", "");
                return new Rules(fingerprint, decode(data.getJSONArray("rules"), null), storedTiming(data.optJSONArray("timing")),
                        names.matches("[a-f0-9]{64}") ? names : "", storedCutoffLabels(data.optJSONArray("cutoffMemory")));
            } catch (Exception invalid) { return empty(); }
        }
    }

    private static Set<HomeworkTiming.Label> storedCutoffLabels(JSONArray memory) {
        if (memory == null) return Set.of();
        try { return HomeworkTiming.decodeLabels(memory); }
        catch (org.json.JSONException | IllegalArgumentException invalid) { return Set.of(); }
    }

    public static List<String> searchCues(Collection<String> shapes) {
        var valid = shapes.stream().filter(HomeworkPatterns::validShape).collect(java.util.stream.Collectors.toList());
        return SEARCH_CUES.stream().filter(cue -> valid.stream().anyMatch(shape -> shape.contains(cue)))
                .collect(java.util.stream.Collectors.toList());
    }

    public static Corpus corpus(Collection<String> rawNotices, Collection<String> titles, Collection<Example> pairs) {
        return corpus(rawNotices, titles, pairs, List.of(), ZoneId.systemDefault());
    }

    public static Corpus corpus(Collection<String> rawNotices, Collection<String> titles, Collection<Example> pairs,
                                Collection<HomeworkTiming.Sample> timing, ZoneId zone) {
        List<String> notices = shapes(rawNotices);
        List<String> assignments = shapes(titles);
        var confirmed = new ArrayList<Example>();
        for (Example pair : pairs) {
            for (Template left : templates(pair.notice())) for (Template right : templates(pair.assignment())) {
                if (!left.values().equals(right.values()) || !notices.contains(left.shape()) || !assignments.contains(right.shape())) continue;
                var example = new Example(left.shape(), right.shape());
                if (!confirmed.contains(example) && confirmed.size() < 8) confirmed.add(example);
            }
        }
        return new Corpus(notices, assignments, immutable(confirmed), HomeworkTiming.candidates(timing, zone), HomeworkTiming.conflicts(timing, zone));
    }

    public static JSONObject request(String model, Corpus corpus) throws Exception {
        var examples = new JSONObject().put("群聊通知样式", new JSONArray(corpus.notices()))
                .put("正式标题样式", new JSONArray(corpus.assignments())).put("已确认对应", examples(corpus.confirmed()));
        var homeworkLabels = labels(corpus, Intake.Kind.HOMEWORK);
        var signupLabels = labels(corpus, Intake.Kind.EVENT);
        if (!homeworkLabels.isEmpty()) examples.put("候选截止标签", new JSONArray(homeworkLabels));
        if (!signupLabels.isEmpty()) examples.put("候选报名截止标签", new JSONArray(signupLabels));
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", """
                从匿名通知与正式标题样式中提炼可复用的作业识别规则。优先使用已确认对应。
                {n} 表示一个编号，槽位的数量和顺序需要保留。题型、章节、阶段、子编号都应对应。排除提问、泛泛提醒和不确定的关系。
                notice 必须从群聊通知样式中原样选取。assignment 必须从正式标题样式中原样选取。
                如果给出候选截止标签，每个标签出现在“标签：{日期时间}”的独立字段中，都有本机重复核对的记录。
                仅选语义可能表示最后允许作答或接收的标签。跳过只表示提交记录、开始时间或含义不清的说法。
                deadlineLabels 必须从候选截止标签原样选取。没有候选时返回空数组。
                只返回 JSON，格式为 {"rules":[{"notice":"作业{n}已经发布","assignment":"作业{n}"}],"deadlineLabels":[]}。rules 最多 10 条。
                """ + (signupLabels.isEmpty() ? "" : """
                候选报名截止标签经过本机与正式活动公告重复核对。只选表示最后允许报名、登记的独立字段。
                另加 signupDeadlineLabels 数组，从候选报名截止标签中原样选取，跳过开始、活动时间和记录时间。
                """))).put(new JSONObject().put("role", "user").put("content", examples.toString()));
        return ModelRules.jsonRequest(model, messages, 1400);
    }

    public static Rules response(String content, Corpus corpus) throws Exception {
        var object = ModelRules.object(content);
        var homework = chosen(object, "deadlineLabels", corpus, Intake.Kind.HOMEWORK);
        var signups = chosen(object, "signupDeadlineLabels", corpus, Intake.Kind.EVENT);
        var timing = new LinkedHashSet<HomeworkTiming.Rule>();
        for (var field : corpus.timing()) {
            if ((field.kind() == Intake.Kind.HOMEWORK ? homework : signups).contains(field.marker())) timing.add(field);
        }
        return new Rules(corpus.fingerprint(), decode(object.getJSONArray("rules"), corpus), timing);
    }

    private static List<String> labels(Corpus corpus, Intake.Kind kind) {
        return corpus.timing().stream().filter(field -> field.kind() == kind).map(HomeworkTiming.Rule::marker).distinct().collect(Collectors.toList());
    }

    private static Set<String> chosen(JSONObject result, String key, Corpus corpus, Intake.Kind kind) {
        var labels = result.optJSONArray(key);
        if (labels == null && !labels(corpus, kind).isEmpty()) throw new IllegalArgumentException("模型未返回要核对的截止标签。");
        var chosen = new LinkedHashSet<String>();
        if (labels != null) for (int i = 0; i < Math.min(labels.length(), HomeworkTiming.LIMIT); i++) {
            if (labels.opt(i) instanceof String label) chosen.add(label);
        }
        return chosen;
    }

    private static Set<HomeworkTiming.Rule> storedTiming(JSONArray rules) {
        var result = new LinkedHashSet<HomeworkTiming.Rule>();
        if (rules != null) for (int i = 0; i < Math.min(rules.length(), HomeworkTiming.LIMIT); i++) {
            var entry = rules.optJSONObject(i);
            if (entry == null) continue;
            try { result.add(new HomeworkTiming.Rule(Intake.Kind.valueOf(entry.optString("kind", "HOMEWORK")),
                    entry.optString("group"), entry.optString("marker"))); }
            catch (IllegalArgumentException invalid) { /* Keep other rules when one stored rule is damaged. */ }
        }
        return result;
    }

    private static List<Example> decode(JSONArray array, Corpus corpus) throws Exception {
        var mappings = new ArrayList<Example>();
        for (int i = 0; i < Math.min(10, array.length()); i++) {
            var item = array.optJSONObject(i);
            if (item == null) continue;
            String notice = item.optString("notice");
            String assignment = item.optString("assignment");
            int count = slots(assignment);
            if (!validShape(notice) || !validShape(assignment) || count != slots(notice) || count > 2
                    || count == 0 && !SPECIFIC.matcher(assignment).find()) continue;
            if (corpus != null && (!corpus.notices().contains(notice) || !corpus.assignments().contains(assignment))) continue;
            mappings.add(new Example(notice, assignment));
        }
        // A source shape must have a unique canonical title shape.
        return immutable(mappings.stream().distinct().filter(mapping -> mappings.stream().noneMatch(other ->
                other.notice().equals(mapping.notice()) && !other.assignment().equals(mapping.assignment()))).collect(java.util.stream.Collectors.toList()));
    }

    private static List<String> shapes(Collection<String> raw) {
        var shapes = new TreeSet<String>();
        for (String text : raw) for (Template template : templates(text)) if (validShape(template.shape())) shapes.add(template.shape());
        return immutable(new ArrayList<>(shapes).subList(0, Math.min(LIMIT, shapes.size())));
    }

    private static boolean validShape(String shape) {
        if (shape.isEmpty() || shape.length() > 52 || !SUBJECT.matcher(shape).find()) return false;
        return TOKEN.matcher(shape).replaceAll("").isEmpty();
    }

    private static int slots(String shape) { return (shape.length() - shape.replace(COUNT, "").length()) / COUNT.length(); }

    private static List<Template> templates(String raw) {
        var result = new ArrayList<Template>();
        String text = Intake.normalize(raw).replaceAll("【[^】]{1,80}】", "");
        for (String line : text.split("\\R", 8)) {
            String fragment = line.split("[，,。；;！？!?：:]", 2)[0];
            if (!SUBJECT.matcher(fragment).find()) continue;
            var matcher = TOKEN.matcher(fragment.substring(0, Math.min(92, fragment.length())));
            var shape = new StringBuilder();
            var values = new ArrayList<String>(2);
            while (matcher.find()) {
                String token = matcher.group();
                if (token.equals(COUNT) || token.matches("[0-9一二两三四五六七八九十零〇]+")) {
                    shape.append(COUNT);
                    if (!token.equals(COUNT)) values.add(Integer.toString(ordinal(token)));
                } else shape.append(token);
            }
            if (shape.length() > 2 && values.size() <= 2) result.add(new Template(shape.toString(), immutable(values)));
        }
        return result;
    }

    public static int ordinal(String value) {
        if (value.matches("[0-9]+")) return Integer.parseInt(value);
        String digits = "零一二三四五六七八九";
        String normalized = value.replace('两', '二').replace('〇', '零');
        int ten = normalized.indexOf('十');
        if (ten >= 0) return (ten == 0 ? 1 : Math.max(0, digits.indexOf(normalized.charAt(0)))) * 10
                + (ten + 1 == normalized.length() ? 0 : Math.max(0, digits.indexOf(normalized.charAt(ten + 1))));
        int result = 0;
        for (int i = 0; i < normalized.length(); i++) result = result * 10 + Math.max(0, digits.indexOf(normalized.charAt(i)));
        return result;
    }

    private static JSONArray examples(List<Example> examples) throws Exception {
        var array = new JSONArray();
        for (Example example : examples) array.put(new JSONObject().put("notice", example.notice()).put("assignment", example.assignment()));
        return array;
    }

    private record Template(String shape, List<String> values) {}

    private static <T> List<T> immutable(Collection<T> values) { return Collections.unmodifiableList(new ArrayList<>(values)); }
}
