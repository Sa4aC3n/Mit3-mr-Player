package com.omniplayer.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, secure, token-gated read-only ContentProvider for sharing local media files
 * (file:// URIs) via Android's ACTION_SEND without ever exposing raw file paths or triggering
 * FileUriExposedException on Android 7+.
 */
public final class MediaFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.omniplayer.app.share";
    private static final Map<String, File> SHARED_TOKENS = new ConcurrentHashMap<>();

    public static Uri registerFileForShare(File file) {
        if (file == null || !file.exists() || !file.isFile()) return null;
        if (SHARED_TOKENS.size() > 64) {
            SHARED_TOKENS.clear();
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        SHARED_TOKENS.put(token, file);
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(token)
                .appendPath(file.getName())
                .build();
    }

    private static File resolveFile(Uri uri) {
        if (uri == null) return null;
        java.util.List<String> segs = uri.getPathSegments();
        if (segs == null || segs.isEmpty()) return null;
        File f = SHARED_TOKENS.get(segs.get(0));
        return (f != null && f.exists() && f.isFile()) ? f : null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        File f = resolveFile(uri);
        if (f == null) return "application/octet-stream";
        String ext = MediaFormats.ext(f.getName()).toLowerCase(Locale.US);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null && !mime.isEmpty()) return mime;
        if (MediaFormats.isVideoExt(ext)) return "video/*";
        if (MediaFormats.isAudioExt(ext)) return "audio/*";
        return "application/octet-stream";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolveFile(uri);
        if (f == null) return null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor mc = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            else row[i] = null;
        }
        mc.addRow(row);
        return mc;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolveFile(uri);
        if (f == null) throw new FileNotFoundException("Shared file no longer available");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
