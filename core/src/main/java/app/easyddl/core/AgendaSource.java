package app.easyddl.core;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

public record AgendaSource(ItemRules.Source platform, String key, String label, boolean isApplicationIntent) {
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");

    public AgendaSource(ItemRules.Source platform, String key, String label) {
        this(platform, key, label, false);
    }

    public AgendaSource {
        if (platform != ItemRules.Source.QQ && platform != ItemRules.Source.WECHAT && platform != ItemRules.Source.WEB && platform != ItemRules.Source.APP
                || !KEY.matcher(key).matches() || label.isBlank() || label.length() > 260
                || label.codePoints().anyMatch(Character::isISOControl)
                || isApplicationIntent && (platform != ItemRules.Source.APP || !key.equals(intentKey(label)))) {
            throw new IllegalArgumentException("查询来源无效。");
        }
    }

    public static String groupKey(Intake.Source platform, String group) {
        if (!ChatGroups.supports(platform) || group == null || group.isBlank()) return "";
        return CourseProgress.hash("agenda-group\n" + platform.name() + "\n" + ChatGroups.key(group));
    }

    public static String conversationKey(Intake.Source platform, String identity) {
        return !ChatGroups.supports(platform) || identity == null || identity.isBlank() ? ""
                : CourseProgress.hash("agenda-conversation\n" + platform.name() + "\n" + identity);
    }

    public static String websiteKey(String address) {
        return address == null || address.isBlank() ? "" : RememberedWebsite.id(address);
    }

    public static String applicationKey(String identity) {
        return identity.isEmpty() ? "" : CourseProgress.hash("agenda-application\n" + identity);
    }

    AgendaSource applicationIntent() {
        return isApplicationIntent ? this : new AgendaSource(platform, intentKey(label), label, true);
    }

    private static String intentKey(String label) {
        return CourseProgress.hash("agenda-application-intent\n" + Intake.normalize(label));
    }

    public static Map<String, Long> receipts(String saved, long originalTime) {
        return Map.copyOf(readReceipts(saved, originalTime));
    }

    private static Map<String, Long> readReceipts(String saved, long originalTime) {
        var receipts = new TreeMap<String, Long>();
        if (saved != null) for (String line : saved.split("\\n")) {
            var fields = line.split(":", 2);
            if (!KEY.matcher(fields[0]).matches()) continue;
            try { receipts.put(fields[0], fields.length == 1 ? originalTime : Long.parseLong(fields[1])); }
            catch (NumberFormatException invalid) { /* Keep other confirmed sources on older records. */ }
        }
        return receipts;
    }

    public static String withReceipt(String saved, long originalTime, String key, long time) {
        if (key.isEmpty()) return saved == null ? "" : saved;
        var receipts = readReceipts(saved, originalTime);
        if (receipts.putIfAbsent(key, time) != null) return saved;
        return receipts.entrySet().stream().map(entry -> entry.getKey() + ":" + entry.getValue())
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    boolean includes(AgendaQuery.Origin origin) {
        return platform == origin.source() && !isApplicationIntent() && origin.receipts().containsKey(key);
    }
}
