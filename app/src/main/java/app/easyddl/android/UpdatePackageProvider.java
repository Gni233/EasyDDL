package app.easyddl.android;

import app.easyddl.core.UpdateSession;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Read-only access to the one APK explicitly handed to the Android package installer. */
public final class UpdatePackageProvider extends ContentProvider {
    static final String APK_TYPE = "application/vnd.android.package-archive";

    static Path directory(Context context) { return UpdateSession.directory(context.getCacheDir().toPath()); }

    static Uri location(Context context, String fileName) {
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".updates")
                .appendPath(fileName).build();
    }

    private Path apk(Uri uri) throws FileNotFoundException {
        var segments = uri.getPathSegments();
        if (segments.size() != 1 || !segments.get(0).matches("easyddl-android-[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}\\.apk"))
            throw new FileNotFoundException();
        var file = directory(getContext()).resolve(segments.get(0));
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new FileNotFoundException();
        return file;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return APK_TYPE; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(apk(uri).toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] fields, String selection, String[] args, String order) {
        if (fields == null) fields = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        var result = new MatrixCursor(fields, 1);
        try {
            var file = apk(uri);
            var row = new Object[fields.length];
            for (int index = 0; index < fields.length; index++) {
                row[index] = switch (fields[index]) {
                    case OpenableColumns.DISPLAY_NAME -> file.getFileName().toString();
                    case OpenableColumns.SIZE -> Files.size(file);
                    default -> null;
                };
            }
            result.addRow(row);
        } catch (java.io.IOException unavailable) { }
        return result;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
