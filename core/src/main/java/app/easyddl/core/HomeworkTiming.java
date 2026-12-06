package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class HomeworkTiming {
    private static final List<String> MARKERS = List.of("作答关门时间", "平台关闭时间", "系统关闭时间", "入口关闭时间",
            "提交窗口关闭时间", "停止接收时间", "收件停止时间", "关闭提交时间", "作答结束时间", "收卷时间",
            "上交时间", "交卷时间", "交件时间", "补交时间", "交齐时间", "收齐时间", "提交时间", "统一收作业");
    private static final List<String> SIGNUP_MARKERS = List.of("报名关门时间", "报名入口关闭时间", "报名窗口关闭",
            "登记窗口关闭", "停止报名时间", "停止登记时间", "报名表关闭时间", "报名通道关闭");
    private static final Pattern FIELD = field(MARKERS);
    private static final Pattern SIGNUP_FIELD = field(SIGNUP_MARKERS);
    private static final Pattern UNSURE = Pattern.compile("[？?]|暂定|待定|可能|预计|是否|如果|示例|原定"
            + "|已经提交|已提交|提交成功|提交记录|提交于|作答记录|(?:请勿|不要|不会|并非|不是).{0,10}(?:提交|关闭|关门)");
    private static final Pattern GROUP = Pattern.compile("[a-f0-9]{64}");
    static final int LIMIT = 24;

    private HomeworkTiming() {}

    /** The meaning of a checked field, independent of the chat where it was learned. */
    public record Label(Intake.Kind kind, String marker) {
        public Label {
            if (!valid(kind, marker)) throw new IllegalArgumentException("无效的截止标签。");
        }
    }

    private static boolean valid(Intake.Kind kind, String marker) {
        return kind == Intake.Kind.HOMEWORK && MARKERS.contains(marker) || kind == Intake.Kind.EVENT && SIGNUP_MARKERS.contains(marker);
    }

    public static org.json.JSONArray encodeLabels(Set<Label> labels) throws org.json.JSONException {
        var ordered = new ArrayList<>(labels);
        ordered.sort(Comparator.comparing(Label::kind).thenComparing(Label::marker));
        var encoded = new org.json.JSONArray();
        for (var label : ordered) encoded.put(new org.json.JSONArray().put(label.kind().name()).put(label.marker()));
        return encoded;
    }

    public static Set<Label> decodeLabels(org.json.JSONArray data) throws org.json.JSONException {
        if (data.length() > MARKERS.size() + SIGNUP_MARKERS.size()) throw new IllegalArgumentException("同步的截止标签超出范围。");
        var labels = new java.util.LinkedHashSet<Label>();
        for (int i = 0; i < data.length(); i++) {
            var row = data.getJSONArray(i);
            if (row.length() != 2 || !labels.add(new Label(Intake.Kind.valueOf(row.getString(0)), row.getString(1)))) {
                throw new IllegalArgumentException("同步的截止标签无效。");
            }
        }
        return Set.copyOf(labels);
    }

    public record Rule(Intake.Kind kind, String group, String marker) {
        public Rule(String group, String marker) { this(Intake.Kind.HOMEWORK, group, marker); }
        public Rule {
            if (!GROUP.matcher(group).matches() || !valid(kind, marker)) throw new IllegalArgumentException("无效的截止样式。");
        }

        public Label label() { return new Label(kind, marker); }

        String fingerprint() { return kind == Intake.Kind.HOMEWORK ? "Rule[group=" + group + ", marker=" + marker + "]" : toString(); }
    }

    public record Sample(String assignment, Rule rule, HomeworkDates.Date reported, long reference) {}
    private record Field(Rule rule, HomeworkDates.Date time) {}
    private record PublishedText(ItemRules.Source source, String group, String body) {}

    public static String verifiedGroup(ItemRules.Source source, String provenance, long observedAt) {
        return verifiedGroup(source, provenance, observedAt, "");
    }

    public static String verifiedGroup(ItemRules.Source source, String provenance, long observedAt, String displayGroup) {
        if (source != ItemRules.Source.QQ && source != ItemRules.Source.WECHAT) return "";
        var receipts = AgendaSource.receipts(provenance, observedAt);
        if (receipts.size() == 1) {
            var first = receipts.entrySet().iterator().next();
            return first.getValue() == observedAt ? first.getKey() : "";
        }
        if (displayGroup.isEmpty()) return "";
        // Android records the displayed group and the device's conversation ID for the same post.
        String named = AgendaSource.groupKey(Intake.Source.valueOf(source.name()), displayGroup);
        if (!java.util.Objects.equals(receipts.get(named), observedAt)) return "";
        var conversations = receipts.entrySet().stream().filter(entry -> entry.getValue() == observedAt && !entry.getKey().equals(named))
                .map(java.util.Map.Entry::getKey).limit(2).collect(Collectors.toList());
        return conversations.size() == 1 ? conversations.get(0) : "";
    }

    public static List<Sample> samples(String assignment, Collection<HomeworkDates.Evidence> originals, long since, ZoneId zone) {
        return samples(assignment, originals, null, since, zone);
    }

    public static List<Sample> samples(String assignment, Collection<HomeworkDates.Evidence> originals, Long verifiedDetailDeadline,
                                       long since, ZoneId zone) {
        if (assignment == null || originals.stream().noneMatch(evidence -> !evidence.group().isEmpty() && evidence.observedAt() >= since)) return List.of();
        Long reference = HomeworkDates.learningReference(originals, verifiedDetailDeadline, zone);
        if (reference == null) return List.of();
        var result = new ArrayList<Sample>();
        for (var evidence : distinctHomeworkNotices(originals)) {
            if (evidence.observedAt() < since) continue;
            for (var field : fields(evidence, zone, Intake.Kind.HOMEWORK)) result.add(new Sample(assignment, field.rule, field.time, reference));
        }
        return result;
    }

    private static List<HomeworkDates.Evidence> distinctHomeworkNotices(Collection<HomeworkDates.Evidence> originals) {
        var ordered = originals.stream().filter(evidence -> !evidence.group().isEmpty())
                .sorted(Comparator.comparingLong(HomeworkDates.Evidence::observedAt)).collect(Collectors.toList());
        var publishedAt = new HashMap<PublishedText, Long>();
        var result = new ArrayList<HomeworkDates.Evidence>();
        for (var evidence : ordered) {
            String body = Intake.normalize(evidence.body()).replace("\r\n", "\n").strip();
            var text = new PublishedText(evidence.source(), evidence.group(), body);
            Long first = publishedAt.get(text);
            if (first != null && evidence.observedAt() - first <= NoticeCopies.WINDOW) continue;
            publishedAt.put(text, evidence.observedAt());
            result.add(evidence);
        }
        return result;
    }

    public static List<Sample> signupSamples(SignupMatch.Published published, Collection<HomeworkDates.Evidence> originals,
                                             long since, ZoneId zone) {
        if (published.form() == null) return List.of();
        var result = new ArrayList<Sample>();
        for (var evidence : originals) {
            if (evidence.observedAt() < since || evidence.observedAt() > published.key().deadline()
                    || evidence.group().isEmpty() || !SignupMatch.learningCopy(evidence.body(), published)) continue;
            for (var field : fields(evidence, zone, Intake.Kind.EVENT)) {
                result.add(new Sample(published.form(), field.rule, field.time, published.key().deadline()));
            }
        }
        return result;
    }

    static List<Rule> candidates(Collection<Sample> samples, ZoneId zone) {
        var grouped = new HashMap<Rule, List<Sample>>();
        for (var sample : samples) grouped.computeIfAbsent(sample.rule, key -> new ArrayList<>()).add(sample);
        return grouped.entrySet().stream().filter(entry -> {
            var readings = entry.getValue();
            if (readings.stream().anyMatch(sample -> disagrees(sample, zone))) return false;
            return independentExamples(readings);
        }).map(java.util.Map.Entry::getKey).sorted(Comparator.comparing(Rule::marker).thenComparing(Rule::group)).limit(LIMIT)
                .collect(Collectors.toList());
    }

    private static boolean independentExamples(List<Sample> readings) {
        for (int first = 0; first < readings.size(); first++) {
            var earlier = readings.get(first);
            if (earlier.reported.exactTime() == null) continue;
            for (int other = first + 1; other < readings.size(); other++) {
                var later = readings.get(other);
                if (later.reported.exactTime() != null && earlier.reference != later.reference
                        && CourseLinks.assignmentMatch(earlier.assignment, later.assignment) == 0) return true;
            }
        }
        return false;
    }

    static Set<Rule> conflicts(Collection<Sample> samples, ZoneId zone) {
        return samples.stream().filter(sample -> disagrees(sample, zone)).map(Sample::rule).collect(Collectors.toSet());
    }

    private static boolean disagrees(Sample sample, ZoneId zone) {
        return !sample.reported.day().equals(Instant.ofEpochMilli(sample.reference).atZone(zone).toLocalDate())
                || sample.reported.time() != null && sample.reported.time() != sample.reference;
    }

    static DeadlineBasis homeworkDeadline(Collection<HomeworkDates.Evidence> originals, ZoneId zone, Set<Rule> rules) {
        if (rules.isEmpty()) return DeadlineBasis.empty();
        DeadlineBasis result = DeadlineBasis.empty();
        HomeworkDates.Evidence basis = null;
        for (var evidence : distinctHomeworkNotices(originals)) {
            for (var field : fields(evidence, zone, Intake.Kind.HOMEWORK)) {
                if (!rules.contains(field.rule)) continue;
                if (result.date() != null && !HomeworkDates.compatible(result.date(), field.time)) return DeadlineBasis.conflict(basis, evidence);
                if (result.date() == null || result.date().time() == null) {
                    result = DeadlineBasis.observed(field.time, DeadlineBasis.Kind.LEARNED_NOTICE, evidence);
                    basis = evidence;
                }
            }
        }
        return result;
    }

    public static DeadlineBasis signupDeadline(Collection<HomeworkDates.Evidence> originals, ZoneId zone, Set<Rule> rules) {
        DeadlineBasis result = DeadlineBasis.empty();
        HomeworkDates.Evidence basis = null;
        var copies = new HashMap<String, Long>();
        var ordered = new ArrayList<>(originals);
        ordered.sort(Comparator.comparingLong(HomeworkDates.Evidence::observedAt));
        for (var evidence : ordered) {
            var fields = fields(evidence, zone, Intake.Kind.EVENT).stream().filter(field -> rules.contains(field.rule)).collect(Collectors.toList());
            if (fields.isEmpty()) continue;
            var explicit = AnnouncementDetails.chatSignupCutoff(Intake.withoutLinks(evidence.body()), evidence.observedAt(), zone);
            if (explicit != null && explicit.conflict()) return DeadlineBasis.conflict(evidence, evidence);
            String text = Intake.normalize(evidence.body()).replace("\r\n", "\n");
            Long first = copies.putIfAbsent(text, evidence.observedAt());
            if (first != null && evidence.observedAt() - first <= NoticeCopies.WINDOW) continue;
            for (var field : fields) {
                if (result.date() != null && !HomeworkDates.compatible(result.date(), field.time)) return DeadlineBasis.conflict(basis, evidence);
                if (result.date() == null || result.date().time() == null) {
                    result = DeadlineBasis.observed(field.time, DeadlineBasis.Kind.LEARNED_NOTICE, evidence);
                    basis = evidence;
                }
            }
        }
        return result;
    }

    private static Pattern field(List<String> labels) {
        return Pattern.compile("^\\s*(?:[-*•·]\\s*)?(" + String.join("|", labels) + ")\\s*(?::|为|是|到|至)\\s*(.+)$");
    }

    static boolean hasSignupField(String body) {
        for (String clause : Intake.normalize(Intake.withoutLinks(body)).split("[,，;；。\\r\\n]+")) {
            if (SIGNUP_FIELD.matcher(clause).matches()) return true;
        }
        return false;
    }

    private static List<Field> fields(HomeworkDates.Evidence evidence, ZoneId zone, Intake.Kind kind) {
        if (evidence.group().isEmpty()) return List.of();
        String body = Intake.normalize(Intake.withoutLinks(evidence.body()));
        if (UNSURE.matcher(body).find() || HomeworkPatterns.question(body) || HomeworkDates.revisionCue(body)
                || kind == Intake.Kind.EVENT && (!GeneralItems.openingNotice(body) || Intake.signupLinks(evidence.body()).size() > 1)
                || kind == Intake.Kind.HOMEWORK && (HomeworkMatch.signatures(body).size() > 1 || Intake.assignmentLinks(evidence.body()).size() > 1)) return List.of();
        var syntax = kind == Intake.Kind.EVENT ? SIGNUP_FIELD : FIELD;
        var result = new ArrayList<Field>();
        for (String clause : body.split("[,，;；。\\r\\n]+")) {
            var match = syntax.matcher(clause.strip());
            if (!match.matches()) continue;
            var date = HomeworkDates.timingValue(match.group(2).strip(), evidence.observedAt(), zone);
            if (date != null) result.add(new Field(new Rule(kind, evidence.group(), match.group(1)), date));
        }
        return result;
    }
}
