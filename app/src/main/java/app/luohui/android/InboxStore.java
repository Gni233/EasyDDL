package app.luohui.android;

import app.luohui.core.Intake;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArraySet;

final class InboxStore extends SQLiteOpenHelper {
    static final long HOUR = 60L * 60L * 1_000L;
    private static final CopyOnWriteArraySet<Runnable> OBSERVERS = new CopyOnWriteArraySet<>();
    private static final String ENTRY_COLUMNS =
            "id, kind, title, due, updated, done, attention, demo, link, remind_sent_due, changed";

    record Entry(long id, Intake.Kind kind, String title, Long due, long updated, boolean done, boolean attention,
                 boolean demo, String link, Long reminderSentFor, boolean changed) {}
    record Evidence(Intake.Source source, String context, String body, long timestamp, String link) {}
    record Result(long id, boolean added, boolean changed) {
        static final Result IGNORED = new Result(-1, false, false);
    }

    private final Context context;

    InboxStore(Context context) {
        super(context.getApplicationContext(), "luohui-inbox.db", null, 1);
        this.context = context.getApplicationContext();
    }

    @Override public void onConfigure(SQLiteDatabase database) {
        database.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE entries (
                    id INTEGER PRIMARY KEY, item_key TEXT UNIQUE, kind TEXT NOT NULL, title TEXT NOT NULL,
                    due INTEGER, updated INTEGER NOT NULL, done INTEGER NOT NULL DEFAULT 0,
                    attention INTEGER NOT NULL DEFAULT 0, demo INTEGER NOT NULL DEFAULT 0, link TEXT,
                    remind_sent_due INTEGER, changed INTEGER NOT NULL DEFAULT 0
                )
                """);
        database.execSQL("""
                CREATE TABLE evidence (
                    id INTEGER PRIMARY KEY, entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    source TEXT NOT NULL, context TEXT NOT NULL, body TEXT NOT NULL, timestamp INTEGER NOT NULL,
                    link TEXT, fingerprint TEXT NOT NULL UNIQUE
                )
                """);
        database.execSQL("CREATE INDEX evidence_by_entry ON evidence(entry_id, timestamp)");
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        throw new IllegalStateException("No database migration from " + oldVersion + " to " + newVersion);
    }

    Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo) {
        String text = trim(body, 12_000);
        String sender = trim(origin, 240);
        if (text.isEmpty()) return Result.IGNORED;
        ZoneId zone = ZoneId.systemDefault();
        Intake.Candidate candidate = Intake.parse(source, sender, text, timestamp, zone, chosen);
        Preferences preferences = new Preferences(context);
        if (candidate == null || !demo && source != Intake.Source.IMPORT && !preferences.rule().accepts(source, candidate.kind(), sender, text)) {
            return Result.IGNORED;
        }
        // Separate samples from live data and give identical daily deliveries an idempotent key.
        String scope = demo ? "demo:" : "live:";
        String date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toString();
        String fingerprint = digest(scope + source.name() + '\n' + sender + '\n' + date + '\n' + text);
        String group = candidate.key() == null ? null : scope + candidate.key();
        SQLiteDatabase database = getWritableDatabase();
        Result result;
        database.beginTransaction();
        try {
            try (Cursor existing = database.rawQuery("SELECT entry_id FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
                if (existing.moveToFirst()) return new Result(existing.getLong(0), false, false);
            }
            Entry previous = group == null ? null : find(database, "item_key", group);
            if (previous == null && candidate.link() != null && candidate.kind() != Intake.Kind.HOMEWORK) {
                previous = findByLink(database, candidate.kind(), demo, candidate.link());
            }
            ContentValues values = new ContentValues();
            if (previous == null) {
                values.put("item_key", group);
                values.put("kind", candidate.kind().name());
                values.put("title", candidate.title());
                values.put("due", candidate.isChange() ? null : candidate.due());
                values.put("updated", timestamp);
                values.put("attention", candidate.isChange() ? 1 : 0);
                values.put("demo", demo ? 1 : 0);
                values.put("link", candidate.link());
                long id = database.insertOrThrow("entries", null, values);
                result = new Result(id, true, false);
            } else {
                boolean isNewer = timestamp >= previous.updated();
                boolean differentDue = candidate.due() != null && !Objects.equals(previous.due(), candidate.due());
                boolean canUpdateDue = differentDue && isNewer && candidate.isChange();
                values.put("updated", Math.max(timestamp, previous.updated()));
                if (candidate.link() != null && (previous.link() == null || canUpdateDue)) values.put("link", candidate.link());
                if (canUpdateDue || previous.due() == null && candidate.due() != null && !candidate.isChange()) {
                    values.put("due", candidate.due());
                    values.put("attention", 0);
                    if (canUpdateDue) values.put("changed", 1);
                } else if (candidate.isChange() && candidate.due() == null || differentDue && !candidate.isChange() && isNewer) {
                    values.put("attention", 1);
                }
                database.update("entries", values, "id = ?", new String[]{Long.toString(previous.id())});
                result = new Result(previous.id(), true, canUpdateDue);
            }
            ContentValues evidence = new ContentValues();
            evidence.put("entry_id", result.id());
            evidence.put("source", source.name());
            evidence.put("context", sender);
            evidence.put("body", text);
            evidence.put("timestamp", timestamp);
            evidence.put("link", candidate.link());
            evidence.put("fingerprint", fingerprint);
            database.insertOrThrow("evidence", null, evidence);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (!demo && source != Intake.Source.IMPORT) preferences.setLastCapture(System.currentTimeMillis());
        changed();
        if (!demo) Reminders.schedule(context);
        if (result.changed() && !demo && preferences.rule().notifyChanges()) {
            Entry changedEntry = find(result.id());
            if (changedEntry != null) Reminders.postChange(context, changedEntry);
        }
        return result;
    }

    List<Entry> all() {
        return query(null, null, "done ASC, due IS NULL ASC, due ASC, updated DESC, id DESC");
    }

    List<Entry> pendingReminders(long now) {
        return query("done = 0 AND demo = 0 AND attention = 0 AND due > ? AND (remind_sent_due IS NULL OR remind_sent_due != due)",
                new String[]{Long.toString(now)}, "due ASC");
    }

    Entry find(long id) {
        return find(getReadableDatabase(), "id", Long.toString(id));
    }

    private Entry find(SQLiteDatabase database, String key, String value) {
        try (Cursor cursor = database.rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE " + key + " = ?",
                new String[]{value})) {
            return cursor.moveToFirst() ? entry(cursor) : null;
        }
    }

    private Entry findByLink(SQLiteDatabase database, Intake.Kind kind, boolean demo, String link) {
        try (Cursor cursor = database.rawQuery(
                "SELECT " + ENTRY_COLUMNS + " FROM entries WHERE kind = ? AND demo = ? AND link = ? ORDER BY updated DESC LIMIT 1",
                new String[]{kind.name(), demo ? "1" : "0", link})) {
            return cursor.moveToFirst() ? entry(cursor) : null;
        }
    }

    private List<Entry> query(String where, String[] inputs, String order) {
        String command = "SELECT " + ENTRY_COLUMNS + " FROM entries"
                + (where == null ? "" : " WHERE " + where) + " ORDER BY " + order;
        ArrayList<Entry> entries = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(command, inputs)) {
            while (cursor.moveToNext()) entries.add(entry(cursor));
        }
        return entries;
    }

    private static Entry entry(Cursor row) {
        return new Entry(row.getLong(0), Intake.Kind.valueOf(row.getString(1)), row.getString(2),
                row.isNull(3) ? null : row.getLong(3), row.getLong(4), row.getInt(5) == 1,
                row.getInt(6) == 1, row.getInt(7) == 1, row.getString(8),
                row.isNull(9) ? null : row.getLong(9), row.getInt(10) == 1);
    }

    List<Evidence> evidence(long id) {
        ArrayList<Evidence> records = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT source, context, body, timestamp, link FROM evidence WHERE entry_id = ? ORDER BY timestamp DESC, id DESC",
                new String[]{Long.toString(id)})) {
            while (cursor.moveToNext()) {
                records.add(new Evidence(Intake.Source.valueOf(cursor.getString(0)), cursor.getString(1),
                        cursor.getString(2), cursor.getLong(3), cursor.getString(4)));
            }
        }
        return records;
    }

    void markReminded(long id, long due) {
        ContentValues values = new ContentValues();
        values.put("remind_sent_due", due);
        getWritableDatabase().update("entries", values, "id = ? AND due = ?",
                new String[]{Long.toString(id), Long.toString(due)});
    }

    void setDone(long id, boolean done) {
        ContentValues values = new ContentValues();
        values.put("done", done ? 1 : 0);
        getWritableDatabase().update("entries", values, "id = ?", new String[]{Long.toString(id)});
        changed();
        Reminders.schedule(context);
    }

    void delete(long id) {
        getWritableDatabase().delete("entries", "id = ?", new String[]{Long.toString(id)});
        changed();
        Reminders.schedule(context);
    }

    void deleteDemo() {
        getWritableDatabase().delete("entries", "demo = 1", null);
        changed();
    }

    static void subscribe(Runnable observer) {
        OBSERVERS.add(observer);
    }

    static void unsubscribe(Runnable observer) {
        OBSERVERS.remove(observer);
    }

    private static void changed() {
        for (Runnable observer : OBSERVERS) observer.run();
    }

    private static String trim(String text, int limit) {
        String clean = text == null ? "" : text.trim();
        return clean.length() > limit ? clean.substring(0, limit) : clean;
    }

    private static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                result.append(Character.forDigit((value & 0xff) >>> 4, 16));
                result.append(Character.forDigit(value & 0xf, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
