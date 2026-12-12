package app.easyddl.core;

import java.util.ArrayList;
import java.util.List;

/** Summarize the effective rules, never the wording of a command. Conditions that
 * cannot be represented faithfully in one line keep the full review visible. */
public record IntakeOverview(List<Field> fields, String note) {
    public record Field(String name, String value) {}
    public IntakeOverview { fields = List.copyOf(fields); }

    public static IntakeOverview of(InstructionPlan plan, IntakeConnections.Setup setup) {
        if (setup == null || plan.intake() == null || plan.intake().stop() != null
                || plan.group() != null || plan.adjustment() != null || plan.website() != null
                || !plan.chatFilters().isEmpty() || !plan.intake().suggestions().isEmpty()
                || setup.connections().web() || setup.connections().needsCalendarAddress()
                || !setup.connections().feedPreview().isEmpty()) return null;
        var rule = setup.rule();
        if (rule.sources().isEmpty() || rule.kinds().size() != 1 || !rule.scopes().isEmpty()
                || !rule.keywords().isEmpty() || !rule.excludedKeywords().isEmpty() || !rule.topicKeywords().isEmpty()
                || !rule.chatGroups().isEmpty() || !rule.chatAdditions().isEmpty() || !rule.webScopes().isEmpty()
                || rule.courseProviders().stream().anyMatch(provider -> !provider.active())) return null;
        var kind = rule.kinds().iterator().next();
        var sources = new ArrayList<String>();
        for (var source : List.of(Intake.Source.CHAOXING, Intake.Source.WECHAT, Intake.Source.QQ)) {
            if (rule.sources().contains(source))
                sources.add(source == Intake.Source.CHAOXING ? rule.courseSourceLabel() : source.label);
        }
        if (sources.size() != rule.sources().size()) return null;
        var items = plan.items() == null ? plan.before().items() : plan.items();
        String title = "";
        var offsets = List.of(rule.reminderHours() * 60);
        for (var item : items.rules()) {
            if (item.kind() != null && item.kind() != kind) return null;
            if (item.source() != null || !item.contains().isEmpty() || item.timing() != null
                    || item.priority() != null || !item.deadlineMarker().isEmpty() || item.originalText() != null) return null;
            if (!item.title().isEmpty()) title = ItemRules.titleDescription(item.title());
            if (item.reminderMinutes() != null) offsets = item.reminders();
        }
        var fields = new ArrayList<Field>();
        fields.add(new Field("范围", String.join("、", sources) + " 的" + kind.label));
        if (!title.isBlank()) fields.add(new Field("标题", title));
        fields.add(new Field("提醒", ReminderSchedule.describe(offsets)));
        String note = IntakeConnections.homeworkMergeSummary(rule).isEmpty() ? "" : "同一份作业自动合并，保留各渠道原文。";
        if (rule.currentQqCourses()) note = "QQ 自动匹配本学期课程群。" + note;
        return new IntakeOverview(fields, note);
    }

    public String details(Intake.Rule rule) {
        return String.join("\n", rule.sourceSummaries()) + "\n" + (rule.notifyChanges() ? "改期时通知" : "改期时不通知");
    }
}
