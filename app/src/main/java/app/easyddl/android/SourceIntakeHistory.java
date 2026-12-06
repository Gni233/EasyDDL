package app.easyddl.android;

import android.database.sqlite.SQLiteDatabase;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.Intake;
import app.easyddl.core.SourceStatistics;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Local write times only, kept in the same transaction as the inbox changes. */
final class SourceIntakeHistory {
    private static final int RETAINED_DAYS = 14;

    record Input(long startedAt, List<SourceStatistics.Original> originals, List<SourceStatistics.NewItem> items) {}

    private SourceIntakeHistory() {}

    static void create(SQLiteDatabase database, long now) {
        database.execSQL("CREATE TABLE intake_tracking (id INTEGER PRIMARY KEY CHECK (id = 1), started_at INTEGER NOT NULL)");
        database.execSQL("INSERT INTO intake_tracking (id, started_at) VALUES (1, ?)", new Object[]{now});
        database.execSQL("""
                CREATE TABLE intake_originals (
                    fingerprint TEXT PRIMARY KEY NOT NULL, source_key TEXT NOT NULL, intake_at INTEGER NOT NULL
                )
                """);
        database.execSQL("CREATE INDEX intake_originals_by_time ON intake_originals(intake_at)");
        database.execSQL("CREATE TABLE intake_items (entry_id INTEGER PRIMARY KEY, intake_at INTEGER NOT NULL)");
        database.execSQL("CREATE INDEX intake_items_by_time ON intake_items(intake_at)");
    }

    static void item(SQLiteDatabase database, long id, long now) {
        if (!track(database, now)) return;
        database.execSQL("INSERT OR IGNORE INTO intake_items (entry_id, intake_at) VALUES (?, ?)", new Object[]{id, now});
    }

    static void discardEmptyItem(SQLiteDatabase database, long id) {
        database.execSQL("DELETE FROM intake_items WHERE entry_id = ? AND NOT EXISTS (SELECT 1 FROM evidence WHERE entry_id = ?)",
                new Object[]{id, id});
    }

    static void original(SQLiteDatabase database, long id, String fingerprint, Intake.Source source, String sourceKey,
                         boolean web, boolean formalCourse, String link, long now) {
        if (!track(database, now)) return;
        database.execSQL("""
                INSERT OR IGNORE INTO intake_originals (fingerprint, source_key, intake_at)
                SELECT ?, ?, ? FROM entries WHERE id = ? AND demo = 0
                """, new Object[]{fingerprint, key(source, sourceKey, web, formalCourse, link), now, id});
    }

    private static String key(Intake.Source source, String sourceKey, boolean web, boolean formalCourse, String link) {
        if (source == Intake.Source.APP || web) {
            return sourceKey.isEmpty() ? web ? "original:WEB" : "original:APP" : sourceKey;
        }
        if (source == Intake.Source.CHAOXING && formalCourse) {
            for (var provider : Provider.values()) if (provider.accepts(link)) return "course:" + provider.name();
            return "original:CHAOXING";
        }
        return switch (source) {
            case QQ, WECHAT, CHAOXING -> "notification:" + source.name();
            default -> "original:" + source.name();
        };
    }

    static void merge(SQLiteDatabase database, long from, long to) {
        String[] ids = {Long.toString(from), Long.toString(to)};
        long earliest = 0;
        try (var rows = database.rawQuery("SELECT COUNT(*), MIN(intake_at) FROM intake_items WHERE entry_id IN (?, ?)", ids)) {
            if (rows.moveToFirst() && rows.getInt(0) == 2) earliest = rows.getLong(1);
        }
        // An older untracked entry is not newly acquired just because a recent duplicate merges into it.
        if (earliest == 0) database.delete("intake_items", "entry_id IN (?, ?)", ids);
        else {
            database.execSQL("UPDATE intake_items SET intake_at = ? WHERE entry_id = ?", new Object[]{earliest, to});
            database.delete("intake_items", "entry_id = ?", new String[]{Long.toString(from)});
        }
    }

    static Input read(SQLiteDatabase database, long now, ZoneId zone) {
        var originals = new ArrayList<SourceStatistics.Original>();
        var items = new ArrayList<SourceStatistics.NewItem>();
        long boundary = boundary(now, zone);
        String cutoff = Long.toString(boundary);
        String latest = Long.toString(now);
        long start = 0;
        try (var rows = database.rawQuery("""
                SELECT 0, '', '', started_at FROM intake_tracking WHERE id = 1
                UNION ALL SELECT 1, fingerprint, source_key, intake_at FROM intake_originals WHERE intake_at BETWEEN ? AND ?
                UNION ALL SELECT 2, CAST(entry_id AS TEXT), '', intake_at FROM intake_items WHERE intake_at BETWEEN ? AND ?
                """, new String[]{cutoff, latest, cutoff, latest})) {
            while (rows.moveToNext()) {
                long time = rows.getLong(3);
                switch (rows.getInt(0)) {
                    case 0 -> start = Math.max(time, boundary);
                    case 1 -> originals.add(new SourceStatistics.Original(rows.getString(1), rows.getString(2), time));
                    default -> items.add(new SourceStatistics.NewItem(rows.getString(1), time));
                }
            }
        }
        return new Input(start, List.copyOf(originals), List.copyOf(items));
    }

    private static boolean track(SQLiteDatabase database, long now) {
        long start;
        try (var query = database.compileStatement("SELECT started_at FROM intake_tracking WHERE id = 1")) {
            start = query.simpleQueryForLong();
        }
        if (now < start) return false;
        long cutoff = boundary(now, ZoneId.systemDefault());
        if (cutoff > start) {
            String[] older = {Long.toString(cutoff)};
            database.delete("intake_originals", "intake_at < ?", older);
            database.delete("intake_items", "intake_at < ?", older);
            database.execSQL("UPDATE intake_tracking SET started_at = ? WHERE id = 1", new Object[]{cutoff});
        }
        return true;
    }

    private static long boundary(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(RETAINED_DAYS - 1L)
                .atStartOfDay(zone).toInstant().toEpochMilli();
    }
}
