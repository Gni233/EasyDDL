package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Proposes a rule from native originals, before the user confirms any change to their rules. */
public final class AppDeadlineLearning {
    private static final String CUTOFF = "(?:截止|截至|到期|期满|失效|有效期?[至到]|最后期限|不晚于|最晚|最迟"
            + "|(?:最晚|最迟)(?:签到|提交|送签|办理|完成|上传|填写|领取|登记|报名)"
            + "|停止接收|作答结束|报名关闭|提交关闭|收件停止)(?:时间|时刻|日期|于|至|到)?";
    private static final Pattern FIELD = Pattern.compile("^(?:[-*•·]\\s*)?([\\p{IsHan}]{0,22}?" + CUTOFF + ")"
            + "\\s*(?:为|是)?\\s*(?:[:=]\\s*|(?=(?:" + HomeworkDates.DATE_EXPRESSION + ")))(.+)$");
    private static final Pattern MISLEADING_FIELD = Pattern.compile(
            "开始|发送|发布|转发|生效|创建|收录|提醒|倒计时|前的|之后|请勿|并非|不是|取消|原截止|原有效|历史");
    private static final Pattern UNSURE = Pattern.compile(
            "[?？]|暂定|待定|可能|预计|是否|如果|示例|原定|待确认|仅供参考|听说|据说|拟定|原计划|不确定|尚未确定"
                    + "|已取消|已经取消|本次取消|取消本次");
    private static final Pattern FORWARDED = Pattern.compile(
            "(?m)^\\s*(?:>+|[\\[【(]?\\s*(?:已转发|合并转发|转发自|转发来自|转发的|转发来"
                    + "|(?:转发(?:消息|内容|通知)?|引用(?:原文|消息)?|原消息|聊天记录|forwarded(?: message)?)"
                    + "(?=[\\s:\\]】)]|$)))");
    private static final Pattern CLAUSE = Pattern.compile("[。;；,，\\r\\n]+");

    private AppDeadlineLearning() {}

    /** All rows for the same current native item must use the same ID, including after merges. */
    public record Example(String itemId, HomeworkDates.ApplicationEvidence receipt) {}

    /** Contains only the relevant field, never the rest of the notification. */
    public record Preview(String itemId, String evidenceKey, String field, long exactTime) {}

    public record Suggestion(String marker, List<Preview> previews) {
        public Suggestion { previews = List.copyOf(previews); }
    }

    private record Field(String text, Long exactTime) {}
    private record Reading(Preview preview, long observedAt) {}

    public static long since(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    /**
     * Call with all recently observed, locally verified originals on OTHER items in the current application.
     * The topic is literal text on each original. Each receipt includes only the native observation clock.
     * A suggestion has no effect until the caller revalidates it and the user confirms a rule.
     */
    public static Suggestion suggest(AgendaSource application, String topic, Collection<Example> examples, long now, ZoneId zone) {
        if (application == null || application.platform() != ItemRules.Source.APP || application.isApplicationIntent()
                || topic == null || topic.isBlank() || now <= 0) return null;
        String keyword = Intake.normalize(topic);
        if (keyword.isBlank()) return null;
        long since = since(now, zone);
        var byItem = new HashMap<String, HomeworkDates.Date>();
        var byEvidence = new HashMap<String, HomeworkDates.Date>();
        var byBody = new HashMap<String, HomeworkDates.Date>();
        var readings = new ArrayList<Reading>();
        String selected = null;
        for (var example : examples) {
            if (example == null || example.itemId() == null || example.itemId().isBlank() || example.receipt() == null
                    || !application.key().equals(example.receipt().applicationKey())) continue;
            var original = example.receipt().original();
            if (original == null || original.body() == null || original.source() != ItemRules.Source.APP
                    || original.key() == null || original.key().isBlank()
                    || original.observedAt() < since || original.observedAt() <= 0 || original.observedAt() > now) continue;
            String body = Intake.normalize(Intake.withoutLinks(original.body()));
            if (!body.contains(keyword) || FORWARDED.matcher(body).find() || UNSURE.matcher(body).find()
                    || GeneralItems.question(body) || HomeworkPatterns.question(body) || HomeworkDates.revisionCue(body)) continue;
            for (var field : cutoffFields(body, original.observedAt(), zone).entrySet()) {
                String marker = field.getKey();
                var basis = HomeworkDates.explainMarked(List.of(original), zone, List.of(new ItemRules.DeadlineMarker(ItemRules.Source.APP, marker)));
                if (basis.date() == null) {
                    if (!basis.proofs().isEmpty()) return null;
                    continue;
                }
                if (selected != null && !selected.equals(marker)) return null;
                selected = marker;

                String copyKey = CourseProgress.hash(body.replaceAll("\\s+", " "));
                if (changed(byItem, example.itemId(), basis.date()) || changed(byEvidence, original.key(), basis.date())
                        || changed(byBody, copyKey, basis.date())) return null;
                // The regular parser also reads relative and date-only values. Neither is a teaching example.
                Long exactTime = field.getValue().exactTime();
                if (exactTime == null || !exactTime.equals(basis.date().exactTime())) continue;
                readings.add(new Reading(new Preview(example.itemId(), original.key(), field.getValue().text(), exactTime), original.observedAt()));
            }
        }
        var examplesForPreview = independentPair(readings);
        return examplesForPreview.isEmpty() ? null : new Suggestion(selected, examplesForPreview);
    }

    private static Map<String, Field> cutoffFields(String body, long observedAt, ZoneId zone) {
        var fields = new LinkedHashMap<String, Field>();
        for (String clause : CLAUSE.split(body)) {
            var field = FIELD.matcher(clause.strip());
            if (!field.matches()) continue;
            String marker = field.group(1);
            if (marker.length() > 24 || MISLEADING_FIELD.matcher(marker).find()) continue;
            String value = field.group(2).strip();
            var absolute = !value.isEmpty() && value.charAt(0) >= '0' && value.charAt(0) <= '9'
                    ? HomeworkDates.timingValue(value.replaceFirst("(?:以前|之前|前)$", "").strip(), observedAt, zone) : null;
            Long exactTime = absolute == null ? null : absolute.exactTime();
            String preview = exactTime == null ? "" : marker + "：" + value.replaceAll("\\s+", " ");
            fields.merge(marker, new Field(preview, exactTime), (prior, next) -> prior.exactTime() == null ? next : prior);
        }
        return fields;
    }

    private static boolean changed(Map<String, HomeworkDates.Date> seen, String key, HomeworkDates.Date date) {
        var previous = seen.putIfAbsent(key, date);
        if (previous == null) return false;
        if (!HomeworkDates.compatible(previous, date)) return true;
        if (previous.exactTime() == null && date.exactTime() != null) seen.put(key, date);
        return false;
    }

    private static List<Preview> independentPair(List<Reading> readings) {
        if (readings.size() < 2) return List.of();
        readings.sort(Comparator.comparingLong(Reading::observedAt).reversed()
                .thenComparing(reading -> reading.preview().itemId()).thenComparing(reading -> reading.preview().evidenceKey()));
        var first = readings.get(0);
        Reading differentDate = null;
        Reading differentObservation = null;
        // Contradictory dates for a repeated item, original key or copied body have already been rejected.
        for (var next : readings) {
            if (next.preview().exactTime() != first.preview().exactTime()) {
                if (next.observedAt() != first.observedAt()) return List.of(first.preview(), next.preview());
                differentDate = next;
            } else if (next.observedAt() != first.observedAt()) differentObservation = next;
        }
        return differentDate == null || differentObservation == null
                ? List.of() : List.of(differentObservation.preview(), differentDate.preview());
    }
}
