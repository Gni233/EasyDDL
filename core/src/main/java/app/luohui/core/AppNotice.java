package app.luohui.core;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Confirmed notification filters for one installed application. */
public final class AppNotice {
    private static final Pattern REQUEST = Pattern.compile("^\\s*(?:请\\s*)?(?:再)?(?:汇入|接入|收集)\\s*(应用\\s*)?(?:[「『“\"]([^」』”\"]{1,120})[」』”\"]|([^，。\\r\\n]{1,120}?))\\s*(?:里面的|里的|的)\\s*(.+)$");
    private static final Pattern TOPIC = Pattern.compile("^([\\p{IsHan}A-Za-z0-9_-]{2,24}?)(?:通知|提醒)$");

    private AppNotice() {}

    public record Request(String name, String filters, boolean explicit) {}

    public record Binding(String identity, String label, Intake.Scope scope) {
        public Binding {
            if (!validIdentity(identity)
                    || label.isBlank() || label.length() > 120 || label.codePoints().anyMatch(Character::isISOControl) || scope.calendar()) {
                throw new IllegalArgumentException("应用通知范围无效。");
            }
        }

        public String context(String title) { return title.isBlank() ? label : label + " · " + title; }

        public Intake.Rule route(List<String> exclusions) {
            var source = Intake.Source.APP;
            return new Intake.Rule(EnumSet.of(source), scope.kinds(), 24, true, List.of(), Map.of(source, scope), Map.of(),
                    Map.of(), java.util.Set.of(), false, exclusions);
        }

        public Intake.Candidate candidate(String context, String text, long timestamp, ZoneId zone, List<String> exclusions) {
            var source = Intake.Source.APP;
            var route = route(exclusions);
            var candidate = Intake.applyTopic(route, source, context, text, timestamp, zone,
                    Intake.parse(source, context, text, timestamp, zone, null));
            if (candidate == null && scope.kinds().contains(Intake.Kind.OTHER) && scope.topicKeywords().isEmpty()) {
                candidate = Intake.parse(source, context, text, timestamp, zone, Intake.Kind.OTHER);
            }
            if (candidate == null || !route.accepts(source, candidate.kind(), context, text)) return null;
            if (candidate.kind() == Intake.Kind.HOMEWORK
                    && Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().isBefore(LocalDate.now(zone).minusMonths(4))) return null;
            return candidate;
        }
    }

    public static boolean validIdentity(String identity) {
        return !identity.isBlank() && identity.length() <= 512 && identity.codePoints().noneMatch(Character::isISOControl);
    }

    public static String original(String title, String body) {
        return title.isBlank() || title.equals(body) ? body : title + "\n" + body;
    }

    public static Request request(String spoken) {
        var match = REQUEST.matcher(spoken.strip());
        if (!match.matches()) return null;
        String name = (match.group(2) == null ? match.group(3) : match.group(2)).strip();
        return new Request(name, match.group(4).strip(), match.group(1) != null);
    }

    public static Intake.Scope localScope(String requirement, Intake.Scope existing) {
        String text = Intake.normalize(requirement).replaceFirst("[。！!]+$", "").strip();
        if (text.matches("全部通知|所有通知")) {
            return new Intake.Scope(EnumSet.allOf(Intake.Kind.class), List.of(), existing.excludedKeywords());
        }
        String subject = text.replaceFirst("^(?:所有|全部)", "").replaceFirst("(?:通知|提醒)$", "");
        var selection = switch (subject) {
            case "作业" -> Intake.Kind.HOMEWORK;
            case "报名", "活动报名" -> Intake.Kind.EVENT;
            case "资料" -> Intake.Kind.REFERENCE;
            case "会议", "日程" -> Intake.Kind.SCHEDULE;
            default -> null;
        };
        if (selection != null) return new Intake.Scope(EnumSet.of(selection), List.of(), existing.excludedKeywords());
        var edited = ScopeAdjustment.localScope(Intake.Rule.defaults(), existing, text);
        if (edited != null) return edited;
        var topic = TOPIC.matcher(text);
        if (!topic.matches() || text.matches(".*(?:的|来自|只收|仅收|不要|以及|或者|转发|发给|发送|回复|删除|替我|提交|授权|登录|屏蔽|排除).*")) return null;
        return new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of(), existing.excludedKeywords(), List.of(topic.group(1)));
    }

    public static Intake.Scope modelScope(String model, String requirement, Intake.Scope existing, InstructionMemory memory,
                                          InstructionPlan.Complete complete) throws Exception {
        var request = ModelRules.sourceScopeRequest(model, requirement, existing, memory);
        var scope = ModelRules.sourceScopeEdit(complete.run(request), existing, requirement, Intake.Source.APP);
        if (scope.kinds().contains(Intake.Kind.OTHER) && scope.keywords().isEmpty() && scope.topicKeywords().isEmpty()
                && !Intake.normalize(requirement).matches(".*(?:全部通知|所有通知|不限关键词).*")) {
            throw new IllegalArgumentException("请给出要收录的主题或关键词。");
        }
        return scope;
    }

    public static Map<String, Binding> decode(String saved) throws Exception {
        if (saved.isEmpty()) return Map.of();
        var json = new JSONObject(saved);
        var bindings = new LinkedHashMap<String, Binding>();
        for (var names = json.keys(); names.hasNext(); ) {
            String name = names.next();
            var source = json.getJSONObject(name);
            bindings.put(name, new Binding(name, source.getString("label"), ModelRules.readScope(source.getJSONObject("scope"))));
        }
        return Map.copyOf(bindings);
    }

    public static String encode(Map<String, Binding> saved) throws Exception {
        var json = new JSONObject();
        for (var binding : saved.values()) json.put(binding.identity(), new JSONObject().put("label", binding.label())
                .put("scope", ModelRules.scopeObject(binding.scope())));
        return json.toString();
    }

    public static Map<String, String> names(String stored, Map<String, Binding> active) {
        var known = new LinkedHashMap<String, String>();
        if (!stored.isEmpty()) try {
            var json = new JSONObject(stored);
            for (var keys = json.keys(); keys.hasNext(); ) {
                var key = keys.next();
                var label = json.optString(key, "");
                if (validIdentity(key) && !label.isBlank() && label.length() <= 120 && label.codePoints().noneMatch(Character::isISOControl)) {
                    known.put(key, label);
                }
            }
        } catch (org.json.JSONException unreadable) { /* Active bindings remain sufficient for current sources. */ }
        active.forEach((identity, binding) -> known.put(identity, binding.label()));
        return Map.copyOf(known);
    }
}
