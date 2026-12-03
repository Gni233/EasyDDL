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

/** Device-only drafts. Attachments are references to user-selected documents. */
final class CourseSummaryDrafts extends SQLiteOpenHelper {
    record Answer(String text, List<CourseDraftAttachments.File> files) {
        Answer { files = List.copyOf(files); }
        boolean empty() { return text.isEmpty() && files.isEmpty(); }
    }

    record Saved(String key, Answer answer) {}

    private final ContentResolver resolver;

    CourseSummaryDrafts(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "course-summary-drafts.db").getAbsolutePath(), null, 1);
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
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported course draft database version.");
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
                + " (SELECT 1 FROM attachments WHERE attachments.uri = grants.uri)", null)) {
            while (rows.moveToNext()) unused.add(rows.getString(0));
        }
        for (var uri : unused) {
            try { resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException expired) { }
            database.delete("grants", "uri = ?", new String[]{uri});
        }
    }
}
