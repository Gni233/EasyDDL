package app.easyddl.windows;

import app.easyddl.core.AgendaSource;
import app.easyddl.core.SourceStatistics;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.json.JSONArray;

/** A local intake record kept in the same atomic write as the Windows inbox. */
final class SourceIntakeHistory {
    private static final String START = "intakeStatistics.startedAt";
    private static final String ORIGINALS = "intakeStatistics.originals";
    private static final String ITEMS = "intakeStatistics.items";
    private static final int RETAINED_DAYS = 14;

    record Input(long startedAt, List<SourceStatistics.Original> originals, List<SourceStatistics.NewItem> items) {}
    private record Original(long at, Set<String> sources) {
        Original { sources = Set.copyOf(sources); }
    }

    private final long startedAt;
    private final Map<String, Original> originals;
    private final Map<Long, Long> items;

    private SourceIntakeHistory(long startedAt, Map<String, Original> originals, Map<Long, Long> items) {
        this.startedAt = startedAt;
        this.originals = Map.copyOf(originals);
        this.items = Map.copyOf(items);
    }

    static SourceIntakeHistory empty() { return new SourceIntakeHistory(0, Map.of(), Map.of()); }

    Input snapshot() {
        var records = new ArrayList<SourceStatistics.Original>();
        originals.forEach((key, original) -> original.sources.forEach(source -> records.add(
                new SourceStatistics.Original(key, source, original.at))));
        var additions = items.entrySet().stream().map(item -> new SourceStatistics.NewItem(
                Long.toString(item.getKey()), item.getValue())).toList();
        return new Input(startedAt, List.copyOf(records), additions);
    }

    SourceIntakeHistory observe(List<DesktopInbox.Item> before, List<DesktopInbox.Item> after, Map<Long, Long> transfers, long now) {
        var knownOriginals = new HashSet<String>();
        var knownItems = new HashSet<Long>();
        for (var item : before) {
            if (item.sample()) continue;
            knownItems.add(DesktopInbox.transferredId(item.id(), transfers));
            for (var evidence : item.evidence()) if (!evidence.approximate()) knownOriginals.add(evidence.key());
        }
        var nextOriginals = new HashMap<>(originals);
        var nextItems = new HashMap<>(items);
        for (var item : after) {
            if (item.sample()) continue;
            boolean hasOriginal = false;
            for (var evidence : item.evidence()) {
                if (evidence.approximate()) continue;
                hasOriginal = true;
                if (!knownOriginals.contains(evidence.key())) nextOriginals.putIfAbsent(evidence.key(), new Original(now, sources(evidence)));
            }
            if (hasOriginal && !knownItems.contains(item.id())) nextItems.putIfAbsent(item.id(), now);
        }
        return new SourceIntakeHistory(startedAt == 0 ? now : startedAt, nextOriginals, nextItems);
    }

    SourceIntakeHistory save(List<DesktopInbox.Item> previous, Map<Long, Long> transfers, long now, ZoneId zone, Properties values) {
        long boundary = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(RETAINED_DAYS - 1L)
                .atStartOfDay(zone).toInstant().toEpochMilli();
        var retainedOriginals = new HashMap<String, Original>();
        originals.forEach((key, value) -> { if (value.at >= boundary) retainedOriginals.put(key, value); });
        var retainedItems = new HashMap<Long, Long>();
        items.forEach((id, at) -> {
            if (at >= boundary) retainedItems.merge(DesktopInbox.transferredId(id, transfers), at, Math::min);
        });
        if (!transfers.isEmpty()) {
            var joined = new HashSet<Long>();
            transfers.keySet().forEach(id -> joined.add(DesktopInbox.transferredId(id, transfers)));
            for (var old : previous) {
                long target = DesktopInbox.transferredId(old.id(), transfers);
                if (!old.sample() && joined.contains(target) && !items.containsKey(old.id())) retainedItems.remove(target);
            }
        }
        long began = startedAt == 0 ? now : Math.max(startedAt, boundary);
        var result = new SourceIntakeHistory(began, retainedOriginals, retainedItems);
        result.write(values);
        return result;
    }

    private static Set<String> sources(DesktopInbox.Evidence evidence) {
        return switch (evidence.channel()) {
            case QQ, WECHAT -> Set.of("notification:" + evidence.channel().name());
            case APP, WEB -> {
                var receipts = AgendaSource.receipts(evidence.provenance(), evidence.time()).keySet();
                yield receipts.isEmpty() ? Set.of("original:" + evidence.channel().name()) : receipts;
            }
            case CHAOXING -> {
                var provider = ChaoxingConnect.Provider.forAssignment(evidence.link());
                yield Set.of(provider == null ? "original:CHAOXING" : "course:" + provider.name());
            }
            default -> Set.of("original:" + evidence.channel().name());
        };
    }

    private void write(Properties values) {
        var recordedOriginals = new JSONArray();
        originals.forEach((key, original) -> recordedOriginals.put(new JSONArray().put(key).put(original.at).put(new JSONArray(original.sources))));
        var createdItems = new JSONArray();
        items.forEach((id, at) -> createdItems.put(new JSONArray().put(id).put(at)));
        values.setProperty(START, Long.toString(startedAt));
        values.setProperty(ORIGINALS, recordedOriginals.toString());
        values.setProperty(ITEMS, createdItems.toString());
    }

    static SourceIntakeHistory read(Properties values) {
        try {
            long startedAt = Long.parseLong(values.getProperty(START, "0"));
            if (startedAt <= 0) return empty();
            var originals = new HashMap<String, Original>();
            for (var record : new JSONArray(values.getProperty(ORIGINALS, "[]"))) {
                var row = (JSONArray) record;
                var sources = new HashSet<String>();
                for (var source : row.getJSONArray(2)) sources.add((String) source);
                if (!row.getString(0).matches("[0-9a-f]{64}") || sources.isEmpty() || sources.stream().anyMatch(String::isBlank)
                        || row.getLong(1) < startedAt) return empty();
                originals.put(row.getString(0), new Original(row.getLong(1), sources));
            }
            var items = new HashMap<Long, Long>();
            for (var record : new JSONArray(values.getProperty(ITEMS, "[]"))) {
                var row = (JSONArray) record;
                if (row.getLong(0) <= 0 || row.getLong(1) < startedAt) return empty();
                items.put(row.getLong(0), row.getLong(1));
            }
            return new SourceIntakeHistory(startedAt, originals, items);
        } catch (RuntimeException malformed) {
            return empty();
        }
    }
}
