package app.luohui.android;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import app.luohui.core.CourseLinks;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Device-only drafts. Attachments are references to user-selected documents. */
final class CourseSummaryDrafts extends SQLiteOpenHelper {
    record Answer(String text, List<CourseDraftAttachments.File> files) {
        Answer { files = List.copyOf(files); }
        boolean empty() { return text.isEmpty() && files.isEmpty(); }
    }

    record Saved(String key, Answer answer) {}
    record Edit(String slot, String baseline, Answer answer, String revision) {
        Edit(String slot, String baseline, Answer answer) { this(slot, baseline, answer, UUID.randomUUID().toString()); }
    }
    record PageDraft(String key, String origin, List<Edit> edits) {}
    record EditorRetirement(PageDraft remaining, int removed) {}

    private final ContentResolver resolver;

    CourseSummaryDrafts(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "course-summary-drafts.db").getAbsolutePath(), null, 3);
        resolver = context.getContentResolver();
    }

    @Override public void onConfigure(SQLiteDatabase database) {
        database.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE drafts (assignment TEXT PRIMARY KEY NOT NULL, entry INTEGER NOT NULL, answer TEXT NOT NULL)");
        database.execSQL("CREATE INDEX draft_entries ON drafts(entry)");
        database.execSQL("CREATE TABLE attachments (assignment TEXT NOT NULL REFERENCES drafts(assignment) ON DELETE CASCADE,"
                + " position INTEGER NOT NULL, uri TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(assignment, position))");
        database.execSQL("CREATE INDEX draft_attachment_uris ON attachments(uri)");
        database.execSQL("CREATE TABLE grants (uri TEXT PRIMARY KEY NOT NULL)");
        createEdits(database);
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        if (newVersion != 3 || oldVersion < 1 || oldVersion > 2) throw new IllegalStateException("Unsupported course draft database version.");
        if (oldVersion == 1) createEdits(database);
        else database.execSQL("ALTER TABLE editor_drafts ADD COLUMN revision TEXT NOT NULL DEFAULT ''");
    }

    private static void createEdits(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE editor_drafts (assignment TEXT NOT NULL, entry INTEGER NOT NULL, slot TEXT NOT NULL,"
                + " baseline TEXT NOT NULL, answer TEXT NOT NULL, origin TEXT NOT NULL, revision TEXT NOT NULL, PRIMARY KEY(assignment,slot))");
        database.execSQL("CREATE INDEX editor_draft_entries ON editor_drafts(entry)");
        database.execSQL("CREATE TABLE editor_attachments (assignment TEXT NOT NULL, slot TEXT NOT NULL, position INTEGER NOT NULL,"
                + " uri TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(assignment,slot,position),"
                + " FOREIGN KEY(assignment,slot) REFERENCES editor_drafts(assignment,slot) ON DELETE CASCADE)");
        database.execSQL("CREATE INDEX editor_attachment_uris ON editor_attachments(uri)");
    }

    synchronized Saved find(long entry, String assignment) {
        var database = getReadableDatabase();
        String key = null;
        String text = "";
        try (var rows = database.rawQuery("SELECT assignment,answer FROM drafts WHERE assignment = ? OR entry = ?",
                new String[]{assignment, Long.toString(entry)})) {
            boolean ambiguous = false;
            while (rows.moveToNext()) {
                String candidate = rows.getString(0);
                if (assignment.equals(candidate)) {
                    key = candidate;
                    text = rows.getString(1);
                    ambiguous = false;
                    break;
                }
                if (!CourseLinks.issuedAnswerOf(candidate, assignment) && !CourseLinks.issuedAnswerOf(assignment, candidate)) continue;
                if (key != null) ambiguous = true;
                key = candidate;
                text = rows.getString(1);
            }
            if (key == null || ambiguous) return new Saved(assignment, new Answer("", List.of()));
        }
        return new Saved(key, answer(database, key, text));
    }

    private static Answer answer(SQLiteDatabase database, String key, String text) {
        var files = new ArrayList<CourseDraftAttachments.File>();
        try (var rows = database.rawQuery("SELECT uri,name FROM attachments WHERE assignment = ? ORDER BY position", new String[]{key})) {
            while (rows.moveToNext()) files.add(new CourseDraftAttachments.File(Uri.parse(rows.getString(0)), rows.getString(1)));
        }
        return new Answer(text, files);
    }

    synchronized void store(long entry, String key, Answer next, List<Uri> mayPersist) {
        var database = getWritableDatabase();
        database.beginTransaction();
        try {
            database.delete("drafts", "assignment = ?", new String[]{key});
            if (!next.empty()) {
                var parent = new ContentValues();
                parent.put("assignment", key);
                parent.put("entry", entry);
                parent.put("answer", next.text());
                database.insertOrThrow("drafts", null, parent);
                int index = 0;
                for (var file : next.files()) {
                    var row = new ContentValues();
                    row.put("assignment", key);
                    row.put("position", index++);
                    row.put("uri", file.address().toString());
                    row.put("name", file.name());
                    database.insertOrThrow("attachments", null, row);
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        for (var uri : mayPersist) if (next.files().stream().anyMatch(file -> file.address().equals(uri))) retain(database, uri);
        releaseUnused(database);
    }

    synchronized boolean retire(String key, Answer expected) {
        var database = getWritableDatabase();
        boolean removed = false;
        database.beginTransaction();
        try {
            try (var rows = database.rawQuery("SELECT answer FROM drafts WHERE assignment = ?", new String[]{key})) {
                if (rows.moveToFirst() && expected.equals(answer(database, key, rows.getString(0)))) {
                    removed = database.delete("drafts", "assignment = ?", new String[]{key}) == 1;
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (removed) releaseUnused(database);
        return removed;
    }

    synchronized PageDraft findEditor(long entry, String assignment) {
        var database = getReadableDatabase();
        String key = assignment;
        try (var rows = database.rawQuery("SELECT DISTINCT assignment FROM editor_drafts WHERE assignment = ? OR entry = ?",
                new String[]{assignment, Long.toString(entry)})) {
            String alternate = null;
            boolean ambiguous = false;
            while (rows.moveToNext()) {
                String candidate = rows.getString(0);
                if (candidate.equals(assignment)) {
                    alternate = null;
                    break;
                }
                if (!CourseLinks.issuedAnswerOf(candidate, assignment) && !CourseLinks.issuedAnswerOf(assignment, candidate)) continue;
                if (alternate != null) ambiguous = true;
                alternate = candidate;
            }
            if (alternate != null && !ambiguous) key = alternate;
        }
        return readEditor(database, key);
    }

    private static PageDraft readEditor(SQLiteDatabase database, String key) {
        var edits = new ArrayList<Edit>();
        String origin = "";
        try (var rows = database.rawQuery("SELECT slot,baseline,answer,origin,revision FROM editor_drafts WHERE assignment = ? ORDER BY slot",
                new String[]{key})) {
            while (rows.moveToNext()) {
                String slot = rows.getString(0);
                var files = new ArrayList<CourseDraftAttachments.File>();
                try (var attachments = database.rawQuery("SELECT uri,name FROM editor_attachments"
                        + " WHERE assignment = ? AND slot = ? ORDER BY position", new String[]{key,slot})) {
                    while (attachments.moveToNext()) files.add(new CourseDraftAttachments.File(Uri.parse(attachments.getString(0)), attachments.getString(1)));
                }
                origin = rows.getString(3);
                edits.add(new Edit(slot, rows.getString(1), new Answer(rows.getString(2), files), rows.getString(4)));
            }
        }
        return new PageDraft(key, origin, List.copyOf(edits));
    }

    synchronized void saveEditor(long entry, String key, String origin, List<Edit> changes, List<Uri> mayPersist) {
        var database = getWritableDatabase();
        database.beginTransaction();
        try {
            for (var edit : changes) {
                database.delete("editor_drafts", "assignment = ? AND slot = ?", new String[]{key,edit.slot()});
                var answer = edit.answer();
                if (answer.files().isEmpty() && edit.baseline().equals(answer.text())) continue;
                var row = new ContentValues();
                row.put("assignment", key);
                row.put("entry", entry);
                row.put("slot", edit.slot());
                row.put("baseline", edit.baseline());
                row.put("answer", answer.text());
                row.put("origin", origin);
                row.put("revision", edit.revision());
                database.insertOrThrow("editor_drafts", null, row);
                int index = 0;
                for (var file : answer.files()) {
                    var attachment = new ContentValues();
                    attachment.put("assignment", key);
                    attachment.put("slot", edit.slot());
                    attachment.put("position", index++);
                    attachment.put("uri", file.address().toString());
                    attachment.put("name", file.name());
                    database.insertOrThrow("editor_attachments", null, attachment);
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        for (var uri : mayPersist) retain(database, uri);
        releaseUnused(database);
    }

    synchronized EditorRetirement retireEditor(String key, Map<String, String> versions) {
        var database = getWritableDatabase();
        int removed = 0;
        PageDraft remaining;
        database.beginTransaction();
        try {
            for (var version : versions.entrySet()) {
                removed += database.delete("editor_drafts", "assignment = ? AND slot = ? AND revision = ?",
                        new String[]{key, version.getKey(), version.getValue()});
            }
            remaining = readEditor(database, key);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (removed > 0) releaseUnused(database);
        return new EditorRetirement(remaining, removed);
    }

    synchronized void removeEditor(String key) {
        var database = getWritableDatabase();
        database.delete("editor_drafts", "assignment = ?", new String[]{key});
        releaseUnused(database);
    }

    private void retain(SQLiteDatabase database, Uri uri) {
        try {
            if (resolver.getPersistedUriPermissions().stream().anyMatch(grant -> grant.isReadPermission() && uri.equals(grant.getUri()))) return;
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            var row = new ContentValues();
            row.put("uri", uri.toString());
            database.insertWithOnConflict("grants", null, row, SQLiteDatabase.CONFLICT_IGNORE);
        } catch (SecurityException unavailable) {
            // A temporary document grant can still be used for this edit.
        }
    }

    private void releaseUnused(SQLiteDatabase database) {
        var unused = new ArrayList<String>();
        try (var rows = database.rawQuery("SELECT uri FROM grants WHERE NOT EXISTS"
                + " (SELECT 1 FROM attachments WHERE attachments.uri = grants.uri) AND NOT EXISTS"
                + " (SELECT 1 FROM editor_attachments WHERE editor_attachments.uri = grants.uri)", null)) {
            while (rows.moveToNext()) unused.add(rows.getString(0));
        }
        for (var uri : unused) {
            try { resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException expired) { }
            database.delete("grants", "uri = ?", new String[]{uri});
        }
    }
}
