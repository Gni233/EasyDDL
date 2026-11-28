package app.luohui.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class HomeworkTiming {
    private static final List<String> MARKERS = List.of("作答关门时间", "平台关闭时间", "系统关闭时间", "入口关闭时间",
            "提交窗口关闭时间", "停止接收时间", "收件停止时间", "关闭提交时间", "作答结束时间", "收卷时间",
            "上交时间", "交卷时间", "交件时间", "补交时间", "交齐时间", "收齐时间", "提交时间", "统一收作业");
    private static final Pattern FIELD = Pattern.compile("^\\s*(?:[-*•·]\\s*)?(" + String.join("|", MARKERS)
            + ")\\s*(?::|为|是|到|至)\\s*(.+)$");
    private static final Pattern UNSURE = Pattern.compile("[？?]|暂定|待定|可能|预计|是否|如果|示例|原定"
            + "|已经提交|已提交|提交成功|提交记录|提交于|作答记录|(?:请勿|不要|不会|并非|不是).{0,10}(?:提交|关闭|关门)");
    private static final Pattern GROUP = Pattern.compile("[a-f0-9]{64}");
    static final int LIMIT = 24;

    private HomeworkTiming() {}

    public record Rule(String group, String marker) {
        public Rule {
            if (!GROUP.matcher(group).matches() || !MARKERS.contains(marker)) throw new IllegalArgumentException("无效的作业截止样式。");
        }
    }

    public record Sample(String assignment, Rule rule, HomeworkDates.Date reported, long reference) {}
    private record Field(Rule rule, HomeworkDates.Date time) {}

    public static String verifiedGroup(ItemRules.Source source, String provenance, long observedAt) {
        if (source != ItemRules.Source.QQ && source != ItemRules.Source.WECHAT) return "";
        var receipts = AgendaSource.receipts(provenance, observedAt);
        if (receipts.size() != 1) return "";
        var first = receipts.entrySet().iterator().next();
        return first.getValue() == observedAt ? first.getKey() : "";
    }

    public static List<Sample> samples(String assignment, Collection<HomeworkDates.Evidence> originals, long since, ZoneId zone) {
        if (assignment == null || originals.stream().noneMatch(evidence -> !evidence.group().isEmpty() && evidence.observedAt() >= since)) return List.of();
        Long reference = HomeworkDates.learningReference(originals, zone);
        if (reference == null) return List.of();
        var result = new ArrayList<Sample>();
        for (var evidence : originals) {
            if (evidence.observedAt() < since) continue;
            for (var field : fields(evidence, zone)) result.add(new Sample(assignment, field.rule, field.time, reference));
        }
        return result;
    }

    static List<Rule> candidates(Collection<Sample> samples, ZoneId zone) {
        var grouped = new HashMap<Rule, List<Sample>>();
        for (var sample : samples) grouped.computeIfAbsent(sample.rule, key -> new ArrayList<>()).add(sample);
        return grouped.entrySet().stream().filter(entry -> {
            var readings = entry.getValue();
            if (readings.stream().anyMatch(sample -> !sample.reported.day().equals(Instant.ofEpochMilli(sample.reference).atZone(zone).toLocalDate())
                    || sample.reported.time() != null && sample.reported.time() != sample.reference)) return false;
            var exact = readings.stream().filter(sample -> sample.reported.time() != null).collect(java.util.stream.Collectors.toList());
            return exact.stream().map(Sample::assignment).distinct().count() >= 2
                    && exact.stream().mapToLong(Sample::reference).distinct().count() >= 2;
        }).map(java.util.Map.Entry::getKey).sorted(Comparator.comparing(Rule::marker).thenComparing(Rule::group)).limit(LIMIT)
                .collect(java.util.stream.Collectors.toList());
    }

    static List<HomeworkDates.Date> dates(HomeworkDates.Evidence evidence, ZoneId zone, Set<Rule> rules) {
        if (rules.isEmpty()) return List.of();
        return fields(evidence, zone).stream().filter(field -> rules.contains(field.rule)).map(Field::time)
                .collect(java.util.stream.Collectors.toList());
    }

    private static List<Field> fields(HomeworkDates.Evidence evidence, ZoneId zone) {
        if (evidence.group().isEmpty()) return List.of();
        String body = Intake.normalize(Intake.withoutLinks(evidence.body()));
        if (UNSURE.matcher(body).find() || HomeworkPatterns.question(body) || HomeworkDates.revisionCue(body)
                || HomeworkMatch.signatures(body).size() > 1 || Intake.assignmentLinks(evidence.body()).size() > 1) return List.of();
        var result = new ArrayList<Field>();
        for (String clause : body.split("[,，;；。\\r\\n]+")) {
            var match = FIELD.matcher(clause.strip());
            if (!match.matches()) continue;
            var date = HomeworkDates.timingValue(match.group(2).strip(), evidence.observedAt(), zone);
            if (date != null) result.add(new Field(new Rule(evidence.group(), match.group(1)), date));
        }
        return result;
    }
}
