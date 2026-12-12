package app.easyddl.core;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Counts confirmed intake on this device. It receives local write times and opaque identities only. */
public final class SourceStatistics {
    /** Shared state words. Platforms may add a contextual detail after the canonical label. */
    public enum Health {
        HEALTHY("正常"), CHECKING("检查中"), ATTENTION("需处理"), PAUSED("已暂停"), UNKNOWN("待检查");

        public final String label;

        Health(String label) { this.label = label; }
    }

    public record Connection(String key, boolean configured, boolean connected, boolean automatic, Health recentHealth,
                             long lastAttemptAt, long lastSuccessAt, boolean currentCoverage) {
        public Connection {
            requireKey(key);
            Objects.requireNonNull(recentHealth);
            if (lastAttemptAt < 0 || lastSuccessAt < 0 || connected && !configured) {
                throw new IllegalArgumentException("Invalid source connection");
            }
        }

        public boolean automaticHealthy(long now) {
            return configured && connected && automatic && currentCoverage && recentHealth == Health.HEALTHY
                    && lastSuccessAt > 0 && lastSuccessAt <= now && lastAttemptAt <= lastSuccessAt;
        }
    }

    public record NamedConnection(String label, Connection connection) {}

    /** Compact answer to the general status question. A successful read need not have yielded new items. */
    public static String brief(long now, Iterable<NamedConnection> rows) {
        var unique = new LinkedHashMap<String, NamedConnection>();
        for (var row : rows) if (row.connection().configured()) unique.put(row.connection().key(), row);
        if (unique.isEmpty()) return "还没有设置汇入来源。可以先用示例选择要接入的平台。";
        var groups = new java.util.EnumMap<Health, List<String>>(Health.class);
        var manual = new ArrayList<String>();
        for (var row : unique.values()) {
            Connection source = row.connection();
            var state = source.recentHealth();
            if (state == Health.HEALTHY && !source.automaticHealthy(now)) state = Health.UNKNOWN;
            if (state == Health.UNKNOWN && !source.automatic()) {
                manual.add(row.label());
                continue;
            }
            groups.computeIfAbsent(state, ignored -> new ArrayList<>()).add(row.label());
        }
        var lines = new ArrayList<String>();
        for (var state : List.of(Health.ATTENTION, Health.PAUSED, Health.CHECKING, Health.UNKNOWN, Health.HEALTHY)) {
            List<String> names = groups.get(state);
            if (names == null) continue;
            lines.add(namesForReply(names) + (state == Health.HEALTHY ? "自动汇入正常" : state.label) + "。");
        }
        if (!manual.isEmpty()) lines.add(namesForReply(manual) + "按需检查。");
        return String.join("\n", lines);
    }

    private static String namesForReply(List<String> names) {
        return names.size() > 3 ? names.size() + " 个来源" : String.join("、", names);
    }

    /** Multiple sources can supply the same original identity. A missing local intake time is zero. */
    public record Original(String identity, String sourceKey, long intakeAt) {
        public Original {
            requireKey(identity);
            requireKey(sourceKey);
        }
    }

    /** A local first insertion, associated with the surviving identity after a merge. */
    public record NewItem(String canonicalIdentity, long intakeAt) {
        public NewItem { requireKey(canonicalIdentity); }
    }

    public record Day(LocalDate date, int originals, boolean coverageComplete) {}

    public record SourceSummary(Connection connection, List<Day> days, int totalOriginals, boolean automaticHealthy) {
        public SourceSummary { days = List.copyOf(days); }
    }

    public record Snapshot(LocalDate today, LocalDate weekStarted, long trackingStartedAt, int configuredCount, int connectedCount,
                           int automaticHealthyCount, int weekOriginals, int weekNewItems, boolean weekCoverageComplete,
                           Map<String, SourceSummary> sources) {
        public Snapshot { sources = Collections.unmodifiableMap(new LinkedHashMap<>(sources)); }
    }

    private SourceStatistics() {}

    public static Snapshot compute(long now, ZoneId zone, long trackingStartedAt, Iterable<Connection> connections,
                                   Iterable<Original> originals, Iterable<NewItem> newItems) {
        if (now <= 0 || trackingStartedAt < 0) throw new IllegalArgumentException("Invalid local intake tracking time");
        LocalDate today = date(now, zone);
        LocalDate weekStarted = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        long weekStartAt = start(weekStarted, zone);
        LocalDate chartStart = today.minusDays(6);
        long chartStartAt = start(chartStart, zone);

        var configuredSources = new LinkedHashMap<String, Connection>();
        for (var source : connections) {
            var previous = configuredSources.putIfAbsent(source.key, source);
            if (previous != null && !previous.equals(source)) throw new IllegalArgumentException("Conflicting source connection");
        }

        var originalTimes = new HashMap<String, Long>();
        var sourceTimes = new HashMap<String, Map<String, Long>>();
        for (var original : originals) {
            if (!known(original.intakeAt, now)) continue;
            earliest(originalTimes, original.identity, original.intakeAt);
            if (configuredSources.containsKey(original.sourceKey)) {
                earliest(sourceTimes.computeIfAbsent(original.sourceKey, key -> new HashMap<>()), original.identity, original.intakeAt);
            }
        }

        var itemTimes = new HashMap<String, Long>();
        for (var item : newItems) {
            if (known(item.intakeAt, now)) earliest(itemTimes, item.canonicalIdentity, item.intakeAt);
        }

        int configured = 0;
        int connected = 0;
        int healthy = 0;
        var sources = new LinkedHashMap<String, SourceSummary>();
        for (var source : configuredSources.values()) {
            if (source.configured) configured++;
            if (source.connected) connected++;
            boolean automaticallyHealthy = source.automaticHealthy(now);
            if (automaticallyHealthy) healthy++;

            var counts = new HashMap<LocalDate, Integer>();
            for (long at : sourceTimes.getOrDefault(source.key, Map.of()).values()) {
                if (at >= chartStartAt) counts.merge(date(at, zone), 1, Integer::sum);
            }
            var days = new ArrayList<Day>(7);
            int total = 0;
            for (int offset = 0; offset < 7; offset++) {
                LocalDate day = chartStart.plusDays(offset);
                int count = counts.getOrDefault(day, 0);
                days.add(new Day(day, count, covers(trackingStartedAt, start(day, zone))));
                total += count;
            }
            sources.put(source.key, new SourceSummary(source, days, total, automaticallyHealthy));
        }

        return new Snapshot(today, weekStarted, trackingStartedAt, configured, connected, healthy,
                since(originalTimes, weekStartAt), since(itemTimes, weekStartAt), covers(trackingStartedAt, weekStartAt), sources);
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing local source identity");
    }

    private static boolean known(long at, long now) { return at > 0 && at <= now; }
    private static boolean covers(long trackedFrom, long startAt) { return trackedFrom > 0 && trackedFrom <= startAt; }
    private static long start(LocalDate day, ZoneId zone) { return day.atStartOfDay(zone).toInstant().toEpochMilli(); }
    private static LocalDate date(long at, ZoneId zone) { return Instant.ofEpochMilli(at).atZone(zone).toLocalDate(); }

    private static void earliest(Map<String, Long> times, String identity, long at) {
        times.merge(identity, at, Math::min);
    }

    private static int since(Map<String, Long> times, long startAt) {
        int count = 0;
        for (long at : times.values()) if (at >= startAt) count++;
        return count;
    }
}
