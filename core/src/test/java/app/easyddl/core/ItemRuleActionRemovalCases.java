package app.easyddl.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public final class ItemRuleActionRemovalCases {
    public static void main(String[] args) {
        var app = application("fixture.ding");
        var other = application("fixture.other");
        var conditions = new ItemRules.OriginalText(List.of("校内", "竞赛"), List.of("广告"));
        var broad = new ItemRules.Rule(null, ItemRules.Source.APP, "审批", null, "", ItemRules.Priority.LOW, "", 60, app);
        var compound = new ItemRules.Rule(Intake.Kind.OTHER, ItemRules.Source.APP, "审批", null, "项目 · {title}",
                ItemRules.Priority.HIGH, "", 25, app, conditions);
        var adjacent = new ItemRules.Rule(Intake.Kind.OTHER, ItemRules.Source.APP, "审批", null, "", ItemRules.Priority.HIGH, "", null,
                other, conditions);
        var before = new ItemRules(List.of(broad, compound, adjacent));
        var applications = Map.of("fixture.ding", "钉钉", "fixture.other", "钉钉");
        var choices = before.removableActions(applications);
        require(choices.size() == 6, "one choice per stored action");
        var target = choices.get(3);
        require(target.label().contains("fixture.ding") && target.label().contains(Intake.Kind.OTHER.label)
                && target.label().contains("同一条原文同时包含「审批」「校内」「竞赛」，不含「广告」")
                && target.label().endsWith("排序优先") && !target.label().contains("提醒"), "exact scope and one operation");
        require(choices.get(5).label().contains("fixture.other"), "same displayed app names show distinct identities");

        var after = before.remove(target);
        require(after.rules().size() == 3 && after.rules().get(0).equals(broad) && after.rules().get(2).equals(adjacent),
                "unselected rows retain their original positions");
        var modified = after.rules().get(1);
        require(modified.priority() == null && modified.title().equals(compound.title()) && modified.reminderMinutes() == 25
                && modified.originalText().equals(conditions) && modified.application().equals(app),
                "same row title, reminder and application conditions remain");
        var item = new ItemRules.Facts(Intake.Kind.OTHER, "工程审批", "", Set.of(ItemRules.Source.APP), null,
                Map.of(app.key(), List.of("校内竞赛审批需要复核")));
        require(before.apply(item).priority() == ItemRules.Priority.HIGH && after.apply(item).priority() == ItemRules.Priority.LOW
                && before.apply(item).title().equals(after.apply(item).title()) && after.reminderMinutes(item, 120) == 25,
                "only the removed action falls back to its next applicable rule");
        var preview = after.preview(before, Stream.of(new ItemRules.PreviewItem(item, item, null)));
        require(preview.startsWith("移除") && preview.contains("优先 → 靠后") && !preview.contains("新增"), "preview shows real fallback");
        require(after.remove(target).equals(after), "old selection must not remove anything from a changed row");
        var noAdjacent = after.remove(after.removableActions(applications).get(4));
        require(noAdjacent.rules().equals(List.of(broad, modified)), "an actionless row is removed");

        var duplicates = new ItemRules(List.of(adjacent, adjacent));
        var two = duplicates.removableActions(Map.of());
        require(!two.get(0).label().equals(two.get(1).label()), "identical rows are selectable separately");
        var one = duplicates.remove(two.get(0));
        require(one.rules().equals(List.of(adjacent))
                && one.preview(duplicates, Stream.empty()).startsWith("移除"), "confirmation describes the selected stored action even if another copy remains");
        System.out.println("PASS exact action removal, restored precedence, stale choices, same labels, and duplicate rows");
    }

    private static AgendaSource application(String identity) {
        return new AgendaSource(ItemRules.Source.APP, AgendaSource.applicationKey(identity), "钉钉");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
