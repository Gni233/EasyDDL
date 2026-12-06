package app.easyddl.core;

import java.util.Map;
import java.util.regex.Pattern;

/** A local request for a single application and topic, before access to any originals. */
public record AppDeadlineRequest(String identity, AgendaSource application, String topic) {
    private static final String START = "^(?:\\s*事项规则\\s*[:：]\\s*)?(?:(?:请|帮我|我想)\\s*){0,3}";
    private static final String LEARN = "(?:学习|学一下|学|识别|找出)";
    private static final String FIELD = "(?:截止(?:时间|日期)?(?:的)?(?:提示语|字段)|提取截止(?:时间|日期)的规律)";
    private static final String END = "\\s*[。！!？?]*\\s*$";
    private static final Pattern FROM = Pattern.compile(START + "(?:从|根据)\\s*(?<target>.+?)"
            + "(?:的?原文)?(?:里|中|里面)?\\s*" + LEARN + "\\s*(?:它的|其中的)?"
            + FIELD + END);
    private static final Pattern DIRECT = Pattern.compile(START + LEARN + "\\s*(?<target>.+?)"
            + "(?:的)?\\s*" + FIELD + END);
    private static final Pattern LEARNING = Pattern.compile(START + "(?:(?:从|根据).{0,180}?)?"
            + "(?:学习|学一下|学)\\s*.{0,180}?" + FIELD);
    public static final String NOT_ENOUGH_EVIDENCE = "近四个月还没有两条独立原文使用同一个明确的截止字段。";
    public static final String STALE = "原文或规则已变化，请重新生成建议。";

    public static AppDeadlineRequest read(String text, Map<String, String> applications) {
        for (var pattern : new Pattern[]{FROM, DIRECT}) {
            var match = pattern.matcher(text);
            if (match.matches()) return AppItemRules.deadlineLearningTarget(match.group("target"), applications);
        }
        if (LEARNING.matcher(text).find()) throw new IllegalArgumentException(scopeHelp());
        return null;
    }

    static String scopeHelp() {
        return "请一次指定一个已接入的应用和一种通知，例如「从钉钉审批通知中学习截止提示语」。";
    }

    public boolean available(AppNotice.Binding binding) {
        return binding != null && identity.equals(binding.identity()) && binding.scope().kinds().contains(Intake.Kind.OTHER);
    }

    public void requireNewRule(ItemRules current) {
        String selected = Intake.normalize(topic);
        for (var rule : current.rules()) {
            if (rule.application() == null || !rule.application().key().equals(application.key())
                    || rule.deadlineMarker().isEmpty()) continue;
            String existing = Intake.normalize(rule.contains());
            if (selected.contains(existing) || existing.contains(selected)) {
                throw new IllegalArgumentException("该范围已有截止提示语。");
            }
        }
    }

    public InstructionPlan plan(InstructionPlan.Snapshot before, AppDeadlineLearning.Suggestion suggestion, String instruction) {
        requireNewRule(before.items());
        var rules = before.items().withApplicationDeadlineMarker(application, topic, suggestion.marker(), null);
        return new InstructionPlan(before, null, "", rules, instruction, null, null, null, null);
    }

    public String preview(AppDeadlineLearning.Suggestion suggestion) {
        return application.label() + " · " + topic + "\n以后从「" + suggestion.marker() + "」后读取截止时间。"
                + "\n\n近期原文\n" + String.join("\n", suggestion.previews().stream()
                .map(AppDeadlineLearning.Preview::field).collect(java.util.stream.Collectors.toList()));
    }
}
