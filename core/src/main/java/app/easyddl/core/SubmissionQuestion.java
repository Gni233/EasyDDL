package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Resolves named homework questions against local items without changing them. */
public record SubmissionQuestion(List<String> terms) {
    public static final String HEADING = "作业提交状态";
    public static final String MISSING = "暂无能匹配的作业";
    public static final String ASK_NAME = "可以带上课程名、作业标题或编号，再问一次提交状态。";
    public static final AgendaItemQuery ITEM = new AgendaItemQuery(null, List.of(AgendaItemQuery.Field.SUBMISSION));
    private static final int MAX_TERMS = 8;
    private static final String APP = "(?:(?:easyddl|轻松汇)|软件|应用|平台)(?:上|里|中)?";
    private static final String SYNC = "(?:自动)?(?:更新|同步|显示|核对到|确认)(?:提交状态|提交记录|已提交)?";
    private static final String POLITE = "(?:(?:一起|同时)\\s*)?(?:(?:请问|我想知道|帮我(?:查|看)(?:一下)?|查(?:一下)?|"
            + "核对(?:一下)?|看一下|看看|告诉我)\\s*)?";
    private static final Pattern AFTER = Pattern.compile("^(?:我)?(?:刚刚?|已经|已)?(?:提交|上交|交)(?:完)?了?\\s*(.+?)[，,。；;\\s]*"
            + POLITE + APP + "\\s*(?:都|已经|是否|有没有)?" + SYNC + "(?:了)?(?:吗|没|没有|呢)[？?。]?$");
    private static final Pattern NAMED = Pattern.compile("^" + POLITE + "(.+?)\\s*"
            + "(?:的?(?:提交状态|提交结果)(?:怎么样|如何|是什么|呢)?|(?:都|是否|有)?(?:已经|已)?(?:提交|交)"
            + "(?:了吗|过了吗|了没|没有|没|成功了吗|成功没有)|(?:都)?(?:是否)(?:已|已经)?提交|(?:都)?(?:有)?提交记录(?:吗|呢))"
            + "[？?。]?$");
    private static final Pattern LIST = Pattern.compile("\\s*(?:、|，|,|以及|还有)\\s*");
    private static final Pattern CONJUNCTION = Pattern.compile("(?<=.)[和与及](?=.)");
    private static final Pattern MUTATION = Pattern.compile("(?:再把|再给|设为|标为|改为|记为|标记|提醒我|删除|停止汇入)");
    private static final Pattern SUBMITTED = Pattern.compile("提交|上交|交了|交完|交过");
    private static final Pattern APP_CHECK = Pattern.compile(APP + ".{0,30}(?:显示|看得|能看|查|认|更新|同步|记录|反映|动静|状态|核对|收到)");
    private static final Pattern QUESTION_END = Pattern.compile("[？?]$|吗[。]?$|没有[。]?$|(?:了没|怎么样|如何|呢)[。]?$");
    private static final Pattern IDENTIFIER = Pattern.compile("(?:第?[0-9一二两三四五六七八九十零〇]+(?:次|份|章)?作业(?:\\([0-9一二两三四五六七八九十]+\\))?"
            + "|作业第?[0-9一二两三四五六七八九十零〇]+|(?:期中|中期)作业|(?:第[0-9一二两三四五六七八九十]+(?:次)?实验|实验[0-9一二两三四五六七八九十]+)(?:报告)?)$");
    private static final Pattern GENERIC = Pattern.compile("(?:这些|那些|这份|那份|本次|这次|那次|这条|那条|这项|那项|两份|全部|所有|一份|几份|哪些|作业|刚才|最近)(?:的|交的|提交的|作业)?");
    private static final Pattern NAME_PUNCTUATION = Pattern.compile("[?？。，,；;、]");

    public SubmissionQuestion { terms = List.copyOf(terms); }

    public static SubmissionQuestion read(String raw) {
        String text = Intake.normalize(raw);
        if (text.length() > 400 || MUTATION.matcher(text).find()) return null;
        var after = AFTER.matcher(text);
        var named = NAMED.matcher(text);
        if (after.matches()) return parse(List.of(LIST.split(after.group(1), -1)));
        return named.matches() ? parse(List.of(LIST.split(named.group(1), -1))) : null;
    }

    public static boolean mightAskModel(String raw) {
        String text = Intake.normalize(raw);
        return text.length() <= 400 && !MUTATION.matcher(text).find() && SUBMITTED.matcher(text).find()
                && APP_CHECK.matcher(text).find() && QUESTION_END.matcher(text).find();
    }

    public static SubmissionQuestion model(String model, String raw, InstructionPlan.Complete complete) throws Exception {
        if (!mightAskModel(raw)) return null;
        String text = Intake.normalize(raw);
        var instructions = """
                Extract names in a read-only question about whether known homework submissions appeared in the app.
                Return only {"terms":["光学","C语言"]}. Each term must be a verbatim contiguous substring from the user's question.
                Keep each course or homework title and any homework number that qualifies it. Do not return generic terms such as 作业.
                Use one term per intended homework or course. Keep their order. Return {"terms":[]} with no named targets,
                for app/source settings, for mutations, or for a different intent. Never supply any submission status.
                """;
        var messages = new JSONArray().put(new JSONObject().put("role", "system").put("content", instructions))
                .put(new JSONObject().put("role", "user").put("content", text));
        var request = ModelRules.jsonRequest(model, messages, 160).put("stream", false).put("temperature", 0);
        var response = ModelRules.object(complete.run(request));
        var results = response.optJSONArray("terms");
        if (response.length() != 1 || results == null || results.length() == 0 || results.length() > MAX_TERMS) return null;
        var terms = new ArrayList<String>();
        for (int i = 0; i < results.length(); i++) {
            if (!(results.opt(i) instanceof String term) || term.isBlank() || !text.contains(term)) return null;
            terms.add(term);
        }
        return parse(terms);
    }

    private static SubmissionQuestion parse(List<String> pieces) {
        if (pieces.size() > MAX_TERMS) return null;
        var terms = new LinkedHashMap<String, String>();
        for (String piece : pieces) {
            String term = piece.strip().replaceFirst("^[「『“\"《]+", "").replaceFirst("[」』”\"》]+$", "").strip();
            if (term.length() > 80 || term.codePoints().anyMatch(Character::isISOControl)
                    || GENERIC.matcher(term).matches() || NAME_PUNCTUATION.matcher(term).find()) return null;
            String key = courseTerm(term);
            if (key.length() < 2 || key.codePoints().noneMatch(Character::isLetterOrDigit)) return null;
            terms.putIfAbsent(key, term);
        }
        return terms.isEmpty() ? null : new SubmissionQuestion(List.copyOf(terms.values()));
    }

    public record Target(AgendaSelection.Ref ref, String title, String course, Long due, long updated, Set<String> courses,
                         Set<String> signatures) implements AgendaReference.Item {
        @Override public Intake.Kind kind() { return Intake.Kind.HOMEWORK; }

        public static Target of(AgendaSelection.Ref ref, String title, String course, Long due, long updated, String link,
                                Collection<HomeworkMatch.Original> originals) {
            var proof = HomeworkMatch.describe(title, link, updated, originals, HomeworkPatterns.Rules.empty());
            return new Target(ref, title, course, due, updated, proof.courses(), proof.signatures());
        }
    }

    public record Match(String term, List<Target> options) {
        public AgendaReference.Choices<Target> choices() {
            var items = new ArrayList<AgendaReference.Choice<Target>>();
            for (int i = 0; i < options.size(); i++) items.add(new AgendaReference.Choice<>(i + 1, options.get(i)));
            return new AgendaReference.Choices<>(items, options.size() != 1);
        }
    }

    public List<Match> resolve(List<Target> targets, long cutoff) {
        var recent = targets.stream().filter(target -> target.updated >= cutoff || target.due != null && target.due >= cutoff)
                .collect(Collectors.toList());
        var results = new LinkedHashMap<String, Match>();
        for (String sentence : terms) {
            String remaining = sentence;
            while (!remaining.isEmpty()) {
                Match whole = match(remaining, recent);
                var boundary = CONJUNCTION.matcher(remaining);
                int split = -1;
                Match prefix = null;
                while (whole.options.isEmpty() && boundary.find()) {
                    var left = remaining.substring(0, boundary.start()).strip();
                    var option = match(left, recent);
                    if (!option.options.isEmpty() || split < 0 && boundary.group().equals("和")) {
                        split = boundary.end();
                        prefix = option;
                    }
                }
                var next = prefix == null ? whole : prefix;
                results.putIfAbsent(courseTerm(next.term), next);
                if (results.size() > MAX_TERMS) throw new IllegalArgumentException("一次最多核对八个作业名称。");
                remaining = split < 0 ? "" : remaining.substring(split).strip();
            }
        }
        return List.copyOf(results.values());
    }

    private static Match match(String term, List<Target> targets) {
        String joined = term.replaceAll("\\s+", "");
        var identifier = IDENTIFIER.matcher(joined);
        boolean numbered = identifier.find();
        var signatures = numbered ? HomeworkMatch.signatures(identifier.group()) : Set.<String>of();
        String key = courseTerm(signatures.isEmpty() ? term : joined.substring(0, identifier.start()));
        var matches = new LinkedHashMap<Long, Target>();
        for (var target : targets) {
            boolean found = signatures.isEmpty() ? key.length() >= 2 && (compact(target.title).contains(key) || hasCourse(key, target))
                    : target.signatures.equals(signatures) && (key.isEmpty() || hasCourse(key, target) || compact(target.title).startsWith(key));
            if (found) matches.putIfAbsent(target.ref().id(), target);
        }
        return new Match(term, List.copyOf(matches.values()));
    }

    private static boolean hasCourse(String name, Target target) {
        return compact(target.course).contains(name) || target.courses.stream().anyMatch(label -> label.contains(name));
    }

    private static String courseTerm(String raw) {
        return compact(raw).replaceFirst("(?:课程)?(?:作业|课程)$", "").replaceFirst("的$", "");
    }

    private static String compact(String text) {
        return Intake.normalize(text).replaceAll("[^\\p{L}\\p{N}+#]", "")
                .replace("高等数学", "高数").replace("计算机组成原理", "计组");
    }
}
