package app.luohui.core;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Matches a dedicated approval notification against verified local application originals. */
public final class ApprovalReceipts {
    private static final String FEISHU = "cli_9cb844403dbb9108";
    private static final String LARK = "cli_9c7cc8a9a9edd105";
    private static final String HOST = "applink.feishu.cn";
    private static final String ROUTE = "/client/mini_program/open";
    private static final int BODY_LIMIT = 12_000;
    private static final Pattern APP_KEY = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DETAILS = Pattern.compile("(?:pages/detail/index|pc/pages/in-process/index)\\?instanceId="
            + "([1-9][0-9]{0,19}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})");
    private static final Pattern FIELD = Pattern.compile("^(审批实例状态|审批详情|审批完成时间|审批事项)\\s*[:：]\\s*(.+)$");
    private static final Pattern FORWARD = Pattern.compile("转发|转述|引用|聊天记录|群聊|转寄|转载|(?i:forwarded)");
    private static final Pattern EPOCH_MILLIS = Pattern.compile("[1-9][0-9]{12}");
    private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm[:ss]", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Set<String> FIELDS = Set.of("appId", "path", "mode", "width", "height");

    private ApprovalReceipts() {}

    public record Original(long itemId, String applicationKey, String body, long observedAt) {}
    public record Approval(String identity, long completedAt) {}
    public record Match(long itemId, long completedAt, boolean settle) {}
    private enum Status { PENDING, APPROVED }
    private record Notice(String identity, Status status, long completedAt) {}

    /**
     * Returns the same instance key for the documented desktop and mobile detail links.
     * This verifies link shape only and never opens the address.
     */
    public static String identityForLink(String link) {
        if (link == null || link.length() > 2_048) return null;
        try {
            var uri = URI.create(link);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !HOST.equalsIgnoreCase(uri.getHost())
                    || !ROUTE.equals(uri.getRawPath()) || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() != -1 && uri.getPort() != 443 || uri.getRawQuery() == null) return null;
            var parts = new HashMap<String, String>();
            for (String pair : uri.getRawQuery().split("&", -1)) {
                int equals = pair.indexOf('=');
                if (equals < 1) return null;
                String key = pair.substring(0, equals);
                if (!FIELDS.contains(key) || parts.putIfAbsent(key, URLDecoder.decode(pair.substring(equals + 1),
                        StandardCharsets.UTF_8.name())) != null) return null;
            }
            String brand = parts.get("appId");
            if (!FEISHU.equals(brand) && !LARK.equals(brand)) return null;
            String mode = parts.get("mode");
            if (mode != null && !mode.equals("appCenter") && !mode.equals("sidebar-semi")) return null;
            for (String field : Set.of("width", "height")) {
                if (parts.containsKey(field) && !parts.get(field).matches("[1-9][0-9]{0,3}")) return null;
            }
            var details = DETAILS.matcher(parts.getOrDefault("path", ""));
            return details.matches() ? brand + "/" + details.group(1).toLowerCase(Locale.ROOT) : null;
        } catch (IllegalArgumentException | UnsupportedEncodingException invalid) {
            return null;
        }
    }

    public static Approval approved(String body, long observedAt, ZoneId zone) {
        if (observedAt <= 0) return null;
        var notice = notice(body, zone);
        return notice == null || notice.status != Status.APPROVED || notice.completedAt <= 0 || notice.completedAt > observedAt
                ? null : new Approval(notice.identity, notice.completedAt);
    }

    public static boolean pending(String body, ZoneId zone) {
        var notice = notice(body, zone);
        return notice != null && notice.status == Status.PENDING;
    }

    /**
     * A null result means there is no uniquely proven pending item. A match with settle=false
     * is stale or already recorded and must not reopen or close the item again.
     * Callers supply application keys from verified local notification origins.
     */
    public static Match match(String applicationKey, Approval approval, Collection<Original> originals, ZoneId zone) {
        if (approval == null || approval.completedAt <= 0) return null;
        var item = exactItem(applicationKey, approval.identity, originals, zone);
        if (item == null) return null;

        boolean pending = false;
        boolean priorApproval = false;
        long latestRelated = 0;
        for (var observation : item.observations) {
            latestRelated = Math.max(latestRelated, observation.observedAt);
            var proof = observation.notice;
            if (proof == null) continue;
            if (proof.status == Status.PENDING) pending = true;
            // A recorded terminal envelope stays consumed after a time zone change.
            else if (proof.completedAt > 0) priorApproval = true;
        }
        return pending ? new Match(item.id, approval.completedAt, !priorApproval && approval.completedAt > latestRelated) : null;
    }

    /** The pending original arrived late. Only one existing, still usable receipt item may be selected. */
    public static Match recover(String applicationKey, String pendingBody, long pendingObservedAt,
                                Collection<Original> trustedOriginals, Set<Long> settledOrManuallyRestoredItems, ZoneId zone) {
        if (pendingObservedAt <= 0) return null;
        var pending = notice(pendingBody, zone);
        if (pending == null || pending.status != Status.PENDING) return null;
        var item = exactItem(applicationKey, pending.identity, trustedOriginals, zone);
        if (item == null || settledOrManuallyRestoredItems.contains(item.id)) return null;

        long lastPending = pendingObservedAt;
        long completion = 0;
        for (var observation : item.observations) {
            var proof = observation.notice;
            if (proof == null) return null;
            if (proof.status == Status.PENDING) {
                lastPending = Math.max(lastPending, observation.observedAt);
            } else {
                long completedAt = proof.completedAt;
                if (completedAt <= 0 || completedAt > observation.observedAt || completion != 0 && completion != completedAt) return null;
                completion = completedAt;
            }
        }
        return completion > lastPending ? new Match(item.id, completion, true) : null;
    }

    private static ExactItem exactItem(String applicationKey, String wanted, Collection<Original> originals, ZoneId zone) {
        if (applicationKey == null || !APP_KEY.matcher(applicationKey).matches() || wanted == null) return null;
        var items = new HashMap<Long, ItemProof>();
        for (var original : originals) {
            if (!applicationKey.equals(original.applicationKey) || original.itemId <= 0 || original.observedAt <= 0
                    || original.body == null || original.body.length() > BODY_LIMIT) continue;
            var identities = new LinkedHashSet<String>();
            for (var link : FeedReader.literalAddresses(original.body)) {
                var identity = identityForLink(link);
                if (identity != null) identities.add(identity);
            }
            if (identities.isEmpty()) continue;
            var item = items.computeIfAbsent(original.itemId, ignored -> new ItemProof());
            if (identities.size() != 1 || !identities.contains(wanted)) item.competingIdentity = true;
            if (!identities.contains(wanted)) continue;
            var proof = notice(original.body, zone);
            item.observations.add(new Observation(original.observedAt, proof != null && wanted.equals(proof.identity) ? proof : null));
        }
        Map.Entry<Long, ItemProof> target = null;
        for (var row : items.entrySet()) {
            if (row.getValue().observations.isEmpty()) continue;
            if (target != null || row.getValue().competingIdentity) return null;
            target = row;
        }
        return target == null ? null : new ExactItem(target.getKey(), target.getValue().observations);
    }

    private record ExactItem(long id, List<Observation> observations) {}
    private record Observation(long observedAt, Notice notice) {}

    private static final class ItemProof {
        private final ArrayList<Observation> observations = new ArrayList<>();
        private boolean competingIdentity;
    }

    private static Notice notice(String body, ZoneId zone) {
        if (body == null || body.length() > BODY_LIMIT) return null;
        var lines = new ArrayList<String>(5);
        for (String raw : body.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (lines.size() == 5) return null;
            lines.add(line);
        }
        if (lines.size() < 3) return null;
        String brand = switch (lines.get(0)) {
            case "飞书审批通知" -> FEISHU;
            case "Lark 审批通知" -> LARK;
            default -> null;
        };
        if (brand == null) return null;
        var fields = new HashMap<String, String>();
        for (int i = 1; i < lines.size(); i++) {
            var line = FIELD.matcher(lines.get(i));
            if (!line.matches() || fields.putIfAbsent(line.group(1), line.group(2)) != null) return null;
        }
        String subject = fields.get("审批事项");
        if (subject != null && (subject.length() > 120 || subject.contains("://") || FORWARD.matcher(subject).find()
                || subject.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))) return null;
        String identity = identityForLink(fields.get("审批详情"));
        if (identity == null || !identity.startsWith(brand + "/")) return null;
        var status = switch (fields.getOrDefault("审批实例状态", "")) {
            case "PENDING", "待审批", "审批中" -> Status.PENDING;
            case "APPROVED", "已通过", "审批通过" -> Status.APPROVED;
            default -> null;
        };
        if (status == null) return null;
        String time = fields.get("审批完成时间");
        if (status == Status.PENDING) return time == null ? new Notice(identity, status, 0) : null;
        return time == null ? null : new Notice(identity, status, completedAt(time, zone));
    }

    private static long completedAt(String text, ZoneId zone) {
        try {
            if (EPOCH_MILLIS.matcher(text).matches()) return Long.parseLong(text);
            if (text.contains("T")) return OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli();
            var clock = LocalDateTime.parse(text, LOCAL_TIME);
            var offsets = zone.getRules().getValidOffsets(clock);
            return offsets.size() == 1 ? clock.toInstant(offsets.get(0)).toEpochMilli() : 0;
        } catch (DateTimeException | ArithmeticException invalid) {
            return 0;
        }
    }
}
