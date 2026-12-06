package app.easyddl.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.regex.Pattern;

final class CommonIntake {
    private static final String SOURCE = "(?:qq|微信|学习通|国科大在线|网页)";
    private static final String KIND = "(?:作业(?:通知)?|报名(?:通知)?|资料(?:更新)?)";
    private static final Pattern REQUEST = Pattern.compile("^(?:请\\s*)?(?:帮我\\s*|我想\\s*)?(?:(只|仅)\\s*)?(?:汇入|收录|收)\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern NEXT_SOURCE = Pattern.compile("[，,；;\\n]+|(?:和|与|以及|、|并且|并|同时)\\s*(?=" + SOURCE + ")");
    private static final Pattern SCOPE = Pattern.compile("^(" + SOURCE + ")\\s*的?\\s*(" + KIND + "(?:\\s*(?:和|与|及|、)\\s*" + KIND + ")*)$");
    private static final Pattern TYPE_SEPARATOR = Pattern.compile("\\s*(?:和|与|及|、)\\s*");

    private CommonIntake() {}

    static ModelRules.Draft draft(String raw, Intake.Rule current) {
        var request = REQUEST.matcher(Intake.normalize(raw).replaceFirst("[。!]+$", "").strip());
        if (!request.matches()) return null;
        var requested = new EnumMap<Intake.Source, EnumSet<Intake.Kind>>(Intake.Source.class);
        var canonical = new ArrayList<String>();
        for (String clause : NEXT_SOURCE.split(request.group(2), -1)) {
            var match = SCOPE.matcher(clause.strip());
            if (!match.matches()) return null;
            String name = match.group(1);
            var source = switch (name) {
                case "qq" -> Intake.Source.QQ;
                case "微信" -> Intake.Source.WECHAT;
                case "网页" -> Intake.Source.IMPORT;
                default -> Intake.Source.CHAOXING;
            };
            if (requested.containsKey(source)) return null;
            var kinds = EnumSet.noneOf(Intake.Kind.class);
            for (String kind : TYPE_SEPARATOR.split(match.group(2))) {
                kinds.add(kind.startsWith("作业") ? Intake.Kind.HOMEWORK : kind.startsWith("报名") ? Intake.Kind.EVENT : Intake.Kind.REFERENCE);
            }
            requested.put(source, kinds);
            // Use the same rule builder and scope inheritance as the explicit local command.
            canonical.add(name + "的" + kinds.stream().map(kind -> kind.label).collect(java.util.stream.Collectors.joining("和")));
        }
        ModelRules.Draft draft;
        try { draft = ModelRules.localDraft((request.group(1) == null ? "汇入" : "只汇入") + String.join("，", canonical), current); }
        catch (IllegalArgumentException unresolved) { return null; }
        if (!draft.rule().sources().equals(requested.keySet()) || requested.entrySet().stream()
                .anyMatch(scope -> !draft.rule().forSource(scope.getKey()).kinds().equals(scope.getValue()))) return null;
        return draft;
    }
}
